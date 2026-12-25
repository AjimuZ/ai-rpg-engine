/**
 * Advice for this computer in Settings → Models (P21.3-F.5, docs/34 section 5): which catalog models fit, which are
 * installed, and suggested sets that fill the slot forms.
 *
 * It only informs. Nothing here downloads, saves or starts a model: a suggested set is handed to the forms, and the
 * owner still saves each slot. When the advice cannot be read, one sentence says so and the forms keep working.
 */
import { formatDate, formatNumber, NgTemplateOutlet } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, DestroyRef, inject, LOCALE_ID, output, signal } from '@angular/core';
import { AdvisedModel, BackendOffers, HardwareSummary, ModelAdvice, ModelsClient, Preset, PresetSlot } from './models-client';
import { adviceNote, fitLabel, installedLabel, presetLabel } from './models-messages';

@Component({
  selector: 'app-model-advice', changeDetection: ChangeDetectionStrategy.OnPush,
  template: `<section class="model-advice" aria-labelledby="models-advice-title" data-advice>
    <h3 id="models-advice-title" i18n="@@models.advice.title">Advice for this computer</h3>
    <p class="muted" i18n="@@models.advice.intro">This compares the model catalog with your last hardware profile. Memory figures are estimates until a model is measured. Nothing is downloaded or assigned until you do it.</p>
    <p role="status" data-advice-state>
      @if (phase() === 'loading') { <ng-container i18n="@@models.advice.loading">Reading the advice…</ng-container> }
      @else if (phase() === 'failed') { <ng-container i18n="@@models.advice.failed">The advice could not be read. The slots below still work.</ng-container> }
      @else { {{ profile() }} }
    </p>
    @if (advice(); as known) {
      @if (known.hostNotes.length > 0) {
        <ul class="muted" data-host-notes>@for (note of known.hostNotes; track note) { <li>{{ noteText(note) }}</li> }</ul>
      }
      @if (known.text.length > 0) {
        <h4 i18n="@@models.advice.text">Text models</h4>
        <ng-container [ngTemplateOutlet]="models" [ngTemplateOutletContext]="{ $implicit: known.text }" />
      }
      @if (known.image.length > 0) {
        <h4 i18n="@@models.advice.image">Image models</h4>
        <ng-container [ngTemplateOutlet]="models" [ngTemplateOutletContext]="{ $implicit: known.image }" />
      }
      @if (known.presets.length > 0) {
        <h4 i18n="@@models.advice.presets">Suggested sets</h4>
        <p class="muted" i18n="@@models.advice.presetsIntro">A set fills the forms below. Check each slot and save it yourself.</p>
        <ul data-presets>
          @for (preset of known.presets; track preset.name) {
            <li [attr.data-preset]="preset.name">
              @if (preset.available) { <button type="button" (click)="apply(preset)">{{ applyName(preset) }}</button> }
              @else { {{ presetName(preset) }}: <span class="muted" i18n="@@models.advice.preset.unavailable">Needs a local text model that fits this computer.</span> }
            </li>
          }
        </ul>
        <p role="status" data-preset-notice>@if (filled()) { <ng-container i18n="@@models.advice.preset.filled">The forms were filled. Save each slot you want to change.</ng-container> }</p>
      }
    }
    <ng-template #models let-list>
      <ul class="model-advice-list">
        @for (model of list; track model.id) {
          <li [attr.data-model]="model.id">
            <strong lang="en">{{ model.name }}</strong>
            @if (model.recommended) { <span class="badge" i18n="@@models.advice.recommended">Recommended</span> }
            <ul>
              @for (fact of facts(model); track $index) { <li>{{ fact }}</li> }
              @for (note of model.notes; track note) { <li class="muted">{{ noteText(note) }}</li> }
            </ul>
          </li>
        }
      </ul>
    </ng-template>
  </section>`,
  imports: [NgTemplateOutlet],
})
export class ModelAdvicePanel {
  /** Emits what each backend offers, once the advice was read. */
  readonly offers = output<readonly BackendOffers[]>();
  /** Emits the assignments of the set the owner chose; the receiver fills forms and saves nothing. */
  readonly preset = output<readonly PresetSlot[]>();

  readonly advice = signal<ModelAdvice | null>(null);
  readonly phase = signal<'loading' | 'ready' | 'failed'>('loading');
  readonly filled = signal(false);
  readonly profile = computed(() => this.advice() === null ? '' : this.profileText(this.advice()!.profile));
  readonly noteText = adviceNote;

  private readonly client = inject(ModelsClient);
  private readonly locale = inject(LOCALE_ID);
  private readonly abort = new AbortController();

  /** Read the advice now and cancel the request if the screen is left first. */
  constructor() {
    inject(DestroyRef).onDestroy(/** Leaving Settings cancels the read. */ () => this.abort.abort());
    void this.load();
  }

  /**
   * Read the advice, or read it again after a model was downloaded. Every failure has the same consequence for the owner, so
   * all of them share one sentence, and an old rating is not kept beside it.
   */
  async load(): Promise<void> {
    try {
      const advice = await this.client.advice(this.abort.signal);
      this.advice.set(advice);
      this.phase.set('ready');
      this.offers.emit(advice.offers);
    } catch {
      if (this.abort.signal.aborted) return;
      this.advice.set(null);
      this.phase.set('failed');
    }
  }

  /** Hand the set to the forms and say that nothing is saved yet. */
  apply(preset: Preset): void {
    this.preset.emit(preset.slots);
    this.filled.set(true);
  }

  /** @returns the name of a set */
  presetName(preset: Preset): string {
    return presetLabel(preset.name);
  }

  /** @returns the label of the button that applies a set */
  applyName(preset: Preset): string {
    const name = presetLabel(preset.name);
    return $localize`:@@models.advice.preset.apply:Fill the forms: ${name}:name:`;
  }

  /** @returns fit, size, installation, assignable name and license of a model, one sentence each */
  facts(model: AdvisedModel): string[] {
    const required = formatNumber(model.requiredMiB, this.locale);
    const context = model.context === null ? '' : formatNumber(model.context, this.locale);
    const name = model.model;
    const license = model.license;
    return [
      fitLabel(model.fit),
      model.context === null ? $localize`:@@models.advice.size:Needs about ${required}:required: MiB`
        : $localize`:@@models.advice.sizeContext:Needs about ${required}:required: MiB with a context of ${context}:context: tokens`,
      installedLabel(model.installed, model.id),
      $localize`:@@models.advice.slotModel:Name to assign: ${name}:model:`,
      $localize`:@@models.advice.license:License: ${license}:license:`,
    ];
  }

  /** @returns what is known of the hardware profile, or how to write one */
  private profileText(profile: HardwareSummary): string {
    if (profile.state === 'missing') return $localize`:@@models.advice.profileMissing:There is no hardware profile yet. Run ./start.sh --models profile, then ./start.sh.`;
    if (profile.state === 'invalid' || profile.generatedAt === null) {
      return $localize`:@@models.advice.profileInvalid:The hardware profile could not be read. Run ./start.sh --models profile again, then ./start.sh.`;
    }
    const when = formatDate(profile.generatedAt, 'medium', this.locale);
    if (profile.gpu === null || profile.gpuFreeMiB === null) return $localize`:@@models.advice.profileNoGpu:Profile of ${when}:when:: no usable NVIDIA GPU was found.`;
    const gpu = profile.gpu;
    const free = formatNumber(profile.gpuFreeMiB, this.locale);
    return $localize`:@@models.advice.profile:Profile of ${when}:when:: ${gpu}:gpu:, ${free}:free: MiB of GPU memory free.`;
  }
}
