/**
 * Growth choices and items left behind (P13.6-G): strict parsing of the two optional panel members, commands built only for what the
 * panels list as possible, and one command per confirmation in the playthrough view, never in a fight or a pause, with a lost reply
 * retried under the same request identity.
 */
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { routes } from '../app.routes';
import { LIBRARY_FETCH } from '../library/saved-library-client';
import { STORY_DRAFT_STORAGE } from '../preview/story-input-state';
import { CampaignProtocolError, parsePlayPanels, PlayPanels } from './campaign-protocol';
import { choiceKey } from './combat-actions';
import { entryKey } from './combat-entry';
import { ADVENTURE, CAMPAIGN, CampaignServer, encounterBody, json, MemoryStore, OP2, panelsBody, resumeCard, syncProvider } from './fixtures';
import { PlayerChoice, playerChoiceKey, playerChoices, resolvePlayerChoice } from './player-choices';

/** The fixture body with both members, optionally changed first, parsed as the page parses it. */
function panelsWith(change: (body: Record<string, any>) => void = () => undefined): PlayPanels {
  const body = JSON.parse(JSON.stringify(panelsBody({ growth: true, loot: true }))) as Record<string, any>;
  change(body);
  return parsePlayPanels(body, ADVENTURE, CAMPAIGN);
}
const SKILL: PlayerChoice = { kind: 'advance', part: 'skill', id: 'fieldwork' };
const LOT: PlayerChoice = { kind: 'loot', encounterId: OP2, lotId: 'raider-coins' };

describe('Growth and loot in the panels', /** Both members are optional and each is checked whole. */ () => {
  it('reads both members exactly as sent, and their absence as nothing declared', /** Absent is not zero points. */ () => {
    const panels = panelsWith();
    expect(panels.advancement).toMatchObject({ level: 5, maxLevel: 6, experience: 1250, levelStart: 1000, nextLevel: 1500, trainingPoints: 3, attributePoints: 0 });
    expect(panels.advancement!.choices.map((offer) => [offer.kind, offer.id, offer.refusal])).toEqual([['attribute', 'might', 'NO_ATTRIBUTE_POINT'],
      ['skill', 'fieldwork', null], ['skill', 'lore', 'RANK_CAP'], ['ability', 'rally', null], ['ability', 'surge', 'PREREQUISITE_MISSING']]);
    expect(panels.advancement!.choices[4].needs[0]).toEqual({ kind: 'skill', id: 'fieldwork', name: { text: 'Trailcraft', locale: 'en', fallback: false }, rank: 4, met: false });
    expect(panels.loot).toEqual([{ encounterId: OP2, lotId: 'raider-coins', holder: { text: 'Raider', locale: 'en', fallback: false },
      definitionId: 'coin', name: { text: 'Coin', locale: 'en', fallback: false }, quantity: 1200 }]);
    const plain = parsePlayPanels(panelsBody(), ADVENTURE, CAMPAIGN);
    expect([plain.advancement, plain.loot]).toEqual([null, []]);
    // The highest level names no next threshold, and content without a cap names no highest level.
    const top = panelsWith((body) => { body['advancement']['nextLevel'] = null; body['advancement']['maxLevel'] = null; });
    expect([top.advancement!.nextLevel, top.advancement!.maxLevel]).toEqual([null, null]);
  });

  it.each<[string, (body: Record<string, any>) => void]>([
    ['an unknown refusal', (body) => { body['advancement']['choices'][0]['refusal'] = 'TOO_YOUNG'; }],
    ['an unknown kind of growth', (body) => { body['advancement']['choices'][0]['kind'] = 'talent'; }],
    ['a negative price', (body) => { body['advancement']['choices'][1]['trainingCost'] = -1; }],
    ['a prerequisite without its state', (body) => { delete body['advancement']['choices'][3]['needs'][0]['met']; }],
    ['growth sent as null', (body) => { body['advancement'] = null; }],
    ['a lot without a fight', (body) => { body['loot'][0]['encounterId'] = 'trail-ambush'; }],
    ['loot that is not a list', (body) => { body['loot'] = {}; }],
  ])('refuses %s', /** One broken field rejects the whole body. */ (_name, change) => {
    expect(() => panelsWith(change)).toThrow(CampaignProtocolError);
  });
});

