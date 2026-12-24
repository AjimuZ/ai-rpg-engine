/**
 * Adapters of the runtime-neutral task port for text APIs that need the owner's key, and for compatible servers the
 * owner runs (P21.3-E.3, ADR 0021 decisions 1, 5 and 6). Contents:
 * <ul>
 *   <li>{@code HostedSettings}: validated {@code engine.inference.gateway.url} and {@code engine.inference.hosted.*};</li>
 *   <li>{@code HostedTaskAdapter}: bounded admission, one request at a time, per-session conversations, cancellation,
 *       deadlines and the owner's checks. One instance per API;</li>
 *   <li>{@code HostedProtocol} with {@code OpenAiChatProtocol} and {@code AnthropicMessagesProtocol}: the requests and
 *       the strict parsers of the two APIs; {@code AnthropicSchema} rewrites the output schemas the second one accepts;</li>
 *   <li>{@code GatewayAnswer} and {@code GatewayStatusClient}: what the gateway refused or reports about itself;</li>
 *   <li>{@code BoundedBody}: a response body subscriber with a size limit;</li>
 *   <li>{@code HostedConfiguration}: installs the adapters when the gateway's address is configured.</li>
 * </ul>
 * No key, no provider address and no error text of a provider ever reaches this package: the gateway holds the first two
 * and drops the third. Everything here is package-private; no other package of the engine may import from it (enforced by
 * {@code InferenceBoundaryTest}). This package never touches the database or canonical state. Its output is untrusted
 * text, validated by the same contract runner as every other adapter's output.
 */
package org.rpgengine.inference.hosted;
