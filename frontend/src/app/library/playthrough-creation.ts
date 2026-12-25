/**
 * Playthrough creation for a saved adventure (`/adventures/<uuid>/create`, P14.1-C, ADR 0047).
 *
 * The screen reads the adventure and its sealed content revisions (`GET /api/v1/packs`), validates a playthrough
 * title and a character name locally, and sends `POST /api/v1/campaigns` only when the player selects
 * "Create playthrough". Since P22.1-B (ADR 0072) it also reads the ready-made characters of the chosen revision
 * (`GET /api/v1/packs/{id}/characters`) and preselects the first one, because a character whose attributes and skills all
 * start at their lowest value, the only one offered before, loses most fights. That character stays available as the
 * last choice, and is the only one when the adventure declares no ready-made characters or they cannot be read; the
 * screen says so in both cases. The same choices keep their request identity until the playthrough exists, so repeating
 * them after a lost reply returns the stored playthrough instead of creating a second one; changed choices start a new
 * identity. After a lost reply a busy or failing engine proves nothing about the first request, so the screen goes on
 * saying that the playthrough may exist. A created playthrough opens in the live campaign view at
 * `/saved/<adventureId>?playthrough=<campaignId>`.
 */
import {
  afterNextRender, ChangeDetectionStrategy, Component, computed, DestroyRef, effect, ElementRef, inject, Injector, LOCALE_ID, resource, signal,
} from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { CampaignProtocolError } from '../campaign/campaign-protocol';
import { CampaignTransport, CreationCommand } from '../campaign/campaign-session';
import { InstalledPack, ReadyCharacter, SavedAdventure, SavedLibraryClient } from './saved-library-client';
import { failureMessage } from './saved-library';

/** Character name bounds shown to the player; the server accepts up to 120 after the same blank check. */
const NAME_MAX = 60;
/** Playthrough title bound of the campaign table. */
const TITLE_MAX = 200;

/** Return the localized explanation of a failed creation; unknown codes use one generic sentence. */
export function creationProblem(code: string): string {
  switch (code) {
    case 'LOST': return $localize`:@@newPlaythrough.lost:The reply was lost, so the playthrough may already exist. Select Create playthrough again without changing anything: the same request is repeated and no second playthrough is created.`;
    case 'INVALID': return $localize`:@@newPlaythrough.invalidReply:The engine sent a reply this interface cannot verify. Open the saved adventure to check whether the playthrough exists.`;
    case 'CREATION_CHOICES_INVALID': return $localize`:@@newPlaythrough.choicesInvalid:The adventure did not accept these choices. Nothing was created.`;
    case 'CREATION_CONTENT_UNSUPPORTED': return $localize`:@@newPlaythrough.contentUnsupported:This adventure declares more characters than one playthrough can hold, or a merchant with goods that have no price, so no playthrough can be created from it. Nothing was created.`;
    case 'CREATION_SCOPE_UNAVAILABLE': return $localize`:@@newPlaythrough.scopeUnavailable:This adventure or its content is no longer available. Nothing was created.`;
    case 'CREATION_REQUEST_CONFLICT': return $localize`:@@newPlaythrough.conflict:This request was already used with other choices. Nothing was created; select Create playthrough to send a new request.`;
    case 'CREATION_BUSY': return $localize`:@@newPlaythrough.busy:The engine is busy. Nothing was created; try again in a moment.`;
    case 'LOCAL_ADMISSION_DENIED': return $localize`:@@saved.denied:This browser session was not admitted. Reload the page to try again.`;
    case 'LOCAL_OWNER_UNCONFIGURED': return $localize`:@@saved.unconfigured:The local owner is not configured, so saved adventures cannot be read.`;
    default: return $localize`:@@newPlaythrough.unavailable:Creating a playthrough is unavailable right now. Nothing was created; try again later.`;
  }
}

/**
 * True for a refusal that says nothing about an earlier request with the same identity: the engine was busy or failing, or the
 * request was stopped before it reached creation. The other `CREATION_*` refusals judge the request itself, so they would have
 * refused the earlier one too.
 */
