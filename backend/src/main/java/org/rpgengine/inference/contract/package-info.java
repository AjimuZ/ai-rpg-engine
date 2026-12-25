/**
 * Typed application task contracts above the runtime-neutral task port (P08.2, docs/21).
 *
 * <p>Two contracts exist: {@link org.rpgengine.inference.contract.IntentContract} interprets one
 * free-text player declaration into at most one typed intention, a focused clarification or a
 * cannot-complete result, and {@link org.rpgengine.inference.contract.NarrationContract} turns a
 * public resolved-event bundle into attributed narration passages plus at most three editable
 * quick-reply suggestions. Each contract owns a versioned English instruction template, a bundled
 * JSON output schema (constraining generation only) and an independent Java validator that
 * performs the structural and semantic checks; the schema is never trusted as validation. Later
 * packages added the quest-plan (P08.7), continuity-summary (P09.3) and tactic-choice (P12.3)
 * contracts; {@link org.rpgengine.inference.contract.TacticContract} is the first that runs in one
 * character's audience, which it takes from its context through {@code TaskContract#audience}.
 * The combat-reply (P12.4-B) and encounter-proposal (P13.2-A) contracts followed;
 * {@link org.rpgengine.inference.contract.EncounterFallback} turns an encounter call's outcome into
 * the runtime's checked composition, the first fitting authored template, or no encounter, and
 * {@link org.rpgengine.inference.contract.EncounterAdmission} (P13.3-A) freezes that encounter for
 * the player once and admits it only when no objective is unreachable and no hostile is a hidden
 * hard counter, falling back to the first fitting feasible authored template or no encounter.
 * The guide contract (P15.3-A, {@link org.rpgengine.inference.contract.GuideContract}) answers one player
 * question as an authored persona in its own {@code guide:<persona>} audience, with text and the identities
 * of offered actions only and no field that could change state.
 * The character-reply contract (P22.6-C, {@link org.rpgengine.inference.contract.CharacterReplyContract}) lets one person answer
 * the words said to them, from their own card, memories and knowledge, in a stance the engine offers.
 *
 * <p>{@link org.rpgengine.inference.contract.ContractRunner} submits one contract task through
 * the fair {@link org.rpgengine.inference.scheduling.InferenceScheduler} (P08.6), which dispatches
 * it through {@link org.rpgengine.inference.session.ScopedSessions} in the session scope derived from the
 * task kind's role, the contract's audience for the context and the binding's campaign, generation and hashes (P08.3), so no
 * caller chooses a session, validates the untrusted output and allows exactly one bounded repair
 * with the same canonical context. Every result keeps the presentation
 * binding (locale, locale revision, glossary revision) it was generated for, so a caller can
 * discard output that became stale. Nothing in this package mutates state, touches the database,
 * publishes text or names a runtime: an accepted intent still goes through ordinary command
 * admission and rule validation, and accepted narration is published only by P08.5.
 */
package org.rpgengine.inference.contract;
