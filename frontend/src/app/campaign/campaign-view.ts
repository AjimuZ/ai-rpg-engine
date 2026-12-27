/**
 * Read-only view of one persisted playthrough: its public starting situation (with explicit
 * source-language fallback disclosure), the resume card (P09.5, docs/08 section 10: location,
 * who the player knows to be there, resources, the next decision, saved actions still awaiting
 * narration with their receipts, and a pause notice when adventure content is missing), the
 * panels and journal (P10.5: clock, character, conditions, inventory, quests, discoveries, promises, events), the
 * operations seen on the resumable stream with localized statuses and receipts, the presentation
 * cues of the stream as text with opt-in line audio (P05.7-B.2.1), localized error
 * and reconnect notices, and the scoped persistent draft (docs/13 section 4, docs/29 sections 3
 * and 6).
 *
 * Since P17.3-B the screen also shows the published narration as an attributed story in the visual-novel or text-focused layout
 * ({@link CampaignStory}) with optional quick replies. A quick reply only fills the draft held by the shared
 * {@link StoryInputState}; the draft is never sent automatically. The only writes are the player's own words sent with the Send
 * button to the person who spoke last ({@link CampaignPlaythrough.sendReply}, P17.3-B), a named combat action the player reviewed
 * and confirmed in the combat panel ({@link CampaignPlaythrough.send}, P12.2-A) and the start of an offered fight confirmed in the
 * offers list ({@link CampaignPlaythrough.engage}, P13.2-B), an exploration action the player reviewed and confirmed in the list of
 * what can be done here ({@link CampaignPlaythrough.act}, P08.8-C) and a growth choice or items left behind confirmed in their section
 * ({@link CampaignPlaythrough.decide}, P13.6-G) and a purchase or a sale confirmed in the list of a merchant
 * ({@link CampaignPlaythrough.trade}, P17.1-D.5), plus a request for a runtime image that the player starts with its button
 * in {@link RuntimeArtwork} (P17.6-C), which changes no game state. A question to the help section ({@link CampaignGuide}, P15.3-B) and the
 * ask for a prepared fight ({@link PreparedFight}, P13.2-C.7) change none either, nor does turning the story memory on or off
 * ({@link StoryMemory}, P22.13-D). The stream/status reads go through
 * {@link CampaignSession}, which persists the operation identities and cursor so the explicit
 * EN↔IT reload resumes without duplicating or dropping deliveries.
 *
 * The in-game book ({@link CampaignBook}, P22.9) is read only once the player opens it, and only read.
 */
import { afterNextRender, ChangeDetectionStrategy, Component, computed, DestroyRef, effect, inject, InjectionToken, Injector, input, LOCALE_ID, signal, untracked } from '@angular/core';
import { PreviewState } from '../preview/preview-state';
import { StoryInputState } from '../preview/story-input-state';
import { Attempt, UnansweredWords } from './unanswered-words';
import { CampaignProtocolError, CampaignView, CombatView, isPending, JournalEntry, OperationView, PlayPanels, ResumeCard } from './campaign-protocol';
import { ActionRequest, CampaignActions } from './campaign-actions';
import { CampaignBook } from './campaign-book';
import { CampaignPanels } from './campaign-panels';
import { ArtworkIndex } from './campaign-artwork';
import { CombatPanel } from './combat-panel';
import { CampaignCues } from './campaign-cues';
import { CampaignGuide } from './campaign-guide';
import { CampaignStory } from './campaign-story';
import { RuntimeArtwork } from './runtime-artwork';
import { OfferedReply, offeredReplies, replyRecipient, speakCommand, storyEntries } from './campaign-story-model';
import {
  awaitingMessage, campaignErrorMessage, commandTypeLabel, decisionMessage, dependencyIssueMessage, fallbackNotice, languageName,
  locationMessage, narrationReasonMessage, operationStatusMessage, presentMessage, receiptLines, resourceMessages, streamResetMessage,
} from './campaign-messages';
import { CampaignScope, CampaignSession, CampaignTransport } from './campaign-session';
import { choiceKey, envelope, resolveChoice, TacticalChoice, TacticalCommand } from './combat-actions';
import { CombatDraftStore } from './combat-draft';
import { EntryChoice, entryKey, resolveEntry } from './combat-entry';
import { speechKey } from './exploration-actions';
import { unsaidMessage } from './exploration-messages';
import { EncounterOffers } from './encounter-offers';
import { PreparedFight } from './encounter-plan';
import { PlayerChoice, playerChoiceKey, resolvePlayerChoice } from './player-choices';
import { PlayerChoicesPanel } from './player-choices-panel';
import { pause } from './pause';
import { ShopOffers } from './shop-offers';
import { StoryMemory } from './story-memory';
import { ShopView } from './shop-protocol';
import { resolveTrade, TradeChoice, tradeKey } from './shop-trade';
import { MusicPanel } from '../music/music-panel';
import { DEFAULT_MOOD_POLICY, moodOf } from '../music/music-mood';
import { NO_PACK_MUSIC, PackMusic } from '../music/music-pack';

/** Delay before the first retry after a failed read, doubled up to {@link MAX_BACKOFF_MS}. */
const BASE_BACKOFF_MS = 2_000;
const MAX_BACKOFF_MS = 30_000;
/** Minimum spacing between successful idle polls, protecting the server if a hold ends early. */
const IDLE_PAUSE_MS = 1_000;

/** Most re-reads of a fight while a reply is pending; with the default interval they outlast the longest reply budget. */
export const MAX_REPLY_READS = 30;
/** Delay between those re-reads; tests shorten it. */
export const COMBAT_REPLY_POLL_MS = new InjectionToken<number>('Combat reply poll interval', {
  providedIn: 'root', factory: /** Prompt enough for a conversation without loading the engine. */ () => 2_000,
});

/**
 * Whether a refusal proves that a request was never stored. A failing server and a busy playthrough prove nothing even at a first try,
 * because both can also answer when the outcome of a commit could not be read in time. After an earlier try with a lost reply only the
 * command route can tell, because it alone looks the identity up before it judges the command: a denied session, a full request limit
 * or an unreadable session reply stops a request before that.
 */
function neverStored(refusal: CampaignProtocolError, triedBefore: boolean): boolean {
  if (refusal.status >= 500 || refusal.code === 'COMMAND_CAMPAIGN_BUSY') return false;
  return !triedBefore || ([409, 422, 429].includes(refusal.status) && refusal.code?.startsWith('COMMAND_') === true);
}

/** Whether an operation is over: it is committed, or it ended without a commit. Before that its command can still go either way. */
function decided(operation: OperationView): boolean {
  return operation.committedRevision !== null || !isPending(operation.status);
}