describe('Player decisions', /** Only what the panels list as possible can become a command. */ () => {
  it('lists the choices that can be bought, then the lots', /** Engine order is kept; a refused choice is no decision. */ () => {
    expect(playerChoices(panelsWith()).map((entry) => entry.key)).toEqual(['advance:skill:fieldwork', 'advance:ability:rally', `loot:${OP2}:raider-coins`]);
    expect(playerChoices(null)).toEqual([]);
    expect(playerChoices(parsePlayPanels(panelsBody(), ADVENTURE, CAMPAIGN))).toEqual([]);
  });

  it('builds the closed payload and never names a price, an item or a quantity', /** The engine decides those. */ () => {
    const panels = panelsWith();
    expect(resolvePlayerChoice(panels, SKILL)).toEqual({ ok: true, command: { commandType: 'ADVANCE_CHARACTER', payload: { kind: 'skill', id: 'fieldwork' } } });
    expect(resolvePlayerChoice(panels, LOT)).toEqual({ ok: true, command: { commandType: 'CLAIM_LOOT', payload: { encounterId: OP2, lotId: 'raider-coins' } } });
  });

  it('refuses everything the panels do not offer', /** A name is not a permission. */ () => {
    const panels = panelsWith();
    const refused = { ok: false, refusal: 'NOT_LISTED' };
    for (const choice of [{ kind: 'advance', part: 'skill', id: 'lore' }, { kind: 'advance', part: 'attribute', id: 'might' },
      { kind: 'advance', part: 'ability', id: 'surge' }, { kind: 'advance', part: 'ability', id: 'fieldwork' }, { kind: 'advance', part: 'skill', id: 'nothing' },
      { kind: 'loot', encounterId: OP2, lotId: 'other' }, { kind: 'loot', encounterId: ADVENTURE, lotId: 'raider-coins' }] satisfies PlayerChoice[]) {
      expect(resolvePlayerChoice(panels, choice), playerChoiceKey(choice)).toEqual(refused);
    }
    expect(resolvePlayerChoice(null, SKILL)).toEqual(refused);
  });

  it('gives a decision a key no other kind of command can have', /** A lost reply never lends its identity to another command. */ () => {
    const others = [choiceKey({ kind: 'end' }), choiceKey({ kind: 'strike', attackId: 'blade', targetId: 'sentry' }), entryKey({ templateId: 'skill', openingStrike: 'fieldwork' })];
    for (const key of [playerChoiceKey(SKILL), playerChoiceKey(LOT)]) for (const other of others) expect(key.split(':')[0]).not.toBe(other.split(':')[0]);
  });
});

