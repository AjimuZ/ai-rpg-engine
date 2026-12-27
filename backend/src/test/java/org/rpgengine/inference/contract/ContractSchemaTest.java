package org.rpgengine.inference.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;

/**
 * Drift between the bundled output schemas (which only constrain generation) and the independent
 * Java validators: every object in a schema must list exactly the validator's field set, require
 * all of it (strict structured-output style) and forbid additional properties.
 */
class ContractSchemaTest {
    static JsonNode schema(TaskContract<?, ?> contract) {
        return ContractFixtures.JSON.readTree(contract.outputSchema());
    }

    static void assertClosedObject(JsonNode node, List<String> fields) {
        assertThat(node.path("additionalProperties").asBoolean(true)).isFalse();
        var properties = new ArrayList<String>(node.path("properties").propertyNames());
        var required = new ArrayList<String>();
        node.path("required").forEach(value -> required.add(value.asString()));
        assertThat(properties).containsExactlyElementsOf(fields);
        assertThat(required).containsExactlyElementsOf(fields);
    }

    @Test
    void intentSchemaMatchesTheValidatorFieldSets() {
        JsonNode root = schema(new IntentContract());
        assertClosedObject(root, ContractEnvelope.RESPONSE_FIELDS);
        JsonNode body = root.path("properties").path("body");
        assertClosedObject(body, IntentContract.BODY_FIELDS);
        JsonNode clarification = body.path("properties").path("clarification");
        assertClosedObject(clarification, IntentContract.CLARIFICATION_FIELDS);
        assertClosedObject(clarification.path("properties").path("interpretations").path("items"),
                IntentContract.INTERPRETATION_FIELDS);
        var statuses = new ArrayList<String>();
        root.path("properties").path("status").path("enum").forEach(v -> statuses.add(v.asString()));
        assertThat(statuses).containsExactlyInAnyOrderElementsOf(IntentContract.STATUSES);
    }

    @Test
    void narrationSchemaMatchesTheValidatorFieldSets() {
        JsonNode root = schema(new NarrationContract());
        assertClosedObject(root, ContractEnvelope.RESPONSE_FIELDS);
        JsonNode body = root.path("properties").path("body");
        assertClosedObject(body, NarrationContract.BODY_FIELDS);
        assertClosedObject(body.path("properties").path("passages").path("items"), NarrationContract.PASSAGE_FIELDS);
        assertClosedObject(body.path("properties").path("suggestions").path("items"), NarrationContract.SUGGESTION_FIELDS);
        assertThat(body.path("properties").path("suggestions").path("maxItems").asInt()).isEqualTo(3);
        assertThat(body.path("properties").path("passages").path("items").path("properties").path("text")
                .path("maxLength").asInt()).isEqualTo(NarrationContract.MAX_PASSAGE);
    }

    @Test
    void summarySchemaMatchesTheValidatorFieldSets() {
        JsonNode root = schema(new SummaryContract(TaskKind.SUMMARY));
        assertThat(root).isEqualTo(schema(new SummaryContract(TaskKind.SUMMARY_PRIVILEGED)));
        assertClosedObject(root, ContractEnvelope.RESPONSE_FIELDS);
        JsonNode body = root.path("properties").path("body");
        assertClosedObject(body, SummaryContract.BODY_FIELDS);
        assertClosedObject(body.path("properties").path("obligations").path("items"), SummaryContract.NOTE_FIELDS);
        assertClosedObject(body.path("properties").path("uncertainties").path("items"), SummaryContract.NOTE_FIELDS);
        assertThat(body.path("properties").path("summary").path("maxLength").asInt())
                .isEqualTo(SummaryContract.MAX_SUMMARY);
        assertThat(body.path("properties").path("coveredEvents").path("maxItems").asInt())
                .isEqualTo(SummaryContext.MAX_EVENTS);
        var kinds = new ArrayList<String>();
        root.path("properties").path("taskKind").path("enum").forEach(v -> kinds.add(v.asString()));
        assertThat(kinds).containsExactly(TaskKind.SUMMARY.wire(), TaskKind.SUMMARY_PRIVILEGED.wire());
    }