/** Show a playthrough's authorized public projection and follow its resumable stream while mounted. */
@Component({
  selector: 'app-campaign-playthrough', changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [CampaignActions, CampaignBook, CampaignGuide, CampaignPanels, CampaignCues, CampaignStory, CombatPanel, EncounterOffers, MusicPanel, PlayerChoicesPanel, RuntimeArtwork, ShopOffers, StoryMemory],
  template: `
    <section class="panel campaign-playthrough" [attr.data-campaign-id]="campaignId()" aria-labelledby="campaign-title">
      @if (view(); as current) {
        <h2 id="campaign-title">{{ current.title }}</h2>
        <app-campaign-story [entries]="story()" [sceneUrl]="sceneUrl()" [sceneLabel]="sceneLabel()" [artwork]="artwork()" />
        @if (current.startingSituation; as situation) {
          <section class="starting-situation" aria-labelledby="starting-title">
            <h3 id="starting-title" i18n="@@campaign.view.startingTitle">Starting situation</h3>
            <p class="passage" [attr.lang]="situation.locale">{{ situation.text }}</p>
            @if (situation.fallback) {
              <p class="notice" role="note" data-fallback>{{ fallbackText(situation.locale) }}
                <span class="muted" i18n="@@campaign.view.fallbackLanguage">Text language: {{ languageText(situation.locale) }}</span></p>
            }
          </section>
        }
        @if (resume(); as card) {
          <section class="resume-card" aria-labelledby="resume-title" data-resume>
            <h3 id="resume-title" i18n="@@campaign.resume.title">Where you are</h3>
            @if (card.mutationPaused) {
              <div class="notice" role="alert" data-paused>
                <p i18n="@@campaign.resume.paused">This playthrough is paused: adventure content it depends on is missing or damaged. Nothing can change until the same content is restored from a backup or imported again.</p>
                <ul>
                  @for (issue of card.issues; track $index) { <li>{{ issueText(issue) }}</li> }
                </ul>
              </div>
            }
            <dl>
              <dt i18n="@@campaign.resume.location">Location</dt>
              <dd [attr.lang]="card.location?.nameLocale ?? null" data-location>{{ locationText(card) }}</dd>
              <dt i18n="@@campaign.resume.present">Known to be here</dt>
              <dd data-present>{{ presentText(card) }}</dd>
              <dt i18n="@@campaign.resume.resources">Resources</dt>
              <dd data-resources>{{ resourceText(card).join(' · ') }}</dd>
              <dt i18n="@@campaign.resume.encounter">Encounter</dt>
              @if (card.inFight) { <dd data-encounter i18n="@@campaign.resume.inFight">In progress</dd> }
              @else { <dd i18n="@@campaign.resume.noEncounter">None</dd> }
              <dt i18n="@@campaign.resume.decision">Next decision</dt>
              <dd data-decision>{{ decisionText(card.pendingDecision) }}</dd>
            </dl>
            @if (card.awaitingNarrationTotal > 0) {
              <h4 i18n="@@campaign.resume.awaiting">Saved actions awaiting narration</h4>
              <ul class="awaiting-list">
                @for (entry of card.awaitingNarration; track entry.operationId) {
                  <li [attr.data-awaiting-id]="entry.operationId">
                    <p><strong>{{ command(entry.commandType) }}</strong> · {{ awaitingText(entry) }}</p>
                    @if (lines(entry.receipt); as receipt) {
                      <ul class="receipt" [attr.aria-label]="receiptLabel">
                        @for (line of receipt; track $index) { <li>{{ line }}</li> }
                      </ul>
                    }
                  </li>
                }
              </ul>
            }
            <p class="muted" i18n="@@campaign.resume.readOnly">This summary is read from the last saved state; reading it does not advance time.</p>
            @if (!card.inFight && !card.mutationPaused) {
              <p><button type="button" data-look-for-fights [disabled]="lookingForFights() || sending()" (click)="lookForFights()"
                i18n="@@campaign.resume.lookForFights">Look for fights you can start here</button>
                <button type="button" data-look-for-shops [disabled]="lookingForShops() || sending()" (click)="lookForShops()"
                i18n="@@campaign.resume.lookForShops">See who trades here</button></p>
            }
          </section>
        }
        @defer (when combat()?.encounter != null) {
          <app-combat-panel [view]="combat()" [journal]="panels()?.journal ?? null" [journalLocale]="panels()?.locale ?? null" [scope]="scope()" [sending]="sending()" [problem]="problem()" (confirmed)="send($event)" (dismissed)="problem.set(null)" />
        }
        @if (combat()?.encounter === null) {
          <app-encounter-offers [view]="combat()" [sending]="sending()" [problem]="problem()" [plan]="fightPlan.plan()" [planProgress]="fightPlan.progress()"
            (planRequested)="prepareFight()" (confirmed)="engage($event)" (dismissed)="problem.set(null)" />
        }
        <app-shop-offers [view]="shops()" [artwork]="shownArtwork()" [sending]="sending()" [problem]="shopProblem()"
          (confirmed)="trade($event)" (dismissed)="shopProblem.set(null)" />
        <app-player-choices [panels]="panels()" [locked]="choicesLocked()" [sending]="sending()" [problem]="choiceProblem()"
          (confirmed)="decide($event)" (dismissed)="choiceProblem.set(null)" />
        <app-campaign-panels [panels]="panels()" [artwork]="shownArtwork()" [older]="older()" [nextBefore]="cursor()" [loadingOlder]="loadingOlder()" (olderRequested)="loadOlder()" />
        <section class="campaign-book-section" aria-labelledby="campaign-book-title">
          <h3 id="campaign-book-title" i18n="@@campaign.book.title">Book</h3>
          <p class="muted" i18n="@@campaign.book.help">Everything your character has come to know so far. It fills itself as you play; reading it takes no time in the story.</p>
          <p><button type="button" data-open-book [attr.aria-expanded]="bookOpen()" (click)="bookOpen.set(!bookOpen())">@if (bookOpen()) {<ng-container i18n="@@campaign.book.close">Close the book</ng-container>} @else {<ng-container i18n="@@campaign.book.open">Open the book</ng-container>}</button></p>
          @if (bookOpen()) { @defer (when bookOpen()) { <app-campaign-book [scope]="scope()" [revision]="panels()?.stateRevision ?? null" /> } }
        </section>
        @if (imagesShown()) {
          <app-runtime-artwork [scope]="scope()" [revision]="panels()?.stateRevision ?? null" (ready)="reloadArtwork()" />
        }
      } @else if (failure()) { <p class="notice" role="alert" data-error>{{ failure() }}</p>
      } @else { <p role="status" i18n="@@campaign.view.loading">Loading the playthrough…</p> }

      <app-campaign-cues [cues]="cues()" />

      <app-music [scope]="musicScope()" [mood]="mood()" [tracks]="packMusic()?.tracks ?? null" />

      <app-campaign-guide [scope]="scope()" [active]="view() !== null" />

      <app-story-memory [scope]="scope()" [revision]="panels()?.stateRevision ?? null" />

      <h3 i18n="@@campaign.view.operations">Actions</h3>
      <p role="status" aria-live="polite" data-connection>{{ connectionMessage() }}</p>
      @if (failure() && view()) { <p class="notice" role="alert" data-error>{{ failure() }}</p> }
      @if (notice()) { <p class="notice" role="status" data-reset>{{ notice() }}</p> }
      @if (operations().length === 0) { <p class="muted" i18n="@@campaign.view.noOperations">No actions have been recorded for this playthrough in this browser.</p> }
      <ol class="operation-list">
        @for (operation of operations(); track operation.operationId) {
          <li [attr.data-operation-id]="operation.operationId" [attr.data-status]="operation.status">
            <p><strong>{{ command(operation.commandType) }}</strong> · {{ statusText(operation.status) }}</p>
            @if (operation.reason) { <p class="muted">{{ narration(operation.reason) }}</p> }
            @if (lines(operation.receipt); as receipt) {
              @if (receipt.length > 0) {
                <ul class="receipt" [attr.aria-label]="receiptLabel">
                  @for (line of receipt; track $index) { <li>{{ line }}</li> }
                </ul>
              }
            }
          </li>
        }
      </ol>
      <button type="button" (click)="refresh()" [disabled]="busy()" i18n="@@campaign.view.refresh">Check for updates</button>

      <div class="composer">
        @if (replies().length > 0) {
          <p id="campaign-suggestion-help" class="muted" i18n="@@campaign.reply.help">Suggestions fill an empty draft. Edit freely; nothing is sent until you press Send or confirm an action below.</p>
          <ul class="quick-replies" aria-label="Suggestions" i18n-aria-label="@@story.suggestionsLabel">
            @for (reply of replies(); track reply.id) {
              <li><button type="button" data-suggestion [disabled]="!canChoose()" aria-describedby="campaign-suggestion-help"
                (click)="chooseReply(reply, field)">{{ replyLabel(reply) }}: {{ reply.label }}</button>
                <button type="button" data-dismiss [attr.aria-label]="dismissLabel(reply.label)"
                  (click)="dismissReply(reply.id, field)" i18n="@@story.dismiss">Dismiss</button></li>
            }
          </ul>
        }
        <label for="campaign-input" i18n="@@campaign.view.inputLabel">What do you say or do?</label>
        <textarea #field id="campaign-input" [value]="input.draft().text" maxlength="4000" rows="3"
          placeholder="Write a draft…" i18n-placeholder="@@story.draftPlaceholder" aria-describedby="campaign-draft-status campaign-composer-help"
          (input)="save(field)" (select)="save(field)" (keyup)="save(field)" (click)="save(field)" (focus)="restore(field)"></textarea>
        <div class="composer-actions"><button type="button" data-send [disabled]="!canSend()" (click)="sendReply()" i18n="@@campaign.view.send">Send</button>
          <button type="button" (click)="clear(field)" [disabled]="input.draft().text === ''" i18n="@@story.clear">Clear draft</button></div>
        <p id="campaign-draft-status" class="muted">{{ draftStatus() }}</p>
        <p role="status" data-send-note>{{ sendNote() }}</p>
        @if (recipient(); as to) {
          <p id="campaign-composer-help" class="muted" [attr.data-recipient]="to.actorId" i18n="@@campaign.reply.sendHelp">Your draft stays on this device. It is sent only when you press Send, as words to {{ to.name }}, or when you confirm an action below. If the reply is lost, sending the same words again is safe.</p>
        } @else {
          <p id="campaign-composer-help" class="muted" i18n="@@campaign.view.composerHelp">Your draft stays on this device and is never sent automatically, including after changing language. Send answers the person who spoke last, so it stays off when there is nobody to answer.</p>
        }
        <app-campaign-actions [scope]="scope()" [revision]="actionsRevision()" [reads]="reads()" [draft]="input.draft().text" [resources]="panels()?.resources ?? []" [attributes]="panels()?.character?.attributes ?? []" [locked]="locked()"
          [sending]="sending()" [acting]="acting()" [problem]="actionProblem()" [answered]="actionsAnswered()" (confirmed)="act($event)" (dismissed)="actionProblem.set(null)"
          (allowed)="refresh()" (interrupted)="handOver($event, field)" />
      </div>
    </section>
  `,
})
export class CampaignPlaythrough {
  readonly adventureId = input.required<string>();
  readonly campaignId = input.required<string>();
  readonly input = inject(StoryInputState);
  private readonly transport = inject(CampaignTransport);
  private readonly session = inject(CampaignSession);
  private readonly drafts = inject(CombatDraftStore);
  /**
   * Words to the story that were sent and never answered. Only an answer or a refusal of the same words forgets them: the expected
   * revision protects every other command from acting twice, but the same words at a newer revision would simply be said again. So
   * nothing that happens in between, a reload included, may cost them their identity.
   */
  private readonly unanswered = inject(UnansweredWords);
  private readonly locale = inject(LOCALE_ID);
  private readonly injector = inject(Injector);
  readonly receiptLabel = $localize`:@@campaign.view.receiptLabel:Result of the action`;
  readonly view = signal<CampaignView | null>(null);
  /** Resume card of the shown revision; null until read (or for a scope without one). */
  readonly resume = signal<ResumeCard | null>(null);
  /** Panels and journal of the shown revision (P10.5); null until read. */
  readonly panels = signal<PlayPanels | null>(null);
  /** Artwork in force for this playthrough (P17.1-B); null until read or when its read failed. */
  readonly artwork = signal<ArtworkIndex | null>(null);
  private readonly reading = inject(PreviewState);
  /**
   * The artwork the screen may draw: none in the text-focused layout, which promises no image element and no image request anywhere
   * on the screen (the gallery and the item icons included), so the panels then show their built-in text and icon fallbacks.
   */
  readonly shownArtwork = computed(() => this.reading.readingLayout() === 'text-focused' ? null : this.artwork());
  /** Whether the runtime artwork section is shown (P17.6-C): only where images are drawn, so the text-focused layout asks for none. */
  readonly imagesShown = computed(() => this.reading.readingLayout() !== 'text-focused');
  /** Combat projection of the shown revision (P12.1-B); read only while the resume card reports a fight, null otherwise. */
  readonly combat = signal<CombatView | null>(null);
  /** Older journal pages fetched on request, newest first; cleared whenever the first page is re-read. */
  readonly older = signal<readonly JournalEntry[]>([]);
  /** Cursor of the next older journal page, or null at the oldest event. */
  readonly cursor = signal<number | null>(null);
  readonly loadingOlder = signal(false);
  /** Whether the in-game book is open (P22.9); it reads nothing while it is closed. */
  readonly bookOpen = signal(false);
  /** True while the player's own request for the fights offered here is being read (P13.2-B). */
  readonly lookingForFights = signal(false);
  /** The preparation of a fight for the shown revision (P13.2-C.7); empty until the player looks for fights. */
  readonly fightPlan = new PreparedFight();
  /** The shops of the shown revision (P17.1-D.5); null until the player asks who trades here, and during a fight or a pause. */
  readonly shops = signal<ShopView | null>(null);
  /** True while the player's own request for the shops is being read. */
  readonly lookingForShops = signal(false);
  /** Whether the shops are read again with a newer revision: from the player's request until nobody trades here any more. */
  private shopsWanted = false;
  private readonly replyPollMs = inject(COMBAT_REPLY_POLL_MS);
  /** Counts the watches for a pending reply, so an older one stops when a newer one starts. */
  private replyWatch = 0;
  /** True while one confirmed tactical action is on its way; a second confirmation is refused meanwhile. */
  readonly sending = signal(false);
  /** Stable code of the last refused or lost tactical submission, or null. */
  readonly problem = signal<string | null>(null);
  /**
   * Stable code of the last refused or lost reply to the story (P17.3-B), `REPEATED` when the words turned out to have arrived
   * before, `UNDECIDED` when the server holds them but has not finished with them, `UNSAID` when it ended without saying them, or
   * null; kept apart from the combat problem line.
   */
  readonly speech = signal<string | null>(null);
  /** True after a fight or a pause closed the review of an action, until the next command; it is explained only while that lasts. */
  readonly interrupted = signal(false);
  /**
   * Stable code of the last refused or lost exploration action (P08.8-C), `UNDECIDED` or `UNSAID` as in `speech`, or null; shown
   * beside the list of actions.
   */
  readonly actionProblem = signal<string | null>(null);
  /** Exploration actions that are over, without words that ended unsaid; the end of each closes the card it was confirmed in. */
  readonly actionsAnswered = signal(0);
  /** True while the command on its way is an exploration action, which its own card reports instead of the composer. */
  readonly acting = signal(false);
  /** True while the command on its way is the words of the Send button. */
  readonly speaking = signal(false);
  /** Completed reads of the playthrough on this page; each one has the list of actions read again, also at an unchanged revision. */
  readonly reads = signal(0);
  /** Stable code of the last refused or lost decision on growth or items (P13.6-G), or null; kept apart from the other two lines. */
  readonly choiceProblem = signal<string | null>(null);
  /** Stable code of the last refused or lost purchase or sale (P17.1-D.5), or null; kept apart from the other lines. */
  readonly shopProblem = signal<string | null>(null);
  /** Quick replies the player dismissed; their identities belong to one narration, so the list never needs resetting. */
  private readonly dismissed = signal<readonly string[]>([]);
  /** Attributed passages of the published narration of this playthrough, oldest first. */
  readonly story = computed(() => storyEntries(this.operations()));
  /** True while the playthrough is paused or a fight is on: replies and exploration actions are then not offered and nothing is sent from the story composer. */
  readonly locked = computed(() => this.resume()?.mutationPaused === true || this.combat()?.encounter != null);
  /** True when no growth choice or claim can be sent: also from the moment the resume card names a fight, before the fight is read. */
  readonly choicesLocked = computed(() => this.locked() || this.resume()?.inFight === true);
  /** Who the player's words go to (the speaker of the newest passage), or null when none is named or the composer is locked. */
  readonly recipient = computed(() => this.locked() ? null : replyRecipient(this.story()));
  /** Current quick replies, never more than three, without those the player dismissed. */
  readonly replies = computed((): OfferedReply[] => this.locked() ? []
    : offeredReplies(this.operations(), this.view()?.stateRevision ?? null).filter((reply) => !this.dismissed().includes(reply.id)));
  /** A chip is usable only for an empty draft, so a second choice never replaces the player's words. */
  readonly canChoose = computed(() => this.input.draft().text === '' && !this.sending());
  /** Send needs a named recipient, words, and no submission in flight. */
  readonly canSend = computed(() => this.recipient() !== null && this.input.draft().text.trim() !== '' && !this.sending() && this.view() !== null);
  /** The stable scene reference: the newest scene cue, else the place the resume card names. */
  private readonly sceneId = computed(() => this.cues().filter((cue) => cue.kind === 'SCENE' && cue.sceneId !== null).at(-1)?.sceneId ?? this.resume()?.location?.id ?? null);
  /** Hash URL of the scene image in force, or null when that scene has none. */
  readonly sceneUrl = computed(() => { const id = this.sceneId(); return id === null ? null : this.artwork()?.imageUrl('scene', id) ?? null; });
  /** Public name of the place, falling back to the scene reference. */
  readonly sceneLabel = computed(() => { const card = this.resume(); return card?.location ? locationMessage(card) : this.sceneId() ?? ''; });
  /** The words on their way to the server, from Send or from a card, or null. */
  private readonly underway = signal<string | null>(null);
  /** True when Send, pressed now, would repeat a request that was never answered: the same words to the same person. */
  private readonly repeats = computed(() => {
    const to = this.recipient();
    if (to === null) return false;
    const key = speechKey(to.actorId, this.input.draft().text);
    return key !== this.underway() && this.unanswered.find(this.scope(), key) !== null;
  });
  /** Localized line about the reply in flight, refused or lost; empty when there is nothing to say. */
  readonly sendNote = computed(() => {
    if (this.speaking()) return $localize`:@@campaign.reply.sending:Sending your words…`;
    if (this.interrupted() && this.locked()) return $localize`:@@campaign.actions.interrupted:The open review was closed because a fight is on or the playthrough is paused.`;
    const code = this.speech();
    if (code === 'REPEATED') return $localize`:@@campaign.reply.repeated:These words had already arrived, so they were not said again. To say them once more, write and send them again.`;
    if (code === 'UNSAID') return unsaidMessage();
    if (code !== null && code !== 'LOST' && code !== 'UNDECIDED') return campaignErrorMessage(code);
    // The promise to repeat the request holds only for the words and the person that Send would use now.
    if (this.repeats()) {
      return code === 'UNDECIDED'
        ? $localize`:@@campaign.reply.undecided:Your words have arrived, but the engine has not finished with them. They stay here: press Send again in a moment to see whether they were said. They are never said twice.`
        : $localize`:@@campaign.reply.lost:The reply was lost, so your words may or may not have arrived. Press Send again: the same request is repeated and nothing is counted twice.`;
    }
    return code === 'LOST' ? $localize`:@@campaign.reply.lostEarlier:The reply to your last words was lost, so they may or may not have arrived. What you send now is a new message.` : '';
  });
  /** The identity of the submission in flight or lost, kept so repeating the same choice at the same revision is idempotent. */
  private attempt: Attempt | null = null;
  readonly failure = signal('');
  readonly notice = signal('');
  readonly busy = signal(false);
  readonly state = signal<'connecting' | 'live' | 'disconnected'>('connecting');
  readonly scope = computed((): CampaignScope => ({ adventureId: this.adventureId(), campaignId: this.campaignId() }));
  /** Scope identity for optional music: an adventure or campaign change silences the previous scope's track (P17.2-B). */
  readonly musicScope = computed(() => JSON.stringify([this.adventureId(), this.campaignId()]));
  /**
   * The pinned pack's mood policy and own tracks (P17.2-D): null while the listing is being read (the player then chooses
   * nothing for this scope), and no policy and no track when the listing fails or is invalid.
   */
  readonly packMusic = signal<PackMusic | null>(null);
  /** False from a (re)start until the combat projection of the read revision is known, so a re-read never flickers the mood. */
  private readonly moodKnown = signal(false);
  /** The revision whose actions may be listed: null during a re-read and until it is known whether a fight is on, so a fight never reads the list. */
  readonly actionsRevision = computed(() => this.moodKnown() ? this.view()?.stateRevision ?? null : null);
  /**
   * Music mood of the public combat projection only, under the pack's policy or the default one; hidden state cannot reach it.
   * Null while the view is being re-read: the panel then keeps the current track instead of cueing the momentary `quiet` state
   * (found on the packaged installation, where the re-read after starting a fight restarted the tension track).
   */
  readonly mood = computed(() => this.moodKnown() ? moodOf(this.combat(), this.packMusic()?.policy ?? DEFAULT_MOOD_POLICY) : null);
  readonly operations = computed(() => this.session.operations(this.scope()));
  /** Presentation cues received on this page load, in display order; none is ever required to read the result. */
  readonly cues = computed(() => this.session.cues(this.scope()));
  readonly connectionMessage = computed(() => {
    switch (this.state()) {
      case 'live': return this.operations().some((o) => isPending(o.status))
        ? $localize`:@@campaign.view.live:Connected. Waiting for pending actions to finish.`
        : $localize`:@@campaign.view.liveIdle:Connected. All known actions are finished.`;
      case 'disconnected': return $localize`:@@campaign.view.disconnected:Connection unavailable. Your last known state and draft remain available; retrying automatically.`;
      default: return $localize`:@@campaign.view.connecting:Checking the playthrough…`;
    }
  });
  readonly draftStatus = computed(() => this.input.persistence() === 'saved'
    ? $localize`:@@story.saved:Draft saved on this device.`
    : this.input.persistence() === 'invalid' ? $localize`:@@story.invalid:Saved draft could not be restored. New edits will replace it.`
      : $localize`:@@story.unavailable:Draft kept in this tab only. Device storage is unavailable.`);
  private epoch = 0;
  private run: AbortController | undefined;
  private scopeKey = '';

