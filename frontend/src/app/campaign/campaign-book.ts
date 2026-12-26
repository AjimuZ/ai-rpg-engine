/**
 * The in-game book on the playthrough screen (P22.9, docs/13 "P22.9 in-game book"): an index of the places, people, things, recipes,
 * quests, statements, factions and adversaries the player's character knows, the endings reached and what happened, with a search, and a page for each with
 * its facts, its events, links to the pages it speaks of, and the player's own bookmark and note.
 *
 * The server decides what is known, what is said and what is new; this component lists it, and never counts, guesses or marks that
 * something is missing. Reading changes nothing in the playthrough and sends nothing to a model. After a page or the chronicle is shown,
 * the server is told how far the player has read; when that fails, a line only stays marked as new. The screen changes only when a reply has arrived: until then, and after
 * a failed read, what was open stays open beside a sentence that says so. Only the newest request may answer. When the playthrough moves
 * on, what is open is read again; an index read before that is read again when the player returns to it. What happened can be shown whole
 * or as the turning points alone (P22.13-A), which the server picks out.
 */
import {
  afterNextRender, ChangeDetectionStrategy, Component, computed, DestroyRef, effect, ElementRef, inject, Injector, input, LOCALE_ID, output, signal, untracked,
} from '@angular/core';
import { BondFacts, bondTexts } from './bond-facts';
import { BookNote } from './book-note';
import {
  changeMessage, entryClockMessage, fateMessage, firstArrivalMessage, firstMeetingMessage, freshMessage, heldMessage, insightMessage, lastArrivalMessage, lifeMessage,
  missedMessage, recipeMessage, roundsMessage, sectionMessage, sightingMessage, sourceMessage, stateMessage, totalMessage, turnLabel, visitsMessage,
  vowDueMessage, vowMessage, vowStatusMessage,
} from './campaign-book-messages';
import {
  BOOK_SECTIONS, BookEntry, BookEvent, BookIndex, BookLink, BookMark, BookPage, BookRecipeFacts, BookSection, BookVow,
} from './campaign-book-protocol';
import { campaignErrorMessage, clockMessage, displayName, fallbackNotice } from './campaign-messages';
import { CampaignProtocolError, PanelClock, PanelText } from './campaign-protocol';
import { CampaignScope, CampaignTransport } from './campaign-session';
import { verdictMessage } from './combat-messages';
import { takesMessage } from './exploration-messages';
import { fallbackLocale, QuestFacts, questTexts } from './quest-facts';

/** An open page: its section and the reference of its entry, or the sequence of an event for a turn. */
interface Spot { readonly section: BookSection; readonly ref: string }

/** One text for a page, to compare pages and to keep the words written on them. */
function spotKey(section: BookSection, ref: string): string { return `${section} ${ref}`; }

/** Whether something happened after what the player had read; without a reading nothing is told apart. */
function later(events: readonly BookEvent[], seen: number | null): boolean {
  return seen === null || events.some((event) => event.stateRevision > seen);
}

/** Every text of a page that can be in the source language instead of the player's. */
function pageTexts(page: BookPage): readonly (PanelText | null)[] {
  const { place, person, thing, quest, tale, faction } = page;
  const named = [...(place?.people ?? []), ...(place?.tales ?? []), ...(person?.facts ?? []), ...(person?.told ?? []), ...(tale?.about ? [tale.about] : []),
    ...(faction?.changes ?? []).map((change) => change.quest)];
  return [page.entry.name, page.text, thing?.appearance ?? null, thing?.rarityName ?? null, person?.role ?? null, ...named.map((link) => link.name),
    ...(person?.stages ?? []).map((stage) => stage.name), ...(person?.vows ?? []).map((vow) => vow.terms), ...(person?.bond ? bondTexts(person.bond) : []),
    ...(quest ? questTexts(quest) : [])];
}

