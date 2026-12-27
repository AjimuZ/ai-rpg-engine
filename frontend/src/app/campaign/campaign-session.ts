/**
 * Campaign transport (reads plus three explicit writes) and durable operation/stream-cursor reconciliation.
 *
 * {@link CampaignTransport} issues same-origin GETs (campaign state, the resume card, the possible actions, one
 * operation's status, one bounded stream long poll) and validates every reply. {@link CampaignSession} keeps, per
 * adventure+campaign scope, the last delivered stream cursor and the identities, versions and
 * statuses of the operations seen so far. The record is written through to device storage so a
 * page reload — notably the explicit EN↔IT language reload — can resume exactly where it
 * stopped: pending operations are re-queried by identity and the stream resumes after the saved
 * cursor. Delivery is deduplicated by cursor and operation version, so replays after a reload
 * never apply a message twice, including presentation cues, which take the same path and are then kept
 * in memory by {@link CueState} (ordered, deduplicated by delivery identity and never persisted, so a
 * reload does not replay them). The narration an operation published is read by identity and kept in memory too
 * ({@link CampaignSession.readNarration}, P17.3-B). There are exactly three writes: {@link CampaignTransport.submit}, called after an explicit
 * confirmation of a previewed tactical or exploration action (P12.2-A, P08.8-C), a purchase or a sale (P17.1-D.5) or the Send button (P17.3-B), {@link CampaignTransport.create}, called only when the player
 * submits the playthrough creation form (P14.1-C) and repeated with the same request identity after a lost reply, and
 * {@link CampaignTransport.requestImage}, called only from a runtime artwork button (P17.6-C); it changes no game state. Two more POSTs
 * change nothing in the playthrough: a question to the help section ({@link CampaignTransport.askGuide}, P15.3-B) and the ask for a
 * prepared fight ({@link CampaignTransport.requestEncounterPlan}, P13.2-C.7). The draft leaves the device in two ways only, both pressed by the player:
 * as spoken words, and to be read as an action ({@link CampaignTransport.interpret}, P08.8-F), which proposes and changes nothing.
 */
import { inject, Injectable, InjectionToken, signal } from '@angular/core';
import { SavedLibraryClient, LIBRARY_FETCH } from '../library/saved-library-client';
import {
  ArtworkEntry, CampaignProtocolError, CampaignView, CombatView, compareCursor, Cursor, FrameDecoder, isPending, OPERATION_STATUSES,
  OperationPresentation, OperationStatus, OperationView, parseCampaignView, parseCombatView, parseArtwork, parseCursor, parseOperation, parsePlayPanels, parseResumeCard, PlayPanels, PublicReceipt, ResumeCard,
  PresentationCue, StreamEvent,
} from './campaign-protocol';
import { GuideReply, GuideView, parseGuideReply, parseGuideView } from './campaign-guide-protocol';
import { EncounterPlan, parseEncounterPlan } from './encounter-plan-protocol';
import { Interpretation, InterpretationRequest, parseInterpretation } from './interpretation-protocol';
import { parseShops, ShopView } from './shop-protocol';
import { PackMusic, parseMusicListing } from '../music/music-pack';
import { CommandEnvelope } from './combat-actions';
import { CueState } from './presentation-cues';
import { ActionListing, parseActionListing, RomanceSettings } from './campaign-actions-protocol';
import { BookIndex, BookMark, BookPage, BookSection, parseBookIndex, parseBookMark, parseBookPage } from './campaign-book-protocol';
import { ImageAnswer, ImageCategory, ImageRequests, parseImageAnswer, parseImageRequests } from './runtime-artwork-protocol';
import { parseStoryMemory, StoryMemoryView } from './story-memory-protocol';

/** Adventure and campaign identity; display names never address a record. */
export interface CampaignScope { readonly adventureId: string; readonly campaignId: string }

/** Device storage for reconciliation records; null keeps state in memory and blocks language reload. */
export const CAMPAIGN_SYNC_STORAGE = new InjectionToken<{ getItem(key: string): string | null; setItem(key: string, value: string): void } | null>(
  'Campaign reconciliation storage', {
    providedIn: 'root', factory: /** Policy denial is represented by null, never thrown into rendering. */ () => {
      try { return globalThis.localStorage ?? null; } catch { return null; }
    },
  });

/** One tracked operation as persisted: identity, newest version seen and its status. */
export interface TrackedOperation {
  readonly operationId: string;
  readonly commandType: string;
  readonly status: OperationStatus;
  readonly operationVersion: number;
  /** In-memory only: the receipt is re-read from the operation endpoint after a reload. */
  readonly receipt?: PublicReceipt | null;
  readonly reason?: string | null;
  /**
   * In-memory only, like the receipt: the narration read from the operation endpoint. `undefined` means not read yet in this
   * page load (it is read again after a reload), `null` means the server reported none.
   */
  readonly presentation?: OperationPresentation | null;
}

/** Persisted reconciliation record for one scope. */
interface SyncRecord { readonly cursor: string | null; readonly operations: readonly TrackedOperation[] }

/**
 * Body of `POST /api/v1/campaigns` (docs/13, P06.1) as the creation screen sends it (P14.1-C). The request
 * identity makes a repeat with the same body return the stored playthrough instead of creating another.
 */
export interface CreationCommand {
  readonly requestId: string;
  readonly adventureId: string;
  readonly contentRevisionId: string;
  readonly title: string;
  readonly narrativeLocale: 'en' | 'it';
  /** `archetypeId` names a ready-made character (P22.1-B); without it every attribute and skill starts at its lowest value. */
  readonly choices: {
    readonly name: string; readonly archetypeId?: string;
    readonly attributes: Record<string, never>; readonly skills: Record<string, never>;
  };
}