  /** Restart the draft scope, state read and stream follower whenever the routed identity changes. */
  constructor() {
    const destroy = inject(DestroyRef);
    destroy.onDestroy(/** Leaving detaches callbacks and aborts the long poll. */ () => { this.run?.abort(); this.input.deactivate(this.epoch); });
    effect(/** Route reuse must discard the previous scope's view and follower. */ () => {
      const scope = this.scope();
      untracked(/** Start work without subscribing to its own signals. */ () => this.start(scope));
    });
  }

  /** Activate the draft scope and begin loading; a previous run for another scope is aborted first. */
  private start(scope: CampaignScope): void {
    this.run?.abort();
    this.view.set(null);
    this.resume.set(null);
    this.panels.set(null);
    this.artwork.set(null);
    this.moodKnown.set(false);
    this.combat.set(null);
    this.fightPlan.clear();
    this.shops.set(null);
    this.older.set([]);
    this.cursor.set(null);
    this.failure.set('');
    this.notice.set('');
    if (this.scopeKey !== JSON.stringify(scope)) {
      this.scopeKey = JSON.stringify(scope);
      this.attempt = null;
      this.interrupted.set(false);
      this.problem.set(null);
      this.speech.set(null);
      this.choiceProblem.set(null);
      this.actionProblem.set(null);
      this.shopProblem.set(null);
      this.shopsWanted = false;
      // The listing belongs to the scope's pinned pack revision: a refresh of the same scope keeps it, a new scope reads its own.
      this.packMusic.set(null);
    }
    this.state.set('connecting');
    this.epoch = this.input.activate(scope);
    const run = new AbortController();
    this.run = run;
    void this.follow(scope, run.signal, this.epoch);
  }

