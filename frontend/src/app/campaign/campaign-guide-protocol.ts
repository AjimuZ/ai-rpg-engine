/**
 * Wire contract of the in-game help (P15.3-B, docs/13): strict parsing of `GET /api/v1/campaigns/{id}/guide` and of the reply to a
 * `POST` on the same path. A reply for another playthrough, an unknown value, or a missing or extra field is refused whole, so
 * nothing the server did not promise reaches the screen. All text is plain text of the playthrough's narrative language.
 */
import { CampaignProtocolError } from './campaign-protocol';

/** What the owner's setting offers: nothing, the built-in help, or the help with written answers. */
export const GUIDE_MODES = ['off', 'help', 'ai'] as const;
export type GuideMode = (typeof GUIDE_MODES)[number];
/** Whether a question can get a written answer now. */
export const GUIDE_ANSWERS = ['enabled', 'disabled', 'unavailable'] as const;
export type GuideAnswers = (typeof GUIDE_ANSWERS)[number];
/** What a question got: a written answer, only the matching entries, or those because another question is being answered. */
export const GUIDE_OUTCOMES = ['answered', 'help', 'busy'] as const;
export type GuideOutcome = (typeof GUIDE_OUTCOMES)[number];
/** Longest question the server accepts, after surrounding space is removed. */
export const MAX_QUESTION = 300;

/** One built-in topic. */
export interface GuideTopic { readonly id: string; readonly title: string; readonly text: string }
/** One entry that shares words with the question: how the game works, or something the player's own panels show. */
export interface GuideMatch extends GuideTopic { readonly kind: 'topic' | 'knowledge' }
/** Something an answer names: an entry it rests on, or an action the page already offers. */
export interface GuideSource { readonly id: string; readonly label: string }
/** A written answer. Naming a suggestion has submitted nothing. */
export interface GuideAnswer {
  readonly text: string;
  readonly uncertain: boolean;
  readonly sources: readonly GuideSource[];
  readonly suggestions: readonly GuideSource[];
}

/** What the help section shows before any question. */
export interface GuideView {
  readonly locale: 'en' | 'it';
  readonly mode: GuideMode;
  readonly answers: GuideAnswers;
  readonly topics: readonly GuideTopic[];
}
/** The reply to one question; `answer` is present exactly when the outcome is `answered`. */
export interface GuideReply { readonly outcome: GuideOutcome; readonly answer: GuideAnswer | null; readonly matches: readonly GuideMatch[] }

/** Longest text the browser accepts; longer text is refused, never cut. The server keeps every text within 1,000 characters. */
const MAX_TEXT = 1_000;

function invalid(field: string): never { throw new CampaignProtocolError('invalid', `Invalid guide field: ${field}`); }

/** An object with exactly the named keys, so a field the server adds (or a hidden one) is refused instead of shown. */
function exact(value: unknown, keys: readonly string[], field: string): Record<string, unknown> {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) invalid(field);
  if (Object.keys(value as object).sort().join(',') !== [...keys].sort().join(',')) invalid(field);
  return value as Record<string, unknown>;
}

function choice<T extends string>(value: unknown, allowed: readonly T[], field: string): T {
  return typeof value === 'string' && (allowed as readonly string[]).includes(value) ? value as T : invalid(field);
}

function text(value: unknown, field: string): string {
  return typeof value === 'string' && value.trim() !== '' && value.length <= MAX_TEXT ? value : invalid(field);
}

/** A list whose entries have distinct identities, because the screen tracks them by identity. */
function entries<T extends { readonly id: string }>(value: unknown, most: number, read: (entry: unknown) => T, field: string): readonly T[] {
  if (!Array.isArray(value) || value.length > most) invalid(field);
  const list = (value as unknown[]).map(read);
  return new Set(list.map((entry) => entry.id)).size === list.length ? list : invalid(field);
}

/** Refuse a reply that belongs to another playthrough. */
function scope(value: unknown, adventureId: string, campaignId: string): void {
  const source = exact(value, ['adventureId', 'campaignId', 'stateRevision'], 'scope');
  const revision = source['stateRevision'];
  if (source['adventureId'] !== adventureId || source['campaignId'] !== campaignId
    || typeof revision !== 'number' || !Number.isSafeInteger(revision) || revision < 0) invalid('scope');
}

function named(value: unknown): GuideSource {
  const source = exact(value, ['id', 'label'], 'source');
  return { id: text(source['id'], 'id'), label: text(source['label'], 'label') };
}

/**
 * Validate the help section against the route's scope.
 *
 * @throws CampaignProtocolError `invalid` for another scope, an unknown value, or a missing or extra field
 */
export function parseGuideView(value: unknown, adventureId: string, campaignId: string): GuideView {
  const source = exact(value, ['scope', 'locale', 'mode', 'answers', 'topics'], 'guide');
  scope(source['scope'], adventureId, campaignId);
  return {
    locale: choice(source['locale'], ['en', 'it'] as const, 'locale'),
    mode: choice(source['mode'], GUIDE_MODES, 'mode'),
    answers: choice(source['answers'], GUIDE_ANSWERS, 'answers'),
    topics: entries(source['topics'], 64, (entry): GuideTopic => {
      const topic = exact(entry, ['id', 'title', 'text'], 'topic');
      return { id: text(topic['id'], 'id'), title: text(topic['title'], 'title'), text: text(topic['text'], 'text') };
    }, 'topics'),
  };
}

/**
 * Validate the reply to one question against the route's scope.
 *
 * @throws CampaignProtocolError `invalid` for another scope, an unknown value, a missing or extra field, or an answer that does
 *   not go with the outcome
 */
export function parseGuideReply(value: unknown, adventureId: string, campaignId: string): GuideReply {
  const source = exact(value, ['scope', 'outcome', 'answer', 'matches'], 'reply');
  scope(source['scope'], adventureId, campaignId);
  const outcome = choice(source['outcome'], GUIDE_OUTCOMES, 'outcome');
  if ((source['answer'] !== null) !== (outcome === 'answered')) invalid('answer');
  let answer: GuideAnswer | null = null;
  if (outcome === 'answered') {
    const written = exact(source['answer'], ['text', 'uncertain', 'sources', 'suggestions'], 'answer');
    const uncertain = written['uncertain'];
    answer = {
      text: text(written['text'], 'text'),
      uncertain: typeof uncertain === 'boolean' ? uncertain : invalid('uncertain'),
      sources: entries(written['sources'], 32, named, 'sources'),
      suggestions: entries(written['suggestions'], 16, named, 'suggestions'),
    };
  }
  return {
    outcome, answer,
    matches: entries(source['matches'], 16, (entry): GuideMatch => {
      const match = exact(entry, ['id', 'kind', 'title', 'text'], 'match');
      return { id: text(match['id'], 'id'), kind: choice(match['kind'], ['topic', 'knowledge'] as const, 'kind'),
        title: text(match['title'], 'title'), text: text(match['text'], 'text') };
    }, 'matches'),
  };
}
