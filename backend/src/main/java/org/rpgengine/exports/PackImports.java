package org.rpgengine.exports;

import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import org.rpgengine.content.PackException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Hold one checked archive between its preview and the owner's decision (P16.2-D; docs/09 section 14).
 *
 * <p>An import has two steps, so that the owner sees what would be installed before anything is written.
 * {@link #stage} reads and checks an upload; {@link #confirm} imports exactly the bytes that were checked, named by
 * their digest. In between the archive lives only in memory, in one slot for the whole installation: a new upload
 * replaces it, a restart forgets it, and it expires. Nothing of an unconfirmed upload reaches the database or a disk.
 *
 * <p>Expired bytes are freed by the next call of any method here, not by a timer. Expanded files are never kept:
 * a confirmation reads and checks the archive again.
 */
@Service
public class PackImports {
    /** Largest accepted value of the archive setting, the limit of the staging boundary itself. */
    static final int MAX_ARCHIVE_MIB = 100;
    /** Longest accepted life of a preview. */
    static final int MAX_PREVIEW_MINUTES = 60;
    private final ArchiveGate gate;
    private final AdventureBundles bundles;
    private final int maximumBytes;
    private final Duration lifetime;
    private final Clock clock;
    private final AtomicReference<Slot> slot = new AtomicReference<>();

    /**
     * @param gate shared permit of every archive operation
     * @param bundles the check and the import
     * @param maxArchiveMib largest accepted upload, 1 to 100 MiB
     * @param previewMinutes life of a preview, and of the result of a confirmed one, 1 to 60 minutes
     * @throws IllegalArgumentException for a setting outside its bounds, which stops the start
     */
    @Autowired
    public PackImports(ArchiveGate gate, AdventureBundles bundles,
            @Value("${engine.imports.max-archive-mib:64}") int maxArchiveMib,
            @Value("${engine.imports.preview-minutes:15}") int previewMinutes) {
        this(gate, bundles, maxArchiveMib, previewMinutes, Clock.systemUTC());
    }

    /** As the public constructor, with a clock for expiry tests. */
    PackImports(ArchiveGate gate, AdventureBundles bundles, int maxArchiveMib, int previewMinutes, Clock clock) {
        this.gate = Objects.requireNonNull(gate, "gate");
        this.bundles = Objects.requireNonNull(bundles, "bundles");
        this.clock = Objects.requireNonNull(clock, "clock");
        if (maxArchiveMib < 1 || maxArchiveMib > MAX_ARCHIVE_MIB) {
            throw new IllegalArgumentException("engine.imports.max-archive-mib must be 1 to " + MAX_ARCHIVE_MIB);
        }
        if (previewMinutes < 1 || previewMinutes > MAX_PREVIEW_MINUTES) {
            throw new IllegalArgumentException("engine.imports.preview-minutes must be 1 to " + MAX_PREVIEW_MINUTES);
        }
        maximumBytes = maxArchiveMib * 1024 * 1024;
        lifetime = Duration.ofMinutes(previewMinutes);
    }

    /** @return the largest accepted upload in bytes */
    public int maximumBytes() {
        return maximumBytes;
    }

    /**
     * Read and check one upload and hold it for a decision. Whatever was held before is dropped first, also when the
     * new upload is then refused, so that two uploads are never in memory together. An archive with a blocking problem
     * is described but its bytes are not kept.
     *
     * @param owner locally admitted owner
     * @param destination owned adventure the import would use, or null for a new adventure
     * @param body the upload, untrusted; at most the limit plus one byte is read
     * @return the held preview
     * @throws IOException when the upload breaks off
     * @throws ArchiveGate.Busy while another archive operation runs; the held preview stays
     * @throws Refusal {@code TOO_LARGE} beyond {@link #maximumBytes()}
     * @throws PackException for an archive that cannot be read or is inconsistent
     * @throws org.rpgengine.adventure.AdventureLibraryService.ScopeUnavailable for a missing or foreign destination
     */
    public Staged stage(UUID owner, UUID destination, InputStream body) throws IOException {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(body, "body");
        return gate.exclusively(() -> {
            slot.set(null);
            byte[] archive = body.readNBytes(maximumBytes + 1);
            if (archive.length > maximumBytes) {
                throw new Refusal(Kind.TOO_LARGE);
            }
            var checked = bundles.check(owner, destination, archive);
            var staged = new Staged(UUID.randomUUID(), clock.instant().plus(lifetime), destination, checked);
            slot.set(new Slot(owner, staged, staged.expiresAt(), checked.blocking() == null ? archive : null, null));
            return staged;
        });
    }

    /**
     * Read the held preview, for example after the page was reloaded.
     *
     * @param owner locally admitted owner
     * @return the owner's undecided preview; empty when there is none, it expired or it was imported
     */
    public Optional<Staged> pending(UUID owner) {
        Slot held = live();
        return held == null || held.imported() != null || !held.owner().equals(owner) ? Optional.empty()
                : Optional.of(held.staged());
    }

    /**
     * Import exactly the archive that was previewed. The result is kept for one more preview life, so repeating a
     * confirmation whose reply was lost returns the same identities instead of importing twice. After a storage
     * failure the preview stays and can be confirmed again; without a destination that creates another new adventure.
     *
     * @param owner locally admitted owner
     * @param importId identity of the preview
     * @param sha256 digest the owner saw in the preview
     * @return the destination and the local revisions
     * @throws ArchiveGate.Busy while another archive operation runs
     * @throws Refusal {@code EXPIRED} for an unknown, replaced, foreign or expired preview, {@code CHANGED} for
     *     another digest
     * @throws PackException for a blocked preview, or a conflict that appeared after it
     * @throws org.rpgengine.adventure.AdventureLibraryService.ScopeUnavailable when the destination is gone
     */
    public AdventureBundles.Imported confirm(UUID owner, UUID importId, String sha256) {
        return gate.exclusively(() -> {
            Slot held = held(owner, importId);
            var checked = held.staged().checked();
            if (!checked.preview().sha256().equals(sha256)) {
                throw new Refusal(Kind.CHANGED);
            }
            if (held.imported() != null) {
                return held.imported();
            }
            if (checked.blocking() != null) {
                throw checked.blocking();
            }
            var imported = bundles.importBundle(owner, held.staged().destination(), held.archive());
            slot.set(new Slot(owner, held.staged(), clock.instant().plus(lifetime), null, imported));
            return imported;
        });
    }

    /**
     * Drop a preview and its bytes. Nothing was installed, or, after a confirmation, only the remembered result goes.
     *
     * @throws ArchiveGate.Busy while another archive operation runs
     * @throws Refusal {@code EXPIRED} for an unknown, replaced, foreign or expired preview
     */
    public void discard(UUID owner, UUID importId) {
        gate.exclusively(() -> {
            held(owner, importId);
            slot.set(null);
            return null;
        });
    }

    /** @return the live slot with this owner and identity; every mismatch gives the same refusal */
    private Slot held(UUID owner, UUID importId) {
        Slot held = live();
        if (held == null || !held.owner().equals(owner) || !held.staged().importId().equals(importId)) {
            throw new Refusal(Kind.EXPIRED);
        }
        return held;
    }

    /** Read the slot and free it once expired; a slot that a concurrent upload just filled is left alone. */
    private Slot live() {
        Slot held = slot.get();
        if (held != null && !clock.instant().isBefore(held.until())) {
            slot.compareAndSet(held, null);
            return null;
        }
        return held;
    }

    /**
     * One preview awaiting the owner's decision.
     *
     * @param importId identity to confirm or discard
     * @param expiresAt when an undecided preview is forgotten
     * @param destination owned adventure the import would use, or null for a new adventure
     * @param checked what the archive holds and the first problem that blocks it, if any
     */
    public record Staged(UUID importId, Instant expiresAt, UUID destination, AdventureBundles.Checked checked) {
    }

    /**
     * The held state.
     *
     * @param until when this state is forgotten: the preview's expiry, later once imported
     * @param archive the checked bytes; null when blocked and after the import
     * @param imported the result of a confirmation, null before it
     */
    private record Slot(UUID owner, Staged staged, Instant until, byte[] archive, AdventureBundles.Imported imported) {
    }

    /** Why a step was refused. */
    public enum Kind {
        /** The upload is larger than the limit. */
        TOO_LARGE,
        /** No such preview is held for this owner any more. */
        EXPIRED,
        /** The digest is not the one of the held archive. */
        CHANGED
    }

    /** A refused step; nothing was written. */
    public static final class Refusal extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final Kind kind;

        /** Construct a fixed refusal without request details. */
        Refusal(Kind kind) {
            super("import refused: " + kind);
            this.kind = Objects.requireNonNull(kind, "kind");
        }

        /** @return why the step was refused */
        public Kind kind() {
            return kind;
        }
    }
}
