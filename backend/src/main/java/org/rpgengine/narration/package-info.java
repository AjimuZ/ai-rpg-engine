/**
 * Grounded narration of committed operations (P08.5). This package joins the two neutral layers
 * that must not depend on each other: the presentation jobs of {@code org.rpgengine.presentation},
 * which own durable job state and publication, and the narration contract of
 * {@code org.rpgengine.inference.contract}, which owns rendering, validation and the single repair.
 * {@link org.rpgengine.narration.NarrationContextAssembler} builds the public context from stored
 * public events and the scene the player's character perceives (P22.2). Since P22.6-C
 * {@link org.rpgengine.narration.CharacterReplyAssembler} builds instead the context of the one person a line was said to, who
 * then answers it (ADR 0082). {@link org.rpgengine.narration.GroundedNarration} runs the contract and
 * returns validated narration, or the outcome that makes the deterministic receipt the
 * presentation. Nothing here writes to the database or names a runtime.
 */
package org.rpgengine.narration;
