/**
 * "Interpret as an action" (P08.8-F): strict parsing of what became of the player's words, and the screen, where interpreting never
 * acts: a proposal opens the review card of the actions list, a question is answered by the player, and everything else is one
 * sentence. The server is simulated; no model is involved.
 */
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { routes } from '../app.routes';
import { LIBRARY_FETCH } from '../library/saved-library-client';
import { STORY_DRAFT_STORAGE } from '../preview/story-input-state';
import { INTERPRETATION_POLL_MS } from './campaign-interpretation';
import { CampaignProtocolError } from './campaign-protocol';
import {
  actionListing, ADVENTURE, CAMPAIGN, CampaignServer, encounterBody, interpretation, json, MemoryStore, narratedOperation, NEIGHBOUR, OP1, OP2, operation, OTHER_CAMPAIGN,
  resumeCard, SPEAKER, state, syncProvider,
} from './fixtures';
import { intentReasonMessage } from './interpretation-messages';
import { parseInterpretation, proposedChoice } from './interpretation-protocol';

const WORDS = 'I walk to the quiet grove.';

describe('Interpretation replies', /** Everything the server sends is checked before the screen uses it. */ () => {
  const parse = (body: object) => parseInterpretation(body, CAMPAIGN, OP1);

  it('reads every status with what belongs to it', /** Each status has its own members. */ () => {
    for (const status of ['pending', 'cancelled', 'stale']) expect(parse(interpretation(OP1, status))).toEqual({ baseRevision: 2, locale: 'en', status });
    expect(parse(interpretation(OP1, 'proposed'))).toEqual({ baseRevision: 2, locale: 'en', status: 'proposed', choice: { kind: 'travel', destinationId: 'grove' } });
    expect(parse(interpretation(OP1, 'clarification', { locale: 'it' }))).toMatchObject({ locale: 'it', question: 'Where do you go?',
      readings: [{ readingId: 'go', label: 'To the grove' }, { readingId: 'stay', label: 'Nowhere' }] });
    expect(parse(interpretation(OP1, 'declined', { reason: 'not-permitted' }))).toMatchObject({ status: 'declined', reason: 'not-permitted' });
    expect(parse(interpretation(OP1, 'refused', { reason: 'COMMAND_TARGET_ILLEGAL' }))).toMatchObject({ reason: 'COMMAND_TARGET_ILLEGAL' });
    expect(parse(interpretation(OP1, 'failed', { reason: 'something-new' }))).toMatchObject({ reason: 'something-new' });
  });

  const question = (change: object) => interpretation(OP1, 'clarification', { clarification: { question: 'Where?', readings: [{ readingId: 'go', label: 'Go' },
    { readingId: 'stay', label: 'Stay' }], ...change } });
  it.each<[string, object]>([
    ['another playthrough', interpretation(OP1, 'pending', { campaignId: OTHER_CAMPAIGN })],
    ['another request', interpretation(OP2, 'pending')],
    ['an extra field', interpretation(OP1, 'pending', { model: 'x' })],
    ['an unknown status', interpretation(OP1, 'done')],
    ['an unknown language', interpretation(OP1, 'pending', { locale: 'fr' })],
    ['a fraction of a revision', interpretation(OP1, 'pending', { baseRevision: 1.5 })],
    ['a proposal without a command', interpretation(OP1, 'proposed', { command: null })],
    ['a command that is not proposed', interpretation(OP1, 'refused', { reason: 'COMMAND_INVALID', command: { commandType: 'WAIT', payload: { seconds: 60 } } })],
    ['a command with more than its payload', interpretation(OP1, 'proposed', { command: { commandType: 'WAIT', payload: { seconds: 60 }, confirmed: true } })],
    ['a question without its status', interpretation(OP1, 'pending', { clarification: { question: 'Where?', readings: [] } })],
    ['a silent question', question({ question: ' ' })],
    ['one answer', question({ readings: [{ readingId: 'go', label: 'Go' }] })],
    ['the same answer twice', question({ readings: [{ readingId: 'go', label: 'Go' }, { readingId: 'go', label: 'Stay' }] })],
    ['an answer that says what it does', question({ readings: [{ readingId: 'go', label: 'Go', commandType: 'MOVE' }, { readingId: 'stay', label: 'Stay' }] })],
    ['a failure without a reason', interpretation(OP1, 'failed')],
    ['a reason that is a sentence', interpretation(OP1, 'failed', { reason: 'The runtime said no' })],
    ['a refusal without a command code', interpretation(OP1, 'refused', { reason: 'not-permitted' })],
    ['a reason for a wait', interpretation(OP1, 'pending', { reason: 'limit' })],
  ])('refuses %s', /** One broken field rejects the whole reply. */ (_name, body) => { expect(() => parse(body)).toThrow(CampaignProtocolError); });

  it('knows the commands an interpretation can propose, and no other', /** An unknown payload is never sent on. */ () => {
    expect(proposedChoice('WAIT', { seconds: 600 })).toEqual({ kind: 'wait', seconds: 600 });
    expect(proposedChoice('SPEAK', { recipientActorId: SPEAKER, text: 'Hello.' })).toEqual({ kind: 'say', recipientActorId: SPEAKER, text: 'Hello.' });
    expect(proposedChoice('USE_ABILITY', { abilityId: 'steady', targetActorIds: [] })).toEqual({ kind: 'ability', abilityId: 'steady', targetActorIds: [] });
    expect(proposedChoice('ENGAGE', { encounterId: 'x' })).toBeNull();
    expect(proposedChoice('MOVE', { destinationId: 'grove', secretly: true })).toBeNull();
    expect(proposedChoice('SPEAK', { recipientActorId: SPEAKER, text: 'I will.', promise: { kept: 'word' } })).toBeNull();
    expect(proposedChoice('USE_ABILITY', { abilityId: 'steady', targetActorIds: [7] })).toBeNull();
  });

  it('has a sentence for every reason', /** An unknown reason gets the general one, never its code. */ () => {
    const known = ['missing-information', 'unsupported-intention', 'not-permitted', 'no-model', 'limit', 'timed-out', 'disabled', 'unavailable'].map(intentReasonMessage);
    expect(new Set(known).size).toBe(known.length);
    for (const reason of ['error', 'invalid-output', 'constructor']) {
      expect(intentReasonMessage(reason)).toBe('Your draft could not be interpreted. Try again, or choose an action below.');
      expect(known).not.toContain(intentReasonMessage(reason));
    }
  });
});

