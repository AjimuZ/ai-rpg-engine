/**
 * Device record of unanswered words (P08.8-C): it survives a new page over the same storage, never mixes playthroughs, stays bounded,
 * falls back to memory when the device refuses to store it, and lets two tabs agree on what was said.
 */
import { TestBed } from '@angular/core/testing';
import { beforeEach, describe, expect, it } from 'vitest';
import { STORY_DRAFT_STORAGE } from '../preview/story-input-state';
import { ADVENTURE, CAMPAIGN, MemoryStore, OP1, OP2, OTHER_CAMPAIGN, SCOPE } from './fixtures';
import { MAX_UNANSWERED, UnansweredWords } from './unanswered-words';

const KEY = `engine.unanswered-words.v1:${JSON.stringify([ADVENTURE, CAMPAIGN])}`;

describe('Unanswered words', /** Identities of requests whose reply never came. */ () => {
  let device: MemoryStore;
  /** A new page over the same device storage; an earlier one stays usable, as a second tab does. */
  const page = (): UnansweredWords => {
    TestBed.resetTestingModule();
    TestBed.configureTestingModule({ providers: [{ provide: STORY_DRAFT_STORAGE, useValue: device }] });
    return TestBed.inject(UnansweredWords);
  };
  /** The record as the device holds it. */
  const record = (): { requestId: string; settled: boolean }[] => JSON.parse(device.getItem(KEY) ?? '{"lines":[]}').lines;
  beforeEach(/** Empty device storage. */ () => { device = new MemoryStore(); });

  it('keeps a request across pages until it is forgotten, for its own playthrough only', /** Same life as the draft. */ () => {
    page().keep(SCOPE, { key: 'speak:a:Hello', revision: 2, requestId: OP1 });
    const later = page();
    expect(later.find(SCOPE, 'speak:a:Hello')).toEqual({ key: 'speak:a:Hello', revision: 2, requestId: OP1 });
    expect(later.find(SCOPE, 'speak:b:Hello')).toBeNull();
    expect(later.find({ adventureId: ADVENTURE, campaignId: OTHER_CAMPAIGN }, 'speak:a:Hello')).toBeNull();
    later.keep(SCOPE, { key: 'speak:a:Hello', revision: 4, requestId: OP2 });
    expect(later.find(SCOPE, 'speak:a:Hello')).toEqual({ key: 'speak:a:Hello', revision: 4, requestId: OP2 });
    later.forget(SCOPE, OP2);
    expect(page().find(SCOPE, 'speak:a:Hello')).toBeNull();
  });

  it('drops the oldest request beyond its bound', /** The record cannot grow without limit. */ () => {
    const words = page();
    for (let index = 0; index <= MAX_UNANSWERED; index++) words.keep(SCOPE, { key: `speak:a:${index}`, revision: 2, requestId: OP1 });
    expect(words.find(SCOPE, 'speak:a:0')).toBeNull();
    expect(words.find(SCOPE, 'speak:a:1')).not.toBeNull();
    expect(words.find(SCOPE, `speak:a:${MAX_UNANSWERED}`)).not.toBeNull();
  });

  it('keeps requests in memory when the device refuses them', /** A denied store loses no identity. */ () => {
    const words = page();
    words.keep(SCOPE, { key: 'speak:a:Hello', revision: 2, requestId: OP1 });
    expect(words.prepareReload()).toBe(true);
    device.denied = true;
    expect(words.find(SCOPE, 'speak:a:Hello')?.requestId).toBe(OP1);
    words.keep(SCOPE, { key: 'speak:a:Again', revision: 2, requestId: OP2 });
    expect(words.find(SCOPE, 'speak:a:Hello')?.requestId).toBe(OP1);
    expect(words.find(SCOPE, 'speak:a:Again')?.requestId).toBe(OP2);
    // Leaving the page would lose the second one, until the device takes it after all.
    expect(words.prepareReload()).toBe(false);
    words.forget(SCOPE, OP2);
    expect(words.find(SCOPE, 'speak:a:Again')).toBeNull();
    words.keep(SCOPE, { key: 'speak:a:Again', revision: 3, requestId: OP2.replace('c2', 'c3') });
    device.denied = false;
    expect(words.prepareReload()).toBe(true);
    expect(page().find(SCOPE, 'speak:a:Again')?.revision).toBe(3);
    expect(page().find(SCOPE, 'speak:a:Hello')?.requestId).toBe(OP1);
  });

  it('never revives a settled request from a device that can be read but not written', /** A full device keeps its old record. */ () => {
    const words = page();
    words.keep(SCOPE, { key: 'speak:a:Hello', revision: 2, requestId: OP1 });
    device.setItem = () => { throw new Error('Quota exceeded'); };
    words.keep(SCOPE, { key: 'speak:a:Hello', revision: 4, requestId: OP2 });
    expect(words.find(SCOPE, 'speak:a:Hello')?.requestId).toBe(OP2);
    words.forget(SCOPE, OP2);
    expect(words.find(SCOPE, 'speak:a:Hello')).toBeNull();
    expect(words.prepareReload()).toBe(true);
  });

  it('holds a line it has found when the device loses it', /** A promise that the page has shown does not depend on the device any more. */ () => {
    page().keep(SCOPE, { key: 'speak:a:Hello', revision: 2, requestId: OP1 });
    const here = page();
    expect(here.find(SCOPE, 'speak:a:Hello')?.requestId).toBe(OP1);
    device.setItem(KEY, JSON.stringify({ version: 1, lines: [] }));
    expect(here.find(SCOPE, 'speak:a:Hello')?.requestId).toBe(OP1);
  });

  it.each<[string, number]>([['the same revision', 2], ['a later one', 5]])('repeats what another tab has said under a new identity at %s', /** Not a third time. */ (_name, revision) => {
    const other = page();
    other.keep(SCOPE, { key: 'speak:a:Hello', revision: 2, requestId: OP1 });
    const here = page();
    expect(here.find(SCOPE, 'speak:a:Hello')?.requestId).toBe(OP1);
    other.keep(SCOPE, { key: 'speak:a:Hello', revision, requestId: OP2 });
    other.forget(SCOPE, OP2);
    // Nothing is open in the other tab or in a new page, where the same words are new; this page still owes the player a repeat.
    expect(other.find(SCOPE, 'speak:a:Hello')).toBeNull();
    expect(here.find(SCOPE, 'speak:a:Hello')).toEqual({ key: 'speak:a:Hello', revision, requestId: OP2 });
    here.keep(SCOPE, { key: 'speak:a:Hello', revision, requestId: OP2 });
    expect(record()).toMatchObject([{ requestId: OP2, settled: true }]);
    here.forget(SCOPE, OP2);
    expect(here.find(SCOPE, 'speak:a:Hello')).toBeNull();
    expect(page().find(SCOPE, 'speak:a:Hello')).toBeNull();
  });

  it('does not bring back what another tab has settled', /** Writing other words stores this page's lines too. */ () => {
    const other = page();
    other.keep(SCOPE, { key: 'speak:a:Yes.', revision: 2, requestId: OP1 });
    const here = page();
    expect(here.find(SCOPE, 'speak:a:Yes.')?.requestId).toBe(OP1);
    other.forget(SCOPE, OP1);
    here.keep(SCOPE, { key: 'speak:a:And you?', revision: 2, requestId: OP2 });
    here.forget(SCOPE, OP2);
    expect(here.find(SCOPE, 'speak:a:Yes.')?.requestId).toBe(OP1);
    expect(page().find(SCOPE, 'speak:a:Yes.')).toBeNull();
  });

  it('gives up settled lines first and then those sent longest ago, whichever tab sent them', /** A full record keeps what can still be lost. */ () => {
    const request = (index: number): string => OP1.slice(0, -2) + `${index + 10}`;
    const here = page();
    for (let index = 0; index < MAX_UNANSWERED; index++) here.keep(SCOPE, { key: `speak:a:${index}`, revision: 2, requestId: request(index) });
    const other = page();
    other.keep(SCOPE, { key: 'speak:a:other', revision: 2, requestId: OP2 });
    here.keep(SCOPE, { key: 'speak:a:1', revision: 2, requestId: request(1) });
    expect(page().find(SCOPE, 'speak:a:other')?.requestId).toBe(OP2);
    expect(page().find(SCOPE, 'speak:a:1')?.requestId).toBe(request(1));
    expect(page().find(SCOPE, 'speak:a:0')).toBeNull();
    // The line sent last is settled, so it goes before the older ones that nobody has answered.
    here.forget(SCOPE, request(1));
    here.keep(SCOPE, { key: 'speak:a:new', revision: 2, requestId: request(20) });
    expect(record().map((line) => line.requestId)).not.toContain(request(1));
    expect(page().find(SCOPE, 'speak:a:2')?.requestId).toBe(request(2));
    expect(page().find(SCOPE, 'speak:a:other')?.requestId).toBe(OP2);
  });

  it.each([
    ['no JSON', '{'], ['another version', JSON.stringify({ version: 2, lines: [] })], ['no list', JSON.stringify({ version: 1, lines: null })], ['null', 'null'],
    ['a request without an identity', JSON.stringify({ version: 1, lines: [{ key: 'speak:a:Hello', revision: 2, requestId: 'x', settled: false, order: 1 }] })],
    ['a negative revision', JSON.stringify({ version: 1, lines: [{ key: 'speak:a:Hello', revision: -1, requestId: OP1, settled: false, order: 1 }] })],
    ['a line without its mark', JSON.stringify({ version: 1, lines: [{ key: 'speak:a:Hello', revision: 2, requestId: OP1, order: 1 }] })],
    ['a line without its order', JSON.stringify({ version: 1, lines: [{ key: 'speak:a:Hello', revision: 2, requestId: OP1, settled: false }] })],
  ])('ignores a record with %s and replaces it with the next one', /** Broken bytes never break the page. */ (_name, bytes) => {
    device.setItem(KEY, bytes);
    const words = page();
    expect(words.find(SCOPE, 'speak:a:Hello')).toBeNull();
    words.keep(SCOPE, { key: 'speak:a:Hello', revision: 2, requestId: OP1 });
    expect(page().find(SCOPE, 'speak:a:Hello')?.requestId).toBe(OP1);
  });
});
