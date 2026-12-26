/**
 * What the player allows in matters of love in one playthrough (P22.7-D, docs/13 "P22.7-D romance"): whether there can be a romance at
 * all, how far it may go and whether it is told with restraint. It starts turned off, and turning it on needs the player's word that
 * the character is an adult.
 *
 * It is the player's own choice and no action of the character: nothing in the world changes and no time passes. The form is shown only
 * for an adventure where somebody can be interested. Nothing is sent before the player saves.
 */
import { ChangeDetectionStrategy, Component, computed, DestroyRef, inject, input, linkedSignal, output, signal } from '@angular/core';
import { ActionRomance, RomanceSettings } from './campaign-actions-protocol';
import { campaignErrorMessage } from './campaign-messages';
import { CampaignProtocolError, ROMANCE_STEPS, RomanceStep } from './campaign-protocol';
import { CampaignScope, CampaignTransport } from './campaign-session';

/** The name of a step where the player says how far a romance may go. */
function stepLabel(step: RomanceStep): string {
  switch (step) {
    case 'interested': return $localize`:@@campaign.romance.stepInterested:Liking each other`;
    case 'courting': return $localize`:@@campaign.romance.stepCourting:Seeing each other`;
    case 'together': return $localize`:@@campaign.romance.stepTogether:Being a couple`;
    case 'committed': return $localize`:@@campaign.romance.stepCommitted:Promising a life together`;
  }
}

function same(one: RomanceSettings, other: RomanceSettings): boolean {
  return one.on === other.on && one.farthest === other.farthest && one.reserved === other.reserved;
}

/** Show and store what the player allows. */
@Component({
  selector: 'app-romance-settings', changeDetection: ChangeDetectionStrategy.OnPush,
  styles: `
    :host { display: block; margin-block: .75rem; }
    summary { min-height: 2.5rem; cursor: pointer; }
    label { display: inline-flex; align-items: center; gap: .5rem; min-height: 2.5rem; }
    input { flex: none; width: 1.25rem; height: 1.25rem; }
    select, button { min-height: 2.5rem; max-width: 100%; }
    button[aria-disabled='true'] { opacity: .6; cursor: default; }
    summary:focus-visible, input:focus-visible, select:focus-visible, button:focus-visible { outline: 3px solid var(--focus, Highlight); outline-offset: 2px; }
  `,
  template: `
    <details data-romance-settings>
      <summary>@if (romance().on) {<ng-container i18n="@@campaign.romance.summaryOn">Romance is turned on</ng-container>} @else {<ng-container i18n="@@campaign.romance.summaryOff">Romance is turned off</ng-container>}</summary>
      <form (submit)="save($event)" novalidate>
        <p class="muted" i18n="@@campaign.romance.help">You always ask first and can end a romance at any time. Others can refuse, and a no is final. Words you write are never read as such a question, and nothing explicit is told or shown.</p>
        <p><label><input type="checkbox" data-romance-on [checked]="draft().on" (change)="change({ on: ticked($event) })" />&ngsp;<span i18n="@@campaign.romance.allow">Allow romance in this playthrough</span></label></p>
        <p><label><input type="checkbox" data-romance-adult [checked]="draft().adult" (change)="change({ adult: ticked($event) })" />&ngsp;<span i18n="@@campaign.romance.adult">My character is an adult</span></label></p>
        <p><label for="romance-farthest" i18n="@@campaign.romance.farthest">Go no further than</label>
          <select id="romance-farthest" #farthest data-romance-farthest (change)="change({ farthest: steps[farthest.selectedIndex].step })">
            @for (option of steps; track option.step) { <option [selected]="option.step === draft().farthest">{{ option.label }}</option> }
          </select></p>
        <p><label><input type="checkbox" data-romance-reserved [checked]="draft().reserved" (change)="change({ reserved: ticked($event) })" />&ngsp;<span i18n="@@campaign.romance.reserved">Keep it reserved: only words and small gestures</span></label></p>
        <p><button type="submit" data-romance-save aria-describedby="romance-status" [attr.aria-disabled]="ready() ? null : 'true'" i18n="@@campaign.romance.save">Save these choices</button></p>
      </form>
      <div id="romance-status" aria-live="polite">
        @if (saving()) { <p class="muted" i18n="@@campaign.book.saving">Saving…</p>
        } @else if (failure()) { <p class="notice" data-romance-error>{{ failure() }}</p>
        } @else if (unconfirmed()) { <p class="muted" data-romance-unconfirmed i18n="@@campaign.romance.needsAdult">To turn it on, confirm that your character is an adult.</p>
        } @else if (saved() && !changed()) { <p class="muted" data-romance-saved i18n="@@campaign.book.saved">Saved.</p> }
      </div>
    </details>
  `,
})
export class RomanceSettingsCard {
  readonly scope = input.required<CampaignScope>();
  /** What is stored now, as the list of actions says it. */
  readonly romance = input.required<ActionRomance>();
  /** True while the page sends something or reads again; nothing is stored then. */
  readonly busy = input(false);
  /** The choices were stored, so what the page shows has to be read again. */
  readonly stored = output<void>();
  private readonly transport = inject(CampaignTransport);
  readonly steps = ROMANCE_STEPS.map((step) => ({ step, label: stepLabel(step) }));
  readonly saving = signal(false);
  /** True once the last choices were stored. */
  readonly saved = signal(false);
  /** Why the last choices were not stored, or empty. */
  readonly failure = signal('');
  /** The form as the player left it. Reading the list again replaces it only when something else is stored now. */
  readonly draft = linkedSignal<RomanceSettings, RomanceSettings>({
    // It is on only for a character the player has confirmed as an adult.
    source: () => { const { on, farthest, reserved } = this.romance(); return { on, adult: on, farthest, reserved }; },
    computation: /** An equal reply keeps what is not saved yet. */ (now, before) => before !== undefined && same(before.source, now) ? before.value : now,
  });
  readonly changed = computed(() => !same(this.draft(), { ...this.romance(), adult: true }));
  /** Turned on without the player's word that the character is an adult. */
  readonly unconfirmed = computed(() => this.draft().on && !this.draft().adult);
  /** The button stays focusable either way, so the focus is never lost to it. */
  readonly ready = computed(() => this.changed() && !this.unconfirmed() && !this.busy() && !this.saving());
  private write: AbortController | undefined;

  constructor() { inject(DestroyRef).onDestroy(/** Nothing outlives the screen. */ () => this.write?.abort()); }

  ticked(event: Event): boolean { return (event.target as HTMLInputElement).checked; }

  /** Change the form; the last failure no longer applies to it. */
  change(part: Partial<RomanceSettings>): void {
    this.failure.set('');
    this.draft.set({ ...this.draft(), ...part });
  }

  /** Store the form as it is now. A failed or lost request changes nothing on the page and can be repeated safely. */
  async save(event: Event): Promise<void> {
    event.preventDefault();
    if (!this.ready()) return;
    const write = new AbortController();
    this.write = write;
    this.saving.set(true);
    this.saved.set(false);
    this.failure.set('');
    try {
      await this.transport.allowRomance(this.scope(), this.draft(), write.signal);
      if (write.signal.aborted) return;
      this.saved.set(true);
      this.stored.emit();
    } catch (error) {
      if (write.signal.aborted) return;
      const code = error instanceof CampaignProtocolError ? error.code : null;
      this.failure.set(code === null ? $localize`:@@campaign.book.notSaved:This could not be saved. Saving again is safe.` : campaignErrorMessage(code));
    } finally {
      this.saving.set(false);
    }
  }
}
