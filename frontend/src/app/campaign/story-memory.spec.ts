/**
 * The story memory on the playthrough screen (P22.13-D): hidden where it is not offered, turned on and off only by the player's button,
 * its cost in words, and a failure that leaves everything as it was. The server is simulated.
 */
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { routes } from '../app.routes';
import { LIBRARY_FETCH } from '../library/saved-library-client';
import { STORY_DRAFT_STORAGE } from '../preview/story-input-state';
import { CampaignProtocolError } from './campaign-protocol';
import { ADVENTURE, CAMPAIGN, CampaignServer, json, MemoryStore, panelsBody, storyMemoryBody, syncProvider } from './fixtures';
import { parseStoryMemory } from './story-memory-protocol';

describe('Story memory replies', /** Everything the server sends is checked before the screen uses it. */ () => {
  it('reads a complete reply', /** Values are carried exactly as sent. */ () => {
    expect(parseStoryMemory(storyMemoryBody({ on: true, attempts: { used: 7, limit: 40 } }), ADVENTURE, CAMPAIGN))
      .toEqual({ offered: true, on: true, attempts: { used: 7, limit: 40 } });
  });

  it.each<[string, unknown]>([
    ['another playthrough', storyMemoryBody({ scope: { adventureId: ADVENTURE, campaignId: '00000000-0000-4000-8000-0000000000ff' } })],
    ['a word instead of a flag', storyMemoryBody({ on: 'yes' })],
    ['a negative count', storyMemoryBody({ attempts: { used: -1, limit: 40 } })],
    ['a count without its limit', storyMemoryBody({ attempts: { used: 1 } })],
    ['an extra field', storyMemoryBody({ summaries: ['A secret.'] })],
    ['a list', []],
  ])('refuses %s', /** One broken field rejects the whole reply. */ (_name, body) => {
    expect(() => parseStoryMemory(body, ADVENTURE, CAMPAIGN)).toThrow(CampaignProtocolError);
  });
});