  /**
   * Load state, then reconcile and follow the stream with bounded exponential backoff until aborted.
   * The state is read again whenever an applied message or reset names a newer world revision.
   */
  private async follow(scope: CampaignScope, signal: AbortSignal, epoch: number): Promise<void> {
    let delay = BASE_BACKOFF_MS;
    let loaded = false;
    // Pending operations are re-queried on entry, after any failure and after a stream reset.
    let requery = true;
    while (!signal.aborted) {
      try {
        this.busy.set(true);
        if (!loaded) {
          // Until the reads below say whether a fight is on, the list of actions may be neither read nor used.
          this.moodKnown.set(false);
          // State and resume card describe the same scope; both are re-read after any newer revision.
          this.view.set(await this.transport.state(scope, signal));
          const card = await this.transport.resume(scope, signal);
          this.resume.set(card);
          const panels = await this.transport.panels(scope, signal);
          this.panels.set(panels);
          // The combat projection is read only during a fight, so a playthrough without one issues no extra request; outside a
          // fight its offers are read only when the player asks for them (lookForFights, P13.2-B).
          const combat = card.inFight ? await this.transport.encounter(scope, signal) : null;
          this.combat.set(combat);
          this.fightPlan.clear();
          if (combat !== null) void this.watchReplies(scope, signal, combat);
          this.moodKnown.set(true);
          this.reads.update((count) => count + 1);
          await this.readShopsAgain(scope, signal, card);
          if (signal.aborted) return;
          // Artwork is decoration: a failed or invalid listing shows the built-in icons and never stops the playthrough.
          try { this.artwork.set(new ArtworkIndex(await this.transport.artwork(scope, signal), scope)); } catch { if (signal.aborted) return; this.artwork.set(null); }
          // The music policy belongs to the sealed pack revision the campaign pins, so one read per scope is enough. Music is
          // optional: a failed or invalid listing keeps the default policy and no pack track, and never stops the playthrough.
          if (this.packMusic() === null) {
            try { this.packMusic.set(await this.transport.music(scope, signal)); } catch { if (signal.aborted) return; this.packMusic.set(NO_PACK_MUSIC); }
          }
          this.older.set([]);
          this.cursor.set(panels.nextBefore);
          loaded = true;
        }
        if (requery) { await this.session.requery(scope, signal); requery = false; }
        // Narration published since the last pass (or lost to a reload) is read by identity before the next hold.
        await this.session.readNarration(scope, signal);
        const result = await this.session.poll(scope, signal, () => {
          // The first chunk of a response proves a live connection even before any message exists.
          this.failure.set('');
          this.state.set('live');
          this.busy.set(false);
          this.input.setStatus('ready', epoch);
          delay = BASE_BACKOFF_MS;
        });
        if (signal.aborted) return;
        if (result.reset) { this.notice.set(streamResetMessage(result.reset)); requery = true; }
        // A commit or reset makes the shown projection stale (for example a starting decision the
        // move already answered); re-read it before the next poll instead of showing old state.
        if (result.reset || (result.stateRevision !== null && result.stateRevision > (this.view()?.stateRevision ?? -1))) loaded = false;
        // An immediately ended poll (nothing new) must not spin; a held poll already waited server-side.
        if (result.applied === 0 && !result.reset) await pause(IDLE_PAUSE_MS, signal);
      } catch (error) {
        if (signal.aborted) return;
        const code = error instanceof CampaignProtocolError ? error.code : null;
        this.failure.set(campaignErrorMessage(code));
        this.state.set('disconnected');
        // A failed re-read keeps the last shown projection, so that case is a disconnection, not an error.
        this.input.setStatus(this.view() ? 'disconnected' : 'error', epoch);
        // Permanent answers (missing scope, denial, invalid payload) are not retried in a tight loop.
        if (error instanceof CampaignProtocolError && (error.kind === 'invalid' || error.status === 404 || error.status === 403)) {
          this.busy.set(false);
          return;
        }
        requery = true;
        await pause(delay, signal);
        delay = Math.min(delay * 2, MAX_BACKOFF_MS);
        this.input.setStatus('reconnecting', epoch);
      } finally { this.busy.set(false); }
    }
  }