/** Sentences of events in the order given, each with a button that opens everything that happened with it. */
@Component({
  selector: 'app-book-events', changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <ol class="journal-list">
      @for (event of events(); track event.sequence) {
        <li [attr.data-event]="event.sequence"><span class="muted">{{ clock(event.clock) }}</span> ·
          @if (placed() && event.place; as place) { <span class="muted"><span data-event-place [attr.lang]="place.name?.locale ?? null">{{ name(place.name, place.ref) }}</span> · </span> }
          <span [attr.lang]="locale()">{{ event.statement }}</span>
          @if (seen() !== null && event.stateRevision > seen()!) { · <strong data-fresh i18n="@@campaign.book.fresh">New</strong> }
          @if (turns()) { <button type="button" [attr.data-book-ref]="event.sequence" [attr.aria-label]="label(event.clock)" (click)="opened.emit(event.sequence)" i18n="@@campaign.book.turn">Whole turn</button> }
        </li>
      }
    </ol>
  `,
})
export class BookEvents {
  readonly events = input.required<readonly BookEvent[]>();
  /** Language of the sentences, which can differ from the page's. */
  readonly locale = input.required<'en' | 'it'>();
  /** Whether to say where each one happened. */
  readonly placed = input(true);
  /** Whether a whole turn can be opened from here. */
  readonly turns = input(true);
  /** The revision the player has read up to; later events are marked as new. Null marks none. */
  readonly seen = input<number | null>(null);
  /** The sequence of the event whose turn the player wants to read. */
  readonly opened = output<number>();
  private readonly pageLocale = inject(LOCALE_ID);
  readonly name = displayName;

  clock(clock: PanelClock): string { return clockMessage(clock, this.pageLocale); }

  label(clock: PanelClock): string { return turnLabel(clock, this.pageLocale); }
}

/** Entries of another section that a page speaks of, each with a button that opens its page. */
@Component({
  selector: 'app-book-links', changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <ul class="book-entries">
      @for (entry of entries(); track entry.ref) {
        <li [attr.data-state]="entry.state"><button type="button" [attr.data-book-link]="entry.ref" [attr.lang]="entry.name?.locale ?? null" (click)="opened.emit(entry.ref)">{{ name(entry.name, entry.ref) }}</button> · <span>{{ stateText(entry.state, section()) }}</span>@if (entry.fresh) { · <strong data-fresh i18n="@@campaign.book.fresh">New</strong> }@if (entry.pinned) { · <span data-pinned i18n="@@campaign.book.pinned">Bookmarked</span> }</li>
      }
    </ul>
  `,
})
export class BookLinks {
  readonly section = input.required<BookSection>();
  readonly entries = input.required<readonly BookEntry[]>();
  /** The reference of the entry the player wants to read. */
  readonly opened = output<string>();
  readonly name = displayName;
  readonly stateText = stateMessage;
}