    @Test
    void chapterSchemaMatchesTheValidatorFieldSets() {
        JsonNode root = schema(new ChapterContract());
        assertClosedObject(root, ContractEnvelope.RESPONSE_FIELDS);
        JsonNode body = root.path("properties").path("body");
        assertClosedObject(body, ChapterContract.BODY_FIELDS);
        assertThat(body.path("properties").path("title").path("maxLength").asInt()).isEqualTo(ChapterContract.MAX_TITLE);
        assertThat(body.path("properties").path("text").path("maxLength").asInt()).isEqualTo(ChapterContract.MAX_TEXT);
        assertThat(body.path("properties").path("line").path("maxLength").asInt()).isEqualTo(ChapterContract.MAX_LINE);
        assertThat(body.path("properties").path("parts").path("maxItems").asInt()).isEqualTo(ChapterContext.MAX_PARTS);
        assertThat(root.path("properties").path("taskKind").path("enum").get(0).asString()).isEqualTo(TaskKind.CHAPTER.wire());
    }

    @Test
    void questPlanSchemaMatchesTheValidatorFieldSets() {
        JsonNode root = schema(new QuestPlanContract(TaskKind.QUEST_PLAN));
        assertThat(root).isEqualTo(schema(new QuestPlanContract(TaskKind.QUEST_PLAN_REFINE)));
        assertClosedObject(root, ContractEnvelope.RESPONSE_FIELDS);
        JsonNode body = root.path("properties").path("body");
        assertClosedObject(body, QuestPlanContract.BODY_FIELDS);
        JsonNode fields = body.path("properties");
        assertClosedObject(fields.path("participants").path("items"), QuestPlanContract.PARTICIPANT_FIELDS);
        assertClosedObject(fields.path("secrets").path("items"), QuestPlanContract.SECRET_FIELDS);
        assertClosedObject(fields.path("nodes").path("items"), QuestPlanContract.NODE_FIELDS);
        assertClosedObject(fields.path("branches").path("items"), QuestPlanContract.BRANCH_FIELDS);
        assertClosedObject(fields.path("failureAndAbandonment"), QuestPlanContract.FAILURE_FIELDS);
        assertClosedObject(fields.path("pendingEventProposals").path("items"), QuestPlanContract.EVENT_FIELDS);
        assertClosedObject(fields.path("assumptions").path("items"), QuestPlanContract.ASSUMPTION_FIELDS);
        JsonNode predicate = root.path("$defs").path("predicate");
        assertClosedObject(predicate, PlanPredicate.FIELDS);
        var operators = new ArrayList<String>();
        predicate.path("properties").path("op").path("enum").forEach(v -> operators.add(v.asString()));
        assertThat(operators).containsExactlyElementsOf(PlanPredicate.OPERATORS);
        assertThat(fields.path("nodes").path("maxItems").asInt()).isEqualTo(QuestPlanContract.MAX_NODES);
        assertThat(fields.path("branches").path("maxItems").asInt()).isEqualTo(QuestPlanContract.MAX_BRANCHES);
        assertThat(fields.path("validationMetadata").path("type").asString()).isEqualTo("null");
        var statuses = new ArrayList<String>();
        root.path("properties").path("status").path("enum").forEach(v -> statuses.add(v.asString()));
        assertThat(statuses).containsExactlyInAnyOrderElementsOf(QuestPlanContract.STATUSES);
    }

    @Test
    void tacticSchemaMatchesTheValidatorFieldSets() {
        JsonNode root = schema(new TacticContract());
        assertClosedObject(root, ContractEnvelope.RESPONSE_FIELDS);
        assertClosedObject(root.path("properties").path("body"), TacticContract.BODY_FIELDS);
        var kinds = new ArrayList<String>();
        root.path("properties").path("taskKind").path("enum").forEach(v -> kinds.add(v.asString()));
        assertThat(kinds).containsExactly(TaskKind.TACTIC.wire());
        var statuses = new ArrayList<String>();
        root.path("properties").path("status").path("enum").forEach(v -> statuses.add(v.asString()));
        assertThat(statuses).containsExactlyInAnyOrderElementsOf(TacticContract.STATUSES);
        var reasons = new ArrayList<String>();
        root.path("properties").path("body").path("properties").path("reasonCode").path("enum")
                .forEach(v -> reasons.add(v.isNull() ? null : v.asString()));
        var expected = new ArrayList<String>(TacticContract.TACTIC_REASONS);
        expected.addAll(TacticContract.CANNOT_REASONS);
        expected.add(null);
        assertThat(reasons).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(root.path("properties").path("body").path("properties").path("candidateActionId").path("maxLength").asInt())
                .isEqualTo(TacticContract.MAX_CANDIDATE_ID);
    }