  /**
   * Fetch the next older journal page and append it. A failure keeps what is shown and reports the usual
   * localized error; the cursor stays so the player can try again.
   */
  async loadOlder(): Promise<void> {
    const before = this.cursor();
    const run = this.run;
    if (before === null || run === undefined || this.loadingOlder()) return;
    this.loadingOlder.set(true);
    try {
      const page = await this.transport.panels(this.scope(), run.signal, before);
      if (run.signal.aborted) return;
      this.older.update((entries) => [...entries, ...page.journal]);
      this.cursor.set(page.nextBefore);
    } catch (error) {
      if (run.signal.aborted) return;
      this.failure.set(campaignErrorMessage(error instanceof CampaignProtocolError ? error.code : null));
    } finally { this.loadingOlder.set(false); }
  }

  /**
   * Read the fights the player may start here (P13.2-B), only because the player asked. This is the combat projection read: it
   * writes nothing and starts nothing. A projection that shows a fight, or a revision other than the shown resume card's, means the
   * playthrough moved on, so the whole view is re-read instead of mixing revisions. A failure keeps what is shown and reports the
   * usual localized error. With a fight on offer it also reads whether one was prepared (P13.2-C.7), which asks for nothing and
   * shows nothing when it cannot be read.
   */
  async lookForFights(): Promise<void> {
    const run = this.run;
    const card = this.resume();
    if (run === undefined || card === null || this.lookingForFights() || this.sending()) return;
    this.lookingForFights.set(true);
    try {
      const view = await this.transport.encounter(this.scope(), run.signal);
      if (run.signal.aborted) return;
      if (view.encounter !== null || view.stateRevision !== card.stateRevision) { this.refresh(); return; }
      this.combat.set(view);
      if (view.offers.length > 0) {
        void this.fightPlan.look(this.scope(), view.stateRevision, run.signal).then((moved) => { if (moved && !run.signal.aborted) this.refresh(); });
      }
    } catch (error) {
      if (run.signal.aborted) return;
      this.failure.set(campaignErrorMessage(error instanceof CampaignProtocolError ? error.code : null));
    } finally { this.lookingForFights.set(false); }
  }

