/**
 * The story memory of one playthrough (P22.13-D, docs/13 "P22.13-D story memory"): whether summaries of what has happened are written in
 * the background, what that may cost, and the button that turns it on or off.
 *
 * It starts turned off, because every summary is an extra request to the AI service. It is the player's own choice and no action of the
 * character: nothing in the world changes and no time passes. Nothing is sent before the player presses the button.
 *
 * The section is optional. In an installation that does not offer it, with a server without the route or after a failed first read it
 * renders nothing, and play goes on.
 */
import { ChangeDetectionStrategy, Component, DestroyRef, effect, inject, input, signal, untracked } from '@angular/core';
import { campaignErrorMessage } from './campaign-messages';
import { CampaignProtocolError } from './campaign-protocol';
import { CampaignScope, CampaignTransport } from './campaign-session';
import { StoryMemoryView } from './story-memory-protocol';

/** Section of the playthrough screen that shows the story memory and turns it on or off. */
@Component({
  selector: 'app-story-memory', changeDetection: ChangeDetectionStrategy.OnPush,
  styles: `
    button { min-height: 2.5rem; max-width: 100%; }
    button[aria-disabled='true'] { opacity: .6; cursor: default; }
    button:focus-visible { outline: 3px solid var(--focus, Highlight); outline-offset: 2px; }
  `,
  template: `
    @if (memory(); as current) {
      @if (current.offered) {
        <section class="story-memory" aria-labelledby="story-memory-title" [attr.data-story-memory]="current.on ? 'on' : 'off'">
          <h3 id="story-memory-title" i18n="@@campaign.memory.title">Story memory</h3>
          <p id="story-memory-help" class="muted" i18n="@@campaign.memory.help">While you play, the configured AI service can write short summaries of what has happened, so that a long story is told with more of its beginning in mind. Without them the narrator knows the turning points and the latest events.</p>
          <p id="story-memory-cost" class="muted" data-story-memory-cost>{{ costText(current) }}</p>
          <p><button type="button" data-story-memory-switch aria-describedby="story-memory-help story-memory-cost story-memory-status"
            [attr.aria-disabled]="saving() ? 'true' : null" (click)="turn(!current.on)">{{ current.on ? turnOff : turnOn }}</button></p>
          <div id="story-memory-status" aria-live="polite">
            @if (saving()) { <p class="muted" i18n="@@campaign.book.saving">Saving…</p>
            } @else {
              @if (failure()) { <p class="notice" data-story-memory-error>{{ failure() }}</p> }
              <p data-story-memory-state>{{ current.on ? isOn : isOff }}</p>
            }
          </div>
          @if (current.on || current.attempts.used > 0) { <p class="muted" data-story-memory-used>{{ usedText(current) }}</p> }
        </section>
      }
    }
  `,
})
export class StoryMemory {
  /** The playthrough; a change forgets the previous one's state and aborts what is in flight. */
  readonly scope = input.required<CampaignScope>();
  /** Committed revision of the shown panels; null until they are read, so nothing is requested before the screen exists. */
  readonly revision = input<number | null>(null);
  private readonly transport = inject(CampaignTransport);
  readonly turnOn = $localize`:@@campaign.memory.turnOn:Turn on the story memory`;
  readonly turnOff = $localize`:@@campaign.memory.turnOff:Turn off the story memory`;
  readonly isOn = $localize`:@@campaign.memory.on:The story memory is turned on.`;
  readonly isOff = $localize`:@@campaign.memory.off:The story memory is turned off.`;
  /** What is in force, as last read; null until then. A failed later read keeps it. */
  readonly memory = signal<StoryMemoryView | null>(null);
  readonly saving = signal(false);
  /** Why the last choice was not stored, or empty. */
  readonly failure = signal('');
  private work: AbortController | undefined;
  private scopeKey = '';

  /** Read it again whenever the shown revision changes, because playing on is what uses attempts. */
  constructor() {
    inject(DestroyRef).onDestroy(/** Nothing outlives the screen. */ () => this.work?.abort());
    effect(/** Only the playthrough and its revision start a read. */ () => {
      const scope = this.scope();
      const revision = this.revision();
      untracked(/** Work starts without subscribing to its own signals. */ () => {
        const key = JSON.stringify([scope.adventureId, scope.campaignId]);
        if (key !== this.scopeKey) {
          this.scopeKey = key;
          this.work?.abort();
          this.memory.set(null);
          this.saving.set(false);
          this.failure.set('');
        }
        // The reply to a choice on its way says what is in force after it, so nothing is read meanwhile.
        if (revision !== null && !this.saving()) void this.read(scope);
      });
    });
  }

  costText(current: StoryMemoryView): string {
    const limit = current.attempts.limit;
    return $localize`:@@campaign.memory.cost:The summaries are extra requests to that service: at most ${limit}:limit: attempts in 24 hours for this playthrough, of one or two requests each. You can turn them off at any time; those already written are still used.`;
  }

  usedText(current: StoryMemoryView): string {
    const { used, limit } = current.attempts;
    return $localize`:@@campaign.memory.used:Attempts in the last 24 hours: ${used}:used: of ${limit}:limit:.`;
  }

  /** Turn it on or off. Runs only from the button. A refused request leaves everything as it was, and repeating one is always safe. */
  async turn(on: boolean): Promise<void> {
    if (this.saving()) return;
    const scope = this.scope();
    const work = this.start();
    this.saving.set(true);
    this.failure.set('');
    try {
      const stored = await this.transport.turnStoryMemory(scope, on, work.signal);
      if (!work.signal.aborted) this.memory.set(stored);
    } catch (error) {
      const code = error instanceof CampaignProtocolError ? error.code : null;
      // A lost reply does not say whether the choice was stored, and it decides about requests that cost something: look what is in force.
      const now = code === null && !work.signal.aborted ? await this.transport.storyMemory(scope, work.signal).catch(/** Not known either. */ () => null) : null;
      if (work.signal.aborted) return;
      if (now !== null) this.memory.set(now);
      if (now?.on !== on) this.failure.set(code === null ? $localize`:@@campaign.book.notSaved:This could not be saved. Saving again is safe.` : campaignErrorMessage(code));
    } finally {
      if (!work.signal.aborted) this.saving.set(false);
    }
  }

  /** Begin a read or a write, which replaces the one in flight. */
  private start(): AbortController {
    this.work?.abort();
    return this.work = new AbortController();
  }

  private async read(scope: CampaignScope): Promise<void> {
    const work = this.start();
    try {
      const read = await this.transport.storyMemory(scope, work.signal);
      if (work.signal.aborted) return;
      this.memory.set(read);
      // What is in force is known again, so what was said about the last choice no longer helps.
      this.failure.set('');
    } catch { /* The section is optional: without a reply it stays as it is. */ }
  }
}