/** Identities of a created (or replayed) playthrough; nothing else is returned by creation. */
export interface CreatedPlaythrough { readonly campaignId: string; readonly actorId: string; readonly contentRevisionId: string }

/**
 * Validate a creation reply: exactly the three documented identities, the revision being the one requested.
 *
 * @throws CampaignProtocolError `invalid` for any other shape
 */
export function parseCreated(value: unknown, contentRevisionId: string): CreatedPlaythrough {
  const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
  if (typeof value !== 'object' || value === null || Array.isArray(value)) throw new CampaignProtocolError('invalid', 'Creation reply is not an object');
  const body = value as Record<string, unknown>;
  const keys = Object.keys(body).sort();
  if (keys.join(',') !== 'actorId,campaignId,contentRevisionId'
    || !keys.every(/** Each identity is a canonical UUID. */ (key) => typeof body[key] === 'string' && uuid.test(body[key] as string))
    || body['contentRevisionId'] !== contentRevisionId) {
    throw new CampaignProtocolError('invalid', 'Invalid creation reply');
  }
  return { campaignId: body['campaignId'] as string, actorId: body['actorId'] as string, contentRevisionId };
}

/** Maximum operations remembered per campaign; terminal ones are evicted first. */
export const MAX_TRACKED = 50;
/** Saved operations whose receipt is re-read after a reload; older receipts stay unloaded to bound requests. */
const RECEIPT_REREADS = 10;

/** Fetch bounded JSON/SSE from the single origin and map failures to {@link CampaignProtocolError}. */
@Injectable({ providedIn: 'root' })
export class CampaignTransport {
  private readonly fetcher = inject(LIBRARY_FETCH);
  private readonly library = inject(SavedLibraryClient);

  /** Read and validate the campaign state for one scope. */
  async state(scope: CampaignScope, signal: AbortSignal): Promise<CampaignView> {
    const body = await this.json(`/api/v1/campaigns/${scope.campaignId}/state?adventureId=${scope.adventureId}`, signal);
    return parseCampaignView(body, scope.adventureId, scope.campaignId);
  }

  /** Read and validate the resume card of one scope (P09.5); reading it never advances time. */
  async resume(scope: CampaignScope, signal: AbortSignal): Promise<ResumeCard> {
    const body = await this.json(`/api/v1/campaigns/${scope.campaignId}/resume?adventureId=${scope.adventureId}`, signal);
    return parseResumeCard(body, scope.adventureId, scope.campaignId);
  }

  /**
   * Read and validate the player panels and journal of one scope (P10.5). `before` pages the journal
   * backwards from a previous page's cursor; reading never advances time or writes anything.
   */
  async panels(scope: CampaignScope, signal: AbortSignal, before: number | null = null): Promise<PlayPanels> {
    const cursor = before === null ? '' : `&before=${before}`;
    const body = await this.json(`/api/v1/campaigns/${scope.campaignId}/panels?adventureId=${scope.adventureId}${cursor}`, signal);
    return parsePlayPanels(body, scope.adventureId, scope.campaignId);
  }

  /**
   * Read one part of a section of the in-game book (P22.9), with the entries that hold every word of `query`. `cursor` is the `next` of
   * the part before; reading never advances time or writes anything. `turning` asks for the turning points of the chronicle alone
   * (P22.13-A) and is ignored for every other section.
   */
  async book(scope: CampaignScope, section: BookSection, query: string, cursor: number | null, signal: AbortSignal, turning = false): Promise<BookIndex> {
    const asked = (query === '' ? '' : `&q=${encodeURIComponent(query)}`) + (cursor === null ? '' : `&cursor=${cursor}`);
    const body = await this.json(`/api/v1/campaigns/${scope.campaignId}/book/${turning && section === 'chronicle' ? 'chronicle/turning-points' : section}?adventureId=${scope.adventureId}${asked}`, signal);
    return parseBookIndex(body, scope.adventureId, scope.campaignId, section);
  }

  /**
   * Read one page of the in-game book (P22.9): the reference of an entry, or the sequence of an event for its turn. `before` is the
   * `nextBefore` of the page read before, for its older events. A page the character has none of is refused with
   * `BOOK_PAGE_UNAVAILABLE`, whether such a thing exists or not.
   */
  async bookPage(scope: CampaignScope, section: BookSection, ref: string, before: number | null, signal: AbortSignal): Promise<BookPage> {
    const older = before === null ? '' : `&before=${before}`;
    const body = await this.json(`/api/v1/campaigns/${scope.campaignId}/book/${section}/page?adventureId=${scope.adventureId}&ref=${encodeURIComponent(ref)}${older}`,
      signal);
    return parseBookPage(body, scope.adventureId, scope.campaignId, section, ref);
  }

  /**
   * Record that the player has read a page of the book as it was at `revision`, or a whole section when `ref` is null (P22.9-C). It is the
   * player's own mark: the playthrough does not change, and repeating it is safe. A 403 renews the session once.
   *
   * @throws CampaignProtocolError as {@link askGuide}
   */
  async bookOpened(scope: CampaignScope, section: BookSection, ref: string | null, revision: number, signal: AbortSignal): Promise<void> {
    await this.ask(`/api/v1/campaigns/${scope.campaignId}/book/${section}/opened?adventureId=${scope.adventureId}`, { ref, revision }, signal);
  }