  /**
   * Read who trades here (P17.1-D.5), only because the player asked. It buys nothing and takes no time in the story. A reply of another
   * revision means the playthrough moved on, so the whole view is re-read. A failure keeps what is shown and reports the usual
   * localized error. While somebody trades here the list is read again with every newer revision, so it is right after a purchase.
   */
  async lookForShops(): Promise<void> {
    const run = this.run;
    const card = this.resume();
    if (run === undefined || card === null || this.lookingForShops() || this.sending()) return;
    this.lookingForShops.set(true);
    try {
      const view = await this.transport.shops(this.scope(), run.signal);
      if (run.signal.aborted) return;
      this.shopsWanted = view.shops.length > 0;
      if (view.stateRevision !== card.stateRevision) { this.refresh(); return; }
      this.shopProblem.set(null);
      this.shops.set(view);
    } catch (error) {
      if (run.signal.aborted) return;
      this.failure.set(campaignErrorMessage(error instanceof CampaignProtocolError ? error.code : null));
    } finally { this.lookingForShops.set(false); }
  }

  /**
   * Read the shops with a newer revision when the player had asked for them. A place where nobody trades ends that without a word, and
   * a failed read only hides the list, because the button asks again; neither ever stops the playthrough.
   */
  private async readShopsAgain(scope: CampaignScope, signal: AbortSignal, card: ResumeCard): Promise<void> {
    if (!this.shopsWanted || card.inFight || card.mutationPaused) return;
    let view: ShopView | null = null;
    try { view = await this.transport.shops(scope, signal); } catch { /* The list stays hidden. */ }
    if (signal.aborted) return;
    this.shopsWanted = view === null || view.shops.length > 0;
    this.shops.set(view !== null && view.shops.length > 0 && view.stateRevision === card.stateRevision ? view : null);
  }

  /**
   * Ask the engine to prepare one of the offered fights (P13.2-C.7). Runs only from its button, starts no fight and does not hold up
   * play: any action the player takes meanwhile ends the use of the preparation.
   */
  async prepareFight(): Promise<void> {
    const run = this.run;
    const view = this.combat();
    if (run === undefined || view === null || view.encounter !== null || this.sending()) return;
    if (await this.fightPlan.ask(this.scope(), view.stateRevision, run.signal) && !run.signal.aborted) this.refresh();
  }

  /**
   * Re-read the fight while an addressed participant's reply is being made (P12.4-C.2), for at most {@link MAX_REPLY_READS} reads. Only
   * the same revision replaces what is shown, so the player's draft and review stay; a newer one is left to the stream follower. When
   * the page gives up, the pending line goes away: nobody answers, and nothing else changes.
   */
  private async watchReplies(scope: CampaignScope, signal: AbortSignal, first: CombatView): Promise<void> {
    const watch = ++this.replyWatch;
    const current = () => !signal.aborted && watch === this.replyWatch && this.combat()?.stateRevision === first.stateRevision;
    const waiting = (view: CombatView) => view.replies.some((reply) => reply.state === 'pending');
    let shown = first;
    for (let reads = 0; reads < MAX_REPLY_READS && waiting(shown); reads++) {
      await pause(this.replyPollMs, signal);
      if (!current()) return;
      let next: CombatView;
      try { next = await this.transport.encounter(scope, signal); } catch { break; }
      if (!current() || next.encounter === null || next.stateRevision !== first.stateRevision) return;
      shown = next;
      this.combat.set(shown);
    }
    if (current() && waiting(shown)) this.combat.set({ ...shown, replies: shown.replies.filter((reply) => reply.state !== 'pending') });
  }

  /**
   * Send one confirmed tactical action (P12.2-A).
   *
   * Runs only from the combat panel's confirm button. The choice is validated again against the newest projection; a choice that is
   * out of turn, unlisted, disabled or unaffordable is refused here and no request is made. A refusal by the server changes nothing
   * and is shown as a sentence; a lost reply keeps the request identity, so repeating the same choice at the same revision returns
   * the stored operation instead of playing it twice. After an answer the page re-reads the state and keeps following the stream.
   */
  async send(choice: TacticalChoice): Promise<void> {
    const view = this.combat();
    if (this.sending() || this.run === undefined || view === null) return;
    const resolved = resolveChoice(view.encounter, choice);
    if (!resolved.ok) { this.problem.set(resolved.refusal); return; }
    const scope = this.scope();
    const fight = view.encounter?.encounterId ?? null;
    // The re-read after an accepted speech can rebuild the chat before it sees the commit, so the device copy is emptied here first.
    const words = choice.kind === 'speak' ? choice.text : null;
    const accepted = words !== null && fight !== null
      ? () => { this.drafts.clearSent(scope.adventureId, scope.campaignId, fight, words); } : undefined;
    await this.dispatch(choiceKey(choice), resolved.command, view.stateRevision, { accepted });
  }