describe('Story memory on the playthrough screen', /** The player decides; the page shows what that costs. */ () => {
  let server: CampaignServer;
  let harness: RouterTestingHarness;
  beforeEach(/** Fresh server, router and storages per test. */ () => {
    sessionStorage.clear();
    server = new CampaignServer();
    server.storyMemoryBody = () => storyMemoryBody();
    TestBed.configureTestingModule({ providers: [provideRouter(routes), { provide: LIBRARY_FETCH, useValue: server.fetch },
      { provide: STORY_DRAFT_STORAGE, useValue: new MemoryStore() }, syncProvider(new MemoryStore())] });
  });
  afterEach(/** Destroying the fixture aborts the follower and any request. */ () => TestBed.resetTestingModule());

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

  const reads = () => server.calls.filter((url) => url.includes('/story-memory?')).length - server.storyMemoryWrites.length;
  const text = (root: HTMLElement, name: string) => root.querySelector(`[data-story-memory-${name}]`)?.textContent?.trim() ?? null;
  const press = (root: HTMLElement) => (root.querySelector('[data-story-memory-switch]') as HTMLButtonElement).click();
  const is = (state: string) => (root: HTMLElement) => root.querySelector(`[data-story-memory="${state}"]`) !== null && text(root, 'state') !== null;

  it('starts turned off, says what it costs and sends nothing by itself', /** Every summary is an extra request. */ async () => {
    const root = await open(is('off'));
    expect(text(root, 'switch')).toBe('Turn on the story memory');
    expect(text(root, 'state')).toBe('The story memory is turned off.');
    expect(text(root, 'cost')).toContain('at most 40 attempts in 24 hours for this playthrough');
    expect(text(root, 'used')).toBeNull();
    expect(reads()).toBe(1);
    expect(server.storyMemoryWrites).toEqual([]);
  });

  it('turns it on and off with its button and shows the attempts', /** The button keeps its place, and so the focus. */ async () => {
    const root = await open(is('off'));
    const button = root.querySelector('[data-story-memory-switch]');
    server.storyMemoryReply = (body) => json(storyMemoryBody({ on: body['on'], attempts: { used: 3, limit: 40 } }));
    press(root);
    await until(is('on'));
    expect(text(root, 'state')).toBe('The story memory is turned on.');
    expect(text(root, 'used')).toBe('Attempts in the last 24 hours: 3 of 40.');
    expect(root.querySelector('[data-story-memory-switch]')).toBe(button);
    expect(text(root, 'switch')).toBe('Turn off the story memory');
    press(root);
    await until(is('off'));
    // What was used today is still told after it is turned off.
    expect(text(root, 'used')).toBe('Attempts in the last 24 hours: 3 of 40.');
    expect(server.storyMemoryWrites).toEqual([{ csrf: 'token', body: { on: true } }, { csrf: 'token', body: { on: false } }]);
    expect(server.commands).toEqual([]);
  });

  it('sends one request while the first is on its way', /** A second press changes nothing. */ async () => {
    const root = await open(is('off'));
    let answer: (response: Response) => void = () => undefined;
    server.storyMemoryReply = () => new Promise((accept) => { answer = accept; });
    press(root);
    await until(() => root.querySelector('[data-story-memory-switch]')!.getAttribute('aria-disabled') === 'true' && server.storyMemoryWrites.length === 1);
    press(root);
    answer(json(storyMemoryBody({ on: true })));
    await until(is('on'));
    expect(server.storyMemoryWrites).toHaveLength(1);
  });

  it('stays as it was when the choice could not be saved', /** Repeating the same request is safe. */ async () => {
    const root = await open(is('off'));
    server.storyMemoryReply = () => { throw new TypeError('lost'); };
    press(root);
    await until(() => text(root, 'error') === 'This could not be saved. Saving again is safe.');
    expect(text(root, 'state')).toBe('The story memory is turned off.');
    server.storyMemoryReply = () => json({ code: 'STORY_MEMORY_NOT_OFFERED' }, 409);
    press(root);
    await until(() => text(root, 'error') === 'The story memory is not available in this installation. Nothing was saved.');
    server.storyMemoryReply = () => json(storyMemoryBody({ on: true }));
    press(root);
    await until(is('on'));
    expect(text(root, 'error')).toBeNull();
    expect(server.storyMemoryWrites.map((write) => write.body['on'])).toEqual([true, true, true]);
  });

  it('looks what is in force when the reply is lost', /** The choice may have been stored, and it costs requests. */ async () => {
    const root = await open(is('off'));
    server.storyMemoryReply = () => { server.storyMemoryBody = () => storyMemoryBody({ on: true }); throw new TypeError('lost'); };
    press(root);
    await until(is('on'));
    expect(text(root, 'error')).toBeNull();
    expect(server.storyMemoryWrites).toHaveLength(1);
  });

  it('does not leave an old failure beside what a later reading shows', /** The choice was stored after all. */ async () => {
    const root = await open(is('off'));
    server.storyMemoryReply = () => { server.storyMemoryBody = null; throw new TypeError('lost'); };
    press(root);
    await until(() => text(root, 'error') === 'This could not be saved. Saving again is safe.');
    // The story moves on, which reads it again.
    server.storyMemoryBody = () => storyMemoryBody({ on: true });
    const panels = panelsBody();
    server.panelsBody = { ...panels, scope: { ...panels.scope, stateRevision: 3 } };
    const refresh = () => [...root.querySelectorAll('button')].find((button) => button.textContent!.includes('Check for updates'))!;
    await until(() => !refresh().disabled);
    refresh().click();
    await until(is('on'));
    expect(text(root, 'error')).toBeNull();
    expect(server.storyMemoryWrites).toHaveLength(1);
  });

  it.each<[string, (() => unknown) | null]>([
    ['does not offer it', () => storyMemoryBody({ offered: false, on: true })],
    ['has no such route', null],
    ['answers something else', () => storyMemoryBody({ on: 1 })],
  ])('shows nothing when the server %s, and play goes on', /** The section is optional. */ async (_name, body) => {
    server.storyMemoryBody = body;
    const root = await open(() => reads() === 1);
    await until((shown) => shown.querySelector('#campaign-input') !== null);
    expect(root.querySelector('[data-story-memory]')).toBeNull();
    expect(root.querySelector('[data-error]')).toBeNull();
  });
});