  /**
   * Replace the bookmark and the note of a page (P22.9-C), called only from the player's buttons. `mark.version` is the one that was read;
   * another one on the server is refused with `BOOK_MARK_CHANGED`. Repeating an equal call after a lost reply is safe.
   *
   * @throws CampaignProtocolError as {@link askGuide}
   */
  async markBookPage(scope: CampaignScope, section: BookSection, ref: string, mark: BookMark, signal: AbortSignal): Promise<BookMark> {
    return parseBookMark(await this.ask(`/api/v1/campaigns/${scope.campaignId}/book/${section}/mark?adventureId=${scope.adventureId}`, { ref, ...mark }, signal));
  }

  /**
   * Read the artwork in force for one scope (P17.1-B): the stable images the panels show and their credit lines. Reading it
   * changes nothing and never asks for an image to be made.
   */
  async artwork(scope: CampaignScope, signal: AbortSignal): Promise<readonly ArtworkEntry[]> {
    const body = await this.json(`/api/v1/campaigns/${scope.campaignId}/artwork?adventureId=${scope.adventureId}`, signal);
    return parseArtwork(body, scope.adventureId, scope.campaignId);
  }

  /**
   * Read the mood policy and own tracks of the scope's pinned pack (P17.2-D). Reading it changes nothing and fetches no
   * audio; the policy maps only closed public states, so it carries no hidden state.
   */
  async music(scope: CampaignScope, signal: AbortSignal): Promise<PackMusic> {
    const body = await this.json(`/api/v1/campaigns/${scope.campaignId}/music?adventureId=${scope.adventureId}`, signal);
    return parseMusicListing(body, scope.adventureId, scope.campaignId);
  }

  /**
   * Read what the player can do now outside a fight (P08.8-C). Reading it starts nothing, and a listed action is an offer: the
   * command route checks everything again.
   */
  async actions(scope: CampaignScope, signal: AbortSignal): Promise<ActionListing> {
    const body = await this.json(`/api/v1/campaigns/${scope.campaignId}/actions?adventureId=${scope.adventureId}`, signal);
    return parseActionListing(body, scope.adventureId, scope.campaignId);
  }

  /**
   * Store what the player allows in matters of love in this playthrough (P22.7-D), called only from their own button. The world does not
   * change, and repeating an equal call after a lost reply is safe. A 403 renews the session once.
   *
   * @throws CampaignProtocolError `api` with `ROMANCE_NOT_OFFERED` when nobody in the adventure can be interested, or as every other write
   */
  async allowRomance(scope: CampaignScope, settings: RomanceSettings, signal: AbortSignal): Promise<void> {
    const path = `/api/v1/campaigns/${scope.campaignId}/romance?adventureId=${scope.adventureId}`;
    let response = await this.post(path, settings, await this.csrf(false, signal), signal);
    if (response.status === 403) response = await this.post(path, settings, await this.csrf(true, signal), signal);
    if (response.status !== 204) throw await this.failure(response);
  }

  /** Read whether summaries of this playthrough are written in the background and what that has cost (P22.13-D). Reading it starts nothing. */
  async storyMemory(scope: CampaignScope, signal: AbortSignal): Promise<StoryMemoryView> {
    const body = await this.json(`/api/v1/campaigns/${scope.campaignId}/story-memory?adventureId=${scope.adventureId}`, signal);
    return parseStoryMemory(body, scope.adventureId, scope.campaignId);
  }

  /**
   * Turn the story memory of this playthrough on or off (P22.13-D), called only from its own button. The world does not change, and
   * repeating an equal call after a lost reply is safe. A 403 renews the session once.
   *
   * @returns what is in force now
   * @throws CampaignProtocolError `api` with `STORY_MEMORY_NOT_OFFERED` when the installation does not offer it, or as {@link askGuide}
   */
  async turnStoryMemory(scope: CampaignScope, on: boolean, signal: AbortSignal): Promise<StoryMemoryView> {
    return parseStoryMemory(await this.ask(`/api/v1/campaigns/${scope.campaignId}/story-memory?adventureId=${scope.adventureId}`, { on }, signal),
      scope.adventureId, scope.campaignId);
  }

  /**
   * Read the subjects the player sees now with the state of their art, the image capability and the budget (P17.6-C). Reading
   * it never asks for an image to be made.
   */
  async imageRequests(scope: CampaignScope, signal: AbortSignal): Promise<ImageRequests> {
    const body = await this.json(`/api/v1/campaigns/${scope.campaignId}/artwork/requests?adventureId=${scope.adventureId}`, signal);
    return parseImageRequests(body, scope.adventureId, scope.campaignId);
  }

  /**
   * Ask for the image of one subject the player sees now (P17.6-C), called only from its button in the runtime artwork section.
   * Only the category and the subject reference are sent; the server builds the appearance from public pack fields. Repeating
   * the call after a lost reply is safe: an equal request joins the job already running. A 403 renews the session once.
   *
   * @throws CampaignProtocolError `api` with the stable code for a refusal (nothing was queued), `unavailable` when the request
   *   could not be made or its reply was lost, `invalid` for a reply that is not the documented answer
   */
  async requestImage(scope: CampaignScope, category: ImageCategory, subject: string, signal: AbortSignal): Promise<ImageAnswer> {
    return parseImageAnswer(await this.ask(`/api/v1/campaigns/${scope.campaignId}/artwork/requests?adventureId=${scope.adventureId}`,
      { category, subject }, signal));
  }

  /** Read the in-game help of one scope (P15.3-B): what it offers and its built-in topics. Reading it asks no runtime. */
  async guide(scope: CampaignScope, signal: AbortSignal): Promise<GuideView> {
    const body = await this.json(`/api/v1/campaigns/${scope.campaignId}/guide?adventureId=${scope.adventureId}`, signal);
    return parseGuideView(body, scope.adventureId, scope.campaignId);
  }

