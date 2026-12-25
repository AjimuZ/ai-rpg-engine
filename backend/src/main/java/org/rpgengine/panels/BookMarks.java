package org.rpgengine.panels;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

import org.rpgengine.narration.SharedNotes;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * What the player keeps beside the in-game book (P22.9-C, ADR 0090): how far each page was read, a bookmark, and a note.
 *
 * <p><b>The player's, not the world's.</b> A mark changes no revision, writes no event and advances nothing, and no rule reads it. Only a
 * note the player shares leaves the database, as an opinion for the narrator ({@link SharedNotes}).
 *
 * <p><b>Only what is known.</b> A page the character has none of can be neither opened nor marked, and the refusal is the one of the page
 * itself, so a mark tells nothing about what exists.
 */
@Service
public class BookMarks {
    /** Longest note. */
    public static final int MAX_NOTE = 2_000;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate write;
    private final Book book;

    /**
     * @param jdbc storage
     * @param manager transaction manager
     * @param book decides which pages the character has
     */
    BookMarks(JdbcTemplate jdbc, PlatformTransactionManager manager, Book book) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.book = Objects.requireNonNull(book, "book");
        write = new TransactionTemplate(Objects.requireNonNull(manager, "manager"));
        write.setTimeout(10);
    }

    /**
     * What the player put on a page.
     *
     * @param pinned whether it has a bookmark
     * @param note their words, or null
     * @param shared whether the narrator is told the note
     * @param version number of changes so far, 0 for a page never marked
     */
    public record Mark(boolean pinned, String note, boolean shared, long version) {
        /** A page without anything. */
        static final Mark NONE = new Mark(false, null, false, 0);

        private boolean says(Mark other) {
            return pinned == other.pinned && shared == other.shared && Objects.equals(note, other.note);
        }
    }

    /** The mark was changed since the caller read it; nothing was stored. */
    public static final class Changed extends RuntimeException {
        private static final long serialVersionUID = 1L;

        /** Construct a fixed refusal without the stored words. */
        Changed() {
            super("the mark has changed");
        }
    }

    /** The campaign already shares {@value SharedNotes#MAX} notes; nothing was stored. */
    public static final class Full extends RuntimeException {
        private static final long serialVersionUID = 1L;

        /** Construct a fixed refusal. */
        Full() {
            super("no more notes can be shared");
        }
    }

    /**
     * Record how far the player has read a page or a whole section. Reading an older state later never takes it back.
     *
     * @param owner locally admitted owner
     * @param adventure adventure that must own the campaign
     * @param campaign campaign identity
     * @param section part of the book; the chronicle is read as a whole
     * @param ref page inside the section, or null for everything in it
     * @param revision world revision of what was read, at most the current one
     * @return the revision up to which it now counts as read, or empty when the character has no such page
     * @throws PlayPanels.ScopeUnavailable for a missing, foreign or mismatched scope
     * @throws IllegalArgumentException for a turn of the chronicle or an impossible revision
     * @throws org.springframework.dao.DataAccessException for storage failures
     */
    public OptionalLong opened(UUID owner, UUID adventure, UUID campaign, Book.Section section, String ref, long revision) {
        if (section == Book.Section.CHRONICLE && ref != null) {
            throw new IllegalArgumentException("a turn is not read by itself");
        }
        var current = book.revision(owner, adventure, campaign, section, ref);
        if (current.isEmpty()) {
            return current;
        }
        if (revision < 0 || revision > current.getAsLong()) {
            throw new IllegalArgumentException("nobody has read that revision");
        }
        return OptionalLong.of(Objects.requireNonNull(jdbc.queryForObject("insert into book_page_mark (campaign_id, section, ref, "
                + "opened_revision) values (?, ?, ?, ?) on conflict (campaign_id, section, ref) do update set opened_revision = "
                + "greatest(book_page_mark.opened_revision, excluded.opened_revision) returning opened_revision", Long.class, campaign,
                section.wire(), ref == null ? "" : ref, revision)));
    }

    /**
     * Replace the bookmark and the note of a page. Asking again for what is already stored changes nothing, so a lost reply is safe to
     * repeat.
     *
     * @param owner locally admitted owner
     * @param adventure adventure that must own the campaign
     * @param campaign campaign identity
     * @param section part of the book other than the chronicle
     * @param ref page inside the section
     * @param wanted what the page shall have, with the version the caller has read
     * @return what it has now, or empty when the character has no such page
     * @throws Changed when the stored mark is another one than the caller has read
     * @throws Full when one more note would be shared than a campaign may
     * @throws PlayPanels.ScopeUnavailable for a missing, foreign or mismatched scope
     * @throws IllegalArgumentException for the chronicle, a note that is too long or holds control characters, or sharing nothing
     * @throws org.springframework.dao.DataAccessException for storage failures
     */
    public Optional<Mark> mark(UUID owner, UUID adventure, UUID campaign, Book.Section section, String ref, Mark wanted) {
        Objects.requireNonNull(ref, "ref");
        String note = note(wanted.note());
        if (section == Book.Section.CHRONICLE || wanted.shared() && (note == null || note.length() > SharedNotes.MAX_TEXT)) {
            throw new IllegalArgumentException("this page cannot have such a mark");
        }
        if (book.revision(owner, adventure, campaign, section, ref).isEmpty()) {
            return Optional.empty();
        }
        var asked = new Mark(wanted.pinned(), note, wanted.shared(), wanted.version());
        return Optional.of(Objects.requireNonNull(write.execute(status -> store(campaign, section, ref, asked))));
    }

    /** Compare and store under one lock for each campaign, which makes the number of shared notes exact. */
    private Mark store(UUID campaign, Book.Section section, String ref, Mark asked) {
        jdbc.queryForObject("select 1 from (select pg_advisory_xact_lock(hashtextextended('book:' || cast(? as text), 0))) l", Integer.class,
                campaign);
        Mark stored = read(jdbc, campaign).leaf(section, ref).mark();
        if (stored.says(asked)) {
            return stored;
        }
        if (stored.version() != asked.version()) {
            throw new Changed();
        }
        if (asked.shared() && !stored.shared() && Objects.requireNonNull(jdbc.queryForObject("select count(*) from book_page_mark where "
                + "campaign_id = ? and shared", Integer.class, campaign)) >= SharedNotes.MAX) {
            throw new Full();
        }
        long version = stored.version() + 1;
        jdbc.update("insert into book_page_mark (campaign_id, section, ref, pinned, note, shared, mark_version) values (?, ?, ?, ?, ?, ?, "
                + "?) on conflict (campaign_id, section, ref) do update set pinned = excluded.pinned, note = excluded.note, shared = "
                + "excluded.shared, mark_version = excluded.mark_version", campaign, section.wire(), ref, asked.pinned(), asked.note(),
                asked.shared(), version);
        return new Mark(asked.pinned(), asked.note(), asked.shared(), version);
    }

    /** The words of a note as they are stored, or null when nothing is left of them; its lines stay lines. */
    private static String note(String words) {
        String note = words == null ? "" : words.replace("\r\n", "\n").strip();
        if (note.length() > MAX_NOTE || note.codePoints().anyMatch(point -> point != '\n' && point != '\t' && Character.isISOControl(point)
                || point >= Character.MIN_SURROGATE && point <= Character.MAX_SURROGATE)) {
            throw new IllegalArgumentException("invalid note");
        }
        return note.isEmpty() ? null : note;
    }

    /**
     * Read everything the player keeps in a campaign.
     *
     * @param jdbc JDBC access joined to the caller's snapshot
     * @param campaign authorized campaign
     * @return the marks of all sections
     */
    static Kept read(JdbcTemplate jdbc, UUID campaign) {
        var leaves = new HashMap<String, Map<String, Leaf>>();
        jdbc.query("select section, ref, opened_revision, pinned, note, shared, mark_version from book_page_mark where campaign_id = ?",
                row -> {
                    leaves.computeIfAbsent(row.getString(1), section -> new HashMap<>()).put(row.getString(2),
                            new Leaf((Long) row.getObject(3), new Mark(row.getBoolean(4), row.getString(5), row.getBoolean(6),
                                    row.getLong(7))));
                }, campaign);
        return new Kept(leaves);
    }

    /** How far one page was read, or null when it was never opened, and what the player put on it. */
    record Leaf(Long opened, Mark mark) {
        private static final Leaf BLANK = new Leaf(null, Mark.NONE);
    }

    /** What the player keeps in one campaign, by section and page. */
    record Kept(Map<String, Map<String, Leaf>> leaves) {
        /** @return the leaf of a page, blank for one the player never touched */
        Leaf leaf(Book.Section section, String ref) {
            return leaves.getOrDefault(section.wire(), Map.of()).getOrDefault(ref, Leaf.BLANK);
        }

        /** @return the revision up to which the player has read a page, by itself or with its section, or null */
        Long seen(Book.Section section, String ref) {
            Long page = leaf(section, ref).opened();
            Long whole = leaf(section, "").opened();
            return page == null || whole != null && whole > page ? whole : page;
        }
    }
}
