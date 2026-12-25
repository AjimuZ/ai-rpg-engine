/** The growth and items section alone (P13.6-G): what it shows, what a press does and when a review ends. */
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { afterEach, describe, expect, it } from 'vitest';
import { parsePlayPanels, PlayPanels } from './campaign-protocol';
import { ADVENTURE, CAMPAIGN, OP2, panelsBody } from './fixtures';
import { PlayerChoice } from './player-choices';
import { PlayerChoicesPanel } from './player-choices-panel';

function panelsWith(change: (body: Record<string, any>) => void = () => undefined): PlayPanels {
  const body = JSON.parse(JSON.stringify(panelsBody({ growth: true, loot: true }))) as Record<string, any>;
  change(body);
  return parsePlayPanels(body, ADVENTURE, CAMPAIGN);
}

/** Render the section with its inputs and record what it emits. */
function render(panels: PlayPanels | null = panelsWith()) {
  const fixture: ComponentFixture<PlayerChoicesPanel> = TestBed.createComponent(PlayerChoicesPanel);
  const confirmed: PlayerChoice[] = [];
  let dismissed = 0;
  fixture.componentInstance.confirmed.subscribe((choice) => confirmed.push(choice));
  fixture.componentInstance.dismissed.subscribe(() => { dismissed++; });
  const set = (inputs: Partial<{ panels: PlayPanels | null; locked: boolean; sending: boolean; problem: string | null }>) => {
    for (const [name, value] of Object.entries(inputs)) fixture.componentRef.setInput(name, value);
    fixture.detectChanges();
  };
  set({ panels });
  const root = fixture.nativeElement as HTMLElement;
  const text = (selector: string) => (root.querySelector(selector)?.textContent ?? '').replace(/\s+/g, ' ').trim();
  const press = (selector: string) => { (root.querySelector(selector) as HTMLButtonElement).click(); fixture.detectChanges(); };
  return { root, set, text, press, confirmed, dismissals: () => dismissed };
}
const SKILL = '[data-choose="advance:skill:fieldwork"]';