  /**
   * Ask the in-game help one question (P15.3-B), called only from the player's submit in the help section. It changes nothing in
   * the campaign, so it carries no request identity and may be repeated after a lost reply. A 403 renews the session once.
   *
   * @throws CampaignProtocolError `api` with the stable code for a refusal, `unavailable` when the request could not be made or its
   *   reply was lost, `invalid` for a reply that is not the documented answer
   */
  async askGuide(scope: CampaignScope, question: string, signal: AbortSignal): Promise<GuideReply> {
    return parseGuideReply(await this.ask(`/api/v1/campaigns/${scope.campaignId}/guide?adventureId=${scope.adventureId}`, { question }, signal),
      scope.adventureId, scope.campaignId);
  }

  /** Read the merchants the player can deal with now and their goods (P17.1-D.5); reading it buys nothing and takes no time in the story. */
  async shops(scope: CampaignScope, signal: AbortSignal): Promise<ShopView> {
    const body = await this.json(`/api/v1/campaigns/${scope.campaignId}/shops?adventureId=${scope.adventureId}`, signal);
    return parseShops(body, scope.adventureId, scope.campaignId);
  }

  /** Read where the preparation of a fight stands at the present revision (P13.2-C.6). Reading it never asks for one. */
  async encounterPlan(scope: CampaignScope, signal: AbortSignal): Promise<EncounterPlan> {
    const body = await this.json(`/api/v1/campaigns/${scope.campaignId}/encounter/plan?adventureId=${scope.adventureId}`, signal);
    return parseEncounterPlan(body, scope.adventureId, scope.campaignId);
  }

  /**
   * Ask the engine to prepare a fight for the present revision (P13.2-C.7), called only from its button in the list of offered
   * fights. It starts no fight and never waits for the work. Repeating it after a lost reply is safe: the server returns the
   * preparation that already runs or has an answer. A 403 renews the session once.
   *
   * @throws CampaignProtocolError as {@link askGuide}
   */
  async requestEncounterPlan(scope: CampaignScope, signal: AbortSignal): Promise<EncounterPlan> {
    return parseEncounterPlan(await this.ask(`/api/v1/campaigns/${scope.campaignId}/encounter/plan?adventureId=${scope.adventureId}`, {}, signal),
      scope.adventureId, scope.campaignId);
  }

  /**
   * Have the player's words read as one action (P08.8-F), called only from the player's button. It commits nothing: the reply is at most a
   * proposal the player has to confirm. Repeating an equal request after a lost reply is safe. A 403 renews the session once.
   *
   * @throws CampaignProtocolError as {@link askGuide}
   */
  async interpret(scope: CampaignScope, request: InterpretationRequest, signal: AbortSignal): Promise<Interpretation> {
    return parseInterpretation(await this.ask(this.interpretations(scope, ''), request, signal), scope.campaignId, request.requestId);
  }

  /** Read where an interpretation stands, judged on the playthrough as it is now (P08.8-F). */
  async interpretation(scope: CampaignScope, requestId: string, signal: AbortSignal): Promise<Interpretation> {
    return parseInterpretation(await this.json(this.interpretations(scope, `/${requestId}`), signal), scope.campaignId, requestId);
  }

  /** Stop an interpretation the player no longer waits for (P08.8-F); one that has ended stays as it is. */
  async stopInterpretation(scope: CampaignScope, requestId: string, signal: AbortSignal): Promise<void> {
    await this.ask(this.interpretations(scope, `/${requestId}/cancel`), {}, signal);
  }

  private interpretations(scope: CampaignScope, rest: string): string {
    return `/api/v1/campaigns/${scope.campaignId}/interpretations${rest}?adventureId=${scope.adventureId}`;
  }

  /** Send one POST whose repetition is safe and return its decoded JSON; 200 and 202 are the only successes. */
  private async ask(path: string, body: object, signal: AbortSignal): Promise<unknown> {
    let response = await this.post(path, body, await this.csrf(false, signal), signal);
    if (response.status === 403) response = await this.post(path, body, await this.csrf(true, signal), signal);
    if (response.status !== 200 && response.status !== 202) throw await this.failure(response);
    if (!(response.headers.get('Content-Type') ?? '').toLowerCase().startsWith('application/json')) {
      throw new CampaignProtocolError('invalid', 'Reply is not JSON');
    }
    try { return await response.json() as unknown; } catch { throw new CampaignProtocolError(signal.aborted ? 'aborted' : 'unavailable', 'Reply lost'); }
  }

  /** Read and validate the player-safe combat projection of one scope (P12.1); reading it never advances time or submits anything. */
  async encounter(scope: CampaignScope, signal: AbortSignal): Promise<CombatView> {
    const body = await this.json(`/api/v1/campaigns/${scope.campaignId}/encounter?adventureId=${scope.adventureId}`, signal);
    return parseCombatView(body, scope.adventureId, scope.campaignId);
  }

