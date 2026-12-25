/**
 * Settings → Runtime checks (P20.3-D): the ordinary state, every reason, the notes, an engine without a runtime, and a
 * failed read with its retry. A simulated owner server replaces `fetch`; `models-client.spec.ts` covers the validation of
 * the reply. It is jsdom, so nothing here shows how a browser lays the section out.
 */
import { formatDate } from '@angular/common';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { LIBRARY_FETCH } from '../library/saved-library-client';
import { AT, ModelsServer, noRuntime, wireRuntime } from './models-fixtures';
import { RuntimeStatusPanel } from './runtime-status';

const WHEN = normalize(formatDate(AT, 'medium', 'en-US'));

/** Collapse whitespace runs so template indentation does not affect comparisons. */
function normalize(value: string | null | undefined): string {
  return (value ?? '').replace(/\s+/g, ' ').trim();
}

describe('Runtime section', /** Register the section's checks. */ () => {
  let server: ModelsServer;
  let fixture: ComponentFixture<RuntimeStatusPanel>;
  let root: HTMLElement;

  /** Normalized text of the first match. */
  const text = (selector: string): string => normalize(root.querySelector(selector)?.textContent);
  /** The notes, one string each. */
  const notes = (): string[] => Array.from(root.querySelectorAll('[data-runtime-notes] li'), (item) => normalize(item.textContent));

  /** Wait in real time until a predicate holds; the bounded loop fails a stuck section. */
  const until = async (ready: () => boolean, label: string): Promise<void> => {
    for (let attempt = 0; attempt < 100 && !ready(); attempt++) {
      await new Promise<void>((accept) => setTimeout(accept, 0));
      fixture.detectChanges();
      await fixture.whenStable();
    }
    expect(ready(), label).toBe(true);
  };

  /** Mount the section against the server's present state and wait for its first answer. */
  const mount = async (runtime: Record<string, unknown>): Promise<void> => {
    server.runtime = runtime;
    fixture = TestBed.createComponent(RuntimeStatusPanel);
    root = fixture.nativeElement as HTMLElement;
    fixture.detectChanges();
    expect(text('[data-runtime-phase]')).toBe('Reading the state of the runtime…');
    await until(() => text('[data-runtime-phase]') !== 'Reading the state of the runtime…', 'first answer');
  };

  beforeEach(/** Each test gets a fresh simulated server. */ () => {
    server = new ModelsServer();
    TestBed.configureTestingModule({ providers: [{ provide: LIBRARY_FETCH, useValue: server.fetch }] });
  });

  afterEach(/** Destroying the fixture aborts a request still in flight. */ () => TestBed.resetTestingModule());

  it('names a ready runtime, who bills for it and how to change it', /** The ordinary case has no notes. */ async () => {
    await mount(wireRuntime());
    expect(text('#runtime-title')).toBe('Runtime');
    expect(text('[data-runtime-name]')).toBe('Codex 0.164.0');
    expect(text('[data-runtime-state]')).toBe('Ready');
    expect(text('[data-runtime-billing]')).toBe('Your plan, with its limits');
    expect(notes()).toEqual([]);
    expect(text('[data-runtime]')).toContain('./start.sh --runtime claude');
    // It only reports: nothing on it can change the runtime or the account.
    expect(root.querySelector('button, input, select, a')).toBeNull();
    expect(server.calls.every((call) => call.method === 'GET')).toBe(true);
  });

  it('explains every state and every reason of a runtime that cannot work', /** No known code may fall back to the generic text. */ async () => {
    const silent = 'The runtime does not answer. Run ./start.sh --logs to see why.';
    const waiting = 'The engine is waiting for earlier work of the runtime to end.';
    const refused = 'The runtime gave an answer the engine does not accept.';
    const cases: readonly (readonly [string, string | null, string])[] = [
      ['starting', 'connecting', 'The runtime is still starting.'],
      ['stopping', 'stopping', 'The runtime is stopped.'],
      ['stopped', 'not-started', 'The runtime is stopped.'],
      ['unavailable', 'sign-in-required', 'The runtime needs your sign-in. Run ./start.sh --login in the project folder.'],
      ['unavailable', 'unsupported-auth', 'The runtime is signed in with a method the engine does not accept. Run ./start.sh --login again.'],
      ['unavailable', 'sign-in-unknown', 'The runtime could not check your sign-in.'],
      ['unavailable', 'unsupported-runtime-version', 'The runtime has a version this engine does not support.'],
      ['unavailable', 'auth-mode-mismatch', 'The engine and the runtime are set to different billing. Restart with ./start.sh.'],
      ['unavailable', 'runtime-guard-refused', 'The runtime found credentials or files it does not accept, so it refused to work. Run ./start.sh --logs for details, then restart.'],
      ['unavailable', 'account-usage-limit', 'The account has reached its usage limit.'],
      ['unavailable', 'billing-action-required', 'The engine stopped using the runtime so that nothing extra is billed. Check the billing of your account, then restart.'],
      ['unavailable', 'account-action-required', 'The account needs your attention. Check it with the provider, then sign in again or restart.'],
      ['unavailable', 'adapter-failure', 'The engine had an internal error and no longer uses the runtime. Restart the engine.'],
      ...['reconciliation-pending', 'runtime-busy'].map((code) => ['unavailable', code, waiting] as const),
      ...['runtime-unreachable', 'runtime-launch', 'runtime-timeout', 'connection-lost', 'handshake-timeout', 'handshake-eof']
        .map((code) => ['unavailable', code, silent] as const),
      ...['handshake-failed', 'invalid-initialize', 'invalid-account', 'invalid-catalog', 'frame-invalid', 'frame-too-large', 'status-invalid', 'request-refused']
        .map((code) => ['unavailable', code, refused] as const),
      // A newer engine may send another code, and a state may be read just before its reason.
      ['unavailable', 'constructor', 'The runtime is unavailable for a reason this page does not know.'],
      ['unavailable', null, 'The runtime is unavailable for a reason this page does not know.'],
    ];
    for (const [state, reason, sentence] of cases) {
      await mount(wireRuntime({ state, reason }));
      expect(text('[data-runtime-state]'), `${state} ${reason}`).toBe(sentence);
      fixture.destroy();
    }
  });

  it('adds the notes that apply, with the amount and the times in words', /** One sentence each. */ async () => {
    await mount(wireRuntime({ runtime: 'claude', version: '2.1.323', billing: 'api-key', experimental: true, state: 'unavailable', reason: 'account-usage-limit',
      signIn: 'api-key', unavailableUntil: AT, estimatedCostUsd: '1234.500000', suspension: { code: 'account-usage-limit', until: AT },
      lastChange: { from: { runtime: 'codex', version: '0.164.0' }, to: { runtime: 'claude', version: '2.1.323' }, billing: 'api-key', at: AT } }));
    expect(text('[data-runtime-name]')).toBe('Claude Code 2.1.323');
    expect(text('[data-runtime-billing]')).toBe('API key; every task is billed');
    expect(notes()).toEqual([
      'This runtime is an experiment, not a supported mode.',
      `The limit is expected to end on ${WHEN}.`,
      `Background work is paused until ${WHEN}. Your own actions are not.`,
      'Estimated cost since the engine started: 1,234.50 US dollars. This is an estimate, not a bill.',
      `Changed from Codex 0.164.0 to Claude Code 2.1.323 on ${WHEN}.`,
    ]);
  });

  it('tells a new billing from a new runtime and is silent about the first record', /** The record also holds changes of the billing alone. */ async () => {
    const same = { runtime: 'claude', version: '2.1.323' };
    await mount(wireRuntime({ ...same, lastChange: { from: same, to: same, billing: 'subscription', at: AT } }));
    expect(notes()).toEqual([`The billing changed on ${WHEN}.`]);
    fixture.destroy();
    await mount(wireRuntime({ ...same, lastChange: { from: null, to: same, billing: 'subscription', at: AT } }));
    expect(notes()).toEqual([]);
  });

  it('says when the engine has no runtime', /** Other backends may still serve the slots. */ async () => {
    await mount(noRuntime());
    expect(text('[data-runtime-none]')).toBe('The engine runs without a narration runtime. Slots on other backends still work.');
    expect(root.querySelector('dl')).toBeNull();
  });

  it('reports a failed read, keeps nothing old and reads again on request', /** The rest of Settings works without it. */ async () => {
    server.outage = 503;
    await mount(wireRuntime());
    expect(text('[data-runtime-phase]')).toBe('The state of the runtime could not be read.');
    expect(root.querySelector('dl')).toBeNull();
    server.outage = null;
    (root.querySelector('[data-runtime-retry]') as HTMLButtonElement).click();
    await until(() => text('[data-runtime-state]') === 'Ready', 'second read');
    expect(root.querySelector('[data-runtime-retry]')).toBeNull();
    expect(text('[data-runtime-phase]')).toBe('');
  });
});
