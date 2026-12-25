/**
 * In-game help on the playthrough screen (P15.3-B.4): hidden when the server offers none, one question at a time sent only by the
 * player, the three outcomes, a failure that keeps the typed question, and answers that stay text. The server is simulated.
 */
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { routes } from '../app.routes';
import { LIBRARY_FETCH } from '../library/saved-library-client';
import { STORY_DRAFT_STORAGE } from '../preview/story-input-state';
import { ADVENTURE, CAMPAIGN, CampaignServer, guideBody, guideReply, json, MemoryStore, syncProvider } from './fixtures';

const TIME = { id: 'topic:time', kind: 'topic', title: 'Time', text: 'Time passes only when you act.' };
const PLACE = { id: 'place', kind: 'knowledge', title: 'Lantern Shelter', text: 'You are here.' };
const ANSWER = { text: 'Waiting lets time pass.', uncertain: false, sources: [{ id: 'topic:time', label: 'Time' }], suggestions: [] };

describe('In-game help on the playthrough screen', /** The player asks; the page shows text and nothing else happens. */ () => {
  let server: CampaignServer;
  let harness: RouterTestingHarness;
  beforeEach(/** Fresh server, router and storages per test. */ () => {
    sessionStorage.clear();
    server = new CampaignServer();
    server.guideBody = guideBody();
    TestBed.configureTestingModule({ providers: [provideRouter(routes), { provide: LIBRARY_FETCH, useValue: server.fetch },
      { provide: STORY_DRAFT_STORAGE, useValue: new MemoryStore() }, syncProvider(new MemoryStore())] });
  });
  afterEach(/** Destroying the fixture aborts the follower and any question. */ () => TestBed.resetTestingModule());

  /** Wait until the routed screen satisfies a predicate; the bounded loop fails a stuck screen. */
  async function until(ready: (root: HTMLElement) => boolean): Promise<HTMLElement> {
    const root = harness.routeNativeElement as HTMLElement;
    for (let attempt = 0; attempt < 200 && !ready(root); attempt++) {
      await new Promise((accept) => setTimeout(accept, 2));
      await harness.fixture.whenStable();
    }
    expect(ready(root)).toBe(true);
    return root;
  }

  async function open(ready: (root: HTMLElement) => boolean): Promise<HTMLElement> {
    harness = await RouterTestingHarness.create();
    await harness.navigateByUrl(`/saved/${ADVENTURE}?playthrough=${CAMPAIGN}`);
    return until(ready);
  }

  const shown = (selector: string) => (root: HTMLElement) => root.querySelector(selector) !== null;
  const text = (root: HTMLElement, selector: string) => root.querySelector(selector)?.textContent?.trim() ?? null;
  const field = (root: HTMLElement) => root.querySelector('#guide-question') as HTMLInputElement;
  const reads = () => server.calls.filter((url) => url.includes('/guide?'));

  /** Type a question and submit the form, as Enter or the button does. */
  async function ask(root: HTMLElement, question: string): Promise<void> {
    field(root).value = question;
    field(root).dispatchEvent(new Event('input'));
    await harness.fixture.whenStable();
    root.querySelector('[data-guide] form')!.dispatchEvent(new Event('submit', { cancelable: true }));
    await harness.fixture.whenStable();
  }

  it('shows the topics without asking anything', /** Opening the page never sends a question. */ async () => {
    const root = await open(shown('[data-guide]'));
    expect(root.querySelector('[data-guide]')!.getAttribute('data-mode')).toBe('help');
    expect([...root.querySelectorAll('[data-topic]')].map((topic) => topic.getAttribute('data-topic'))).toEqual(['topic:time', 'topic:quests']);
    expect(text(root, '[data-topic="topic:time"] p')).toBe('Time passes only when you act.');
    // Nothing is sent to a service in this mode, so the page does not say that something is.
    expect(root.querySelector('[data-guide-notice]')).toBeNull();
    expect(root.querySelector('[data-guide-ask]')!.getAttribute('aria-disabled')).toBe('true');
    expect(server.guideAsks).toEqual([]);
    expect(reads()).toEqual([`/api/v1/campaigns/${CAMPAIGN}/guide?adventureId=${ADVENTURE}`]);
  });

  it.each<[string, unknown]>([
    ['is switched off', guideBody({ mode: 'off', topics: [] })],
    ['has no such route', null],
    ['answers something else', guideBody({ mode: 'everything' })],
  ])('shows no help when the server %s, and play goes on', /** Help is optional. */ async (_name, body) => {
    server.guideBody = body;
    const root = await open(() => reads().length === 1);
    await until(shown('#campaign-input'));
    expect(root.querySelector('[data-guide]')).toBeNull();
    expect(root.querySelector('[data-error]')).toBeNull();
  });

  it('sends the question once and shows the matching entries', /** The help without a runtime. */ async () => {
    server.guideReply = () => json(guideReply({ matches: [TIME, PLACE] }));
    const root = await open(shown('[data-guide]'));
    await ask(root, '  How does time pass?  ');
    await until(shown('[data-guide-matches]'));
    expect(server.guideAsks).toEqual([{ csrf: 'token', body: { question: 'How does time pass?' } }]);
    expect(text(root, '[data-guide-matches] [data-kind="topic"] dt')).toContain('How the game works');
    expect(text(root, '[data-guide-matches] [data-kind="knowledge"] dt')).toContain('What you know');
    expect(text(root, '[data-guide-matches] [data-kind="knowledge"] dd')).toBe('You are here.');
    // The owner's setting offers no written answer, so its absence is not reported.
    expect(root.querySelector('[data-guide-fallback]')).toBeNull();
    expect(root.querySelector('[data-guide-answer]')).toBeNull();
    // A question is not a command, and the page does not re-read the playthrough after one.
    expect(server.calls.some((url) => url.includes('/commands'))).toBe(false);
    expect(server.calls.filter((url) => url.includes('/state?'))).toHaveLength(1);
  });

  it('says that nothing answers a question without a match', /** Nothing is guessed. */ async () => {
    server.guideReply = () => json(guideReply());
    const root = await open(shown('[data-guide]'));
    await ask(root, 'zzz');
    await until(shown('[data-guide-none]'));
    expect(root.querySelector('[data-guide-matches]')).toBeNull();
  });

  it('shows a written answer as text, with what it rests on', /** The mode `ai`; markup in an answer stays visible text. */ async () => {
    server.guideBody = guideBody({ mode: 'ai', answers: 'enabled' });
    server.guideReply = () => json(guideReply({ outcome: 'answered', matches: [TIME], answer: { ...ANSWER, text: '<b>Wait</b> by the fire.', uncertain: true,
      suggestions: [{ id: 'wait', label: 'Wait an hour' }] } }));
    const root = await open(shown('[data-guide-notice]'));
    await ask(root, 'How does time pass?');
    await until(shown('[data-guide-answer]'));
    expect(text(root, '[data-guide-text]')).toBe('<b>Wait</b> by the fire.');
    expect(root.querySelector('[data-guide-text] b')).toBeNull();
    expect(root.querySelector('[data-guide-text]')!.getAttribute('lang')).toBe('en');
    expect(root.querySelector('[data-guide-uncertain]')).not.toBeNull();
    expect(text(root, '[data-guide-sources]')).toBe('Time');
    expect(text(root, '[data-guide-suggestions]')).toBe('Wait an hour');
    // A suggestion cannot act: the answer holds no control at all.
    expect(root.querySelector('[data-guide-answer] a, [data-guide-answer] button')).toBeNull();
    expect(root.querySelector('[data-guide-fallback]')).toBeNull();
  });

  it('explains a missing written answer and a busy guide', /** Neither is an error. */ async () => {
    server.guideBody = guideBody({ mode: 'ai', answers: 'unavailable' });
    server.guideReply = () => json(guideReply({ matches: [TIME] }));
    const root = await open(shown('[data-guide]'));
    await ask(root, 'How does time pass?');
    await until(shown('[data-guide-fallback]'));
    server.guideReply = () => json(guideReply({ outcome: 'busy', matches: [TIME] }));
    await ask(root, 'And now?');
    await until(shown('[data-guide-busy]'));
    expect(root.querySelector('[data-guide-matches]')).not.toBeNull();
    expect(root.querySelector('[data-guide-fallback]')).toBeNull();
    expect(root.querySelector('[data-guide-failed]')).toBeNull();
  });

  it('keeps the question after a lost reply and answers when asked again', /** A repeat is safe, and only the player repeats. */ async () => {
    server.guideReply = () => { throw new TypeError('lost'); };
    const root = await open(shown('[data-guide]'));
    await ask(root, 'How does time pass?');
    await until(shown('[data-guide-failed]'));
    expect(field(root).value).toBe('How does time pass?');
    expect(server.guideAsks).toHaveLength(1);
    server.guideReply = () => json(guideReply({ matches: [TIME] }));
    await ask(root, field(root).value);
    await until(shown('[data-guide-matches]'));
    expect(root.querySelector('[data-guide-failed]')).toBeNull();
    expect(server.guideAsks).toHaveLength(2);
  });

  it('asks one question at a time and leaves the button focusable', /** A second submit while waiting is ignored. */ async () => {
    let answer: (response: Response) => void = () => undefined;
    server.guideReply = () => new Promise<Response>((accept) => { answer = accept; });
    const root = await open(shown('[data-guide]'));
    await ask(root, 'How does time pass?');
    await until(shown('[data-guide-asking]'));
    const button = root.querySelector('[data-guide-ask]') as HTMLButtonElement;
    expect(button.getAttribute('aria-disabled')).toBe('true');
    expect(button.disabled).toBe(false);
    await ask(root, 'Another one?');
    await until(() => server.guideAsks.length > 0);
    expect(server.guideAsks).toHaveLength(1);
    answer(json(guideReply({ matches: [TIME] })));
    await until(shown('[data-guide-matches]'));
    expect(root.querySelector('[data-guide-asking]')).toBeNull();
    // The words typed while waiting are still there.
    expect(field(root).value).toBe('Another one?');
  });

  it('renews a refused session once and then gives up', /** One renewal, never a loop. */ async () => {
    server.guideReply = () => json({ code: 'SESSION_REQUIRED' }, 403);
    const root = await open(shown('[data-guide]'));
    await ask(root, 'How does time pass?');
    await until(shown('[data-guide-failed]'));
    expect(server.guideAsks).toHaveLength(2);
    // A code of the server is not shown to the player.
    expect(text(root, '[data-guide-result]')).not.toContain('SESSION_REQUIRED');
  });
});