  /**
   * Submit one typed command (P12.2-A) and return the operation the server created or replayed.
   *
   * The only write of this module and the only caller of it is an explicit confirmation in the combat panel. Retrying with the same
   * `requestId` and body returns the stored operation instead of running it again, so a lost reply is recovered by repeating this
   * call. A 403 renews the session once and repeats, since a denied request was refused before it was processed.
   *
   * @throws CampaignProtocolError `api` with the stable error code for every refusal (nothing was changed), `unavailable` when the
   *   request could not be made or the reply is lost (the operation may exist: repeat with the same identity), `invalid` for a
   *   reply that is not a valid operation of this campaign
   */
  async submit(scope: CampaignScope, command: CommandEnvelope, signal: AbortSignal): Promise<OperationView> {
    const path = `/api/v1/campaigns/${scope.campaignId}/commands?adventureId=${scope.adventureId}`;
    let response = await this.post(path, command, await this.csrf(false, signal), signal);
    if (response.status === 403) response = await this.post(path, command, await this.csrf(true, signal), signal);
    if (response.status !== 200 && response.status !== 202) throw await this.failure(response);
    if (!(response.headers.get('Content-Type') ?? '').toLowerCase().startsWith('application/json')) {
      throw new CampaignProtocolError('invalid', 'Reply is not JSON');
    }
    let body: unknown;
    try { body = await response.json(); } catch { throw new CampaignProtocolError('invalid', 'Reply is not valid JSON'); }
    return parseOperation(body, scope.campaignId);
  }

  /**
   * Create one playthrough (P14.1-C), called only from the creation screen's explicit submit.
   *
   * Like {@link submit}, a lost reply is recovered by repeating the call with the same `requestId` and body: the
   * server answers 201 with the stored identities and creates nothing new. A 403 renews the session once.
   *
   * @throws CampaignProtocolError `api` with the stable code for a refusal (nothing was created), `unavailable` when
   *   the request could not be made or its reply was lost (the playthrough may exist: repeat with the same identity),
   *   `invalid` for a reply that is not the documented identities
   */
  async create(command: CreationCommand, signal: AbortSignal): Promise<CreatedPlaythrough> {
    let response = await this.post('/api/v1/campaigns', command, await this.csrf(false, signal), signal);
    if (response.status === 403) response = await this.post('/api/v1/campaigns', command, await this.csrf(true, signal), signal);
    if (response.status !== 201) throw await this.failure(response);
    if (!(response.headers.get('Content-Type') ?? '').toLowerCase().startsWith('application/json')) {
      throw new CampaignProtocolError('invalid', 'Reply is not JSON');
    }
    let body: unknown;
    // A reply cut off while its body is read is a lost reply, not a malformed one: the playthrough may exist.
    try { body = await response.json(); } catch { throw new CampaignProtocolError(signal.aborted ? 'aborted' : 'unavailable', 'Creation reply lost'); }
    return parseCreated(body, command.contentRevisionId);
  }

  /** Read one operation's current status by identity; the safe query after a reload or a lost reply. */
  async operation(scope: CampaignScope, operationId: string, signal: AbortSignal): Promise<OperationView> {
    const body = await this.json(`/api/v1/campaigns/${scope.campaignId}/operations/${operationId}?adventureId=${scope.adventureId}`, signal);
    const view = parseOperation(body, scope.campaignId);
    if (view.operationId !== operationId) throw new CampaignProtocolError('invalid', 'Foreign operation');
    return view;
  }

  /**
   * Run one bounded stream long poll after `after` (null starts at the head).
   *
   * Validated events are handed to `onChunk` as each network chunk completes, so a held
   * connection delivers messages immediately rather than when the server ends the response.
   * `onChunk` is called once with no events when the response opens. It returns `'stop'` to cancel the rest of this response (used when the server
   * resets the stream). The call resolves when the response ends, is stopped or is aborted;
   * an abort rejects with `aborted`.
   */
  async stream(scope: CampaignScope, after: string | null, signal: AbortSignal,
    onChunk: (events: StreamEvent[]) => 'stop' | void): Promise<void> {
    const query = new URLSearchParams({ adventureId: scope.adventureId });
    if (after !== null) query.set('after', after);
    const response = await this.get(`/api/v1/campaigns/${scope.campaignId}/stream?${query}`, 'text/event-stream', signal);
    if (response.status !== 200) throw await this.failure(response);
    if (!(response.headers.get('Content-Type') ?? '').toLowerCase().startsWith('text/event-stream') || !response.body) {
      throw new CampaignProtocolError('invalid', 'Stream reply is not an event stream');
    }
    const decoder = new FrameDecoder(scope.campaignId);
    const text = new TextDecoder();
    const reader = response.body.getReader();
    try {
      // An empty first delivery tells the caller the connection is open before any message exists.
      if (onChunk([]) === 'stop') { await reader.cancel(); return; }
      for (;;) {
        const { done, value } = await reader.read();
        if (done) break;
        if (onChunk(decoder.push(text.decode(value, { stream: true }))) === 'stop') { await reader.cancel(); break; }
      }
    } catch (error) {
      if (error instanceof CampaignProtocolError) throw error;
      throw new CampaignProtocolError(signal.aborted ? 'aborted' : 'unavailable', 'Stream interrupted');
    }
  }

  /** Read a JSON reply; non-200 statuses carry their stable error code. */
  private async json(path: string, signal: AbortSignal): Promise<unknown> {
    let response = await this.get(path, 'application/json', signal);
    if (response.status === 403) response = await this.get(path, 'application/json', signal, true);
    if (response.status !== 200) throw await this.failure(response);
    if (!(response.headers.get('Content-Type') ?? '').toLowerCase().startsWith('application/json')) {
      throw new CampaignProtocolError('invalid', 'Reply is not JSON');
    }
    try { return await response.json(); } catch { throw new CampaignProtocolError('invalid', 'Reply is not valid JSON'); }
  }

  /** Issue one admitted GET; a denial renews the session once through the shared bootstrap. */
  private async get(path: string, accept: string, signal: AbortSignal, renew = false): Promise<Response> {
    try {
      await this.library.ensureSession(renew);
      return await this.fetcher(path, { method: 'GET', credentials: 'same-origin', cache: 'no-store', signal, headers: { Accept: accept } });
    } catch {
      throw new CampaignProtocolError(signal.aborted ? 'aborted' : 'unavailable', 'Campaign request failed');
    }
  }