/** Show the index of a section, or one page over it. */
@Component({
  selector: 'app-campaign-book', imports: [BondFacts, BookEvents, BookLinks, BookNote, QuestFacts], changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="campaign-book" data-book [attr.aria-busy]="loading()">
      <nav aria-label="Sections of the book" i18n-aria-label="@@campaign.book.sections">
        <ul class="book-sections">
          @for (one of sections; track one) {
            <li><button type="button" [attr.data-book-section]="one" [attr.aria-current]="one === section() ? 'true' : null" (click)="choose(one)">{{ sectionText(one) }}</button></li>
          }
        </ul>
      </nav>
      @if (failure()) {
        <p class="notice" role="alert" data-book-error>{{ failure() }} <button type="button" data-book-retry (click)="retry()" i18n="@@campaign.artwork.retry">Try again</button></p>
      }
      <p class="muted" role="status" data-book-status>{{ status() }}</p>
      @if (missing()) {
        <p class="notice" role="note" data-book-missing i18n="@@campaign.book.contentMissing">Names, descriptions and quests cannot be shown because the adventure content is unavailable.</p>
      }

      @if (page(); as leaf) {
        <article [attr.data-book-page]="leaf.entry.ref" [attr.data-page-section]="leaf.section" aria-labelledby="book-title">
          <p><button type="button" data-book-back (click)="back()" i18n="@@campaign.book.back">Back</button></p>
          <h4 id="book-title" tabindex="-1" data-book-title [attr.lang]="titleLocale(leaf)">{{ title(leaf) }}</h4>
          @if (stateText(leaf.entry.state, leaf.section); as state) { <p data-book-state>{{ state }}</p> }
          @if (leaf.text; as text) { <p data-book-text [attr.lang]="text.locale">{{ text.text }}</p> }
          @if (leaf.section === 'endings') { <p class="muted" data-book-ending i18n="@@campaign.book.endingHelp">The playthrough is not over: you can go on from here.</p> }

          @if (leaf.place; as place) {
            @if (place.first && place.last) {
              <ul class="book-facts" data-book-visits>
                <li>{{ firstArrival(place.first) }}</li><li>{{ lastArrival(place.last) }}</li><li>{{ visitsText(place.visits) }}</li>
              </ul>
            }
            @if (place.ways.length > 0) {
              <h5 i18n="@@campaign.book.ways">Ways you know</h5>
              <ul data-book-ways>
                @for (way of place.ways; track way.place.ref) {
                  <li><button type="button" [attr.data-book-link]="way.place.ref" [attr.lang]="way.place.name?.locale ?? null" (click)="open('places', way.place.ref)">{{ name(way.place.name, way.place.ref) }}</button> · <span class="muted">{{ takes(way.seconds) }}</span></li>
                }
              </ul>
            }
            @if (place.people.length > 0) {
              <h5 i18n="@@campaign.book.peopleThere">Whom you last knew to be there</h5>
              <app-book-links data-book-people section="people" [entries]="place.people" (opened)="open('people', $event)" />
            }
            @if (place.tales.length > 0) {
              <h5 i18n="@@campaign.book.talesAbout">What you know about it</h5>
              <app-book-links data-book-about section="tales" [entries]="place.tales" (opened)="open('tales', $event)" />
            }
          }

          @if (leaf.person; as person) {
            <ul class="book-facts">
              @if (person.role; as role) { <li data-book-role [attr.lang]="role.locale">{{ role.text }}</li> }
              @if (person.life; as life) { @if (lifeText(life); as words) { <li data-book-life>{{ words }}</li> } }
              @if (person.last; as last) {
                <li data-book-last>{{ sightingText(last.seen, last.clock) }} · <button type="button" [attr.data-book-link]="last.place.ref" [attr.lang]="last.place.name?.locale ?? null" (click)="open('places', last.place.ref)">{{ name(last.place.name, last.place.ref) }}</button>
                  @if (last.informant; as informant) { · <ng-container i18n="@@campaign.book.toldBy">Told by</ng-container>&ngsp;<button type="button" [attr.data-book-link]="informant.ref" (click)="open('people', informant.ref)">{{ name(informant.name, informant.ref) }}</button> }
                </li>
                @if (last.missed; as missed) { <li data-book-missed>{{ missedText(missed) }}</li> }
              }
              @if (person.first; as first) {
                <li data-book-first>{{ firstMeeting(first.clock) }}
                  @if (first.place; as place) { · <button type="button" [attr.data-book-link]="place.ref" [attr.lang]="place.name?.locale ?? null" (click)="open('places', place.ref)">{{ name(place.name, place.ref) }}</button> }
                  · <button type="button" [attr.data-book-ref]="first.sequence" [attr.aria-label]="turnText(first.clock)" (click)="openTurn(first.sequence)" i18n="@@campaign.book.turn">Whole turn</button>
                </li>
              }
            </ul>
            @if (person.bond; as bond) {
              <h5 i18n="@@campaign.book.bond">Your bond</h5>
              <div data-book-bond>
                <p class="muted" i18n="@@campaign.book.bondHelp">As it was when you last dealt with this person.</p>
                @if (bond.stage; as stage) { <p data-bond-stage [attr.lang]="stage.locale">{{ stage.text }}</p> }
                <app-bond-facts [bond]="bond" />
              </div>
            }
            @if (person.stages.length > 0) {
              <h5 i18n="@@campaign.book.stages">What the bond became</h5>
              <ol data-book-stages>
                @for (stage of person.stages; track stage.sequence) {
                  <li><span [attr.lang]="stage.name.locale">{{ stage.name.text }}</span> · <span class="muted">{{ clock(stage.clock) }}</span> · <button type="button" [attr.data-book-ref]="stage.sequence" [attr.aria-label]="turnText(stage.clock)" (click)="openTurn(stage.sequence)" i18n="@@campaign.book.turn">Whole turn</button></li>
                }
              </ol>
            }
            @if (person.vows.length > 0) {
              <h5 i18n="@@campaign.panels.promises">Promises and agreements</h5>
              <ul class="quest-list" data-book-vows>
                @for (vow of person.vows; track $index) {
                  <li [attr.data-vow]="vow.status">
                    <p><strong>{{ vowText(vow) }}</strong> · {{ vowStatusText(vow) }}@if (vow.status === 'open' && vow.due; as due) { · {{ vowDueText(due) }} }</p>
                    <p [attr.lang]="vow.terms.locale">{{ vow.terms.text }}</p>
                  </li>
                }
              </ul>
            }
            @if (person.facts.length > 0) {
              <h5 i18n="@@campaign.book.factsAbout">What you know about this person</h5>
              <app-book-links data-book-about section="tales" [entries]="person.facts" (opened)="open('tales', $event)" />
            }
            @if (person.told.length > 0) {
              <h5 i18n="@@campaign.book.toldYou">What this person told you</h5>
              <app-book-links data-book-told section="tales" [entries]="person.told" (opened)="open('tales', $event)" />
            }
          }

          @if (leaf.thing; as thing) {
            @if (thing.appearance; as appearance) { @if (appearance.text !== leaf.text?.text) { <p data-book-appearance [attr.lang]="appearance.locale">{{ appearance.text }}</p> } }
            <ul class="book-facts">
              @if (thing.held > 0) { <li data-book-held>{{ heldText(thing.held) }}</li> }
              @if (thing.rarity; as rarity) { <li data-book-rarity><ng-container i18n="@@campaign.book.rarity">Rarity</ng-container>: <span [attr.lang]="thing.rarityName?.locale ?? null">{{ name(thing.rarityName, rarity) }}</span></li> }
            </ul>
          }

          @if (leaf.recipe; as recipe) { <p data-book-recipe>{{ recipeText(recipe) }}</p> }

          @if (leaf.quest; as quest) { <app-quest-facts [quest]="quest" /> }

          @if (leaf.tale; as tale) {
            <ul class="book-facts">
              @if (tale.informant; as informant) {
                <li data-book-source><ng-container i18n="@@campaign.book.toldBy">Told by</ng-container>&ngsp;<button type="button" [attr.data-book-link]="informant.ref" (click)="open('people', informant.ref)">{{ name(informant.name, informant.ref) }}</button></li>
              } @else { <li data-book-source>{{ sourceText(tale.acquisition) }}</li> }
              @if (tale.about; as about) {
                <li data-book-subject><ng-container i18n="@@campaign.book.about">It is about</ng-container>&ngsp;<button type="button" [attr.data-book-link]="about.ref" [attr.lang]="about.name?.locale ?? null" (click)="open(about.section, about.ref)">{{ name(about.name, about.ref) }}</button></li>
              }
            </ul>
          }

          @if (leaf.faction; as faction) {
            <h5 i18n="@@campaign.book.changes">What changed their view of you</h5>
            <ul data-book-changes>
              @for (change of faction.changes; track change.quest.ref) {
                <li [attr.data-effect]="change.effect"><button type="button" [attr.data-book-link]="change.quest.ref" [attr.lang]="change.quest.name?.locale ?? null" (click)="open('quests', change.quest.ref)">{{ name(change.quest.name, change.quest.ref) }}</button> · {{ changeText(change.effect) }} · <span class="muted">{{ clock(change.clock) }}</span></li>
              }
            </ul>
          }

          @if (leaf.meetings.length > 0) {
            <h5 i18n="@@campaign.book.meetings">Fights, the newest first</h5>
            <ul class="quest-list" data-book-meetings>
              @for (meeting of leaf.meetings; track meeting.sequence) {
                <li [attr.data-meeting]="meeting.sequence">
                  <p><strong [attr.lang]="meeting.fight.name?.locale ?? null">{{ name(meeting.fight.name, meeting.fight.ref) }}</strong> · <span class="muted">{{ clock(meeting.clock) }}</span></p>
                  <p><button type="button" [attr.data-book-link]="meeting.place.ref" [attr.lang]="meeting.place.name?.locale ?? null" (click)="open('places', meeting.place.ref)">{{ name(meeting.place.name, meeting.place.ref) }}</button> · <button type="button" [attr.data-book-ref]="meeting.sequence" [attr.aria-label]="turnText(meeting.clock)" (click)="openTurn(meeting.sequence)" i18n="@@campaign.book.turn">Whole turn</button></p>
                  @if (meeting.outcome; as outcome) { <p data-meeting-end>{{ verdictText(outcome) }} · {{ fateText(meeting.fate) }} · {{ roundsText(meeting.round) }}</p> }
                  @else { <p data-meeting-end>{{ stateText('fighting', 'adversaries') }}</p> }
                  @if (meeting.known; as known) { <p data-meeting-known>{{ insightText(known) }}</p> }
                </li>
              }
            </ul>
          }

          @if (leaf.turn; as turn) {
            @if (turn.place; as place) {
              <p><button type="button" [attr.data-book-link]="place.ref" [attr.lang]="place.name?.locale ?? null" (click)="open('places', place.ref)">{{ name(place.name, place.ref) }}</button></p>
            }
            <h5 i18n="@@campaign.book.story">The story as it was told</h5>
            @if (turn.passages.length === 0) { <p class="muted" data-book-untold i18n="@@campaign.book.untold">No story was told about this turn.</p> }
            @for (passage of turn.passages; track $index) {
              <div data-book-passage>
                @if (passage.speaker; as speaker) { <p class="speaker">{{ speaker }}</p> }
                <p class="passage" [attr.lang]="passage.locale">{{ passage.text }}</p>
              </div>
            }
          }

          @if (leaf.events.length > 0 || leaf.nextBefore !== null) {
            <h5 i18n="@@campaign.book.events">What happened</h5>
            <app-book-events [events]="leaf.events" [locale]="leaf.locale" [placed]="leaf.section !== 'places' && leaf.section !== 'chronicle'" [turns]="leaf.section !== 'chronicle'" [seen]="leaf.seen" (opened)="openTurn($event)" />
          }
          @if (leaf.turn?.complete === false) { <p class="muted" data-book-incomplete i18n="@@campaign.book.incomplete">This turn has more events than the book shows.</p> }
          @if (leaf.nextBefore !== null) {
            <p><button type="button" data-book-older [attr.aria-disabled]="loading()" (click)="older()" i18n="@@campaign.panels.older">Show older events</button></p>
          }
          @if (leaf.turn; as turn) {
            <p class="book-turns">
              @if (turn.previous; as sequence) { <button type="button" data-book-previous (click)="goTo(sequence)" i18n="@@campaign.book.previous">Previous turn</button> }
              @if (turn.next; as sequence) { <button type="button" data-book-next (click)="goTo(sequence)" i18n="@@campaign.book.next">Next turn</button> }
            </p>
          }
          @if (fallback(); as notice) { <p class="notice" role="note" data-fallback>{{ notice }}</p> }
          @if (leaf.mark; as mark) {
            <app-book-note [spot]="spot(leaf)" [mark]="mark" [drafts]="drafts" [saving]="keeping()?.saving === true" [saved]="kept(leaf)" [failure]="refusal(leaf)" (wanted)="keep($event)" />
          }
        </article>
      } @else if (index(); as list) {
        <section aria-labelledby="book-title" [attr.data-book-index]="list.section">
          <h4 id="book-title" tabindex="-1" data-book-title>{{ sectionText(list.section) }}</h4>
          <form class="book-search" role="search" (submit)="search($event, words)">
            <label for="book-words" i18n="@@campaign.book.searchLabel">Search this section</label>
            <input #words id="book-words" type="search" maxlength="100" autocomplete="off" [value]="query()" />
            <button type="submit" i18n="@@campaign.book.search">Search</button>
          </form>
          @if (list.section === 'chronicle') {
            <p><button type="button" data-book-turning [attr.aria-pressed]="turning()" [attr.aria-disabled]="loading()" (click)="turn()" i18n="@@campaign.book.turningPoints">Only the turning points</button></p>
          }
          @if (list.fresh) {
            <p data-book-news>{{ freshText(list.fresh) }} <button type="button" data-book-read-all [attr.aria-disabled]="loading()" (click)="readAll()" i18n="@@campaign.book.readAll">Mark all as read</button></p>
          }
          @if (list.entries.length > 0) {
            <ul class="book-entries">
              @for (entry of list.entries; track entry.ref) {
                <li [attr.data-book-entry]="entry.ref" [attr.data-state]="entry.state">
                  <button type="button" [attr.data-book-ref]="entry.ref" [attr.lang]="entry.name?.locale ?? null" (click)="open(list.section, entry.ref)">{{ entryName(list.section, entry) }}</button> · <span>{{ stateText(entry.state, list.section) }}</span>
                  @if (entry.clock; as clock) { <span class="muted"> · {{ entryClock(list.section, clock) }}</span> }
                  @if (entry.fresh) { · <strong data-fresh i18n="@@campaign.book.fresh">New</strong> }
                  @if (entry.pinned) { · <span data-pinned i18n="@@campaign.book.pinned">Bookmarked</span> }
                </li>
              }
            </ul>
          }
          @if (list.events.length > 0) { <app-book-events [events]="list.events" [locale]="list.locale" [seen]="list.seen" (opened)="openTurn($event)" /> }
          @if (list.entries.length === 0 && list.events.length === 0) {
            @if (list.next !== null) { <p class="muted" data-book-empty i18n="@@campaign.book.nothingYet">Nothing found in the events searched so far.</p> }
            @else if (turning()) { <p class="muted" data-book-empty i18n="@@campaign.book.noTurningPoint">No turning point found.</p> }
            @else if (query() !== '') { <p class="muted" data-book-empty i18n="@@campaign.book.nothingFound">Nothing in this section contains these words.</p> }
            @else { <p class="muted" data-book-empty i18n="@@campaign.book.empty">Nothing is written here yet.</p> }
          }
          @if (list.next !== null) {
            <p><button type="button" data-book-more [attr.aria-disabled]="loading()" (click)="more()">@if (list.section === 'chronicle') {<ng-container i18n="@@campaign.panels.older">Show older events</ng-container>} @else {<ng-container i18n="@@campaign.book.more">Show more</ng-container>}</button></p>
          }
          @if (fallback(); as notice) { <p class="notice" role="note" data-fallback>{{ notice }}</p> }
        </section>
      }
    </div>
  `,
})
export class CampaignBook {
  /** The playthrough; a change closes everything of the previous one. */
  readonly scope = input.required<CampaignScope>();
  /** Committed revision of the shown playthrough; null until it is read, so the book asks for nothing before. */
  readonly revision = input<number | null>(null);
  private readonly transport = inject(CampaignTransport);
  private readonly locale = inject(LOCALE_ID);
  private readonly injector = inject(Injector);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  readonly sections = BOOK_SECTIONS;
  /** The index with every part read so far, or null before the first. */
  readonly index = signal<BookIndex | null>(null);
  /** The words {@link index} was searched for. */
  readonly query = signal('');
  /** Whether {@link index} has the turning points alone; true only for the chronicle. */
  readonly turning = signal(false);
  /** The open page with every part of its events read so far, or null while the index is shown. */
  readonly page = signal<BookPage | null>(null);
  readonly loading = signal(false);
  /** Why the last read failed, or empty; what was shown before it stays. */
  readonly failure = signal('');
  readonly section = computed((): BookSection => this.index()?.section ?? 'places');
  readonly missing = computed(() => (this.page() ?? this.index())?.contentAvailable === false);
  readonly status = computed(() => {
    if (this.loading()) return $localize`:@@campaign.book.loading:Reading the book…`;
    const total = this.page() === null ? this.index()?.total ?? null : null;
    return total === null ? '' : totalMessage(total, this.locale);
  });
  /** The notice for texts in the source language of what is shown, or empty. */
  readonly fallback = computed(() => {
    const page = this.page();
    const locale = fallbackLocale(page === null ? this.index()?.entries.map((entry) => entry.name) ?? [] : pageTexts(page));
    return locale === null ? '' : fallbackNotice(locale);
  });
  /** The page whose bookmark or note was changed last, and what came of it: on its way, stored, or not stored and why. */
  readonly keeping = signal<{ readonly spot: string; readonly saving: boolean; readonly failure: string } | null>(null);
  /** Notes that were written and not saved, by page; they live as long as the book is open. */
  readonly drafts = new Map<string, string>();
  /** Ends what is sent about pages when the book closes or shows another playthrough; leaving a page does not. */
  private sending = new AbortController();
  /** The pages between the index and the open one, which is the last. */
  private trail: readonly Spot[] = [];
  private reading: AbortController | undefined;
  /** What was asked for last, to ask again after a failure. */
  private work: ((signal: AbortSignal) => Promise<void>) | undefined;
  private scopeKey = '';

  readonly name = displayName;
  readonly sectionText = sectionMessage;
  readonly stateText = stateMessage;
  readonly fateText = fateMessage;
  readonly verdictText = verdictMessage;
  readonly lifeText = lifeMessage;
  readonly vowText = vowMessage;
  readonly sourceText = sourceMessage;
  readonly changeText = changeMessage;

  /** Open the first section when the playthrough is known, and read again what is open whenever it has moved on. */
  constructor() {
    inject(DestroyRef).onDestroy(/** Nothing outlives the book. */ () => { this.reading?.abort(); this.sending.abort(); });
    effect(/** Only the scope and the revision start a read here. */ () => {
      const scope = this.scope();
      const revision = this.revision();
      untracked(/** Work starts without subscribing to its own signals. */ () => {
        const key = JSON.stringify([scope.adventureId, scope.campaignId]);
        if (key !== this.scopeKey) {
          this.scopeKey = key;
          this.reading?.abort();
          this.reading = undefined;
          this.sending.abort();
          this.sending = new AbortController();
          this.keeping.set(null);
          this.drafts.clear();
          this.trail = [];
          this.index.set(null);
          this.page.set(null);
          this.query.set('');
          this.turning.set(false);
          this.failure.set('');
          this.loading.set(false);
        }
        // A read on its way looks after its own end whether the playthrough has moved on meanwhile.
        if (revision !== null && !this.loading() && this.behind()) this.refresh();
      });
    });
  }

  /** Show another section, whole, with the words of the search kept. */
  choose(section: BookSection): void { void this.run((signal) => this.list(section, this.query(), false, signal)); }

  /** Show the turning points of the chronicle alone, or everything again, with the words of the search kept. */
  turn(): void {
    if (this.loading()) return;
    const turning = !this.turning();
    void this.run((signal) => this.list('chronicle', this.query(), turning, signal));
  }

  /** Search the shown section; blank words list everything again. */
  search(event: Event, field: HTMLInputElement): void {
    event.preventDefault();
    const words = field.value.trim();
    void this.run((signal) => this.list(this.section(), words, this.turning(), signal));
  }

  /** Open a page over what is shown now. */
  open(section: BookSection, ref: string): void { this.visit([...this.trail, { section, ref }]); }

  openTurn(sequence: number): void { this.open('chronicle', String(sequence)); }

  /** Read the turn beside the open one in its place, so Back still leads to where the first one was opened. */
  goTo(sequence: number): void { this.visit([...this.trail.slice(0, -1), { section: 'chronicle', ref: String(sequence) }]); }

  /** Return to the page before, or to the index with the focus on the entry that was opened. */
  back(): void {
    const left = this.trail.at(-1);
    const rest = this.trail.slice(0, -1);
    if (rest.length > 0) return this.visit(rest);
    const index = this.index();
    const ref = left?.ref ?? null;
    if (index !== null && index.stateRevision >= (this.revision() ?? 0)) {
      this.reading?.abort();
      this.reading = undefined;
      this.loading.set(false);
      this.failure.set('');
      this.close();
      this.focus(ref);
    } else {
      void this.run(async (signal) => { await this.list(this.section(), this.query(), this.turning(), signal); if (!signal.aborted) this.focus(ref); });
    }
  }

  /** Read the next part of the index; the focus goes to its first line. */
  more(): void {
    const shown = this.index();
    if (this.loading() || shown === null || shown.next === null) return;
    const { section, next } = shown;
    void this.run(async (signal) => {
      const part = await this.transport.book(this.scope(), section, this.query(), next, signal, this.turning());
      if (signal.aborted) return;
      // Entries are ordered as a whole, so a part of a later state does not continue the shown list; events are, so it does.
      if (section !== 'chronicle' && part.stateRevision !== shown.stateRevision) return this.list(section, this.query(), false, signal);
      this.index.set({ ...part, stateRevision: shown.stateRevision, seen: shown.seen, entries: [...shown.entries, ...part.entries], events: [...shown.events, ...part.events] });
      const first = part.entries[0]?.ref ?? part.events[0]?.sequence;
      if (first !== undefined) this.focus(String(first));
    });
  }

  /** Read older events of the open page; the focus goes to the first of them. */
  older(): void {
    const shown = this.page();
    if (this.loading() || shown === null || shown.nextBefore === null) return;
    const before = shown.nextBefore;
    void this.run(async (signal) => {
      const part = await this.transport.bookPage(this.scope(), shown.section, shown.entry.ref, before, signal);
      if (signal.aborted) return;
      this.page.set({ ...part, stateRevision: shown.stateRevision, seen: shown.seen, events: [...shown.events, ...part.events] });
      if (part.events.length > 0) this.focus(String(part.events[0].sequence));
    });
  }

  /** Mark everything the shown section had as read; what the character learns afterwards is new again. */
  readAll(): void {
    const shown = this.index();
    if (this.loading() || shown === null || !shown.fresh) return;
    void this.run(async (signal) => {
      await this.transport.bookOpened(this.scope(), shown.section, null, shown.stateRevision, signal);
      if (signal.aborted) return;
      this.index.update((list) => list && { ...list, fresh: 0, entries: list.entries.map((entry) => ({ ...entry, fresh: false })) });
      // The button is gone now, so the focus returns to the heading.
      this.focus(null);
    });
  }

  /** Store the bookmark and the note the player wants for the open page; one change at a time. */
  async keep(wanted: BookMark): Promise<void> {
    const page = this.page();
    if (page === null || this.keeping()?.saving) return;
    const { section, entry: { ref } } = page;
    const spot = spotKey(section, ref);
    const signal = this.sending.signal;
    this.keeping.set({ spot, saving: true, failure: '' });
    try {
      const mark = await this.transport.markBookPage(this.scope(), section, ref, wanted, signal);
      if (signal.aborted) return;
      if ((mark.note ?? '') === (this.drafts.get(spot) ?? '').trim()) this.drafts.delete(spot);
      this.page.update((shown) => shown && this.spot(shown) === spot ? { ...shown, mark, entry: { ...shown.entry, pinned: mark.pinned } } : shown);
      this.entry(section, ref, (entry) => ({ ...entry, pinned: mark.pinned }));
      this.keeping.set({ spot, saving: false, failure: '' });
    } catch (error) {
      if (signal.aborted) return;
      const code = error instanceof CampaignProtocolError && error.kind === 'api' ? error.code : undefined;
      this.keeping.set({ spot, saving: false, failure: code === undefined
        ? $localize`:@@campaign.book.notSaved:This could not be saved. Saving again is safe.` : campaignErrorMessage(code) });
      // The newer mark is shown beside the words that were not stored.
      const open = this.page();
      if (code === 'BOOK_MARK_CHANGED' && open !== null && this.spot(open) === spot) this.refresh();
    }
  }

  /** The page in one text. */
  spot(page: BookPage): string { return spotKey(page.section, page.entry.ref); }

  /** Whether the last change of this page was stored. */
  kept(page: BookPage): boolean { const last = this.keeping(); return last !== null && last.spot === this.spot(page) && !last.saving && last.failure === ''; }

  /** Why the last change of this page was not stored, or empty. */
  refusal(page: BookPage): string { const last = this.keeping(); return last?.spot === this.spot(page) ? last.failure : ''; }

  /** Ask again for what failed. */
  retry(): void { if (this.work) void this.run(this.work); }

  /** Localized helpers for the template; each returns display text only. */
  clock(clock: PanelClock): string { return clockMessage(clock, this.locale); }
  entryClock(section: BookSection, clock: PanelClock): string { return entryClockMessage(section, clock, this.locale); }
  firstArrival(clock: PanelClock): string { return firstArrivalMessage(clock, this.locale); }
  lastArrival(clock: PanelClock): string { return lastArrivalMessage(clock, this.locale); }
  visitsText(visits: number): string { return visitsMessage(visits, this.locale); }
  takes(seconds: number): string { return takesMessage(seconds, this.locale); }
  heldText(held: number): string { return heldMessage(held, this.locale); }
  roundsText(rounds: number): string { return roundsMessage(rounds, this.locale); }
  insightText(known: Parameters<typeof insightMessage>[0]): string { return insightMessage(known, this.locale); }
  turnText(clock: PanelClock): string { return turnLabel(clock, this.locale); }
  firstMeeting(clock: PanelClock): string { return firstMeetingMessage(clock, this.locale); }
  sightingText(seen: boolean, clock: PanelClock): string { return sightingMessage(seen, clock, this.locale); }
  missedText(clock: PanelClock): string { return missedMessage(clock, this.locale); }
  vowStatusText(vow: BookVow): string { return vowStatusMessage(vow, this.locale); }
  vowDueText(due: PanelClock): string { return vowDueMessage(due, this.locale); }
  recipeText(recipe: BookRecipeFacts): string { return recipeMessage(recipe, this.locale); }
  freshText(fresh: number): string { return freshMessage(fresh, this.locale); }

  /** The name of an entry, or its identity: of an opponent only the part that tells it from the others of its fight. */
  entryName(section: BookSection, entry: BookLink): string {
    return displayName(entry.name, section === 'adversaries' ? entry.ref.slice(entry.ref.lastIndexOf('/') + 1) : entry.ref);
  }

  /** The heading of a page; a turn is headed by its moment. */
  title(page: BookPage): string {
    return page.section === 'chronicle' && page.entry.clock ? this.clock(page.entry.clock) : this.entryName(page.section, page.entry);
  }

  /** The language of that heading, or null for the page's own. */
  titleLocale(page: BookPage): string | null { return page.section === 'chronicle' ? null : page.entry.name?.locale ?? null; }

  /** Whether what is shown was read before the playthrough reached the revision on the screen. */
  private behind(): boolean {
    const shown = this.page() ?? this.index();
    const revision = this.revision();
    return revision !== null && (shown === null || shown.stateRevision < revision);
  }

  /** Read again what is open, without moving the focus. */
  private refresh(): void {
    const spot = this.trail.at(-1);
    void this.run(async (signal) => {
      if (spot === undefined) return this.list(this.section(), this.query(), this.turning(), signal);
      const page = await this.transport.bookPage(this.scope(), spot.section, spot.ref, null, signal);
      if (!signal.aborted) this.show(page);
    });
  }

  /** Put a page on the screen and note that it was read, unless the player had read all of it before. */
  private show(page: BookPage): void {
    this.page.set(page);
    if (page.section !== 'chronicle' && (page.entry.fresh || later(page.events, page.seen))) {
      void this.read(page.section, page.entry.ref, page.stateRevision);
    }
  }

  /**
   * Tell the server how far the player has read a page, or the chronicle when `ref` is null, and take the mark of something new from its
   * line. Nobody waits for it, and a failure is not reported: the line then stays marked.
   */
  private async read(section: BookSection, ref: string | null, revision: number): Promise<void> {
    const signal = this.sending.signal;
    try {
      await this.transport.bookOpened(this.scope(), section, ref, revision, signal);
    } catch { return; }
    if (signal.aborted || ref === null) return;
    const list = this.index();
    // An index read later can know something newer than the page did.
    if (list === null || list.section !== section || list.stateRevision > revision) return;
    if (list.entries.some((entry) => entry.ref === ref && entry.fresh)) {
      this.index.set({ ...list, fresh: Math.max(0, (list.fresh ?? 0) - 1) });
      this.entry(section, ref, (entry) => ({ ...entry, fresh: false }));
    }
  }

  /** Change one line of the index that is kept under the open page. */
  private entry(section: BookSection, ref: string, change: (entry: BookEntry) => BookEntry): void {
    this.index.update((list) => list && list.section === section ? { ...list, entries: list.entries.map((entry) => entry.ref === ref ? change(entry) : entry) } : list);
  }

  /** Read the first part of an index and show it in place of any page. */
  private async list(section: BookSection, query: string, turning: boolean, signal: AbortSignal): Promise<void> {
    const index = await this.transport.book(this.scope(), section, query, null, signal, turning);
    if (signal.aborted) return;
    this.index.set(index);
    this.query.set(query);
    this.turning.set(turning);
    this.close();
    // Only the newest events, unsearched and unfiltered, are the chronicle as a whole.
    if (section === 'chronicle' && query === '' && !turning && index.events.length > 0 && later(index.events, index.seen)) {
      void this.read(section, null, index.stateRevision);
    }
  }

  /** Read the last page of a trail and show it once it is there. */
  private visit(trail: readonly Spot[]): void {
    const spot = trail[trail.length - 1];
    // What became of a change is told once, where it was made.
    if (this.keeping()?.saving === false) this.keeping.set(null);
    void this.run(async (signal) => {
      const page = await this.transport.bookPage(this.scope(), spot.section, spot.ref, null, signal);
      if (signal.aborted) return;
      this.trail = trail;
      this.show(page);
      this.focus(null);
    });
  }

  private close(): void {
    this.trail = [];
    this.page.set(null);
  }

  /** Do one read in place of any other; afterwards catch up with a playthrough that has moved on meanwhile. */
  private async run(work: (signal: AbortSignal) => Promise<void>): Promise<void> {
    this.reading?.abort();
    const reading = new AbortController();
    this.reading = reading;
    this.work = work;
    this.loading.set(true);
    this.failure.set('');
    try { await work(reading.signal); } catch (error) {
      if (!reading.signal.aborted) {
        this.failure.set(error instanceof CampaignProtocolError && error.kind === 'api' ? campaignErrorMessage(error.code)
          : $localize`:@@campaign.book.failed:The book cannot be read right now. The playthrough goes on as before.`);
      }
    }
    if (this.reading !== reading || reading.signal.aborted) return;
    this.loading.set(false);
    if (this.failure() === '' && this.behind()) this.refresh();
  }

  /** Focus the line of an entry or event once it is on the page, or the heading when it is not there or none is named. */
  private focus(ref: string | null): void {
    afterNextRender(/** The line exists only after this render. */ () => {
      const lines = this.host.nativeElement.querySelectorAll<HTMLElement>('[data-book-ref]');
      const line = ref === null ? undefined : [...lines].find((one) => one.dataset['bookRef'] === ref);
      (line ?? this.host.nativeElement.querySelector<HTMLElement>('[data-book-title]'))?.focus();
    }, { injector: this.injector });
  }
}
