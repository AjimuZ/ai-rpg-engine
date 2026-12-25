/**
 * Client of the service that downloads catalog models for the owner (P21.3-F.10, ADR 0063, docs/34 section 5). Contents:
 * <ul>
 *   <li>{@code DownloadSettings}: the service's address and the time limit of one call;</li>
 *   <li>{@code DownloadClient}: its routes as the neutral {@link org.rpgengine.inference.ModelDownloads};</li>
 *   <li>{@code DownloadConfiguration}: the client, only with the service's address.</li>
 * </ul>
 * Everything here is package-private; no other package of the engine may import from it (enforced by
 * {@code InferenceBoundaryTest}). This package never touches the database, the model directory or canonical state.
 */
package org.rpgengine.inference.downloads;