  /** CSRF proof of the current session, shared by concurrent writes; forgotten when its bootstrap fails. */
  private proof: Promise<string> | undefined;

  /** Bootstrap the session once, or again after a denial, and return the CSRF proof its reply carries. */
  private csrf(renew: boolean, signal: AbortSignal): Promise<string> {
    if (renew || !this.proof) {
      const attempt = this.fetcher('/api/v1/session', { method: 'GET', credentials: 'same-origin', cache: 'no-store', signal, headers: { Accept: 'application/json' } })
        .catch(/** A failed bootstrap request is an unavailable server, never a denial. */ () => {
          throw new CampaignProtocolError(signal.aborted ? 'aborted' : 'unavailable', 'Campaign request failed');
        }).then(async (response) => {
          const body = response.status === 200 ? await response.json().catch(/** An unreadable session reply proves nothing. */ () => undefined) as { csrfToken?: unknown } | undefined : undefined;
          if (typeof body?.csrfToken !== 'string' || !/^[A-Za-z0-9_-]{1,128}$/.test(body.csrfToken)) throw await this.failure(response);
          return body.csrfToken;
        });
      attempt.catch(/** A failed bootstrap is not inherited by the next write. */ () => { if (this.proof === attempt) this.proof = undefined; });
      this.proof = attempt;
    }
    return this.proof;
  }

  /** Issue one admitted JSON POST with the CSRF proof; network failures become `unavailable`. */
  private async post(path: string, body: unknown, proof: string, signal: AbortSignal): Promise<Response> {
    try {
      return await this.fetcher(path, {
        method: 'POST', credentials: 'same-origin', cache: 'no-store', signal, body: JSON.stringify(body),
        headers: { Accept: 'application/json', 'Content-Type': 'application/json', 'X-CSRF-Token': proof },
      });
    } catch {
      throw new CampaignProtocolError(signal.aborted ? 'aborted' : 'unavailable', 'Campaign request failed');
    }
  }

  /** Build a typed failure carrying only an allowlist-shaped stable code from the body. */
  private async failure(response: Response): Promise<CampaignProtocolError> {
    const body = await response.json().catch(/** Unreadable error bodies carry no code. */ () => undefined) as { code?: unknown } | undefined;
    const code = typeof body?.code === 'string' && /^[A-Z][A-Z_]{2,63}$/.test(body.code) ? body.code : null;
    return new CampaignProtocolError('api', `Campaign status ${response.status}`, response.status, code);
  }
}

/** Outcome of one reconcile pass. */
export interface ReconcileResult {
  /** True when the server reset the stream and the saved cursor was replaced by the current head. */
  readonly reset: string | null;
  /** Events newly applied (duplicates excluded). */
  readonly applied: number;
  /** Events skipped as already delivered. */
  readonly duplicates: number;
  /**
   * Highest world revision named by an applied message or a reset, or null when neither occurred.
   * A value above the displayed state's revision means that state is stale and must be re-read.
   */
  readonly stateRevision: number | null;
}

/** Own per-scope reconciliation records, durable across language reloads; see the module comment. */
@Injectable({ providedIn: 'root' })
export class CampaignSession {
  private readonly storage = inject(CAMPAIGN_SYNC_STORAGE);
  private readonly transport = inject(CampaignTransport);
  private readonly records = new Map<string, { cursor: string | null; operations: Map<string, TrackedOperation> }>();
  /** Cues applied in this page load, per scope; never persisted. */
  private readonly cueStates = new Map<string, CueState>();
  /** Bumps on every change so views recompute; carries no data. */
  readonly revision = signal(0);
  /** `saved` while the last write verified; `unavailable` when storage failed, which blocks language reload. */
  readonly persistence = signal<'saved' | 'unavailable'>('saved');

  /** Storage key for one scope; JSON encoding keeps punctuation in IDs from merging scopes. */
  private key(scope: CampaignScope): string {
    return 'engine.campaign-sync.v1:' + JSON.stringify([scope.adventureId, scope.campaignId]);
  }

  /** Load (once) and return the scope's record, merging any persisted bytes. */
  private record(scope: CampaignScope): { cursor: string | null; operations: Map<string, TrackedOperation> } {
    const key = this.key(scope);
    let current = this.records.get(key);
    if (!current) {
      current = { cursor: null, operations: new Map() };
      this.records.set(key, current);
      this.merge(current, this.read(key));
    }
    return current;
  }

  /** Parse persisted bytes; corrupt, oversized or foreign data yields an empty record and is overwritten later. */
  private read(key: string): SyncRecord {
    const empty: SyncRecord = { cursor: null, operations: [] };
    try {
      const raw = this.storage?.getItem(key) ?? null;
      if (raw === null || raw.length > 40_000) return empty;
      const value = JSON.parse(raw) as Record<string, unknown>;
      if (value['version'] !== 1 || !Array.isArray(value['operations']) || value['operations'].length > MAX_TRACKED) return empty;
      const cursor = value['cursor'];
      if (cursor !== null && !parseCursor(cursor)) return empty;
      const operations: TrackedOperation[] = [];
      for (const entry of value['operations'] as Record<string, unknown>[]) {
        const id = entry['operationId'];
        const status = entry['status'];
        const version = entry['operationVersion'];
        const type = entry['commandType'];
        if (typeof id !== 'string' || !/^[0-9a-f-]{36}$/.test(id) || !OPERATION_STATUSES.includes(status as OperationStatus) ||
          typeof version !== 'number' || !Number.isSafeInteger(version) || version < 0 ||
          typeof type !== 'string' || !/^[A-Z][A-Z0-9_]{0,63}$/.test(type)) return empty;
        operations.push({ operationId: id, commandType: type, status: status as OperationStatus, operationVersion: version });
      }
      return { cursor: cursor as string | null, operations };
    } catch { return empty; }
  }

