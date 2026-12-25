/**
 * Adapter of the selectable second narration runtime behind the runtime-neutral task port (P20.3-A, ADR 0020,
 * docs/33). It speaks protocol 1 of {@code docker/claude-runtime/runtime_server.py} (docs/33 section 4.1), which runs
 * the pinned client 2.1.323 in its own container. Contents:
 * <ul>
 *   <li>{@code SupervisorConnection}: one operation over the private Unix socket, with bounded lines, a single reader
 *       thread and a time limit on connecting and writing;</li>
 *   <li>{@code ClaudeProtocol}: request builders, validators of the answers, and the turn tracker, which enforces the
 *       tool-free profile and maps every signal of the client to a fixed code (docs/33 section 9);</li>
 *   <li>{@code ClaudeTaskAdapter}: bounded admission queue, one task at a time, session-to-conversation bindings,
 *       cancellation, deadlines, reconciliation, holds after a limit or billing signal, and lifecycle.</li>
 * </ul>
 * Everything here is package-private except what Spring needs; no other package of the engine may import from it
 * (enforced by {@code InferenceBoundaryTest}). This package never touches the database, canonical state or HTTP, holds
 * no credential, and never forwards text of the client other than a completed task's structured output.
 */
package org.rpgengine.inference.claude;
