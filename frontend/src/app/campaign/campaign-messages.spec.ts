/** Localized error/receipt wording: closed code allowlists, generic fallback and locale-neutral mechanics. */
import { describe, expect, it } from 'vitest';
import { OPERATION_STATUSES, parseReceipt, TACTIC_NOTICES } from './campaign-protocol';
import { campaignErrorMessage, commandTypeLabel, fallbackNotice, narrationReasonMessage, operationStatusMessage, receiptLines, streamResetMessage } from './campaign-messages';
import { receipt } from './fixtures';

/** Public codes every campaign controller can answer; the repository check keeps this list complete. */
const KNOWN = ['LOCAL_ADMISSION_DENIED', 'COMMAND_INPUT_MALFORMED', 'COMMAND_BODY_TOO_LARGE', 'COMMAND_SCOPE_UNAVAILABLE',
  'COMMAND_REQUEST_CONFLICT', 'COMMAND_STALE_REVISION', 'COMMAND_CAMPAIGN_BUSY', 'COMMAND_ADMISSION_LIMIT', 'COMMAND_INVALID',
  'COMMAND_MODE_ILLEGAL', 'COMMAND_DECISION_UNAVAILABLE', 'COMMAND_ACTOR_UNAVAILABLE', 'COMMAND_DESTINATION_UNAVAILABLE',
  'COMMAND_ABILITY_UNAVAILABLE', 'COMMAND_PREREQUISITE_UNMET', 'COMMAND_TARGET_ILLEGAL', 'COMMAND_RESOURCE_INSUFFICIENT',
  'COMMAND_CONTENT_UNAVAILABLE', 'COMMAND_EFFECT_UNSUPPORTED', 'COMMAND_ITEM_UNAVAILABLE', 'COMMAND_EQUIPMENT_ILLEGAL',
  'COMMAND_QUANTITY_ILLEGAL', 'COMMAND_TRADE_REFUSED', 'COMMAND_QUEST_UNAVAILABLE', 'COMMAND_TIME_ILLEGAL', 'COMMAND_REST_UNAVAILABLE', 'COMMAND_ACTIVITY_UNAVAILABLE', 'COMMAND_ACTIVITY_CLOSED', 'COMMAND_MEETING_UNAVAILABLE',
  'COMMAND_MOMENT_UNAVAILABLE', 'COMMAND_CONTEST_UNAVAILABLE',
  'COMMAND_ENCOUNTER_UNAVAILABLE',
  'COMMAND_TURN_UNAVAILABLE', 'COMMAND_ACTION_POINTS_INSUFFICIENT', 'COMMAND_ZONE_UNAVAILABLE', 'COMMAND_SPEECH_LIMIT_REACHED',
  'COMMAND_INTERACTION_UNAVAILABLE', 'COMMAND_ATTACK_UNAVAILABLE', 'COMMAND_GUARD_UNAVAILABLE', 'COMMAND_REACTION_UNAVAILABLE', 'COMMAND_ACTION_PREVENTED', 'COMMAND_OFFER_UNAVAILABLE', 'COMMAND_ADVANCEMENT_UNAVAILABLE', 'COMMAND_LOOT_UNAVAILABLE',
  'COMMAND_INTERPRETATION_UNKNOWN', 'COMMAND_STORAGE_UNAVAILABLE', 'CAMPAIGN_SCOPE_UNAVAILABLE',
  'CAMPAIGN_READ_INPUT_INVALID', 'CAMPAIGN_READ_STORAGE_UNAVAILABLE', 'CAMPAIGN_READ_CONTENT_UNAVAILABLE', 'BOOK_PAGE_UNAVAILABLE', 'BOOK_MARK_CHANGED', 'BOOK_NOTES_FULL', 'STREAM_CAPACITY_EXCEEDED',
  'LOCAL_OWNER_UNCONFIGURED'];