  /**
   * Merge an incoming record into memory, keeping the newer cursor and higher operation versions.
   *
   * @param adoptCursor true when the in-memory cursor was just taken from a server reset: the
   *   server has declared the stored position unknown or expired, so a larger stored value is
   *   exactly the stale position being replaced and must not win the comparison
   */
  private merge(into: { cursor: string | null; operations: Map<string, TrackedOperation> }, from: SyncRecord, adoptCursor = false): void {
    const a = parseCursor(into.cursor);
    const b = parseCursor(from.cursor);
    if (!adoptCursor && b && (!a || (compareCursor(b, a) ?? (b.generation > a.generation ? 1 : -1)) > 0)) into.cursor = from.cursor;
    for (const operation of from.operations) this.upsert(into.operations, operation);
  }

  /** Insert or advance one operation; an equal or lower version is a duplicate and returns false. */
  private upsert(operations: Map<string, TrackedOperation>, next: TrackedOperation): boolean {
    const known = operations.get(next.operationId);
    // An equal version is a duplicate, except that it may supply the receipt a reload dropped.
    const sameVersion = known !== undefined && known.operationVersion === next.operationVersion;
    // The same holds for narration: a re-read of the same version may supply or change what the page has not shown yet.
    const supplies = sameVersion && next.presentation !== undefined && JSON.stringify(next.presentation) !== JSON.stringify(known.presentation);
    const receiptOnly = (sameVersion && !!next.receipt && !known.receipt) || supplies;
    if (known && known.operationVersion >= next.operationVersion && !receiptOnly) return false;
    // A newer version makes an earlier reading of the narration stale, so only the same version keeps it.
    const presentation = next.presentation !== undefined ? next.presentation : sameVersion ? known.presentation : undefined;
    // Updating a known key keeps its place: the list stays oldest first across a reload's re-reads.
    operations.set(next.operationId, { ...next, receipt: next.receipt ?? known?.receipt ?? null, presentation });
    while (operations.size > MAX_TRACKED) {
      const victim = [...operations.values()].find(/** Prefer evicting finished work over pending work. */ (entry) => !isPending(entry.status)) ??
        operations.values().next().value!;
      operations.delete(victim.operationId);
    }
    return true;
  }

  /** Serialize the persisted subset (no receipts, text or drafts). */
  private serialize(current: { cursor: string | null; operations: Map<string, TrackedOperation> }): string {
    return JSON.stringify({ version: 1, cursor: current.cursor, operations: [...current.operations.values()].map(
      /** Persist identity, version and status only. */ (o) => ({ operationId: o.operationId, commandType: o.commandType, status: o.status, operationVersion: o.operationVersion })) });
  }

  /**
   * Persist the scope's record after merging whatever another tab wrote, then re-read the exact bytes.
   *
   * @param adoptCursor true after a stream reset; the server's head replaces the stored cursor
   *   (see {@link merge}) while operations still merge
   * @returns true only when the stored bytes equal the in-memory record; false on any storage failure
   */
  private persist(scope: CampaignScope, adoptCursor = false): boolean {
    const current = this.record(scope);
    const key = this.key(scope);
    try {
      if (!this.storage) throw new Error('Storage unavailable');
      // Another tab may have advanced the cursor; never regress it by blindly overwriting,
      // except when a reset says the stored position itself is no longer valid.
      this.merge(current, this.read(key), adoptCursor);
      const bytes = this.serialize(current);
      this.storage.setItem(key, bytes);
      if (this.storage.getItem(key) !== bytes) throw new Error('Storage verification failed');
      this.persistence.set('saved');
      return true;
    } catch {
      this.persistence.set('unavailable');
      return false;
    }
  }

  /** Last delivered stream identity for a scope, or null before any delivery. */
  cursor(scope: CampaignScope): string | null {
    this.revision();
    return this.record(scope).cursor;
  }

  /** Presentation cues applied for a scope in display order (see {@link CueState}); empty before any cue. */
  cues(scope: CampaignScope): readonly PresentationCue[] {
    this.revision();
    return this.cueStates.get(this.key(scope))?.cues() ?? [];
  }

  /** Tracked operations, oldest first; pending ones are those {@link isPending} reports. */
  operations(scope: CampaignScope): readonly TrackedOperation[] {
    this.revision();
    return [...this.record(scope).operations.values()];
  }

  /**
   * Verify that this scope can survive a reload: the record is merged, written and read back exactly.
   * Pending operations are acceptable because they are re-queried by identity after the reload.
   */
  verified(scope: CampaignScope): boolean {
    return this.persist(scope);
  }

  /** Record an operation view obtained from a status query; returns false for a duplicate/older version. */
  applyOperation(scope: CampaignScope, view: OperationView): boolean {
    const changed = this.upsert(this.record(scope).operations, {
      operationId: view.operationId, commandType: view.commandType, status: view.status,
      operationVersion: view.operationVersion, receipt: view.receipt, presentation: view.presentation,
    });
    if (changed) { this.persist(scope); this.revision.update((n) => n + 1); }
    return changed;
  }

