package org.rpgengine.inference;

import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;

/**
 * Read-only facts of the server behind an image backend. Every call is bounded, needs no free job slot, starts no work and
 * never throws: a server that is absent, slow or answers something else gives an empty value.
 *
 * <p>Only a server that can see the GPU and list its own files provides one. The packaged image worker does.
 */
public interface ImageServerFacts {
    /** @return the image backend these facts belong to, as in {@link ImageGenerationPort#backend()} */
    String backend();

    /** @return the free bytes of the GPU the server uses, or empty when it gave no clean number in time */
    OptionalLong freeGpuBytes();

    /** @return the checkpoint file names the server can load now, or empty when it did not answer in time */
    Optional<Set<String>> checkpoints();
}
