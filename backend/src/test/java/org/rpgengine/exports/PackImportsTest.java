package org.rpgengine.exports;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rpgengine.content.PackException;
import org.rpgengine.content.SourceLocation;
import org.rpgengine.exports.AdventureBundles.Checked;
import org.rpgengine.exports.AdventureBundles.Coordinates;
import org.rpgengine.exports.AdventureBundles.Imported;
import org.rpgengine.exports.AdventureBundles.Installed;
import org.rpgengine.exports.AdventureBundles.PackSummary;
import org.rpgengine.exports.AdventureBundles.Preview;
import org.rpgengine.exports.AdventureBundles.Rights;
import org.rpgengine.exports.AdventureBundles.Standing;

/** The rules of the one held preview (P16.2-D) over a scripted bundle service and a controlled clock; no database. */
class PackImportsTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-0000000162d1");
    private static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-0000000162d2");
    private static final String DIGEST = "a".repeat(64);
    private static final byte[] ARCHIVE = {1, 2, 3};
    private static final Coordinates PACK = new Coordinates("test:pack", "1.0.0", "b".repeat(64));
    private static final Imported IMPORTED = new Imported(UUID.randomUUID(), true,
            List.of(new Installed(PACK, UUID.randomUUID(), true)));
    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-24T10:00:00Z"));
    private final AdventureBundles bundles = mock(AdventureBundles.class);
    private final PackImports imports = new PackImports(new ArchiveGate(), bundles, 1, 15, clock);

    /** Construct the scripted fixture; it has no external effects. */
    PackImportsTest() { }

    /** Accept every archive unless a test says otherwise. */
    @BeforeEach
    void accept() {
        when(bundles.check(any(), any(), any())).thenReturn(checked(null));
        when(bundles.importBundle(any(), any(), any())).thenReturn(IMPORTED);
    }

    /**
     * A confirmation imports the previewed bytes into the previewed destination once. Repeating it returns the same
     * identities, for one preview life counted from the import, and the preview is no longer pending.
     */
    @Test
    void confirmsTheCheckedBytesOnceAndRepeatsTheResult() throws Exception {
        UUID destination = UUID.randomUUID();
        var staged = imports.stage(OWNER, destination, upload(ARCHIVE));
        assertEquals(clock.instant().plus(Duration.ofMinutes(15)), staged.expiresAt());
        assertEquals(destination, staged.destination());
        assertEquals(Optional.of(staged), imports.pending(OWNER));
        verify(bundles, never()).importBundle(any(), any(), any());

        clock.advance(Duration.ofMinutes(14));
        assertSame(IMPORTED, imports.confirm(OWNER, staged.importId(), DIGEST));
        assertEquals(Optional.empty(), imports.pending(OWNER));
        clock.advance(Duration.ofMinutes(14));
        assertSame(IMPORTED, imports.confirm(OWNER, staged.importId(), DIGEST));
        refused(PackImports.Kind.CHANGED, () -> imports.confirm(OWNER, staged.importId(), "c".repeat(64)));
        clock.advance(Duration.ofMinutes(1));
        refused(PackImports.Kind.EXPIRED, () -> imports.confirm(OWNER, staged.importId(), DIGEST));
        verify(bundles, times(1)).importBundle(OWNER, destination, ARCHIVE);
    }

    /** Another digest, owner or identity, and a preview past its time, import nothing. */
    @Test
    void refusesAnotherDigestOwnerIdentityAndAnExpiredPreview() throws Exception {
        var staged = imports.stage(OWNER, null, upload(ARCHIVE));
        refused(PackImports.Kind.CHANGED, () -> imports.confirm(OWNER, staged.importId(), "c".repeat(64)));
        refused(PackImports.Kind.EXPIRED, () -> imports.confirm(OTHER, staged.importId(), DIGEST));
        refused(PackImports.Kind.EXPIRED, () -> imports.confirm(OWNER, UUID.randomUUID(), DIGEST));
        refused(PackImports.Kind.EXPIRED, () -> imports.discard(OTHER, staged.importId()));
        assertEquals(Optional.empty(), imports.pending(OTHER));
        assertEquals(Optional.of(staged), imports.pending(OWNER));
        clock.advance(Duration.ofMinutes(15));
        assertEquals(Optional.empty(), imports.pending(OWNER));
        refused(PackImports.Kind.EXPIRED, () -> imports.confirm(OWNER, staged.importId(), DIGEST));
        verify(bundles, never()).importBundle(any(), any(), any());
    }

    /** One upload is held at a time: a new one drops the old one first, also when the new one is then refused. */
    @Test
    void aNewUploadReplacesTheHeldOneEvenWhenItIsRefused() throws Exception {
        var first = imports.stage(OWNER, null, upload(ARCHIVE));
        var second = imports.stage(OWNER, null, upload(new byte[imports.maximumBytes()]));
        refused(PackImports.Kind.EXPIRED, () -> imports.confirm(OWNER, first.importId(), DIGEST));
        assertEquals(Optional.of(second), imports.pending(OWNER));
        refused(PackImports.Kind.TOO_LARGE,
                () -> imports.stage(OWNER, null, upload(new byte[imports.maximumBytes() + 1])));
        assertEquals(Optional.empty(), imports.pending(OWNER));

        imports.stage(OWNER, null, upload(ARCHIVE));
        when(bundles.check(any(), any(), any())).thenThrow(problem());
        assertEquals("ARCHIVE", assertThrows(PackException.class,
                () -> imports.stage(OWNER, null, upload(ARCHIVE))).code());
        assertEquals(Optional.empty(), imports.pending(OWNER));
        assertThrows(IOException.class, () -> imports.stage(OWNER, null, new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("the browser went away");
            }
        }));
        assertEquals(Optional.empty(), imports.pending(OWNER));
    }

    /** A blocked archive can be read as a report but never imported. */
    @Test
    void aBlockedPreviewIsShownAndNeverImported() throws Exception {
        var problem = problem();
        when(bundles.check(any(), any(), any())).thenReturn(checked(problem));
        var staged = imports.stage(OWNER, null, upload(ARCHIVE));
        assertEquals(Optional.of(staged), imports.pending(OWNER));
        assertSame(problem, assertThrows(PackException.class,
                () -> imports.confirm(OWNER, staged.importId(), DIGEST)));
        verify(bundles, never()).importBundle(any(), any(), any());
    }

    /** After a storage failure the same preview can be confirmed again. */
    @Test
    void aFailedImportKeepsThePreview() throws Exception {
        when(bundles.importBundle(any(), any(), any())).thenThrow(new IllegalStateException("storage"))
                .thenReturn(IMPORTED);
        var staged = imports.stage(OWNER, null, upload(ARCHIVE));
        assertThrows(IllegalStateException.class, () -> imports.confirm(OWNER, staged.importId(), DIGEST));
        assertEquals(Optional.of(staged), imports.pending(OWNER));
        assertSame(IMPORTED, imports.confirm(OWNER, staged.importId(), DIGEST));
    }

    /** Discarding forgets the preview; a second discard and a late confirmation find nothing. */
    @Test
    void aDiscardedPreviewIsGone() throws Exception {
        var staged = imports.stage(OWNER, null, upload(ARCHIVE));
        imports.discard(OWNER, staged.importId());
        assertEquals(Optional.empty(), imports.pending(OWNER));
        refused(PackImports.Kind.EXPIRED, () -> imports.discard(OWNER, staged.importId()));
        refused(PackImports.Kind.EXPIRED, () -> imports.confirm(OWNER, staged.importId(), DIGEST));
    }

    /**
     * While one archive operation runs, every other one is refused without touching its input, and the permit is free
     * again after a success and after a failure.
     */
    @Test
    void runsOneArchiveOperationAtATime() throws Exception {
        var untouched = upload(ARCHIVE);
        when(bundles.check(any(), any(), any())).thenAnswer(call -> {
            assertThrows(ArchiveGate.Busy.class, () -> imports.stage(OWNER, null, untouched));
            assertThrows(ArchiveGate.Busy.class, () -> imports.confirm(OWNER, UUID.randomUUID(), DIGEST));
            assertThrows(ArchiveGate.Busy.class, () -> imports.discard(OWNER, UUID.randomUUID()));
            assertEquals(Optional.empty(), imports.pending(OWNER), "reading the state never waits for the permit");
            return checked(null);
        }).thenThrow(problem()).thenReturn(checked(null));
        imports.stage(OWNER, null, upload(ARCHIVE));
        assertEquals(ARCHIVE.length, untouched.available());
        assertThrows(PackException.class, () -> imports.stage(OWNER, null, upload(ARCHIVE)));
        assertTrue(imports.pending(OWNER).isEmpty());
        imports.stage(OWNER, null, upload(ARCHIVE));
        assertFalse(imports.pending(OWNER).isEmpty());
    }

    /** A setting outside its bounds stops the start instead of being corrected silently. */
    @Test
    void settingsOutsideTheirBoundsStopTheStart() {
        for (int mebibytes : new int[] {-1, 0, 101, Integer.MAX_VALUE}) {
            assertThrows(IllegalArgumentException.class,
                    () -> new PackImports(new ArchiveGate(), bundles, mebibytes, 15, clock), "MiB " + mebibytes);
        }
        for (int minutes : new int[] {-1, 0, 61}) {
            assertThrows(IllegalArgumentException.class,
                    () -> new PackImports(new ArchiveGate(), bundles, 64, minutes, clock), "minutes " + minutes);
        }
        assertEquals(100 * 1024 * 1024, new PackImports(new ArchiveGate(), bundles, 100, 60, clock).maximumBytes());
    }

    /** Require one refusal kind. */
    private static void refused(PackImports.Kind kind, org.junit.jupiter.api.function.Executable step) {
        assertEquals(kind, assertThrows(PackImports.Refusal.class, step).kind());
    }

    /** A checked plain pack, blocked by {@code problem} unless it is null. */
    private static Checked checked(PackException problem) {
        var pack = new PackSummary(PACK, "Title", "Summary", "en", List.of(), new Rights("MIT", List.of("Author"), null,
                null, List.of(), List.of()), List.of(), 1, 10, true, Standing.NEW);
        return new Checked(AdventureBundles.Kind.PACK, new Preview(DIGEST, List.of(pack)), List.of(), problem);
    }

    /** A diagnostic of an unreadable archive. */
    private static PackException problem() {
        return new PackException("ARCHIVE", new SourceLocation("archive.zip", 1, 1, ""), "Not a ZIP archive");
    }

    /** A complete upload. */
    private static ByteArrayInputStream upload(byte[] bytes) {
        return new ByteArrayInputStream(bytes);
    }

    /** UTC clock that a test moves by hand. */
    private static final class MutableClock extends Clock {
        private Instant now;

        private MutableClock(Instant now) { this.now = now; }

        private void advance(Duration time) { now = now.plus(time); }

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }

        @Override public Clock withZone(ZoneId zone) { return this; }

        @Override public Instant instant() { return now; }
    }
}