describe('Growth and loot in the playthrough view', /** Review first, send only on confirmation. */ () => {
  let server: CampaignServer;
  beforeEach(/** Fresh server and router per test, outside a fight. */ () => {
    server = new CampaignServer();
    server.panelsBody = panelsBody({ growth: true, loot: true });
    TestBed.configureTestingModule({ providers: [provideRouter(routes), { provide: LIBRARY_FETCH, useValue: server.fetch },
      { provide: STORY_DRAFT_STORAGE, useValue: new MemoryStore() }, syncProvider(new MemoryStore())] });
  });
  afterEach(/** Destroying the fixture aborts the long-poll follower. */ () => TestBed.resetTestingModule());

  async function settle(harness: RouterTestingHarness, ready: () => boolean): Promise<void> {
    for (let attempt = 0; attempt < 80 && !ready(); attempt++) {
      await new Promise((accept) => setTimeout(accept, 0));
      await harness.fixture.whenStable();
    }
    expect(ready()).toBe(true);
  }
  async function open(ready = '[data-growth]'): Promise<{ harness: RouterTestingHarness; root: HTMLElement }> {
    const harness = await RouterTestingHarness.create();
    await harness.navigateByUrl(`/saved/${ADVENTURE}?playthrough=${CAMPAIGN}`);
    const root = harness.routeNativeElement as HTMLElement;
    await settle(harness, () => root.querySelector(ready) !== null && root.querySelector('[data-panels]') !== null);
    return { harness, root };
  }
  const text = (root: HTMLElement, selector: string) => (root.querySelector(selector)?.textContent ?? '').replace(/\s+/g, ' ').trim();
  async function press(harness: RouterTestingHarness, root: HTMLElement, selector: string): Promise<void> {
    (root.querySelector(selector) as HTMLButtonElement).click();
    await new Promise((accept) => setTimeout(accept, 0));
    harness.fixture.detectChanges();
    await harness.fixture.whenStable();
  }

  it('sends one choice after confirmation and retries a lost reply with the same identity', /** Points are never spent twice. */ async () => {
    let lost = true;
    const committed = server.commandReply;
    server.commandReply = () => {
      if (lost) throw new TypeError('network');
      const after = JSON.parse(JSON.stringify(panelsBody({ growth: true }))) as Record<string, any>;
      Object.assign(after['scope'], { stateRevision: 3 });
      after['advancement']['trainingPoints'] = 0;
      server.panelsBody = after;
      return committed();
    };
    const { harness, root } = await open();
    await press(harness, root, '[data-choose="advance:skill:fieldwork"]');
    expect(server.commands).toEqual([]);
    await press(harness, root, '[data-choice-confirm]');
    await settle(harness, () => root.querySelector('[data-choice-problem]') !== null);
    expect(text(root, '[data-choice-problem]')).toBe('The reply was lost. If you repeat the action, it is played at most once.');
    const first = server.commands[0].body;
    expect(Object.keys(first).sort()).toEqual(['commandType', 'expectedRevision', 'payload', 'requestId']);
    expect([first['commandType'], first['expectedRevision'], first['payload']]).toEqual(['ADVANCE_CHARACTER', 2, { kind: 'skill', id: 'fieldwork' }]);
    lost = false;
    await press(harness, root, '[data-choice-confirm]');
    await settle(harness, () => text(root, '[data-growth-points]').includes('0 training'));
    expect(server.commands).toHaveLength(2);
    expect(server.commands[1].body).toEqual(first);
    // The newer revision ends the review, so the same press cannot be confirmed once more.
    expect(root.querySelector('[data-choice-review]')).toBeNull();
    expect(root.querySelector('[data-choice-problem]')).toBeNull();
  });

  it('takes a lot whole after confirmation', /** The payload names the lot alone. */ async () => {
    const { harness, root } = await open('[data-loot]');
    await press(harness, root, `[data-choose="loot:${OP2}:raider-coins"]`);
    await press(harness, root, '[data-choice-confirm]');
    await settle(harness, () => server.commands.length === 1);
    expect([server.commands[0].body['commandType'], server.commands[0].body['payload']]).toEqual(['CLAIM_LOOT', { encounterId: OP2, lotId: 'raider-coins' }]);
  });

  it('tells a refusal in its own section and uses a new identity for the next try', /** A refusal is final for its request. */ async () => {
    server.commandReply = () => json({ code: 'COMMAND_ADVANCEMENT_UNAVAILABLE' }, 422);
    const { harness, root } = await open();
    await press(harness, root, '[data-choose="advance:ability:rally"]');
    await press(harness, root, '[data-choice-confirm]');
    await settle(harness, () => root.querySelector('[data-choice-problem]') !== null);
    expect(text(root, '[data-choice-problem]')).toBe('That growth choice is not available now. Nothing was changed.');
    expect(root.querySelectorAll('[role="alert"]')).toHaveLength(1);
    await press(harness, root, '[data-choice-confirm]');
    await settle(harness, () => server.commands.length === 2 && root.querySelector('[data-choice-problem]') !== null);
    expect(server.commands[1].body['requestId']).not.toBe(server.commands[0].body['requestId']);
    // Backing out forgets the refusal.
    await press(harness, root, '[data-choice-cancel]');
    expect(root.querySelector('[data-choice-problem]')).toBeNull();
  });

  it.each<[string, () => void]>([
    ['a fight', () => { server.resumeBody = resumeCard({ fight: true }); server.encounterBody = encounterBody(); }],
    ['a pause', () => { server.resumeBody = resumeCard({ paused: true }); }],
  ])('keeps the lists readable and offers nothing to press during %s', /** The engine would refuse both commands. */ async (_name, prepare) => {
    prepare();
    const { root } = await open('[data-growth-locked]');
    expect(text(root, '[data-decision="advance:skill:fieldwork"]')).toContain('from 2 to 3');
    expect(root.querySelector('[data-choose]')).toBeNull();
    expect(server.commands).toEqual([]);
  });

  it('shows neither section when the adventure declares nothing', /** Other packs look as before. */ async () => {
    server.panelsBody = panelsBody();
    const { root } = await open('[data-sheet]');
    expect(root.querySelector('[data-growth], [data-loot], [data-choice-problem]')).toBeNull();
  });
});