function inconclusive(refusal: CampaignProtocolError): boolean {
  return refusal.status >= 500 || refusal.code === 'CREATION_BUSY' || refusal.code?.startsWith('CREATION_') !== true;
}

/** Adventure and sealed revisions loaded together for one adventure identity. */
interface CreationScope {
  readonly adventure: SavedAdventure;
  readonly packs: readonly InstalledPack[];
}

/** Create one playthrough of the routed saved adventure on explicit request; see the module comment. */
@Component({
  selector: 'app-playthrough-creation', imports: [RouterLink], changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (scope(); as current) {
      <section class="panel narrow" [attr.data-adventure-id]="current.adventure.adventureId">
        <h1 i18n="@@newPlaythrough.title">New playthrough</h1>
        <p><strong [attr.lang]="current.adventure.sourceLocale">{{ current.adventure.title }}</strong></p>
        <p i18n="@@newPlaythrough.intro">Nothing is saved until you select Create playthrough.</p>
        @if (current.packs.length === 0) {
          <p class="notice" role="alert" i18n="@@newPlaythrough.noContent">This adventure has no installed content yet, so a playthrough cannot be created.</p>
        } @else {
          <form (submit)="create($event)" novalidate>
            <fieldset><legend i18n="@@newPlaythrough.content">Adventure content</legend>
              @for (pack of current.packs; track pack.contentRevisionId) {
                <div class="pack-choice" [attr.data-revision-id]="pack.contentRevisionId">
                  <input type="radio" name="revision" [id]="'revision-' + pack.contentRevisionId" [checked]="pack.contentRevisionId === chosen(current)"
                    [disabled]="sending()" (change)="revision.set(pack.contentRevisionId)" />
                  <label [for]="'revision-' + pack.contentRevisionId"><span [attr.lang]="pack.sourceLocale">{{ pack.title }}</span>&ngsp;<span class="muted">{{ pack.packVersion }}</span></label>
                  <p class="muted" [attr.lang]="pack.sourceLocale">{{ pack.summary }}</p>
                  <p class="muted"><span i18n="@@newPlaythrough.authors">Authors:</span>&ngsp;<span [attr.lang]="pack.sourceLocale">{{ pack.authors.join(', ') }}</span>
                    · <span i18n="@@newPlaythrough.license">License:</span>&ngsp;<span [attr.lang]="pack.sourceLocale">{{ pack.license }}</span></p>
                </div>
              }
            </fieldset>
            @if (attempted() && chosen(current) === null) { <p role="alert" i18n="@@newPlaythrough.contentError">Choose the adventure content to play.</p> }
            <label for="playthrough-title" i18n="@@newPlaythrough.titleLabel">Playthrough title</label>
            <input id="playthrough-title" [value]="title()" [disabled]="sending()" (input)="title.set(value($event))" aria-describedby="playthrough-title-help" />
            <p id="playthrough-title-help" i18n="@@newPlaythrough.titleHelp">Enter a title of 1–200 characters.</p>
            @if (attempted() && !titleValid()) { <p role="alert" i18n="@@newPlaythrough.titleError">Enter a title of 1–200 characters.</p> }
            @if (chosen(current) !== null) {
              @if (characters.error()) {
                <div class="notice" data-characters-unavailable>
                  @if (!characters.isLoading()) { <p role="alert" i18n="@@newPlaythrough.charactersUnavailable">The ready-made characters cannot be shown right now. If you create the playthrough anyway, every attribute and skill starts at its lowest value.</p> }
                  <button type="button" [disabled]="sending()" (click)="retry()" i18n="@@newPlaythrough.charactersRetry">Try again</button>
                </div>
              } @else if (!characters.isLoading() && ready().length === 0) {
                <p data-no-characters i18n="@@newPlaythrough.noCharacters">This adventure has no ready-made characters. Every attribute and skill starts at its lowest value.</p>
              } @else if (!characters.isLoading()) {
                <fieldset data-characters><legend i18n="@@newPlaythrough.characters">Starting character</legend>
                  @for (character of ready(); track character.archetypeId; let index = $index) {
                    <div class="character-choice" [attr.data-archetype-id]="character.archetypeId">
                      <input type="radio" name="character" [id]="'character-' + index" [checked]="character.archetypeId === archetype()"
                        [disabled]="sending()" (change)="pick(character.archetypeId)" [attr.aria-describedby]="'character-' + index + '-values'" />
                      <label [for]="'character-' + index" [attr.lang]="character.name.locale">{{ character.name.text }}</label>
                      <div class="muted" [id]="'character-' + index + '-values'">
                        <p><span i18n="@@newPlaythrough.attributes">Attributes:</span>&ngsp;@for (value of character.attributes; track value.id; let last = $last) {<span><span [attr.lang]="value.name.locale">{{ value.name.text }}</span> {{ value.value }}{{ last ? '' : ', ' }}</span>}</p>
                        @if (character.skills.length > 0) {
                          <p><span i18n="@@newPlaythrough.skills">Skills:</span>&ngsp;@for (value of character.skills; track value.id; let last = $last) {<span><span [attr.lang]="value.name.locale">{{ value.name.text }}</span> {{ value.value }}{{ last ? '' : ', ' }}</span>}</p>
                        }
                      </div>
                    </div>
                  }
                  <div class="character-choice" data-archetype-id="">
                    <input type="radio" name="character" id="character-lowest" [checked]="archetype() === null" [disabled]="sending()"
                      (change)="pick(null)" aria-describedby="character-lowest-help" />
                    <label for="character-lowest" i18n="@@newPlaythrough.lowest">An untrained character</label>
                    <p id="character-lowest-help" class="muted" i18n="@@newPlaythrough.lowestHelp">Every attribute and skill starts at its lowest value. Fights and checks are much harder.</p>
                  </div>
                </fieldset>
              }
              @if (characters.isLoading()) { <p role="status" i18n="@@newPlaythrough.charactersLoading">Loading the ready-made characters…</p> }
            }
            <label for="character-name" i18n="@@newPlaythrough.nameLabel">Character name</label>
            <input id="character-name" [value]="name()" [disabled]="sending()" (input)="name.set(value($event))" aria-describedby="character-name-help" />
            <p id="character-name-help" i18n="@@creation.nameError">Enter a name of 1–60 characters.</p>
            @if (attempted() && !nameValid()) { <p role="alert" i18n="@@creation.nameError">Enter a name of 1–60 characters.</p> }
            <button type="submit" [disabled]="sending() || characters.isLoading()" i18n="@@newPlaythrough.create">Create playthrough</button>
          </form>
          @if (sending()) { <p role="status" i18n="@@newPlaythrough.sending">Creating the playthrough…</p> }
          @if (problem(); as code) { <p class="notice" role="alert">{{ problemText(code) }}</p> }
        }
        <a [routerLink]="['/saved', current.adventure.adventureId]" i18n="@@newPlaythrough.back">Back to the saved adventure</a>
      </section>
    } @else if (loaded.isLoading()) {
      <section class="panel"><p role="status" i18n="@@saved.loadingOne">Loading saved adventure…</p></section>
    } @else {
      <section class="panel"><h1 i18n="@@workspace.missing">Adventure unavailable</h1><p role="alert">{{ failure() }}</p><a routerLink="/library" i18n="@@workspace.return">Return to library</a></section>
    }
  `,
})
export class PlaythroughCreation {
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly client = inject(SavedLibraryClient);
  private readonly transport = inject(CampaignTransport);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly injector = inject(Injector);
  // The interface language is the narration language asked for; a pack without it falls back to its source language.
  private readonly narrativeLocale: 'en' | 'it' = inject(LOCALE_ID).toLowerCase().startsWith('it') ? 'it' : 'en';
  private readonly params = toSignal(this.route.paramMap, { initialValue: this.route.snapshot.paramMap });
  // Aborted when the screen is destroyed so a late creation reply cannot navigate a detached screen.
  private readonly lifetime = new AbortController();
  readonly adventureId = computed(/** Route reuse must re-resolve the new identity. */ () => this.params().get('adventureId') ?? '');
  readonly title = signal('');
  readonly name = signal('');
  /** The revision the player selected, or null to use the only one listed. */
  readonly revision = signal<string | null>(null);
  /** The ready-made character the player selected, null for the untrained one, or undefined before any choice. */
  readonly picked = signal<string | null | undefined>(undefined);
  /** The character that a lost request asked for, null for the untrained one, and the revision it belongs to; it lasts until the player selects one. */
  readonly kept = signal<{ readonly revision: string; readonly archetype: string | null } | null>(null);
  readonly attempted = signal(false);
  readonly sending = signal(false);
  /** `LOST`, `INVALID` or the stable code of the last refusal, or null. */
  readonly problem = signal<string | null>(null);
  readonly problemText = creationProblem;
  /** The identity of the last creation without a playthrough, and whether a reply to it was lost; repeating the same choices is idempotent. */
  private attempt: { readonly key: string; readonly requestId: string; readonly lost: boolean } | null = null;
  /** True from the press of "Try again" until that read ends. */
  private retrying = false;

  /**
   * Load the adventure and its sealed revisions for the routed identity; an identity change aborts the previous
   * loader, so a slow reply for one adventure can never offer its revisions under another.
   */
  readonly loaded = resource({
    params: () => this.adventureId(),
    loader: async ({ params: adventureId, abortSignal }): Promise<CreationScope> => {
      const [adventure, packs] = await Promise.all([
        this.client.adventure(adventureId, abortSignal), this.client.packs(adventureId, abortSignal)]);
      return { adventure, packs };
    },
  });

  /** Expose a scope only when it belongs to the current route identity (defence in depth). */
  readonly scope = computed(/** Never render a value loaded for another identity. */ (): CreationScope | undefined => {
    if (!this.loaded.hasValue()) return undefined;
    const value = this.loaded.value();
    return value.adventure.adventureId === this.adventureId() ? value : undefined;
  });

  /**
   * The ready-made characters of the chosen revision; nothing is read before one is chosen. Another revision aborts the
   * previous read, so a slow reply can never offer the characters of a different version.
   */
  readonly characters = resource({
    params: () => {
      const scope = this.scope();
      const revision = scope ? this.chosen(scope) : null;
      return scope && revision ? { adventureId: scope.adventure.adventureId, revision } : undefined;
    },
    loader: ({ params, abortSignal }): Promise<ReadyCharacter[]> =>
      this.client.readyCharacters(params.adventureId, params.revision, this.narrativeLocale, abortSignal),
  });
  /** The characters to offer: none while they are loading or after a failure. */
  readonly ready = computed(/** Reading a failed resource would throw. */ (): readonly ReadyCharacter[] =>
    this.characters.hasValue() ? this.characters.value() : []);
  /**
   * The archetype creation will receive, or null for the untrained character. The first one is preselected, and a choice
   * that the current revision does not have falls back to it. A lost request keeps its character selected for its own revision, or
   * a list read again would preselect another one and change the request.
   */
  readonly archetype = computed(/** Never send an identity the screen does not show. */ (): string | null => {
    const scope = this.scope();
    const kept = this.kept();
    const picked = scope && kept !== null && kept.revision === this.chosen(scope) ? kept.archetype : this.picked();
    const ready = this.ready();
    if (picked === null || ready.length === 0) return null;
    return ready.some(/** Only a listed character counts. */ (character) => character.archetypeId === picked) ? picked! : ready[0].archetypeId;
  });

  readonly titleValid = computed(/** Same blank rule as the server, after trimming. */ () => valid(this.title(), TITLE_MAX));
  readonly nameValid = computed(/** Same blank rule as the server, after trimming. */ () => valid(this.name(), NAME_MAX));
  /** Localized load failure for the fallback panel. */
  readonly failure = computed(/** Only meaningful in the error state. */ () => failureMessage(this.loaded.error()));

  /** Abort pending work when the screen is left. */
  constructor() {
    inject(DestroyRef).onDestroy(/** Detach pending requests. */ () => this.lifetime.abort());
    effect(/** A retry that works removes the pressed button, so the focus goes to what replaces it. */ () => {
      const failed = this.characters.error() !== undefined;
      if (this.characters.isLoading() || !this.retrying) return;
      this.retrying = false;
      if (failed) return;
      afterNextRender(/** The choices exist only after this render. */ () => {
        // Only a focus that the vanished button dropped is moved; a player who went on typing keeps the place.
        const active = this.host.nativeElement.ownerDocument.activeElement;
        if (active !== null && active !== this.host.nativeElement.ownerDocument.body) return;
        this.host.nativeElement.querySelector<HTMLElement>('[data-characters] input:checked, #character-name')?.focus();
      }, { injector: this.injector });
    });
  }

  /** Select one ready-made character, or null for the untrained one, in place of what a lost request asked for. */
  pick(archetypeId: string | null): void {
    this.kept.set(null);
    this.picked.set(archetypeId);
  }

  /** Read the ready-made characters again on the player's request. */
  retry(): void {
    this.retrying = true;
    this.characters.reload();
  }

  /** The selected revision of this scope: the player's choice when listed, otherwise the only revision, else none. */
  chosen(scope: CreationScope): string | null {
    const picked = this.revision();
    if (picked && scope.packs.some(/** Only a listed revision counts. */ (pack) => pack.contentRevisionId === picked)) return picked;
    return scope.packs.length === 1 ? scope.packs[0].contentRevisionId : null;
  }

  /** Read the current text of an input event. */
  value(event: Event): string {
    return (event.target as HTMLInputElement).value;
  }

  /**
   * Submit the creation on the player's explicit request. Invalid input sends nothing. The same choices reuse the
   * request identity, which is always safe because a refused creation stores nothing; any other choices get a new one.
   */
  async create(event: Event): Promise<void> {
    event.preventDefault();
    const scope = this.scope();
    if (!scope || this.sending() || this.characters.isLoading()) return;
    this.attempted.set(true);
    const revision = this.chosen(scope);
    if (!this.titleValid() || !this.nameValid() || revision === null) return;
    const archetype = this.archetype();
    const body = {
      adventureId: scope.adventure.adventureId, contentRevisionId: revision, title: this.title().trim(),
      narrativeLocale: this.narrativeLocale, choices: { name: this.name().trim(), ...(archetype === null ? {} : { archetypeId: archetype }), attributes: {}, skills: {} },
    };
    const key = JSON.stringify(body);
    const attempt = this.attempt?.key === key ? this.attempt : { key, requestId: globalThis.crypto.randomUUID(), lost: false };
    this.attempt = attempt;
    const command: CreationCommand = { requestId: attempt.requestId, ...body };
    this.sending.set(true);
    this.problem.set(null);
    try {
      const created = await this.transport.create(command, this.lifetime.signal);
      if (this.lifetime.signal.aborted) return;
      this.attempt = null;
      await this.router.navigate(['/saved', scope.adventure.adventureId], { queryParams: { playthrough: created.campaignId } });
    } catch (error) {
      if (this.lifetime.signal.aborted) return;
      if (error instanceof CampaignProtocolError && error.kind === 'api') {
        // This try stored nothing, so its identity stays safe to repeat; only a conflict means that it belongs to something else.
        if (error.code === 'CREATION_REQUEST_CONFLICT') this.attempt = null;
        // An earlier try whose reply was lost may have been stored, and then "Nothing was created" would be false.
        this.problem.set(attempt.lost && inconclusive(error) ? 'LOST' : error.code ?? 'UNAVAILABLE');
      } else {
        // The playthrough may exist, and repeating the same request cannot duplicate it.
        this.attempt = { ...attempt, lost: true };
        this.kept.set({ revision, archetype });
        this.problem.set(error instanceof CampaignProtocolError && error.kind === 'invalid' ? 'INVALID' : 'LOST');
      }
    } finally { this.sending.set(false); }
  }
}

/** True for text that is non-blank and at most `max` characters after trimming. */
function valid(text: string, max: number): boolean {
  const trimmed = text.trim();
  return trimmed.length > 0 && trimmed.length <= max;
}