describe('Interpret as an action', /** The words are read only when asked, and nothing happens before a confirmation. */ () => {
  let server: CampaignServer;
  let harness: RouterTestingHarness;
  let root: HTMLElement;
  beforeEach(/** Fresh server, router and storages, with a runtime that can interpret. */ () => {
    sessionStorage.clear();
    server = new CampaignServer();
    server.actionsBody = () => actionListing({ interpretation: 'enabled' });
    server.operations.set(OP1, narratedOperation(OP1, { speech: false, suggestions: false }));
    const sync = new MemoryStore();
    sync.setItem(`engine.campaign-sync.v1:["${ADVENTURE}","${CAMPAIGN}"]`, JSON.stringify({ version: 1, cursor: '0:1',
      operations: [{ operationId: OP1, commandType: 'WAIT', status: 'DELIVERED', operationVersion: 6 }] }));
    TestBed.configureTestingModule({ providers: [provideRouter(routes), { provide: LIBRARY_FETCH, useValue: server.fetch },
      { provide: STORY_DRAFT_STORAGE, useValue: new MemoryStore() }, syncProvider(sync), { provide: INTERPRETATION_POLL_MS, useValue: 5 }] });
  });
  afterEach(/** Destroying the fixture aborts every read. */ () => TestBed.resetTestingModule());

  /** Wait until the routed screen satisfies a predicate. */
  async function until(ready: () => boolean, attempts = 200): Promise<void> {
    for (let attempt = 0; attempt < attempts && !ready(); attempt++) {
      await new Promise((accept) => setTimeout(accept, 2));
      await harness.fixture.whenStable();
    }
    expect(ready()).toBe(true);
  }
  async function open(ready: () => boolean = () => find('[data-action]') !== null): Promise<void> {
    harness = await RouterTestingHarness.create();
    await harness.navigateByUrl(`/saved/${ADVENTURE}?playthrough=${CAMPAIGN}`);
    root = harness.routeNativeElement as HTMLElement;
    await until(ready);
  }
  const find = <T extends HTMLElement = HTMLElement>(selector: string): T | null => root.querySelector<T>(selector);
  const ask = () => find<HTMLButtonElement>('[data-interpret]')!;
  const status = () => find('[data-interpret-status]')?.textContent ?? '';
  const field = () => find<HTMLTextAreaElement>('#campaign-input')!;
  /** Type into the composer like a player. */
  async function write(text: string): Promise<void> {
    field().value = text;
    field().dispatchEvent(new Event('input'));
    await harness.fixture.whenStable();
  }
  /** Write the words and press the button with the keyboard focus on it. */
  async function interpret(text = WORDS): Promise<void> {
    await write(text);
    await until(() => ask().getAttribute('aria-disabled') === null);
    ask().focus();
    ask().click();
  }
  /** End the next interpretation in this status. */
  const ends = (kind: string, change: object = {}) => { server.interpretationBody = (requestId) => interpretation(requestId, kind, change); };

  it('opens the review card of the proposed action, and sends it only when it is confirmed', /** Interpreting is not acting. */ async () => {
    await open();
    expect(ask().getAttribute('aria-disabled')).toBe('true');
    ask().click();
    await interpret();
    await until(() => find('[data-action-review]') !== null);
    expect(server.interpretations).toHaveLength(1);
    expect(server.interpretations[0].csrf).toBe('token');
    expect(server.interpretations[0].body).toEqual({ requestId: expect.stringMatching(/^[0-9a-f-]{36}$/), expectedRevision: 2, text: WORDS, reading: null });
    expect(find('[data-action-understood]')!.textContent).toBe('Understood from your draft');
    // The card is written from the list, not from anything the runtime said.
    expect(find('[data-action-sentence]')!.textContent).toBe('Go to Quiet Grove');
    expect(document.activeElement?.id).toBe('action-review-title');
    expect(server.commands).toEqual([]);
    expect(field().value).toBe(WORDS);

    find('[data-action-confirm]')!.click();
    await until(() => server.commands.length === 1 && find('[data-action-review]') === null);
    expect(server.commands[0].body).toMatchObject({ expectedRevision: 2, commandType: 'MOVE', payload: { destinationId: 'grove' } });
    await until(() => field().value === '');
  });

  it('shows the exact words that would be spoken, and empties the whole draft once they are', /** Only a part of the draft is speech. */ async () => {
    ends('proposed', { command: { commandType: 'SPEAK', payload: { recipientActorId: NEIGHBOUR, text: 'Good evening.' } } });
    await open();
    await interpret('I say to Ines: Good evening.');
    await until(() => find('[data-action-review]') !== null);
    expect(find('[data-action-words]')!.textContent).toBe('Good evening.');
    server.commandReply = () => json(operation(OP2, 'COMMITTED', 1, true), 202);
    find('[data-action-confirm]')!.click();
    await until(() => server.commands.length === 1 && field().value === '');
    expect(server.commands[0].body['payload']).toEqual({ recipientActorId: NEIGHBOUR, text: 'Good evening.' });
  });

  it('asks the question of the runtime in its own language and sends the chosen answer', /** Its text is never markup. */ async () => {
    ends('clarification', { locale: 'it', clarification: { question: 'Dove vai? <b>Subito</b>', readings: [{ readingId: 'go', label: 'Al bosco' }, { readingId: 'stay', label: 'Resto' }] } });
    await open();
    await interpret();
    await until(() => find('[data-interpret-question]') !== null);
    expect(document.activeElement?.id).toBe('intent-question-title');
    expect(find('[data-question-text]')!.textContent).toBe('Dove vai? <b>Subito</b>');
    expect(find('[data-question-text]')!.getAttribute('lang')).toBe('it');
    expect(find('[data-reading="go"]')!.getAttribute('lang')).toBe('it');
    const first = server.interpretations[0].body['requestId'];
    server.interpretationReply = (body) => json(interpretation(body['requestId'], 'proposed'));
    find('[data-reading="go"]')!.focus();
    find('[data-reading="go"]')!.click();
    await until(() => find('[data-action-review]') !== null);
    expect(server.interpretations[1].body).toEqual({ requestId: expect.not.stringMatching(first), expectedRevision: 2, text: WORDS, reading: { interpretationId: first, readingId: 'go' } });
    expect(find('[data-interpret-question]')).toBeNull();
    expect(server.commands).toEqual([]);
  });

  it('lets the player leave the question or change the words', /** An answer belongs to the words it was asked about. */ async () => {
    ends('clarification');
    await open();
    await interpret();
    await until(() => find('[data-interpret-question]') !== null);
    find('[data-reading-none]')!.focus();
    find('[data-reading-none]')!.click();
    await until(() => find('[data-interpret-question]') === null);
    expect(status()).toBe('');
    expect(document.activeElement).toBe(ask());
    await interpret();
    await until(() => find('[data-interpret-question]') !== null);
    await write('I stay.');
    find('[data-reading="go"]')!.click();
    await until(() => status() === 'Your draft changed, so the earlier interpretation was dropped.');
    expect(server.interpretations).toHaveLength(2);
  });

  it('stops at once, and drops what comes later', /** The wait never holds the player up. */ async () => {
    ends('pending');
    await open();
    await interpret();
    await until(() => find('[data-interpret-stop]') !== null);
    expect(status()).toBe('Interpreting your draft…');
    expect(ask().getAttribute('aria-disabled')).toBe('true');
    ends('proposed');
    find('[data-interpret-stop]')!.focus();
    find('[data-interpret-stop]')!.click();
    await until(() => status() === 'Interpreting was stopped. Nothing was changed.');
    expect(document.activeElement).toBe(ask());
    await until(() => server.interpretationStops.length === 1);
    expect(server.interpretationStops).toEqual([server.interpretations[0].body['requestId']]);
    expect(find('[data-interpret-stop]')).toBeNull();
    expect(find('[data-action-review]')).toBeNull();
  });

  it.each<[string, object, string]>([
    ['declined', { reason: 'missing-information' }, 'Your draft leaves out something needed. Add it and try again, or choose an action below.'],
    ['declined', { reason: 'not-permitted' }, 'Nothing you can do here matches your draft. Write something else, or choose an action below.'],
    ['refused', { reason: 'COMMAND_RESOURCE_INSUFFICIENT' }, 'There are not enough resources for this action.'],
    ['failed', { reason: 'no-model' }, 'No usable model is assigned to this kind of task. Check Settings → Models, or choose an action below.'],
    ['failed', { reason: 'invalid-output' }, 'Your draft could not be interpreted. Try again, or choose an action below.'],
    ['cancelled', {}, 'Interpreting was stopped. Nothing was changed.'],
    ['stale', {}, 'Things changed while your draft was being interpreted. Interpret it again.'],
    // What the shown list does not offer, or what this page does not know, never becomes a card.
    ['proposed', { command: { commandType: 'MOVE', payload: { destinationId: 'vault' } } }, 'That action is not available now. Nothing changed.'],
    ['proposed', { command: { commandType: 'ENGAGE', payload: { encounterId: 'ambush' } } }, 'Your draft could not be interpreted. Try again, or choose an action below.'],
    ['proposed', { baseRevision: 1 }, 'Things changed while your draft was being interpreted. Interpret it again.'],
  ])('explains an interpretation that is %s with %o', /** The draft stays, and the list can still be used. */ async (kind, change, sentence) => {
    ends(kind, change);
    await open();
    await interpret();
    await until(() => status() === sentence);
    expect(document.activeElement).toBe(ask());
    expect(find('[data-action-review]')).toBeNull();
    expect(find('[data-interpret-question]')).toBeNull();
    expect(field().value).toBe(WORDS);
    expect(server.commands).toEqual([]);
  });

  it('drops a proposal for words the player has changed, and leaves the focus alone', /** The proposal no longer says what the draft says. */ async () => {
    ends('pending');
    await open();
    await interpret();
    await until(() => find('[data-interpret-stop]') !== null);
    await write('I stay here.');
    field().focus();
    ends('proposed');
    await until(() => status() === 'Your draft changed, so the earlier interpretation was dropped.');
    expect(find('[data-action-review]')).toBeNull();
    expect(document.activeElement).toBe(field());
  });

  it('repeats lost replies under the same identity and gives up after three', /** A repeat can never start a second interpretation. */ async () => {
    const lost = () => { throw new TypeError('network'); };
    let tries = 0;
    server.interpretationReply = (body) => ++tries < 3 ? lost() : json(interpretation(body['requestId'], 'pending'), 202);
    await open();
    await interpret();
    await until(() => find('[data-action-review]') !== null);
    expect(new Set(server.interpretations.map((asked) => asked.body['requestId'])).size).toBe(1);
    expect(server.interpretations).toHaveLength(3);
    server.interpretationBody = lost;
    await interpret();
    await until(() => status() === 'The connection was lost while interpreting. Nothing was changed; interpret it again.');
  });

  it('explains a refused request in words', /** A refusal has a stable code, never shown as such. */ async () => {
    server.interpretationReply = () => json({ code: 'COMMAND_STALE_REVISION' }, 409);
    await open();
    await interpret();
    await until(() => status() === 'Things changed while your draft was being interpreted. Interpret it again.');
    server.interpretationReply = () => json({ code: 'COMMAND_INTERPRETATION_UNKNOWN' }, 404);
    await interpret();
    await until(() => status() === 'That interpretation is no longer available. Nothing was changed.');
    expect(server.interpretations).toHaveLength(2);
  });

  it('closes a question when the playthrough moves on', /** Its answers were about another state. */ async () => {
    ends('clarification');
    await open();
    await interpret();
    await until(() => find('[data-interpret-question]') !== null);
    const body = state() as { scope: object; campaign: object };
    server.stateBody = { ...body, scope: { ...body.scope, stateRevision: 3 }, campaign: { ...body.campaign, stateRevision: 3 } };
    server.actionsBody = () => actionListing({ interpretation: 'enabled' }, 3);
    const refresh = [...root.querySelectorAll('button')].find((button) => button.textContent!.includes('Check for updates'))!;
    await until(() => !refresh.disabled);
    refresh.click();
    await until(() => find('[data-interpret-question]') === null);
    expect(status()).toBe('Things changed while your draft was being interpreted. Interpret it again.');
  });

  it.each([['disabled', 'Interpreting drafts is turned off. Choose an action below instead.'],
    ['unavailable', 'No AI model can interpret drafts right now. Choose an action below instead.']])('keeps the list and offers no button when it is %s',
    /** The actions never depend on a model. */ async (capability, sentence) => {
      server.actionsBody = () => actionListing({ interpretation: capability });
      await open();
      await write(WORDS);
      expect(find('[data-interpret]')).toBeNull();
      expect(find('[data-interpret-off]')!.textContent).toBe(sentence);
      expect(find('[data-action="travel:grove"]')).not.toBeNull();
      expect(server.interpretations).toEqual([]);
    });

  it('is absent during a fight and while the playthrough is paused', /** The list it belongs to is absent too. */ async () => {
    server.resumeBody = resumeCard({ fight: true });
    server.encounterBody = encounterBody();
    await open(() => find('[data-combat]') !== null);
    expect(find('app-campaign-interpretation')).toBeNull();
  });
});