  /**
   * Send the player's draft as words to the person who spoke last (P17.3-B). Runs only from the Send button.
   *
   * The draft goes out exactly as written, never because a quick reply was chosen: a chip only fills the draft. Nothing is sent
   * during a fight (its own chat applies), while the playthrough is paused, without a named recipient or for an unsendable text.
   * A lost reply keeps the request identity and its revision, so pressing Send again with the same words returns the stored
   * operation instead of speaking twice. The draft is emptied once the words are committed, never for a refusal, a clarification
   * request, a lost reply or an operation that can still end without a commit, and never when the player has changed it meanwhile.
   */
  async sendReply(): Promise<void> {
    const view = this.view();
    const to = this.recipient();
    const text = this.input.draft().text;
    if (this.sending() || this.run === undefined || view === null || to === null || this.locked()) return;
    const resolved = speakCommand(to.actorId, text);
    if (!resolved.ok) { this.speech.set(resolved.refusal); return; }
    this.speaking.set(true);
    try {
      await this.dispatch(speechKey(to.actorId, text), resolved.command, view.stateRevision, {
        words: true,
        report: (code) => this.speech.set(code),
        answered: (operation, repeated) => this.speech.set(this.said(text, operation, repeated, view.stateRevision)),
      });
    } finally { this.speaking.set(false); }
  }

  /** Empty the draft that a committed action came from, unless the player has changed it meanwhile. */
  private used(draft: string | null, operation: OperationView): void {
    if (draft !== null && operation.committedRevision !== null && this.input.draft().text === draft) this.input.edit('');
  }

  /**
   * Empty the draft once its words are committed, unless the player has changed it meanwhile, and return what the player has to learn
   * about them, or null when they were simply said. `REPEATED`: a repeated request had been committed at or before `shown`, the
   * revision on the page at the press, and the player may have meant to say the same words a second time. `UNDECIDED`: the operation
   * can still end without saying them. `UNSAID`: it ended without saying them. In the last two cases the draft stays.
   */
  private said(draft: string | null, operation: OperationView, repeated: boolean, shown: number): 'REPEATED' | 'UNDECIDED' | 'UNSAID' | null {
    this.used(draft, operation);
    if (operation.committedRevision === null) return decided(operation) ? 'UNSAID' : 'UNDECIDED';
    return repeated && operation.committedRevision <= shown ? 'REPEATED' : null;
  }

  /**
   * Send one exploration action (P08.8-C). Runs only from the confirm button of the actions list, which built the command from the
   * server's own list; nothing is sent during a fight, while the playthrough is paused or for a revision that is no longer shown.
   *
   * A lost reply keeps the request identity, so confirming the same card again returns the stored operation. Words are the one case
   * that is repeated at its first revision even after the playthrough moved on, as in {@link sendReply}. Any other action chosen at a
   * newer revision is a new decision and a new request.
   */
  async act(request: ActionRequest): Promise<void> {
    const view = this.view();
    if (this.sending() || this.run === undefined || view === null || this.locked()) return;
    const words = request.words;
    const lost = words !== null && this.unanswered.find(this.scope(), request.key) !== null;
    if (!lost && request.revision !== view.stateRevision) { this.actionProblem.set('COMMAND_STALE_REVISION'); this.refresh(); return; }
    this.acting.set(true);
    if (words !== null) this.speech.set(null);
    try {
      await this.dispatch(request.key, request.command, request.revision, {
        words: words !== null,
        report: (code) => this.actionProblem.set(code),
        answered: (operation, repeated) => {
          if (words === null) this.used(request.draft, operation);
          const outcome = words === null ? null : this.said(request.draft, operation, repeated, view.stateRevision);
          // Words that were not said keep their card, which can send them again. The line beside Send speaks only of what Send can repeat.
          if (words !== null && outcome !== 'UNSAID') this.speech.set(outcome);
          if (outcome === 'UNSAID' || outcome === 'UNDECIDED') this.actionProblem.set(outcome);
          else this.actionsAnswered.update((count) => count + 1);
        },
      });
    } finally { this.acting.set(false); }
  }

  /**
   * A fight or a pause closed the list of actions. A review that was open is explained beside the composer, and a keyboard position
   * that was inside the list moves there, because the composer stays on the page.
   */
  handOver(closed: { readonly review: boolean; readonly focus: boolean }, field: HTMLTextAreaElement): void {
    if (closed.review) this.interrupted.set(true);
    if (closed.focus) afterNextRender(/** The list is gone after this render. */ () => field.focus(), { injector: this.injector });
  }

  /** Fill an empty draft from a quick reply and move focus to it; a nonempty draft is never replaced and nothing is sent. */
  chooseReply(reply: OfferedReply, field: HTMLTextAreaElement): void {
    if (!this.canChoose()) return;
    this.input.edit(reply.draftText);
    field.value = this.input.draft().text;
    field.focus();
    field.setSelectionRange(this.input.draft().start, this.input.draft().end);
  }

  /** Hide one chip and keep keyboard position on the draft before its button disappears; the draft and the world are untouched. */
  dismissReply(id: string, field: HTMLTextAreaElement): void {
    field.focus();
    field.setSelectionRange(this.input.draft().start, this.input.draft().end);
    this.dismissed.update((ids) => [...ids, id]);
  }

  /**
   * Start one offered fight with `ENGAGE` (P13.2-B). Runs only from the confirm button of the offers list. The entry is validated
   * again against the newest projection: during a fight, for a template the projection no longer offers, for an opening target the
   * offer does not list, or for a prepared fight that is not the one ready at this revision, nothing is sent. A lost reply keeps the
   * request identity, so confirming the same entry at the same revision again cannot start the fight twice.
   */
  async engage(choice: EntryChoice): Promise<void> {
    const view = this.combat();
    if (this.sending() || this.run === undefined || view === null) return;
    const resolved = resolveEntry(view, choice, this.fightPlan.plan());
    if (!resolved.ok) { this.problem.set(resolved.refusal); return; }
    await this.dispatch(entryKey(choice), resolved.command, view.stateRevision);
  }

  /**
   * Send one confirmed growth choice or claim of items left behind (P13.6-G). Runs only from the confirm button of that section. The
   * decision is validated again against the newest panels: one they do not list, or list as refused, sends nothing, and neither does
   * a fight or a pause. A lost reply keeps the request identity, so confirming again cannot spend points or take items twice.
   */
  async decide(choice: PlayerChoice): Promise<void> {
    const panels = this.panels();
    if (this.sending() || this.run === undefined || panels === null || this.choicesLocked()) return;
    const resolved = resolvePlayerChoice(panels, choice);
    if (!resolved.ok) { this.choiceProblem.set(resolved.refusal); return; }
    await this.dispatch(playerChoiceKey(choice), resolved.command, panels.stateRevision, { report: (code) => this.choiceProblem.set(code) });
  }

