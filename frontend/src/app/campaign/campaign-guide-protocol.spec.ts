/** Replies of the in-game help (P15.3-B.4): exact shapes, one playthrough only, and nothing hidden or unknown let through. */
import { describe, expect, it } from 'vitest';
import { parseGuideReply, parseGuideView } from './campaign-guide-protocol';
import { CampaignProtocolError } from './campaign-protocol';
import { ADVENTURE, CAMPAIGN, guideBody, guideReply } from './fixtures';

const FOREIGN = { adventureId: ADVENTURE, campaignId: '00000000-0000-4000-8000-0000000000ff', stateRevision: 2 };
const TOPIC = { id: 'topic:time', title: 'Time', text: 'Time passes only when you act.' };
const MATCH = { ...TOPIC, kind: 'topic' };
const ANSWER = { text: 'Waiting lets time pass.', uncertain: false, sources: [{ id: 'topic:time', label: 'Time' }],
  suggestions: [{ id: 'wait', label: 'Wait' }] };

describe('In-game help replies', /** Everything the server sends is checked before the page shows it. */ () => {
  it('reads the section and a written answer', /** Values are carried exactly as sent. */ () => {
    expect(parseGuideView(guideBody(), ADVENTURE, CAMPAIGN)).toEqual({ locale: 'en', mode: 'help', answers: 'disabled',
      topics: [TOPIC, { id: 'topic:quests', title: 'Quests', text: 'The journal lists your open quests.' }] });
    expect(parseGuideView(guideBody({ mode: 'off', topics: [] }), ADVENTURE, CAMPAIGN).mode).toBe('off');
    expect(parseGuideReply(guideReply({ outcome: 'answered', answer: ANSWER, matches: [MATCH] }), ADVENTURE, CAMPAIGN))
      .toEqual({ outcome: 'answered', answer: ANSWER, matches: [MATCH] });
    expect(parseGuideReply(guideReply({ outcome: 'busy' }), ADVENTURE, CAMPAIGN)).toEqual({ outcome: 'busy', answer: null, matches: [] });
  });

  it.each<[string, unknown]>([
    ['another playthrough', guideBody({ scope: FOREIGN })],
    ['a scope without a revision', guideBody({ scope: { adventureId: ADVENTURE, campaignId: CAMPAIGN } })],
    ['an unknown mode', guideBody({ mode: 'full' })],
    ['an unknown availability', guideBody({ answers: 'maybe' })],
    ['an unknown language', guideBody({ locale: 'fr' })],
    ['a topic with its search words', guideBody({ topics: [{ ...TOPIC, words: ['time'] }] })],
    ['an empty topic', guideBody({ topics: [{ ...TOPIC, text: ' ' }] })],
    ['a repeated topic', guideBody({ topics: [TOPIC, TOPIC] })],
    ['an overlong text', guideBody({ topics: [{ ...TOPIC, text: 'x'.repeat(1_001) }] })],
    ['an extra top-level field', guideBody({ slot: 'standard' })],
    ['something that is not an object', [guideBody()]],
  ])('refuses a section with %s', /** One broken field rejects the whole section. */ (_name, body) => {
    expect(() => parseGuideView(body, ADVENTURE, CAMPAIGN)).toThrow(CampaignProtocolError);
  });

  it.each<[string, unknown]>([
    ['another playthrough', guideReply({ scope: FOREIGN })],
    ['an unknown outcome', guideReply({ outcome: 'failed' })],
    ['an outcome that promises a missing answer', guideReply({ outcome: 'answered' })],
    ['an answer the outcome does not announce', guideReply({ outcome: 'help', answer: ANSWER })],
    ['a suggestion that carries a command', guideReply({ outcome: 'answered', answer: { ...ANSWER, suggestions: [{ id: 'wait', label: 'Wait', command: {} }] } })],
    ['an uncertain mark that is not a boolean', guideReply({ outcome: 'answered', answer: { ...ANSWER, uncertain: 'no' } })],
    ['an unknown kind of entry', guideReply({ matches: [{ ...MATCH, kind: 'secret' }] })],
    ['too many entries', guideReply({ matches: Array.from({ length: 17 }, (_value, index) => ({ ...MATCH, id: `topic:${index}` })) })],
    ['a missing list of entries', { scope: { adventureId: ADVENTURE, campaignId: CAMPAIGN, stateRevision: 2 }, outcome: 'help', answer: null }],
  ])('refuses a reply with %s', /** One broken field rejects the whole reply. */ (_name, body) => {
    expect(() => parseGuideReply(body, ADVENTURE, CAMPAIGN)).toThrow(CampaignProtocolError);
  });
});