describe('Campaign messages', /** Register localized wording checks. */ () => {
  it('gives every known code a specific sentence and unknown or hostile codes the generic one', /** Server text never becomes UI text. */ () => {
    const generic = campaignErrorMessage(null);
    for (const code of KNOWN) {
      const message = campaignErrorMessage(code);
      expect(message, code).not.toBe(generic);
      expect(message).not.toContain('COMMAND_');
    }
    for (const code of ['NOPE', '__proto__', 'constructor', 'toString', '<script>']) expect(campaignErrorMessage(code)).toBe(generic);
  });

  it('describes every status, narration reason, reset reason and command type', /** No enum value may render empty. */ () => {
    for (const status of OPERATION_STATUSES) expect(operationStatusMessage(status).length).toBeGreaterThan(3);
    for (const reason of ['NARRATION_UNAVAILABLE', 'NARRATION_CANCELLED', 'NARRATION_FAILED', 'GENERATION_RETIRED', 'NARRATION_INTERRUPTED']) {
      expect(narrationReasonMessage(reason)).toContain('saved result');
    }
    for (const reason of ['CURSOR_EXPIRED', 'CURSOR_UNKNOWN', 'GENERATION_CHANGED']) expect(streamResetMessage(reason).length).toBeGreaterThan(10);
    expect(commandTypeLabel('MOVE')).toBe('Move');
    // Item commands (P10.2) have their own plain labels; unknown types stay literal.
    expect(['USE_ITEM', 'EQUIP_ITEM', 'UNEQUIP_ITEM', 'TRANSFER_ITEM', 'TRADE_ITEMS'].map(commandTypeLabel))
      .toEqual(['Use an item', 'Equip an item', 'Take off an item', 'Give an item', 'Trade items']);
    // Quest commands (P10.3) have plain labels of their own.
    expect(['ACCEPT_QUEST', 'SUSPEND_QUEST', 'RESUME_QUEST'].map(commandTypeLabel))
      .toEqual(['Accept a quest', 'Set a quest aside', 'Resume a quest']);
    // Decisions between fights (P13.6-G).
    expect(['ADVANCE_CHARACTER', 'CLAIM_LOOT'].map(commandTypeLabel)).toEqual(['Improve your character', 'Take items left behind']);
    expect(['KEEP_PROMISE', 'RELEASE_PROMISE'].map(commandTypeLabel)).toEqual(['Keep a promise', 'End a promise by agreement']);
    expect(['ASK_ROMANCE', 'END_ROMANCE'].map(commandTypeLabel)).toEqual(['Ask about a romance', 'End a romance']);
    expect(commandTypeLabel('ARRANGE_MEETING')).toBe('Ask someone to meet you');
    expect(commandTypeLabel('CHOOSE_MOMENT')).toBe('Make a decision');
    expect(commandTypeLabel('CUSTOM_THING')).toBe('CUSTOM_THING');
    expect(fallbackNotice('it')).toContain('Italian');
    expect(fallbackNotice('en')).toContain('English');
  });

  it('formats the same committed mechanics for each locale without changing the values', /** EN and IT receipts carry identical numbers. */ () => {
    const value = parseReceipt({ ...receipt(1234), resources: [{ resourceKey: 'vigor', before: 1234567, after: -8 }] });
    const en = receiptLines(value, 'en');
    const it = receiptLines(value, 'it');
    expect(en).toHaveLength(it.length);
    expect(en.join('|')).toContain('1,234,567');
    expect(it.join('|')).toContain('1.234.567');
    const digits = (lines: string[]) => lines.join(' ').replace(/[.,]/g, '').match(/-?\d+/g);
    expect(digits(en)).toEqual(digits(it));
    expect(en.some((line) => line.includes('vigor'))).toBe(true);
    expect(en.some((line) => line.includes('succeeded'))).toBe(true);
  });

  it('tells what an action changed in the growth of the character and what it obtained', /** P13.6-G: only what happened has a sentence. */ () => {
    const plain = parseReceipt(receipt(2));
    expect(['advancement', 'items'].filter((member) => member in plain)).toEqual([]);
    const added = (extra: Record<string, unknown>) => {
      const before = receiptLines(plain, 'en');
      return receiptLines(parseReceipt({ ...receipt(2), ...extra }), 'en').filter((line) => !before.includes(line));
    };
    const growth = { gained: 1200, experience: 1400, fromLevel: 4, level: 5, trainingPoints: 3, attributePoints: 1, changes: [] };
    expect(added({ advancement: growth })).toEqual(['Experience gained: 1,200 (total 1,400).', 'You reached level 5.', 'Points to spend: 3 training, 1 attribute.']);
    // Experience without a new level leaves the points alone, so nothing is said about them.
    expect(added({ advancement: { ...growth, fromLevel: 5 } })).toEqual(['Experience gained: 1,200 (total 1,400).']);
    expect(added({ advancement: { ...growth, gained: 0, fromLevel: 5, trainingPoints: 0, changes: [{ kind: 'skill', id: 'fieldwork', from: 2, to: 3 }] } }))
      .toEqual(['Improved fieldwork: 2 → 3.', 'Points to spend: 0 training, 1 attribute.']);
    expect(added({ advancement: { ...growth, gained: 0, fromLevel: 5, changes: [{ kind: 'ability', id: 'rally', from: 0, to: 1 }] } })[0]).toBe('Learned: rally.');
    // Every kind of item line has its sentence, in the order it happened (P17.1-D.5); a kind of a newer server stays silent.
    const items = ['CREATED', 'RECEIVED', 'GIVEN', 'CONSUMED', 'LATER', 'LOST', 'EQUIPPED', 'UNEQUIPPED']
      .map((kind) => ({ kind, definitionId: 'coin', itemInstanceId: 'x', quantity: 1200 }));
    expect(added({ items })).toEqual(['Obtained: 1,200 × coin.', 'Received: 1,200 × coin.', 'Given: 1,200 × coin.', 'Used up: 1,200 × coin.',
      'Taken from you: 1,200 × coin.', 'Equipped: coin.', 'Taken off: coin.']);
    expect(added({ items: [items[4]] })).toEqual([]);
    for (const broken of [{ advancement: null }, { advancement: { ...growth, level: -1 } }, { advancement: { ...growth, changes: [{ kind: 'talent', id: 'x', from: 0, to: 1 }] } },
      { items: [{ kind: 'CREATED', definitionId: 'coin' }] }, { items: {} }]) {
      expect(() => parseReceipt({ ...receipt(2), ...broken }), JSON.stringify(broken)).toThrow();
    }
  });

  it('tells how an attempt went with the dice that decided it', /** P22.12-A: a result the dice do not lead to is refused. */ () => {
    const plain = parseReceipt(receipt(2));
    expect('attempt' in plain).toBe(false);
    const told = (attempt: unknown, locale = 'en') => {
      const before = receiptLines(plain, locale);
      return receiptLines(parseReceipt({ ...receipt(2), attempt }), locale).filter((line) => !before.includes(line));
    };
    expect(told({ success: true, dice: [7, 5], bonus: 4, score: 12 })).toEqual(['The attempt succeeded: dice 7 + 5, bonus +4, total 16 against 12.']);
    expect(told({ success: false, dice: [2, 5], bonus: 0, score: 12 })).toEqual(['The attempt did not succeed: dice 2 + 5, bonus 0, total 7 against 12.']);
    expect(told({ success: true, dice: [], bonus: 6, score: 8 })).toEqual(['The attempt could not go wrong, so it took no roll to succeed.']);
    for (const broken of [null, {}, { success: false, dice: [7, 5], bonus: 4, score: 12 }, { success: true, dice: [2, 5], bonus: 0, score: 12 },
      { success: false, dice: [], bonus: 0, score: 12 }, { success: true, dice: [10], bonus: 4, score: 12 }, { success: true, dice: [7, 11], bonus: 4, score: 12 },
      { success: true, dice: [7, 5, 1], bonus: 4, score: 12 }, { success: 'yes', dice: [7, 5], bonus: 4, score: 12 }]) {
      expect(() => parseReceipt({ ...receipt(2), attempt: broken }), JSON.stringify(broken)).toThrow();
    }
  });

  it('tells how a contest stands and how it ended', /** P22.12-B: a result the figures do not lead to is refused. */ () => {
    const plain = parseReceipt(receipt(2));
    expect('contest' in plain).toBe(false);
    const open = { gained: 1, pressed: 0, goal: 1, goalMax: 4, pressure: 2, pressureMax: 3, result: null, againAfterDays: null };
    const lost = { ...open, gained: 0, pressed: 1, pressure: 3, result: 'lost', againAfterDays: 2 };
    const told = (contest: unknown) => {
      const before = receiptLines(plain, 'en');
      return receiptLines(parseReceipt({ ...receipt(2), contest }), 'en').filter((line) => !before.includes(line));
    };
    expect(told(open)).toEqual(['Progress: 1 of 4. Strain: 2 of 3.']);
    expect(told({ ...open, goal: 4, result: 'won' })).toEqual(['Progress: 4 of 4. Strain: 2 of 3.', 'You won them over.']);
    expect(told(lost)).toEqual(['Progress: 1 of 4. Strain: 3 of 3.', 'You did not win them over. You can try again in 2 days.']);
    expect(told({ ...lost, againAfterDays: 1 })[1]).toBe('You did not win them over. You can try again tomorrow.');
    for (const broken of [null, {}, { ...open, result: 'won' }, { ...open, goal: 4 }, { ...open, goal: 5, result: 'won' }, { ...lost, result: 'won' }, { ...lost, pressure: 4 },
      { ...lost, againAfterDays: null }, { ...lost, againAfterDays: 0 }, { ...open, againAfterDays: 2 }, { ...open, goal: -1 }, { ...open, result: 'open' }]) {
      expect(() => parseReceipt({ ...receipt(2), contest: broken }), JSON.stringify(broken)).toThrow();
    }
    expect(commandTypeLabel('CONTEST_STEP')).toBe('Win someone over');
  });

  it('tells once that the standard tactic was played, and nothing for a code it does not know', /** P12.3-B.3: the code never reaches the page. */ () => {
    const plain = parseReceipt(receipt(2));
    expect('tacticNotice' in plain).toBe(false);
    const told = TACTIC_NOTICES.map((notice) => {
      const value = parseReceipt({ ...receipt(2), combat: { tactics: { notice } } });
      expect(value).toEqual({ ...plain, tacticNotice: notice });
      const lines = receiptLines(value, 'en');
      expect(lines).toHaveLength(receiptLines(plain, 'en').length + 1);
      return lines.find((line) => line.includes('standard tactic'));
    });
    expect(new Set(told).size).toBe(TACTIC_NOTICES.length);
    for (const line of told) expect(line).not.toContain('tactic-fallback');
    for (const combat of [null, 'x', [], {}, { tactics: null }, { tactics: [] }, { tactics: { notice: 'tactic-fallback.newer' } },
      { tactics: { notice: 7 } }, JSON.parse('{"tactics":{"__proto__":{"notice":"tactic-fallback.invalid"}}}')]) {
      expect(parseReceipt({ ...receipt(2), combat }), JSON.stringify(combat)).toEqual(plain);
    }
  });
});
