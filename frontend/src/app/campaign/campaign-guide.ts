/**
 * In-game help of one playthrough (P15.3-B, docs/13 "P15.3-B in-game help"): the built-in topics, one question at a time, the
 * written answer when the owner's setting offers one, and the entries that share words with the question.
 *
 * The server decides everything shown here. A question changes nothing in the playthrough, so the page never re-reads it after
 * one, and asking again after a lost reply is safe. Sources and suggestions are plain text: none is a button or a link, so an
 * answer can never act for the player. Every text is bound as text, never as markup.
 *
 * The section is optional. With the setting off, a server without the route or a failed read it renders nothing, and play goes on.
 */
import { ChangeDetectionStrategy, Component, DestroyRef, effect, inject, input, signal, untracked } from '@angular/core';
import { GuideMatch, GuideReply, GuideView, MAX_QUESTION } from './campaign-guide-protocol';
import { CampaignScope, CampaignTransport } from './campaign-session';

/** Help section of the playthrough screen; renders nothing until the server offers help. */
@Component({
  selector: 'app-campaign-guide', changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (guide(); as help) {
      @if (help.mode !== 'off') {
        <section class="campaign-guide" data-guide [attr.data-mode]="help.mode" aria-labelledby="guide-title">
          <h3 id="guide-title" i18n="@@campaign.guide.title">Help</h3>
          <p id="guide-intro" class="muted" i18n="@@campaign.guide.intro">Ask how the game works, or about what your character has already discovered. Asking never changes the story or the time.</p>
          @if (help.mode === 'ai') {
            <p id="guide-notice" class="notice" role="note" data-guide-notice i18n="@@campaign.guide.aiNotice">Your question and what your character knows are sent to the configured AI service. Do not write personal information.</p>
          }
          <form (submit)="ask($event)" novalidate>
            <label for="guide-question" i18n="@@campaign.guide.label">Your question</label>
            <input id="guide-question" type="text" autocomplete="off" [attr.maxlength]="longest" [value]="question()" (input)="write($event)"
              [attr.aria-describedby]="help.mode === 'ai' ? 'guide-intro guide-notice' : 'guide-intro'">
            <button type="submit" data-guide-ask [attr.aria-disabled]="ready() ? null : 'true'" i18n="@@campaign.guide.ask">Ask</button>
          </form>
          <div aria-live="polite" data-guide-result>
            @if (asking()) { <p data-guide-asking i18n="@@campaign.guide.asking">Looking for an answer…</p> }
            @if (failed()) { <p class="notice" data-guide-failed i18n="@@campaign.guide.failed">The question could not be answered and nothing changed. Asking again is safe.</p> }
            @if (reply(); as shown) {
              @if (shown.outcome === 'busy') { <p data-guide-busy i18n="@@campaign.guide.busy">Another question is still being answered. Try again in a moment.</p> }
              @if (shown.answer; as answer) {
                <section aria-labelledby="guide-answer-title" data-guide-answer>
                  <h4 id="guide-answer-title" i18n="@@campaign.guide.answer">Answer</h4>
                  <p class="passage" data-guide-text [attr.lang]="help.locale">{{ answer.text }}</p>
                  @if (answer.uncertain) { <p class="muted" data-guide-uncertain i18n="@@campaign.guide.uncertain">The guide is not certain about this answer.</p> }
                  @if (answer.sources.length > 0) {
                    <h5 i18n="@@campaign.guide.sources">Based on</h5>
                    <ul data-guide-sources [attr.lang]="help.locale">@for (source of answer.sources; track source.id) { <li>{{ source.label }}</li> }</ul>
                  }
                  @if (answer.suggestions.length > 0) {
                    <h5 i18n="@@campaign.guide.suggestions">You could</h5>
                    <p class="muted" i18n="@@campaign.guide.suggestionsHelp">These are only ideas; nothing is sent.</p>
                    <ul data-guide-suggestions [attr.lang]="help.locale">@for (idea of answer.suggestions; track idea.id) { <li>{{ idea.label }}</li> }</ul>
                  }
                </section>
              }
              @if (shown.matches.length > 0) {
                @if (withoutAnswer(help, shown)) { <p class="muted" data-guide-fallback i18n="@@campaign.guide.fallback">No written answer is available now, so only the matching entries are shown.</p> }
                <h4 i18n="@@campaign.guide.matches">What you can read about this</h4>
                <dl data-guide-matches>
                  @for (match of shown.matches; track match.id) {
                    <div [attr.data-kind]="match.kind"><dt><span [attr.lang]="help.locale">{{ match.title }}</span>&ngsp;<span class="muted">({{ kindText(match) }})</span></dt>
                      <dd [attr.lang]="help.locale">{{ match.text }}</dd></div>
                  }
                </dl>
              } @else if (shown.outcome === 'help') {
                <p data-guide-none i18n="@@campaign.guide.noMatches">Nothing here answers this. Read the topics below, or ask in other words.</p>
              }
            }
          </div>
          @if (help.topics.length > 0) {
            <h4 i18n="@@campaign.guide.topics">Topics</h4>
            @for (topic of help.topics; track topic.id) {
              <details [attr.data-topic]="topic.id" [attr.lang]="help.locale"><summary>{{ topic.title }}</summary><p>{{ topic.text }}</p></details>
            }
          }
        </section>
      }
    }
  `,
})
export class CampaignGuide {
  /** The playthrough; a change forgets the previous one's topics, question and reply. */
  readonly scope = input.required<CampaignScope>();
  /** True once the playthrough itself could be read, so a missing or refused one causes no second request. */
  readonly active = input(false);
  private readonly transport = inject(CampaignTransport);
  readonly longest = MAX_QUESTION;
  /** The help section as last read; null until then, and after a failed read. */
  readonly guide = signal<GuideView | null>(null);
  readonly question = signal('');
  readonly asking = signal(false);
  /** True when the last question got no reply the page could use. */
  readonly failed = signal(false);
  readonly reply = signal<GuideReply | null>(null);
  private work: AbortController | undefined;
  private scopeKey = '';

  /** Read the help once per playthrough; leaving or switching aborts what is in flight. */
  constructor() {
    inject(DestroyRef).onDestroy(/** Nothing outlives the screen. */ () => this.work?.abort());
    effect(/** A refresh of the screen clears `active` and sets it again, which retries only a read that failed. */ () => {
      const scope = this.scope();
      const active = this.active();
      untracked(/** Work starts without subscribing to its own signals. */ () => {
        const key = JSON.stringify([scope.adventureId, scope.campaignId]);
        if (key !== this.scopeKey) {
          this.scopeKey = key;
          this.work?.abort();
          this.work = new AbortController();
          this.guide.set(null);
          this.question.set('');
          this.asking.set(false);
          this.failed.set(false);
          this.reply.set(null);
        }
        if (active && this.guide() === null) void this.read(scope, this.work!.signal);
      });
    });
  }

  /** Keep the player's words; they stay after a reply and after a failure. */
  write(event: Event): void { this.question.set((event.target as HTMLInputElement).value); }

  /** Whether the question can be asked now. The button stays focusable either way, so the focus is never lost to it. */
  ready(): boolean { return !this.asking() && this.question().trim() !== ''; }

  /** Ask the written question; runs only from the player's submit. */
  async ask(event: Event): Promise<void> {
    event.preventDefault();
    if (!this.ready()) return;
    const signal = this.work!.signal;
    this.asking.set(true);
    this.failed.set(false);
    this.reply.set(null);
    try {
      const reply = await this.transport.askGuide(this.scope(), this.question().trim(), signal);
      if (!signal.aborted) this.reply.set(reply);
    } catch { if (!signal.aborted) this.failed.set(true); } finally { if (!signal.aborted) this.asking.set(false); }
  }

  /** True when the setting offers written answers and this question got none. */
  withoutAnswer(help: GuideView, reply: GuideReply): boolean { return help.mode === 'ai' && reply.outcome === 'help'; }

  /** Where an entry comes from; the second label is the heading of the player's own knowledge panel. */
  kindText(match: GuideMatch): string {
    return match.kind === 'topic' ? $localize`:@@campaign.guide.kindTopic:How the game works` : $localize`:@@campaign.panels.knowledge:What you know`;
  }

  /** Read the help section; optional, so a failure shows nothing and is not reported. */
  private async read(scope: CampaignScope, signal: AbortSignal): Promise<void> {
    try {
      const guide = await this.transport.guide(scope, signal);
      if (!signal.aborted) this.guide.set(guide);
    } catch { /* The playthrough works without help. */ }
  }
}
