package org.rpgengine.inference.contract;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Chapter contract, version 1 (P22.13-C, docs/21 section 15h, docs/08 section 8). It serves chapters, which retell summaries, and books,
 * which retell chapters.
 *
 * <p>A {@code proposed} output is accepted only when all of these hold:
 * <ul>
 *   <li>Structure: exact field set; a title of at most {@value #MAX_TITLE}, a text of at most {@value #MAX_TEXT} and a line of at most
 *       {@value #MAX_LINE} characters, none of them blank, plain text only.</li>
 *   <li>Coverage: {@code parts} lists every supplied part ({@code part-not-covered}) and nothing else ({@code unknown-reference}).</li>
 *   <li>Grounding: every number and every quoted span of four or more characters occurs in supplied text
 *       ({@code unsupported-number}, {@code unsupported-quote}).</li>
 *   <li>Scope and language: no guard marker, glossary renderings respected, not dominated by the other supported language.</li>
 * </ul>
 * Whether the text leaves out what matters is beyond these checks. That is why the turning points of the story also stand beside the
 * chapters in every context that has them.
 */
public final class ChapterContract implements TaskContract<ChapterContext, ChapterProposal> {
    /** Classpath resource of the output schema. */
    static final String SCHEMA_RESOURCE = "/ai-contract/1/chapter.schema.json";
    /** Ordered body fields; the schema drift test compares them with the bundled schema. */
    static final List<String> BODY_FIELDS = List.of("title", "text", "line", "parts", "reasonCode");
    static final Set<String> STATUSES = Set.of("proposed", "cannot-complete");
    static final Set<String> REASONS = Set.of("missing-information", "out-of-scope");
    /** Longest title. */
    public static final int MAX_TITLE = 80;
    /** Longest text. */
    public static final int MAX_TEXT = 1200;
    /** Longest line. */
    public static final int MAX_LINE = 200;

    static final String TASK_INSTRUCTION = """
            Task: chapter of a story that has been played. Retell the supplied parts in their order as \
            one text for later recall by the same audience: what happened, what it led to, who matters \
            in it and what is still open. level says whether the parts are summaries of one chapter or \
            chapters of one book. The parts are derived notes; the milestones are recorded facts, so \
            they win where a part differs, and the text must not pass over a milestone that changes how \
            things stand. Leave out detail that nothing came of. Keep what a part calls uncertain \
            uncertain. title names the chapter in a few words, without a number and without telling \
            more than the text. line is one sentence that would be enough if only it remained. List \
            every supplied part identity in parts and nothing else. Do not invent events, consequences, \
            quotations, numbers or current values such as resources or locations, and do not guess what \
            comes next. Quote only text that appears verbatim in CONTEXT. If the parts cannot be retold \
            within these rules, return cannot-complete. Unused fields are null or empty arrays.""";

    private final String schema = ContractEnvelope.resource(SCHEMA_RESOURCE);
    private final String templateHash = ContractEnvelope.sha256(ContractEnvelope.SHARED_INSTRUCTION + "\n"
            + TASK_INSTRUCTION + "\n" + schema);

    /** @return {@link TaskKind#CHAPTER} */
    @Override
    public TaskKind kind() {
        return TaskKind.CHAPTER;
    }

    /** @return the bundled chapter schema text */
    @Override
    public String outputSchema() {
        return schema;
    }

    /** @return SHA-256 of the shared instruction, task instruction and schema */
    @Override
    public String templateHash() {
        return templateHash;
    }

    /** {@inheritDoc} */
    @Override
    public RenderedTask render(ChapterContext context, List<ContractViolation> repair) {
        return ContractEnvelope.render(TaskKind.CHAPTER, context, TASK_INSTRUCTION, data(context), repair);
    }

    /** Ordered context tree in supplied order, so equal contexts digest equally. */
    static Map<String, Object> data(ChapterContext context) {
        var data = new LinkedHashMap<String, Object>();
        data.put("level", context.book() ? "book" : "chapter");
        data.put("parts", context.parts().stream().map(part -> IntentContract.ordered("id", part.id(), "text", part.text())).toList());
        data.put("milestones", context.milestones().stream()
                .map(milestone -> IntentContract.ordered("id", milestone.id(), "text", milestone.text())).toList());
        data.put("glossary", ContractEnvelope.glossary(context.glossary()));
        return data;
    }

    /** {@inheritDoc} */
    @Override
    public Validation<ChapterProposal> validate(ChapterContext context, String output) {
        var violations = new ArrayList<ContractViolation>();
        var warnings = new ArrayList<String>();
        var reader = new StrictJson(violations);
        String digest = ContractEnvelope.sha256(ContractEnvelope.json(data(context)));
        Map<String, Object> root = ContractEnvelope.root(reader, output, TaskKind.CHAPTER, context.binding(), digest, STATUSES);
        if (root == null) {
            return Validation.rejected(violations, warnings);
        }
        Map<String, Object> body = reader.object(root.get("body"), "/body", Set.copyOf(BODY_FIELDS));
        Object status = root.get("status");
        if (body == null || !(status instanceof String) || !STATUSES.contains(status)) {
            return Validation.rejected(violations, warnings);
        }
        ChapterProposal proposal;
        if (status.equals("cannot-complete")) {
            for (String field : List.of("title", "text", "line", "parts")) {
                IntentContract.requireEmpty(reader, body, field);
            }
            String reason = reader.choice(body, "reasonCode", "/body", REASONS, false);
            proposal = reason == null ? null : new ChapterProposal.CannotTell(reason);
        } else {
            proposal = told(context, reader, body, warnings);
        }
        return violations.isEmpty() && proposal != null ? new Validation<>(proposal, violations, warnings)
                : Validation.rejected(violations.isEmpty()
                        ? List.of(ContractViolation.structural("unexpected-type", "/body")) : violations, warnings);
    }

    /** Validate a proposed chapter; returns null when any part is unreadable. */
    private static ChapterProposal told(ChapterContext context, StrictJson reader, Map<String, Object> body, List<String> warnings) {
        IntentContract.requireEmpty(reader, body, "reasonCode");
        var texts = new ArrayList<PublicText.Located>();
        String title = text(reader, body, "title", MAX_TITLE, texts);
        String text = text(reader, body, "text", MAX_TEXT, texts);
        String line = text(reader, body, "line", MAX_LINE, texts);
        List<String> covered = reader.references(body, "parts", "/body", ChapterContext.MAX_PARTS);
        if (covered != null) {
            var supplied = context.parts().stream().map(ChapterContext.Part::id).toList();
            for (int index = 0; index < covered.size(); index++) {
                if (!supplied.contains(covered.get(index))) {
                    reader.semantic("unknown-reference", "/body/parts/" + index);
                }
            }
            if (!covered.containsAll(supplied)) {
                // Reported once at the list: naming the missing part in a pointer would mix context into it.
                reader.semantic("part-not-covered", "/body/parts");
            }
        }
        var supplied = new ArrayList<String>();
        context.parts().forEach(part -> supplied.add(part.text()));
        context.milestones().forEach(milestone -> supplied.add(milestone.text()));
        context.glossary().forEach(term -> supplied.add(term.rendering()));
        // Grounded quotations keep their source language, so they are excluded from the locale signal.
        PublicText.check(reader, context, texts, SummaryContract.grounded(reader, supplied, texts), warnings);
        return title == null || text == null || line == null || covered == null ? null : new ChapterProposal.Told(title, text, line);
    }

    /** Read one required text and remember where it stands; returns null after recording a violation. */
    private static String text(StrictJson reader, Map<String, Object> body, String field, int max, List<PublicText.Located> texts) {
        String text = reader.text(body, field, "/body", max, false);
        if (text == null) {
            return null;
        }
        if (text.isBlank()) {
            reader.structural("missing-value", "/body/" + field);
        }
        texts.add(new PublicText.Located("/body/" + field, text));
        return text;
    }
}
