package org.rpgengine.narration;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

import org.rpgengine.inference.InferenceSlot;
import org.rpgengine.inference.NarrationTaskPort;
import org.rpgengine.inference.TaskRequest;
import org.rpgengine.inference.TaskResult;
import org.rpgengine.inference.contract.CharacterReplyContext;
import org.rpgengine.inference.contract.CharacterReplyContract;
import org.rpgengine.inference.contract.CharacterReplyProposal;
import org.rpgengine.inference.contract.ContractCall;
import org.rpgengine.inference.contract.ContractContext;
import org.rpgengine.inference.contract.ContractOutcome;
import org.rpgengine.inference.contract.ContractRunner;
import org.rpgengine.inference.contract.KnownActor;
import org.rpgengine.inference.contract.NarrationContext;
import org.rpgengine.inference.contract.NarrationContract;
import org.rpgengine.inference.contract.NarrationProposal;
import org.rpgengine.inference.contract.TaskContract;
import org.rpgengine.inference.contract.TaskKind;
import org.rpgengine.inference.scheduling.InferenceScheduler;
import org.rpgengine.presentation.NarrationPort;
import org.rpgengine.presentation.PresentationJobService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * The engine's {@link NarrationPort} (P08.5): grounded narration of one committed operation
 * through the narration contract, validated before anything can be published.
 *
 * <p>One call: when the selected runtime reports itself disabled, unavailable or stopping, the
 * answer is {@link NarrationPort.Outcome#UNAVAILABLE} at once and nothing is read; otherwise
 * decide who tells it. Since P22.6-C (ADR 0082) that is the person the player spoke to, when {@link CharacterReplyAssembler} finds
 * that the operation is a line to one person and nothing else: the character-reply contract runs in that person's own session. In
 * every other case assemble the public context ({@link NarrationContextAssembler}) and run the narration contract in the campaign's
 * public narrator session. Both run with {@link ContractRunner} on the {@code standard} slot with the default 90-second budget, which
 * includes the single bounded repair; wait at most the budget plus {@link #WAIT_MARGIN}; map the terminal outcome:
 * <ul>
 *   <li>accepted output becomes a {@link NarrationPort.Publication} (speaker names from the trusted context; passages and
 *       suggestions exactly as validated);</li>
 *   <li>an unnarratable context, a cannot-complete answer, output still invalid after the repair, a context refused by the
 *       disclosure guard, and the answer of somebody who has died or gone away meanwhile are
 *       {@link NarrationPort.Outcome#REJECTED}: the receipt is shown at once, and the narrator is not asked in the person's place,
 *       because that would double what one line may cost;</li>
 *   <li>an unavailable runtime is {@link NarrationPort.Outcome#UNAVAILABLE};</li>
 *   <li>any other transport outcome (failed, timed out, unresolved, cancelled, a stale session
 *       generation) and an expired wait are {@link NarrationPort.Outcome#FAILED}, which the job
 *       retries within its attempt budget.</li>
 * </ul>
 * Nothing is written here: the job's settling transaction alone decides publication, including
 * the final locale and glossary currency check. Raw output text, prompts and runtime diagnostics
 * never leave this class except as the validated publication.
 *
 * <p>The caller is the single presentation worker. Its tasks are interactive work of the P08.6 fair
 * scheduler: they wait for the installation's single turn permit (preempting background work), and
 * their queue time counts against the narration budget. A scheduler refusal (queue places, quota)
 * is a transport outcome and maps to {@link NarrationPort.Outcome#FAILED}.
 */
@Component
public class GroundedNarration implements NarrationPort {
    /** Wait beyond the contract budget for the port's own terminal result after its deadline. */
    static final Duration WAIT_MARGIN = Duration.ofSeconds(10);

    private final NarrationTaskPort port;
    private final NarrationContextAssembler assembler;
    private final CharacterReplyAssembler replies;
    private final ContractRunner runner;
    private final NarrationContract contract;
    private final CharacterReplyContract reply;
    private final Duration budget;

    /**
     * Spring constructor: the installation's fair scheduler and the default narration budget.
     *
     * @param port the installation's task port, read only for its readiness
     * @param assembler public context assembler
     * @param replies context assembler of a person's own answer
     * @param scheduler fair inference scheduler (P08.6) in front of the scoped sessions of the same port
     */
    @Autowired
    GroundedNarration(NarrationTaskPort port, NarrationContextAssembler assembler, CharacterReplyAssembler replies,
            InferenceScheduler scheduler) {
        this(port, assembler, replies, new ContractRunner(scheduler, Clock.systemUTC()), TaskKind.NARRATION.defaultBudget());
    }

    /**
     * @param port task port whose readiness is checked first; tasks go through {@code runner}
     * @param assembler public context assembler
     * @param replies context assembler of a person's own answer
     * @param runner contract runner over the fair scheduler
     * @param budget total budget of both attempts; with {@link #WAIT_MARGIN} it must fit the job lease
     * @throws IllegalArgumentException when the budget is outside the task port range or the lease
     */
    GroundedNarration(NarrationTaskPort port, NarrationContextAssembler assembler, CharacterReplyAssembler replies,
            ContractRunner runner, Duration budget) {
        this.port = Objects.requireNonNull(port, "port");
        this.assembler = Objects.requireNonNull(assembler, "assembler");
        this.replies = Objects.requireNonNull(replies, "replies");
        this.runner = Objects.requireNonNull(runner, "runner");
        contract = new NarrationContract();
        reply = new CharacterReplyContract();
        if (budget.compareTo(TaskRequest.MIN_TIMEOUT) < 0 || budget.compareTo(TaskRequest.MAX_TIMEOUT) > 0
                || budget.plus(WAIT_MARGIN).compareTo(Duration.ofSeconds(PresentationJobService.LEASE_SECONDS)) >= 0) {
            throw new IllegalArgumentException("narration budget must fit the task port range and the job lease");
        }
        this.budget = budget;
    }

    /** {@inheritDoc} */
    @Override
    public Result narrate(Request request) {
        switch (port.status().state()) {
            // STARTING queues tasks, so only states that end every task UNAVAILABLE short-circuit.
            case DISABLED, UNAVAILABLE, STOPPING, STOPPED -> {
                return Result.of(Outcome.UNAVAILABLE);
            }
            case STARTING, READY -> { }
        }
        var answer = replies.assemble(request);
        if (answer.isPresent()) {
            CharacterReplyContext context = answer.get();
            return ask(reply, context, accepted -> switch (accepted.value()) {
                case CharacterReplyProposal.Replied replied -> replies.heard(request.campaignId(), context.speaker().actorId())
                        ? Result.delivered(publication(context, replied, accepted)) : Result.of(Outcome.REJECTED);
                case CharacterReplyProposal.CannotReply declined -> Result.of(Outcome.REJECTED);
            });
        }
        NarrationContextAssembler.Assembly assembly = assembler.assemble(request);
        if (!(assembly instanceof NarrationContextAssembler.Assembly.Ready ready)) {
            return Result.of(Outcome.REJECTED);
        }
        NarrationContext context = ready.context();
        return ask(contract, context, accepted -> switch (accepted.value()) {
            case NarrationProposal.Narrated narrated -> Result.delivered(publication(context, narrated, accepted));
            case NarrationProposal.CannotNarrate declined -> Result.of(Outcome.REJECTED);
        });
    }

    /** Run one contract, wait for it within the budget and map how it ended; {@code told} maps an accepted answer. */
    private <C extends ContractContext, T> Result ask(TaskContract<C, T> contract, C context,
            Function<ContractOutcome.Accepted<T>, Result> told) {
        ContractCall<T> call = runner.start(contract, context, InferenceSlot.STANDARD, budget);
        ContractOutcome<T> outcome;
        try {
            outcome = call.outcome().toCompletableFuture().get(budget.plus(WAIT_MARGIN).toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException expired) {
            call.cancel();
            return Result.of(Outcome.FAILED);
        } catch (InterruptedException interrupted) {
            call.cancel();
            Thread.currentThread().interrupt();
            return Result.of(Outcome.FAILED);
        } catch (ExecutionException impossible) {
            // The outcome stage never completes exceptionally; treat a violation as transient.
            return Result.of(Outcome.FAILED);
        }
        return switch (outcome) {
            case ContractOutcome.Accepted<T> accepted -> told.apply(accepted);
            case ContractOutcome.Rejected<T> rejected -> Result.of(Outcome.REJECTED);
            case ContractOutcome.Refused<T> refused -> Result.of(Outcome.REJECTED);
            case ContractOutcome.NotCompleted<T> missing ->
                    Result.of(missing.status() == TaskResult.Status.UNAVAILABLE ? Outcome.UNAVAILABLE : Outcome.FAILED);
        };
    }

    /** Map validated output to the runtime-neutral publication; names come from the context. */
    private Publication publication(NarrationContext context, NarrationProposal.Narrated narrated,
            ContractOutcome.Accepted<NarrationProposal> accepted) {
        var passages = new ArrayList<Passage>();
        for (NarrationProposal.Passage passage : narrated.passages()) {
            boolean speech = passage.kind() == NarrationProposal.PassageKind.CHARACTER_SPEECH;
            UUID speaker = speech ? passage.speakerId() : null;
            String name = speech ? context.speakers().stream().filter(s -> s.actorId().equals(speaker))
                    .map(KnownActor::name).findFirst().orElseThrow() : null;
            passages.add(new Passage(speech ? PassageKind.CHARACTER_SPEECH : PassageKind.NARRATION, speaker, name,
                    passage.text(), passage.references()));
        }
        var suggestions = new ArrayList<Suggestion>();
        for (NarrationProposal.Suggestion suggestion : narrated.suggestions()) {
            suggestions.add(new Suggestion(SuggestionKind.valueOf(suggestion.kind().name()), suggestion.label(),
                    suggestion.draftText(), suggestion.actionId()));
        }
        return publication(accepted, contract.templateHash(), passages, suggestions);
    }

    /** Map a person's validated answer: what can be seen of them as prose, then their own words. */
    private Publication publication(CharacterReplyContext context, CharacterReplyProposal.Replied replied,
            ContractOutcome.Accepted<CharacterReplyProposal> accepted) {
        var passages = new ArrayList<Passage>();
        if (replied.reaction() != null) {
            passages.add(new Passage(PassageKind.NARRATION, null, null, replied.reaction(), replied.references()));
        }
        if (replied.speech() != null) {
            passages.add(new Passage(PassageKind.CHARACTER_SPEECH, context.speaker().actorId(), context.speaker().name(),
                    replied.speech(), replied.references()));
        }
        return publication(accepted, reply.templateHash(), passages, replied.suggestions().stream()
                .map(suggestion -> new Suggestion(suggestion.question() ? SuggestionKind.QUESTION : SuggestionKind.REPLY,
                        suggestion.label(), suggestion.draftText(), null)).toList());
    }

    /** Bind passages to the locale they were written in and to the attempt that wrote them. */
    private static Publication publication(ContractOutcome.Accepted<?> accepted, String template, List<Passage> passages,
            List<Suggestion> suggestions) {
        List<ContractOutcome.Attempt> attempts = accepted.attempts();
        TaskResult.Provenance provenance = attempts.isEmpty() ? null : attempts.getLast().provenance();
        var binding = accepted.binding();
        return new Publication(binding.outputLocale(), binding.localeRevision(), binding.glossaryRevision(),
                template, accepted.repaired(), passages, suggestions,
                provenance == null ? null : provenance.runtime(), provenance == null ? null : provenance.model(),
                provenance == null ? null : provenance.effort());
    }
}
