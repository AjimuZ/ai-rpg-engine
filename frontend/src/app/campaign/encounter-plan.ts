/**
 * Follows the preparation of one fight for the playthrough screen (P13.2-C.7, ADR 0065): reads where it stands, asks for one when the
 * player presses the button, and re-reads it while it runs. It starts no fight and shows nothing itself.
 *
 * A preparation belongs to one revision. The screen clears this state whenever it reads the playthrough again, and a reply for
 * another revision is never kept.
 */
import { inject, InjectionToken, signal } from '@angular/core';
import { CampaignScope, CampaignTransport } from './campaign-session';
import { EncounterPlan } from './encounter-plan-protocol';
import { pause } from './pause';

/** Delay between re-reads while a preparation runs; tests shorten it. */
export const ENCOUNTER_PLAN_POLL_MS = new InjectionToken<number>('Prepared fight poll interval', {
  providedIn: 'root', factory: /** Often enough to feel prompt, rarely enough not to load the engine. */ () => 2_000,
});
/** Most re-reads of one preparation; work the server forgets cannot make the page poll forever. */
export const MAX_PLAN_READS = 60;

/** What the page itself is doing about a preparation: nothing, sending the ask, tired of waiting, or left without an answer. */
export type PlanProgress = 'idle' | 'asking' | 'slow' | 'failed';

/** Preparation state of the shown playthrough. Create it where `inject` works, such as a component's field. */
export class PreparedFight {
  private readonly transport = inject(CampaignTransport);
  private readonly pollMs = inject(ENCOUNTER_PLAN_POLL_MS);
  /** The preparation as last read; null when it was not read, could not be read or no longer applies. */
  readonly plan = signal<EncounterPlan | null>(null);
  readonly progress = signal<PlanProgress>('idle');
  /** Counts the followed reads, so an older one stops as soon as a newer one starts. */
  private turn = 0;

  /** Forget the preparation and stop following it. */
  clear(): void {
    this.turn++;
    this.plan.set(null);
    this.progress.set('idle');
  }

  /**
   * Read where the preparation of `revision` stands and follow it while it runs. A failed read leaves no plan.
   *
   * @returns true when the server is at another revision, so the caller must read the playthrough again
   */
  look(scope: CampaignScope, revision: number, signal: AbortSignal): Promise<boolean> {
    this.clear();
    return this.follow(() => this.transport.encounterPlan(scope, signal), scope, revision, signal);
  }

  /**
   * Ask for a preparation of `revision` and follow it while it runs. Asking again after a lost reply is safe: the server returns the
   * preparation that already runs or has an answer.
   *
   * @returns true when the server is at another revision, so the caller must read the playthrough again
   */
  ask(scope: CampaignScope, revision: number, signal: AbortSignal): Promise<boolean> {
    this.progress.set('asking');
    return this.follow(() => this.transport.requestEncounterPlan(scope, signal), scope, revision, signal);
  }

  private async follow(first: () => Promise<EncounterPlan>, scope: CampaignScope, revision: number, signal: AbortSignal): Promise<boolean> {
    const turn = ++this.turn;
    const current = () => !signal.aborted && turn === this.turn;
    try {
      let plan = await first();
      for (let reads = 0; current(); reads++) {
        if (plan.stateRevision !== revision) { this.clear(); return true; }
        const waiting = plan.enabled && plan.state === 'preparing';
        this.plan.set(plan);
        this.progress.set(waiting && reads >= MAX_PLAN_READS ? 'slow' : 'idle');
        if (!waiting || reads >= MAX_PLAN_READS) return false;
        await pause(this.pollMs, signal);
        if (!current()) return false;
        plan = await this.transport.encounterPlan(scope, signal);
      }
    } catch {
      // Without a plan on screen the section stays absent; with one, the player is told and may ask again.
      if (current()) this.progress.set(this.plan() === null ? 'idle' : 'failed');
    }
    return false;
  }
}