  /**
   * Send one confirmed purchase or sale (P17.1-D.5). Runs only from the confirm button of the shops. The exchange is validated again
   * against the newest list: a stack it does not hold, an impossible number or too little money sends nothing, and neither does a fight
   * or a pause. The command names no price. A lost reply keeps the request identity, so confirming again cannot pay twice.
   */
  async trade(choice: TradeChoice): Promise<void> {
    const view = this.shops();
    if (this.sending() || this.run === undefined || view === null || this.choicesLocked()) return;
    const resolved = resolveTrade(view, choice);
    if (!resolved.ok) { this.shopProblem.set(resolved.refusal); return; }
    await this.dispatch(tradeKey(choice), resolved.command, view.stateRevision, { report: (code) => this.shopProblem.set(code) });
  }

  /**
   * Submit one validated command that the player chose at `shown`, under the identity rule: the same key at the same revision reuses
   * the request identity of a lost attempt; any other key or revision gets a new one. `words` are kept apart in
   * {@link UnansweredWords}, so no other command replaces or forgets them, and are repeated at the revision they were first sent at:
   * the server matches a stored request by identity and body. They keep their identity until their operation is over or a refusal
   * proves that they were never stored. `accepted` runs once when the server answered with a committed
   * operation (new or replayed), before the re-read starts; it never runs for a refusal, an uncommitted operation or a lost reply.
   * `answered` runs for any operation the server returned and learns whether the request repeated an earlier one. `report` receives
   * the stable code of a refusal or `LOST`, and `null` when a new submission starts; it defaults to the combat problem line.
   */
  private async dispatch(key: string, command: TacticalCommand, shown: number,
    hooks: { words?: boolean; accepted?: () => void; answered?: (operation: OperationView, repeated: boolean) => void; report?: (code: string | null) => void } = {}): Promise<void> {
    const { accepted, answered, words = false } = hooks;
    const report = hooks.report ?? ((code: string | null) => this.problem.set(code));
    const run = this.run;
    if (run === undefined) return;
    const scope = this.scope();
    const known = words ? this.unanswered.find(scope, key) : this.attempt?.key === key && this.attempt.revision === shown ? this.attempt : null;
    const fresh = (): Attempt => ({ key, revision: shown, requestId: globalThis.crypto.randomUUID() });
    let tried = known ?? fresh();
    const forget = () => { if (words) this.unanswered.forget(scope, tried.requestId); else this.attempt = null; };
    /** Remember one try before it leaves, send it, and forget it when the server returns an operation that settles it. */
    const submit = async (attempt: Attempt): Promise<OperationView> => {
      tried = attempt;
      if (words) this.unanswered.keep(scope, attempt); else this.attempt = attempt;
      const operation = await this.transport.submit(scope, envelope(command, attempt.requestId, attempt.revision), run.signal);
      if (!run.signal.aborted && (!words || decided(operation))) forget();
      return operation;
    };
    this.sending.set(true);
    if (words) this.underway.set(key);
    this.interrupted.set(false);
    if (this.speech() === 'REPEATED') this.speech.set(null);
    report(null);
    try {
      let repeated = known !== null;
      let operation: OperationView;
      try {
        operation = await submit(tried);
      } catch (error) {
        // The world left the revision of these words without storing them, so nothing was said and they go out once more, as chosen now.
        if (!words || known === null || known.revision === shown || run.signal.aborted ||
          !(error instanceof CampaignProtocolError) || error.kind !== 'api' || error.code !== 'COMMAND_STALE_REVISION') throw error;
        repeated = false;
        operation = await submit(fresh());
      }
      if (run.signal.aborted) return;
      this.session.applyOperation(scope, operation);
      answered?.(operation, repeated);
      if (operation.committedRevision !== null) accepted?.();
      this.refresh();
    } catch (error) {
      if (run.signal.aborted) return;
      if (error instanceof CampaignProtocolError && error.kind === 'api') {
        // A refusal is final for this identity, so the next try is a new request. Any other command is tied to its revision, which a
        // commit has left; words are repeated at a later one too, so they keep their identity until a refusal says that nothing was stored.
        if (!words || neverStored(error, tried === known)) forget();
        report(error.code ?? 'REFUSED');
        if (error.code === 'COMMAND_STALE_REVISION') this.refresh();
      } else {
        report('LOST');
      }
    } finally { this.sending.set(false); this.underway.set(null); }
  }

  /** Check once for updates now; the continuous follower resumes by itself. */
  refresh(): void { this.start(this.scope()); }

  /**
   * Re-read the artwork listing after the runtime artwork section reports a new image (P17.6-C), so it replaces the fallback in
   * the story and the panels. Art is decoration: a failed read keeps what is shown.
   */
  async reloadArtwork(): Promise<void> {
    const run = this.run;
    if (run === undefined) return;
    const scope = this.scope();
    try {
      const entries = await this.transport.artwork(scope, run.signal);
      if (!run.signal.aborted) this.artwork.set(new ArtworkIndex(entries, scope));
    } catch { /* The shown artwork and its fallbacks stay. */ }
  }

  /** Localized text helpers for the template; each returns display text only. */
  /** Localized kind label of a quick reply, so its kind never relies on colour. */
  replyLabel(reply: OfferedReply): string {
    return reply.kind === 'question' ? $localize`:@@story.question:Question` : reply.kind === 'speech' ? $localize`:@@story.speech:Speech` : $localize`:@@story.action:Action`;
  }

  /** Accessible name of a chip's dismiss button; the reply text is interpolated literally. */
  dismissLabel(reply: string): string {
    return $localize`:@@story.dismissLabel:Dismiss suggestion: ${reply}:reply:`;
  }

  command = commandTypeLabel;
  statusText = operationStatusMessage;
  narration = narrationReasonMessage;
  fallbackText = fallbackNotice;
  languageText = languageName;
  decisionText = decisionMessage;
  awaitingText = awaitingMessage;
  issueText = dependencyIssueMessage;
  locationText = locationMessage;
  presentText = presentMessage;

  /** Localized resource lines of the resume card, formatted for the compiled locale. */
  resourceText(card: ResumeCard): string[] { return resourceMessages(card, this.locale); }

  /** Localized receipt sentences, or null when the operation has no committed receipt. */
  lines(receipt: Parameters<typeof receiptLines>[0] | null | undefined): string[] | null {
    return receipt ? receiptLines(receipt, this.locale) : null;
  }

  /** Save literal draft text and native selection; storage failures remain visible without blocking editing. */
  save(field: HTMLTextAreaElement): void { this.input.edit(field.value, field.selectionStart, field.selectionEnd); }

  /** Restore the saved selection on keyboard focus without moving focus on reload. */
  restore(field: HTMLTextAreaElement): void { field.setSelectionRange(this.input.draft().start, this.input.draft().end); }

  /** Clear only this scope's unsent draft; nothing is submitted. */
  clear(field: HTMLTextAreaElement): void {
    this.input.edit('');
    field.value = '';
    field.focus();
  }
}
