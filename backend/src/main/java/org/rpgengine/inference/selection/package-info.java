/**
 * Record of the narration runtime an installation runs with (P20.3-B, ADR 0020 decision 4, docs/33 section 6).
 *
 * <p>The setting alone chooses the runtime ({@link org.rpgengine.inference.SelectedRuntime}). At every start with a
 * runtime, {@link org.rpgengine.inference.selection.RuntimeSelectionRecorder} compares it with the recorded one and
 * writes a difference to {@link org.rpgengine.inference.selection.RuntimeSelectionStore}, so the owner can see when the
 * runtime, its version or its billing changed. Nothing here chooses, starts or falls back to a runtime, and no record
 * holds an account, a credential, a path, a model or a prompt.
 */
package org.rpgengine.inference.selection;