    @Test
    void combatReplySchemaMatchesTheValidatorFieldSets() {
        JsonNode root = schema(new CombatReplyContract());
        assertClosedObject(root, ContractEnvelope.RESPONSE_FIELDS);
        JsonNode body = root.path("properties").path("body");
        assertClosedObject(body, CombatReplyContract.BODY_FIELDS);
        var kinds = new ArrayList<String>();
        root.path("properties").path("taskKind").path("enum").forEach(v -> kinds.add(v.asString()));
        assertThat(kinds).containsExactly(TaskKind.COMBAT_REPLY.wire());
        var statuses = new ArrayList<String>();
        root.path("properties").path("status").path("enum").forEach(v -> statuses.add(v.asString()));
        assertThat(statuses).containsExactlyInAnyOrderElementsOf(CombatReplyContract.STATUSES);
        var reasons = new ArrayList<String>();
        body.path("properties").path("reasonCode").path("enum").forEach(v -> reasons.add(v.isNull() ? null : v.asString()));
        var expected = new ArrayList<String>(CombatReplyContract.REASONS);
        expected.add(null);
        assertThat(reasons).containsExactlyInAnyOrderElementsOf(expected);
        for (String line : List.of("speech", "narration")) {
            assertThat(body.path("properties").path(line).path("maxLength").asInt()).isEqualTo(CombatReplyContract.MAX_LINE);
        }
        assertThat(body.path("properties").path("references").path("maxItems").asInt())
                .isEqualTo(CombatReplyContract.MAX_REFERENCES);
    }

    @Test
    void characterReplySchemaMatchesTheValidatorFieldSets() {
        JsonNode root = schema(new CharacterReplyContract());
        assertClosedObject(root, ContractEnvelope.RESPONSE_FIELDS);
        JsonNode body = root.path("properties").path("body");
        assertClosedObject(body, CharacterReplyContract.BODY_FIELDS);
        JsonNode suggestions = body.path("properties").path("suggestions");
        assertClosedObject(suggestions.path("items"), CharacterReplyContract.SUGGESTION_FIELDS);
        assertThat(choices(root.path("properties").path("taskKind"))).containsExactly(TaskKind.CHARACTER_REPLY.wire());
        assertThat(choices(root.path("properties").path("status")))
                .containsExactlyInAnyOrderElementsOf(CharacterReplyContract.STATUSES);
        var stances = new ArrayList<String>();
        for (CharacterStance stance : CharacterStance.values()) {
            stances.add(stance.wire());
        }
        stances.add(null);
        assertThat(choices(body.path("properties").path("stance"))).containsExactlyInAnyOrderElementsOf(stances);
        var reasons = new ArrayList<String>(CharacterReplyContract.REASONS);
        reasons.add(null);
        assertThat(choices(body.path("properties").path("reasonCode"))).containsExactlyInAnyOrderElementsOf(reasons);
        assertThat(choices(suggestions.path("items").path("properties").path("kind")))
                .containsExactlyInAnyOrderElementsOf(CharacterReplyContract.SUGGESTION_KINDS);
        assertThat(body.path("properties").path("speech").path("maxLength").asInt()).isEqualTo(CharacterReplyContract.MAX_SPEECH);
        assertThat(body.path("properties").path("reaction").path("maxLength").asInt())
                .isEqualTo(CharacterReplyContract.MAX_REACTION);
        assertThat(body.path("properties").path("references").path("maxItems").asInt())
                .isEqualTo(CharacterReplyContract.MAX_REFERENCES);
        assertThat(suggestions.path("maxItems").asInt()).isEqualTo(CharacterReplyContract.MAX_SUGGESTIONS);
        assertThat(suggestions.path("items").path("properties").path("label").path("maxLength").asInt())
                .isEqualTo(CharacterReplyContract.MAX_LABEL);
        assertThat(suggestions.path("items").path("properties").path("draftText").path("maxLength").asInt())
                .isEqualTo(CharacterReplyContract.MAX_DRAFT);
    }

    /** The values an enumeration admits, null included. */
    private static List<String> choices(JsonNode property) {
        var values = new ArrayList<String>();
        property.path("enum").forEach(value -> values.add(value.isNull() ? null : value.asString()));
        return values;
    }