  /**
   * Apply one stream event.
   *
   * Control events never touch operations. A message is applied only when its identity is
   * strictly after the saved cursor in the same generation; anything else is a duplicate.
   * The cursor moves only after the message is applied, so a crash replays instead of skipping.
   *
   * @returns 'applied', 'duplicate' or 'foreign-generation' (the caller must treat the stream as reset)
   */
  applyEvent(scope: CampaignScope, event: StreamEvent): 'applied' | 'duplicate' | 'foreign-generation' {
    const current = this.record(scope);
    const saved = parseCursor(current.cursor);
    if (event.type === 'stream.ready' || event.type === 'stream.reset') return 'applied';
    if (saved) {
      const order = compareCursor(event.cursor, saved);
      if (order === undefined) return 'foreign-generation';
      if (order <= 0) return 'duplicate';
    }
    if (event.operationId !== null && event.status !== null && event.operationVersion !== null && event.commandType !== null) {
      this.upsert(current.operations, {
        operationId: event.operationId, commandType: event.commandType, status: event.status,
        operationVersion: event.operationVersion, receipt: event.receipt, reason: event.reason,
      });
    }
    if (event.presentation && event.operationId !== null) {
      const key = this.key(scope);
      let cues = this.cueStates.get(key);
      if (!cues) { cues = new CueState(); this.cueStates.set(key, cues); }
      cues.add(event.operationId, event.presentation);
    }
    current.cursor = event.id;
    this.persist(scope);
    this.revision.update((n) => n + 1);
    return 'applied';
  }

  /**
   * Re-query unfinished operations by identity, the authoritative state after a load, reload
   * or reconnect. Recent saved operations whose in-memory receipt was dropped by a reload are
   * re-read too (bounded). Network failures propagate; the saved record stays valid.
   */
  async requery(scope: CampaignScope, signal: AbortSignal): Promise<void> {
    const all = this.operations(scope);
    // Unfinished work can still change; recent saved operations lost their in-memory receipt in the reload.
    const missingReceipts = all.filter(/** Delivered and narration-pending operations always have a receipt on the server. */ (entry) =>
      !entry.receipt && ['DELIVERED', 'COMMITTED_NARRATION_PENDING'].includes(entry.status)).slice(-RECEIPT_REREADS);
    const wanted = new Set([...all.filter(/** Pending operations. */ (entry) => isPending(entry.status)), ...missingReceipts]);
    for (const operation of wanted) this.applyOperation(scope, await this.transport.operation(scope, operation.operationId, signal));
  }

  /**
   * Read the narration of delivered operations the page has not read in this load (P17.3-B): an operation whose narration was
   * delivered is read by identity once, so a reload and a `narrative.ready` message both end with the attributed passages shown.
   * An operation saved without narration (`COMMITTED_NARRATION_PENDING`) is not read here: its result is the receipt, and the
   * browser has no narration retry yet, so its presentation cannot change. Bounded to the most recent saved operations; network
   * failures propagate and leave the record valid.
   */
  async readNarration(scope: CampaignScope, signal: AbortSignal): Promise<void> {
    const unread = this.operations(scope).filter(/** Delivered work whose narration was not read yet. */ (entry) =>
      entry.presentation === undefined && entry.status === 'DELIVERED').slice(-RECEIPT_REREADS);
    for (const operation of unread) this.applyOperation(scope, await this.transport.operation(scope, operation.operationId, signal));
  }

  /**
   * Read one bounded stream response after the saved cursor, applying messages as they arrive.
   *
   * A reset adopts the server's head as the new cursor and stops reading; the caller must then
   * {@link requery} so no message class is silently skipped. A message from another generation
   * is reported as `GENERATION_CHANGED` without moving the cursor (the next poll is answered
   * with a reset). `onActivity` fires after every network chunk, which proves a live connection.
   * The result names the highest revision an applied message or reset carried, so a caller can
   * re-read a state projection that a commit made stale; duplicates never raise it.
   */
  async poll(scope: CampaignScope, signal: AbortSignal, onActivity: () => void = () => undefined): Promise<ReconcileResult> {
    let reset: string | null = null;
    let applied = 0;
    let duplicates = 0;
    let stateRevision: number | null = null;
    await this.transport.stream(scope, this.record(scope).cursor, signal, (events) => {
      onActivity();
      for (const event of events) {
        if (event.type === 'stream.reset') {
          reset = event.reason;
          stateRevision = Math.max(stateRevision ?? 0, event.stateRevision);
          this.record(scope).cursor = event.id;
          // The reset declares the stored position invalid (an unknown cursor can be ahead of the head);
          // merging that value back would make every later poll reset again.
          this.persist(scope, true);
          this.revision.update((n) => n + 1);
          return 'stop';
        }
        if (event.type === 'stream.ready') {
          // First connection: start after the head so history already reflected in state is not replayed.
          if (this.record(scope).cursor === null) { this.record(scope).cursor = event.id; this.persist(scope); }
          continue;
        }
        const outcome = this.applyEvent(scope, event);
        if (outcome === 'applied') { applied++; stateRevision = Math.max(stateRevision ?? 0, event.stateRevision); }
        else if (outcome === 'duplicate') duplicates++;
        else { reset = 'GENERATION_CHANGED'; return 'stop'; }
      }
      return undefined;
    });
    return { reset, applied, duplicates, stateRevision };
  }

  /** Requery pending work then poll once, requerying again after a reset; the combined load/reload step. */
  async reconcile(scope: CampaignScope, signal: AbortSignal): Promise<ReconcileResult> {
    await this.requery(scope, signal);
    const result = await this.poll(scope, signal);
    if (result.reset) await this.requery(scope, signal);
    return result;
  }
}