describe('Growth and items section', /** Every number and refusal is the engine's. */ () => {
  afterEach(/** Each test renders its own section. */ () => TestBed.resetTestingModule());

  it('shows the level, the points and every choice with its price', /** Words, never codes or colour alone. */ () => {
    const { root, text } = render();
    expect(text('[data-growth-level]')).toBe('Level 5 · 1,250 experience points; level 6 at 1,500');
    expect(text('[data-growth-points]')).toBe('Points to spend: 3 training, 0 attribute');
    expect([...root.querySelectorAll('summary')].map((summary) => summary.textContent!.trim()))
      .toEqual(['Attributes · available now: 0', 'Skills · available now: 1', 'Abilities · available now: 1']);
    expect([...root.querySelectorAll('details')].map((group) => group.open)).toEqual([false, true, true]);
    expect(text('[data-decision="advance:skill:fieldwork"] p')).toBe('Trailcraft · from 2 to 3 · training points needed: 3');
    expect(text('[data-decision="advance:attribute:might"] p')).toBe('Might · from 2 to 3 · attribute points needed: 1');
    // Learning an ability has a price and no step.
    expect(text('[data-decision="advance:ability:rally"] p')).toBe('Rally · training points needed: 2');
    expect(text('[data-decision="advance:ability:rally"] [data-need="fieldwork"]')).toBe('Trailcraft · rank 2, reached');
    expect(text('[data-decision="advance:ability:surge"] [data-need="fieldwork"]')).toBe('Trailcraft · rank 4, not reached yet');
    expect(text('[data-decision="advance:ability:surge"] [data-need="rally"]')).toBe('Rally · not learned yet');
  });

  it('gives a refused choice a reason and no button', /** A refusal is not a disabled control without words. */ () => {
    const { root, text } = render();
    expect(text('[data-decision="advance:attribute:might"] [data-refusal]')).toBe('You have no attribute point to spend.');
    expect(text('[data-decision="advance:skill:lore"] [data-refusal]')).toBe('This skill cannot rise further at your level.');
    expect(text('[data-decision="advance:ability:surge"] [data-refusal]')).toBe('You do not meet the requirements yet.');
    expect([...root.querySelectorAll('[data-choose]')].map((button) => button.getAttribute('data-choose')))
      .toEqual(['advance:skill:fieldwork', 'advance:ability:rally', `loot:${OP2}:raider-coins`]);
    expect(root.textContent).not.toMatch(/RANK_CAP|NO_ATTRIBUTE_POINT|PREREQUISITE_MISSING/);
  });

  it('says so at the highest level and when nothing is left to improve', /** Neither state looks like a missing list. */ () => {
    const { text } = render(panelsWith((body) => { Object.assign(body['advancement'], { nextLevel: null, choices: [] }); }));
    expect(text('[data-growth-level]')).toBe('Level 5 · 1,250 experience points; this is the highest level of this adventure');
    expect(text('[data-growth-none]')).toBe('There is nothing left to improve.');
  });

  it('names each button with its subject and tags the language of every name', /** Three buttons say "Raise" or "Take" on screen. */ () => {
    const { root } = render();
    const button = root.querySelector(SKILL)!;
    const named = button.getAttribute('aria-labelledby')!.split(' ').map((id) => root.querySelector(`#${id}`)!.textContent!.trim());
    expect(named).toEqual(['Raise', 'Trailcraft']);
    expect(root.querySelector('#growth-skill-0-name')!.getAttribute('lang')).toBe('it');
    // A definition without a public name shows its identifier, which has no language.
    const lore = root.querySelector('#growth-skill-1-name')!;
    expect([lore.textContent!.trim(), lore.hasAttribute('lang')]).toEqual(['lore', false]);
  });

  it('shows what an opponent left and takes it whole', /** The quantity is shown, never chosen. */ () => {
    const { root, text, press, confirmed } = render();
    const row = `[data-decision="loot:${OP2}:raider-coins"]`;
    expect(text(`${row} p`)).toBe('Coin × 1,200');
    expect(text(`${row} [data-holder]`)).toBe('Carried by: Raider');
    press(`${row} [data-choose]`);
    expect(text('[data-choice-review-action]')).toBe('Take: Coin × 1,200');
    expect(root.querySelector(`${row} [data-choice-review]`)).not.toBeNull();
    press('[data-choice-confirm]');
    expect(confirmed).toEqual([{ kind: 'loot', encounterId: OP2, lotId: 'raider-coins' }]);
  });

  it('confirms only from the review, once per press', /** Choosing sends nothing. */ () => {
    const { root, text, press, confirmed, dismissals } = render();
    press(SKILL);
    expect([confirmed.length, dismissals()]).toEqual([0, 1]);
    expect(root.querySelector(SKILL)!.getAttribute('aria-pressed')).toBe('true');
    expect(text('[data-choice-review-action]')).toBe('Raise: Trailcraft · from 2 to 3 · training points needed: 3');
    // Another choice replaces the review instead of adding one.
    press('[data-choose="advance:ability:rally"]');
    expect(root.querySelectorAll('[data-choice-review]')).toHaveLength(1);
    press('[data-choice-confirm]');
    expect(confirmed).toEqual([{ kind: 'advance', part: 'ability', id: 'rally' }]);
    press('[data-choice-cancel]');
    expect(root.querySelector('[data-choice-review]')).toBeNull();
    expect(confirmed).toHaveLength(1);
  });

  it('drops a review at a newer revision, in a fight or a pause, and when the choice is gone', /** A stale review never lingers. */ () => {
    const { root, set, press } = render();
    const shown = () => root.querySelector('[data-choice-review]') !== null;
    press(SKILL);
    expect(shown()).toBe(true);
    set({ panels: panelsWith((body) => { body['scope']['stateRevision'] = 3; }) });
    expect(shown()).toBe(false);
    press(SKILL);
    set({ locked: true });
    expect([shown(), root.querySelector('[data-choose]')]).toEqual([false, null]);
    set({ locked: false, panels: panelsWith((body) => { body['scope']['stateRevision'] = 3; body['advancement']['choices'][1]['refusal'] = 'NOT_ENOUGH_TRAINING'; }) });
    expect(shown()).toBe(false);
  });

  it('disables every control while a command is on its way and shows a refusal once', /** No second send, no code. */ () => {
    const { root, set, text, press, confirmed } = render();
    press(SKILL);
    set({ sending: true });
    expect([...root.querySelectorAll('button')].every((button) => button.disabled)).toBe(true);
    expect(text('[data-choice-sending]')).toBe('Sending…');
    set({ sending: false, problem: 'NOT_LISTED' });
    expect(root.querySelectorAll('[data-choice-problem]')).toHaveLength(1);
    expect(text('[data-choice-review] [data-choice-problem]')).toBe('That action is not available now. Nothing changed.');
    // Without a review the sentence stays readable on its own.
    set({ panels: panelsWith((body) => { body['scope']['stateRevision'] = 3; }), problem: 'COMMAND_STALE_REVISION' });
    expect(root.querySelectorAll('[data-choice-problem]')).toHaveLength(1);
    expect(text('[data-choice-problem]')).toContain('The world has changed');
    expect(confirmed).toEqual([]);
  });

  it('keeps the lists and removes every button while play is locked', /** Reading is always possible. */ () => {
    const { root, set, text } = render();
    set({ locked: true });
    expect(text('[data-growth-locked]')).toBe('You can do this again when nothing is blocking the story, for example after the fight.');
    expect(root.querySelector('[data-loot-locked]')).not.toBeNull();
    expect(root.querySelectorAll('[data-decision]')).toHaveLength(6);
    expect(root.querySelector('button')).toBeNull();
    expect(root.querySelector('summary')!.textContent!.trim()).toBe('Attributes');
  });

  it('renders nothing without panels or without declared growth and items', /** Other adventures look as before. */ () => {
    const { root, set } = render(null);
    expect(root.textContent!.trim()).toBe('');
    set({ panels: parsePlayPanels(panelsBody(), ADVENTURE, CAMPAIGN) });
    expect(root.textContent!.trim()).toBe('');
  });
});