    @Test
    void guideSchemaMatchesTheValidatorFieldSets() {
        JsonNode root = schema(new GuideContract());
        assertClosedObject(root, ContractEnvelope.RESPONSE_FIELDS);
        JsonNode body = root.path("properties").path("body");
        assertClosedObject(body, GuideContract.BODY_FIELDS);
        var kinds = new ArrayList<String>();
        root.path("properties").path("taskKind").path("enum").forEach(v -> kinds.add(v.asString()));
        assertThat(kinds).containsExactly(TaskKind.GUIDE.wire());
        var statuses = new ArrayList<String>();
        root.path("properties").path("status").path("enum").forEach(v -> statuses.add(v.asString()));
        assertThat(statuses).containsExactlyInAnyOrderElementsOf(GuideContract.STATUSES);
        var reasons = new ArrayList<String>();
        body.path("properties").path("reasonCode").path("enum").forEach(v -> reasons.add(v.isNull() ? null : v.asString()));
        var expected = new ArrayList<String>(GuideContract.REASONS);
        expected.add(null);
        assertThat(reasons).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(body.path("properties").path("answer").path("maxLength").asInt()).isEqualTo(GuideContract.MAX_ANSWER);
        assertThat(body.path("properties").path("references").path("maxItems").asInt())
                .isEqualTo(GuideContract.MAX_REFERENCES);
        assertThat(body.path("properties").path("suggestions").path("maxItems").asInt())
                .isEqualTo(GuideContract.MAX_SUGGESTIONS);
    }

    @Test
    void encounterSchemaMatchesTheValidatorFieldSets() {
        JsonNode root = schema(new EncounterContract());
        assertClosedObject(root, ContractEnvelope.RESPONSE_FIELDS);
        JsonNode body = root.path("properties").path("body");
        assertClosedObject(body, EncounterContract.BODY_FIELDS);
        JsonNode roster = body.path("properties").path("roster");
        assertClosedObject(roster.path("items"), EncounterContract.ROSTER_FIELDS);
        assertThat(roster.path("maxItems").asInt()).isEqualTo(EncounterContract.MAX_ROSTER);
        assertThat(body.path("properties").path("templateId").path("maxLength").asInt())
                .isEqualTo(EncounterContract.MAX_TEMPLATE_ID);
        assertThat(body.path("properties").path("snapshotHash").path("maxLength").asInt())
                .isEqualTo(EncounterContract.HASH_LENGTH);
        for (String field : EncounterContract.ROSTER_FIELDS) {
            assertThat(roster.path("items").path("properties").path(field).path("maxLength").asInt())
                    .isEqualTo(EncounterContract.MAX_ID);
        }
        var kinds = new ArrayList<String>();
        root.path("properties").path("taskKind").path("enum").forEach(v -> kinds.add(v.asString()));
        assertThat(kinds).containsExactly(TaskKind.ENCOUNTER.wire());
        var statuses = new ArrayList<String>();
        root.path("properties").path("status").path("enum").forEach(v -> statuses.add(v.asString()));
        assertThat(statuses).containsExactlyInAnyOrderElementsOf(EncounterContract.STATUSES);
        var reasons = new ArrayList<String>();
        body.path("properties").path("reasonCode").path("enum").forEach(v -> reasons.add(v.isNull() ? null : v.asString()));
        var expected = new ArrayList<String>(EncounterContract.CANNOT_REASONS);
        expected.add(null);
        assertThat(reasons).containsExactlyInAnyOrderElementsOf(expected);
    }

    @Test
    void templatesAreVersionedEnglishAndHashed() {
        var intent = new IntentContract();
        var narration = new NarrationContract();
        assertThat(intent.templateHash()).matches("[0-9a-f]{64}").isEqualTo(new IntentContract().templateHash())
                .isNotEqualTo(narration.templateHash());
        assertThat(TaskContract.CONTRACT_VERSION).isEqualTo(1);
        // Technical templates stay English whatever the output locale; only output strings switch.
        for (String text : List.of(ContractEnvelope.SHARED_INSTRUCTION, IntentContract.TASK_INSTRUCTION,
                NarrationContract.TASK_INSTRUCTION, SummaryContract.TASK_INSTRUCTION, ChapterContract.TASK_INSTRUCTION,
                QuestPlanContract.PLAN_INSTRUCTION,
                QuestPlanContract.REFINE_INSTRUCTION, TacticContract.TASK_INSTRUCTION, CombatReplyContract.TASK_INSTRUCTION,
                CharacterReplyContract.TASK_INSTRUCTION, GuideContract.TASK_INSTRUCTION, EncounterContract.TASK_INSTRUCTION)) {
            assertThat(Pattern.compile("[^\\x20-\\x7E\\n]").matcher(text).find()).isFalse();
        }
    }
}
