/**
 * Settings → Models panel checks (P21.3-D): slot rendering, class badges, probe results, fallback
 * editing, the held class change and its acknowledgement, failure sentences, keyboard-reachable
 * native controls, the advice section with its suggested sets (P21.3-F.5), and the keys, call budgets and live test of
 * hosted services (P21.3-E.7). `models-downloads.spec.ts` covers the downloads section. A simulated owner server replaces `fetch`.
 *
 * What this does not establish: it is jsdom, so focus order, focus rings and real key handling are
 * not exercised; the browser journey recorded in the roadmap covers those.
 */
import { formatDate } from '@angular/common';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { LIBRARY_FETCH } from '../library/saved-library-client';
import { CLASS_BADGES } from './models-client';
import { AT, initialAdvice, initialBackends, LOCAL_TEXT, ModelsServer, wireBackend, wireSlot } from './models-fixtures';
import { ModelsPanel } from './models-panel';

const WHEN = normalize(formatDate(AT, 'medium', 'en-US'));

/** Collapse whitespace runs so template indentation does not affect comparisons. */
function normalize(value: string | null | undefined): string {
  return (value ?? '').replace(/\s+/g, ' ').trim();
}

/** Wait in real time until a predicate holds; the bounded loop fails a stuck screen. */
async function until(fixture: ComponentFixture<unknown>, ready: () => boolean, label: string): Promise<void> {
  for (let attempt = 0; attempt < 100 && !ready(); attempt++) {
    await new Promise<void>((accept) => setTimeout(accept, 0));
    fixture.detectChanges();
    await fixture.whenStable();
  }
  expect(ready(), label).toBe(true);
}

/** Type into a native text input the way a keyboard user does: set the value, then raise `input`. */
function type(input: Element | null, value: string): void {
  const field = input as HTMLInputElement;
  field.value = value;
  field.dispatchEvent(new Event('input', { bubbles: true }));
}

/** Choose an option of a native select and raise `change`. */
function choose(select: Element | null, value: string): void {
  const field = select as HTMLSelectElement;
  field.value = value;
  field.dispatchEvent(new Event('change', { bubbles: true }));
}

describe('Models panel', /** Register panel checks. */ () => {
  let server: ModelsServer;
  let fixture: ComponentFixture<ModelsPanel>;
  let root: HTMLElement;

  /** The element of one slot. */
  const slot = (id: string): HTMLElement => root.querySelector(`[data-slot="${id}"]`) as HTMLElement;
  /** Normalized text of the first match inside one slot. */
  const text = (id: string, selector: string): string => normalize(slot(id).querySelector(selector)?.textContent);
  /** Normalized text of every match inside one slot, joined by spaces as a reader announces separate items. */
  const items = (id: string, selector: string): string => Array.from(slot(id).querySelectorAll(selector), (item) => normalize(item.textContent)).join(' ');
  /** A form control of a slot by its field suffix, for example `light` + `model`. */
  const field = (id: string, name: string): HTMLElement => slot(id).querySelector(`#model-${id.replace('.', '-')}-${name}`) as HTMLElement;
  /** Let pending requests settle and render. */
  const settle = async (ready: () => boolean, label: string): Promise<void> => until(fixture, ready, label);

  beforeEach(/** Each test mounts the panel against a fresh simulated server. */ async () => {
    server = new ModelsServer();
    TestBed.configureTestingModule({ providers: [{ provide: LIBRARY_FETCH, useValue: server.fetch }] });
    fixture = TestBed.createComponent(ModelsPanel);
    root = fixture.nativeElement as HTMLElement;
    fixture.detectChanges();
    await settle(() => root.querySelectorAll('[data-slot]').length === 4, 'four slots');
  });

  afterEach(/** Destroying the fixture aborts requests still in flight. */ () => TestBed.resetTestingModule());

  it('lists the four slots with badges, fallbacks and probe results', /** Reading the status. */ () => {
    expect(root.querySelector('#models-title')?.textContent).toBe('Models');
    expect(Array.from(root.querySelectorAll('[data-slot] h3'), (heading) => heading.textContent)).toEqual(['Light text', 'Standard text', 'Deliberate text', 'Images']);

    expect(slot('text.light').querySelector('[data-class]')?.getAttribute('data-class-id')).toBe('local');
    expect(items('text.light', '[data-badge] li')).toBe('Free; uses your own hardware Prompts stay on this machine');
    expect(text('text.light', '[data-probe]')).toBe(`Ready · Checked ${WHEN} in 42 ms.`);
    expect(text('text.light', '[data-source]')).toBe('Saved in settings');

    expect(slot('text.standard').querySelector('[data-class]')?.getAttribute('data-class-id')).toBe('subscription');
    expect(items('text.standard', '[data-badge] li')).toBe('Counts against your plan limits Prompts leave this machine for the runtime vendor');
    expect(text('text.standard', '[data-fallbacks]')).toBe('claude · model-two · low');
    expect(text('text.standard', '[data-acknowledged]')).toBe(`You acknowledged the class Subscription on ${WHEN}.`);
    expect(text('text.standard', '[data-probe]')).toBe(`Not ready · This model is not on your approved list. Checked ${WHEN} in 7 ms.`);

    // An unassigned slot shows no class, no probe and the empty form, never a made-up default model.
    expect(text('text.deliberate', '[data-source]')).toBe('Not assigned');
    expect(slot('text.deliberate').querySelector('[data-class], [data-probe], [data-probe-button]')).toBeNull();
    expect((field('text.deliberate', 'model') as HTMLInputElement).value).toBe('');
    expect(Array.from(field('text.deliberate', 'backend').querySelectorAll('option'), (option) => option.value)).toEqual(['codex', 'claude', 'local', 'openai-compatible', 'anthropic-api']);
    expect(Array.from(field('image', 'backend').querySelectorAll('option'), (option) => option.value)).toEqual(['local-image', 'a1111-http', 'openai-images']);
    expect(field('image', 'effort')).toBeNull();
  });

  it('asks for names only: no key, address or secret field exists', /** The API publishes identifiers only. */ () => {
    expect(root.querySelector('input[type="password"], input[type="url"], input[type="file"], textarea')).toBeNull();
    const inputs = Array.from(root.querySelectorAll('input:not([type="checkbox"])'), (input) => input.id.replace(/^model-[a-z]+(-[a-z]+)?-/, ''));
    expect(inputs.every((name) => /^(model|effort|fb-\d-model|fb-\d-effort)$/.test(name)), inputs.join()).toBe(true);
  });

  it('saves an edited assignment, sends only identifiers and shows the stored slot', /** The ordinary save. */ async () => {
    type(field('text.light', 'model'), 'gemma-4-large');
    expect(text('text.light', '[data-notice]')).toBe('');
    (slot('text.light').querySelector('[data-save]') as HTMLButtonElement).click();
    await settle(() => text('text.light', '[data-notice]') === 'The assignment was saved.', 'saved notice');
    const put = server.of('PUT', '/api/v1/settings/models');
    expect(put).toHaveLength(1);
    expect(JSON.parse(put[0].body!)).toEqual({ slot: 'text.light', backend: 'local', model: 'gemma-4-large', effort: 'low' });
    expect(put[0].headers['X-CSRF-Token']).toBeDefined();
    expect(items('text.light', '.model-facts dt, .model-facts dd')).toBe('Backend local Model gemma-4-large Effort low');
    // Saving a different model discards the result that described the old one.
    expect(text('text.light', '[data-probe]')).toBe('Not checked yet');
  });

  it('explains an incomplete draft without contacting the server', /** Client-side completeness. */ async () => {
    type(field('text.light', 'model'), '  ');
    (slot('text.light').querySelector('[data-save]') as HTMLButtonElement).click();
    await settle(() => text('text.light', '[data-notice]') !== '', 'incomplete notice');
    expect(text('text.light', '[data-notice]')).toBe('Fill in the model, the effort and every fallback. A custom endpoint also needs its class.');
    expect(server.of('PUT', '/api/v1/settings/models')).toHaveLength(0);
  });

  it('shows the sentence for a refused assignment and never the raw code', /** Fixed codes only. */ async () => {
    type(field('text.light', 'model'), 'not valid!');
    (slot('text.light').querySelector('[data-save]') as HTMLButtonElement).click();
    await settle(() => text('text.light', '[data-notice]') !== '' && !text('text.light', '[data-notice]').startsWith('Saving'), 'refusal');
    expect(text('text.light', '[data-notice]')).toBe('The model or the effort is not a valid identifier. Nothing was saved.');
    expect(slot('text.light').querySelector('[data-notice]')?.classList.contains('error')).toBe(true);
    expect(root.textContent).not.toContain('SLOT_MODEL_INVALID');
    expect(text('text.light', '.model-facts')).toContain('gemma-4');
  });

  it('holds a class change until it is acknowledged, then saves it with the named class', /** The 409 flow. */ async () => {
    choose(field('text.light', 'backend'), 'anthropic-api');
    type(field('text.light', 'model'), 'model-nine');
    (slot('text.light').querySelector('[data-save]') as HTMLButtonElement).click();
    await settle(() => slot('text.light').querySelector('[data-acknowledge]') !== null, 'acknowledgement');

    const block = slot('text.light').querySelector('[data-acknowledge]') as HTMLElement;
    expect(normalize(block.querySelector('p')?.textContent)).toBe('This slot would change from the class Local to the class Metered.');
    expect(Array.from(block.querySelectorAll('li'), (item) => normalize(item.textContent))).toEqual(['Billed per use by the vendor', 'Prompts leave this machine for the API vendor']);
    expect(text('text.light', '[data-notice]')).toBe('This change needs your acknowledgement. Nothing was saved yet.');
    // Focus lands on the explanation, so a repeated Enter cannot confirm by accident.
    await settle(() => document.activeElement === block.querySelector('h4'), 'focus on the explanation');
    // Nothing was stored and the slot still shows the old assignment.
    expect(server.slots[0]['backend']).toBe('local');
    expect(text('text.light', '.model-facts')).toContain('local');
    expect(server.of('PUT', '/api/v1/settings/models')).toHaveLength(1);

    (block.querySelector('[data-confirm]') as HTMLButtonElement).click();
    await settle(() => slot('text.light').querySelector('[data-acknowledge]') === null && text('text.light', '[data-notice]') === 'The assignment was saved.', 'confirmed save');
    const puts = server.of('PUT', '/api/v1/settings/models');
    expect(puts).toHaveLength(2);
    expect(JSON.parse(puts[1].body!)).toEqual({ slot: 'text.light', backend: 'anthropic-api', model: 'model-nine', effort: 'low', acknowledgeClass: 'metered' });
    expect(slot('text.light').querySelector('[data-class]')?.getAttribute('data-class-id')).toBe('metered');
    expect(text('text.light', '[data-acknowledged]')).toBe(`You acknowledged the class Metered on ${WHEN}.`);
  });

  it('cancels a held class change without storing anything and returns focus to the save button', /** Cancelling is safe. */ async () => {
    choose(field('text.light', 'backend'), 'anthropic-api');
    type(field('text.light', 'model'), 'model-nine');
    (slot('text.light').querySelector('[data-save]') as HTMLButtonElement).click();
    await settle(() => slot('text.light').querySelector('[data-acknowledge]') !== null, 'acknowledgement');
    (slot('text.light').querySelector('[data-cancel]') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(slot('text.light').querySelector('[data-acknowledge]')).toBeNull();
    expect(text('text.light', '[data-notice]')).toBe('The class change was cancelled. Nothing was saved.');
    expect(document.activeElement).toBe(slot('text.light').querySelector('[data-save]'));
    expect(server.slots[0]['backend']).toBe('local');
    expect(server.of('PUT', '/api/v1/settings/models')).toHaveLength(1);
  });

  it('withdraws a held class change as soon as the draft changes', /** An acknowledgement covers one exact request. */ async () => {
    choose(field('text.light', 'backend'), 'anthropic-api');
    type(field('text.light', 'model'), 'model-nine');
    (slot('text.light').querySelector('[data-save]') as HTMLButtonElement).click();
    await settle(() => slot('text.light').querySelector('[data-acknowledge]') !== null, 'acknowledgement');
    type(field('text.light', 'model'), 'model-ten');
    fixture.detectChanges();
    expect(slot('text.light').querySelector('[data-acknowledge]')).toBeNull();
    expect(server.of('PUT', '/api/v1/settings/models')).toHaveLength(1);
  });

  it('needs a declared class for a custom endpoint and sends it', /** The only backend whose class the owner declares. */ async () => {
    expect(field('text.deliberate', 'declared')).toBeNull();
    choose(field('text.deliberate', 'backend'), 'openai-compatible');
    fixture.detectChanges();
    expect(Array.from(field('text.deliberate', 'declared').querySelectorAll('option'), (option) => option.value)).toEqual(['', 'local', 'metered']);
    type(field('text.deliberate', 'model'), 'model-seven');
    type(field('text.deliberate', 'effort'), 'high');
    (slot('text.deliberate').querySelector('[data-save]') as HTMLButtonElement).click();
    await settle(() => text('text.deliberate', '[data-notice]') !== '', 'incomplete notice');
    expect(server.of('PUT', '/api/v1/settings/models')).toHaveLength(0);

    choose(field('text.deliberate', 'declared'), 'local');
    (slot('text.deliberate').querySelector('[data-save]') as HTMLButtonElement).click();
    await settle(() => text('text.deliberate', '[data-notice]') === 'The assignment was saved.', 'saved');
    expect(JSON.parse(server.of('PUT', '/api/v1/settings/models')[0].body!)).toEqual(
      { slot: 'text.deliberate', backend: 'openai-compatible', model: 'model-seven', effort: 'high', declaredClass: 'local' });
    expect(slot('text.deliberate').querySelector('[data-class]')?.getAttribute('data-class-id')).toBe('local');
    // Switching away from the custom endpoint drops the declaration.
    choose(field('text.deliberate', 'backend'), 'local');
    fixture.detectChanges();
    expect(field('text.deliberate', 'declared')).toBeNull();
  });

  it('edits fallbacks up to the server limit and shows a same-class refusal', /** Add, remove and cross-class. */ async () => {
    const add = () => slot('text.light').querySelector('[data-add-fallback]') as HTMLButtonElement | null;
    for (let count = 0; count < 4; count++) { add()!.click(); fixture.detectChanges(); }
    expect(slot('text.light').querySelectorAll('[data-fallback]')).toHaveLength(4);
    expect(add()).toBeNull();
    expect(Array.from(slot('text.light').querySelectorAll('[data-fallback] legend'), (legend) => legend.textContent)).toEqual(['Fallback 1', 'Fallback 2', 'Fallback 3', 'Fallback 4']);
    expect(Array.from(slot('text.light').querySelectorAll('[data-remove-fallback]'), (button) => button.textContent)[2]).toBe('Remove fallback 3');

    (slot('text.light').querySelectorAll('[data-remove-fallback]')[3] as HTMLButtonElement).click();
    (slot('text.light').querySelectorAll('[data-remove-fallback]')[2] as HTMLButtonElement).click();
    (slot('text.light').querySelectorAll('[data-remove-fallback]')[1] as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(document.activeElement).toBe(slot('text.light').querySelector('[data-save]'));
    expect(add()).not.toBeNull();
    type(field('text.light', 'fb-0-model'), 'small-one');
    type(field('text.light', 'fb-0-effort'), 'low');
    (slot('text.light').querySelector('[data-save]') as HTMLButtonElement).click();
    await settle(() => text('text.light', '[data-notice]') === 'The assignment was saved.', 'saved with a fallback');
    expect(JSON.parse(server.of('PUT', '/api/v1/settings/models')[0].body!).fallbacks).toEqual([{ backend: 'local', model: 'small-one', effort: 'low' }]);
    expect(text('text.light', '[data-fallbacks]')).toBe('local · small-one · low');

    choose(field('text.light', 'fb-0-backend'), 'codex');
    (slot('text.light').querySelector('[data-save]') as HTMLButtonElement).click();
    await settle(() => text('text.light', '[data-notice]') === 'A fallback must stay in the same class as the main assignment. Nothing was saved.', 'crossing refused');
    expect(text('text.light', '[data-fallbacks]')).toBe('local · small-one · low');
  });

  it('probes the stored assignment and shows the stored result', /** Readiness checks. */ async () => {
    (slot('text.light').querySelector('[data-probe-button]') as HTMLButtonElement).click();
    await settle(() => text('text.light', '[data-notice]') === 'The check finished.', 'probe finished');
    expect(server.of('POST', '/api/v1/models/probe')).toHaveLength(1);
    expect(text('text.light', '[data-probe]')).toBe(`Unreachable · No adapter for this backend is installed in this engine. Checked ${WHEN} in 3 ms.`);
    expect(slot('text.light').querySelector('[data-probe]')?.getAttribute('data-probe-state')).toBe('unreachable');
    // The probe replaced the stored result only; an unsaved edit survives it.
    type(field('text.light', 'model'), 'edited-not-saved');
    (slot('text.light').querySelector('[data-probe-button]') as HTMLButtonElement).click();
    await settle(() => server.of('POST', '/api/v1/models/probe').length === 2 && text('text.light', '[data-notice]') === 'The check finished.', 'second probe');
    expect((field('text.light', 'model') as HTMLInputElement).value).toBe('edited-not-saved');
  });

  it('explains every reason the engine sends for a slot that is not ready', /** No known code may fall back to the generic text. */ async () => {
    const reasons: Readonly<Record<string, string>> = {
      'model-not-listed': 'The backend does not list this model. Use the name exactly as the backend lists it.',
      'sign-in-required': 'The runtime needs your sign-in. Run ./start.sh --login in the project folder.',
      'unsupported-auth': 'The runtime is signed in with a method the engine does not accept. Run ./start.sh --login again.',
      'runtime-unreachable': 'The runtime or the model server does not answer.',
      'model-server-starting': 'The model server is still starting.',
      'destination-not-configured': 'This backend is not set up. See Keys and budgets on this page.',
      'destination-protocol-mismatch': 'The gateway settings for this backend are wrong.',
      'key-missing': 'The key for this backend is missing or unreadable.',
      'key-rejected': 'The provider refused the key.',
      'gateway-unreachable': 'The gateway for hosted models does not answer.',
      'provider-unreachable': 'The service behind this backend does not answer.',
      'provider-error': 'The service behind this backend answered with an error.',
      'provider-rate-limited': 'The provider is limiting requests, or your credit or spending limit is used up.',
      'catalog-malformed': 'The model list of this service could not be read.',
      'model-lacks-structured-output': 'This model cannot give the structured answers the engine needs.',
      'effort-not-supported': 'This model does not accept this effort.',
      'image-server-busy': 'The image server is busy with other work.',
    };
    for (const [code, sentence] of Object.entries(reasons)) {
      server.probeCode = code;
      (slot('text.light').querySelector('[data-probe-button]') as HTMLButtonElement).click();
      await settle(() => text('text.light', '[data-probe]') === `Unreachable · ${sentence} Checked ${WHEN} in 3 ms.`, code);
    }
  });

  it('explains the reasons of a narration runtime in its own words', /** P20.3-D: two codes also exist for other backends. */ async () => {
    const reasons: Readonly<Record<string, string>> = {
      'runtime-unreachable': 'The runtime does not answer. Run ./start.sh --logs to see why.',
      'account-usage-limit': 'The account has reached its usage limit.',
      'connection-lost': 'The runtime does not answer. Run ./start.sh --logs to see why.',
      'key-rejected': 'The provider refused the key.',
    };
    for (const [code, sentence] of Object.entries(reasons)) {
      server.probeCode = code;
      (slot('text.standard').querySelector('[data-probe-button]') as HTMLButtonElement).click();
      await settle(() => text('text.standard', '[data-probe]') === `Unreachable · ${sentence} Checked ${WHEN} in 3 ms.`, code);
    }
  });

  it('keeps focusable controls enabled while a request runs and ignores repeated activation', /** Keyboard users keep their place. */ async () => {
    let release!: () => void;
    server.gate = new Promise<void>((accept) => { release = accept; });
    const save = slot('text.light').querySelector('[data-save]') as HTMLButtonElement;
    save.focus();
    save.click();
    save.click();
    await settle(() => text('text.light', '[data-notice]') === 'Saving the assignment…', 'in flight');
    expect(save.getAttribute('aria-disabled')).toBe('true');
    expect(save.disabled).toBe(false);
    expect(document.activeElement).toBe(save);
    expect(server.of('PUT', '/api/v1/settings/models')).toHaveLength(1);
    release();
    await settle(() => text('text.light', '[data-notice]') === 'The assignment was saved.', 'released');
    expect(save.getAttribute('aria-disabled')).toBeNull();
  });

  it('uses native controls only, so the panel is operable by keyboard', /** Tab, Enter and Space come from the platform. */ () => {
    const interactive = Array.from(root.querySelectorAll('button, input, select, a, [tabindex], [role="button"], [onclick]'));
    expect(interactive.length).toBeGreaterThan(20);
    for (const element of interactive) {
      // The only links are those to the licenses of catalog models.
      if (element.localName === 'a') { expect(element.closest('[data-license]'), element.outerHTML.slice(0, 80)).not.toBeNull(); continue; }
      expect(['button', 'input', 'select', 'h4'], element.outerHTML.slice(0, 80)).toContain(element.localName);
      // Only the acknowledgement heading takes programmatic focus; nothing joins the tab order by tabindex.
      if (element.hasAttribute('tabindex')) expect(element.getAttribute('tabindex')).toBe('-1');
      if (element.localName === 'button') expect(['button', 'submit']).toContain((element as HTMLButtonElement).type);
    }
    expect(root.querySelector('[role="button"], [onclick]')).toBeNull();
    // Enter in a text field submits its form through the one submit button.
    for (const form of Array.from(root.querySelectorAll('form'))) {
      expect(form.querySelectorAll('button[type="submit"]')).toHaveLength(1);
      expect(form.querySelector('fieldset > legend')?.textContent).toBe('Change the assignment');
    }
    // Every field has a programmatic label.
    for (const control of Array.from(root.querySelectorAll('input, select'))) {
      expect(root.querySelector(`label[for="${control.id}"]`), control.id).not.toBeNull();
    }
    expect(root.querySelector('[role="status"][data-notice]')).not.toBeNull();
  });
});

describe('Models panel advice', /** Register advice checks (P21.3-F.5). */ () => {
  let server: ModelsServer;
  let fixture: ComponentFixture<ModelsPanel>;
  let root: HTMLElement;

  afterEach(/** Destroying the fixture aborts requests still in flight. */ () => TestBed.resetTestingModule());

  /** Mount the panel with fields of the advice replaced, or with no advice route at all, and wait for the outcome. */
  async function mount(over: Record<string, unknown> | null = {}): Promise<void> {
    server = new ModelsServer();
    server.advice = over === null ? null : { ...initialAdvice(), ...over };
    TestBed.configureTestingModule({ providers: [{ provide: LIBRARY_FETCH, useValue: server.fetch }] });
    fixture = TestBed.createComponent(ModelsPanel);
    root = fixture.nativeElement as HTMLElement;
    fixture.detectChanges();
    await until(fixture, () => ![undefined, '', 'Reading the advice…'].includes(root.querySelector('[data-advice-state]')?.textContent?.trim()), 'advice');
  }

  const text = (selector: string): string => normalize(root.querySelector(selector)?.textContent);
  const lines = (selector: string): string[] => Array.from(root.querySelectorAll(selector), (item) => normalize(item.textContent));
  const field = (slot: string, name: string): HTMLInputElement => root.querySelector(`#model-${slot.replace('.', '-')}-${name}`) as HTMLInputElement;
  const press = (selector: string): void => { (root.querySelector(selector) as HTMLButtonElement).click(); fixture.detectChanges(); };
  /** What a slot's form holds: backend, model and effort (no effort for images). */
  const draft = (slot: string): (string | undefined)[] => [field(slot, 'backend').value, field(slot, 'model').value, field(slot, 'effort')?.value];
  /** Values the native suggestion list of a field offers, or null when the field has no list. */
  const suggestions = (slot: string, name: string): string[] | null => {
    const id = field(slot, name).getAttribute('list');
    return id === null ? null : Array.from(root.querySelectorAll(`datalist[id="${id}"] option`), (option) => (option as HTMLOptionElement).value);
  };

  it('shows what fits, what is installed and the name to assign', /** A ready profile. */ async () => {
    await mount();
    expect(text('[data-advice-state]')).toBe(`Profile of ${WHEN}: NVIDIA GeForce RTX 4070, 11,012 MiB of GPU memory free.`);
    expect(lines('[data-host-notes] li')).toEqual([
      'GPU access from a container was not tested. Run ./start.sh --models profile --gpu-check.',
      'One memory module is installed, so models on the processor run slower.']);
    expect(lines(`[data-model="${LOCAL_TEXT}"] > ul > li`)).toEqual(['Fits in the GPU memory', 'Needs about 8,413 MiB with a context of 32,768 tokens', 'Installed',
      `Name to assign: ${LOCAL_TEXT}`, 'License: apache-2.0', 'Estimated size, not measured.', 'Italian support is not confirmed.']);
    expect(lines('[data-advice] .badge')).toEqual(['Recommended', 'Recommended']);
    // The name to assign differs from the ID the fetch command takes.
    const other = lines('[data-model="qwen3.5-9b-q4_k_m"] > ul > li');
    expect(other).toContain('Not installed. Download it below or with ./start.sh --models fetch qwen3.5-9b-q4_k_m.');
    expect(other).toContain('Name to assign: Qwen3.5-9B-Q4_K_M');
    expect(lines('[data-model="gemma-4-26b-a4b-it-qat-q4_0"] > ul > li').slice(0, 3)).toEqual(
      ['Too large for this computer', 'Needs about 18,000 MiB', 'The local server is not running, so installed files are not known.']);
    expect(lines('[data-model="anima-aesthetic-v1.1"] > ul > li')).toContain('Draws in an anime or illustrated style.');
    expect(lines('[data-presets] button')).toEqual(['Fill the forms: Everything on this computer', 'Fill the forms: Local, with the runtime for deliberate text',
      'Fill the forms: Text on the runtime']);
    expect(server.of('GET', '/api/v1/models/advice')).toHaveLength(1);
  });

  it('says how to write a profile when there is none, one that cannot be read, or no usable GPU', /** Each state has a sentence. */ async () => {
    const none = { generatedAt: null, gpu: null, gpuTotalMiB: null, gpuFreeMiB: null, containerMemoryMiB: null };
    const states: [Record<string, unknown>, string][] = [
      [{ ...none, state: 'missing' }, 'There is no hardware profile yet. Run ./start.sh --models profile, then ./start.sh.'],
      [{ ...none, state: 'invalid' }, 'The hardware profile could not be read. Run ./start.sh --models profile again, then ./start.sh.'],
      [{ ...none, state: 'ready', generatedAt: AT, containerMemoryMiB: 7823 }, `Profile of ${WHEN}: no usable NVIDIA GPU was found.`],
    ];
    for (const [profile, sentence] of states) {
      await mount({ profile, hostNotes: [], text: [], image: [], presets: [] });
      expect(text('[data-advice-state]')).toBe(sentence);
      expect(root.querySelector('[data-model], [data-presets], [data-host-notes]')).toBeNull();
      // The offers do not need a profile.
      expect(suggestions('text.light', 'model')).toEqual([LOCAL_TEXT]);
      TestBed.resetTestingModule();
    }
  });

  it('fills the four forms from a set and saves nothing', /** The owner still saves each slot. */ async () => {
    await mount();
    press('[data-preset="local-only"] button');
    for (const slot of ['text.light', 'text.standard', 'text.deliberate']) expect(draft(slot), slot).toEqual(['local', LOCAL_TEXT, 'none']);
    expect(draft('image')).toEqual(['local-image', 'anima-aesthetic-v1.1', undefined]);
    // The fallback of another class goes with the backend it belonged to.
    expect(root.querySelector('[data-slot="text.standard"] [data-fallback]')).toBeNull();
    expect(text('[data-preset-notice]')).toBe('The forms were filled. Save each slot you want to change.');
    expect(server.calls.filter((call) => call.method !== 'GET')).toEqual([]);
    expect(lines('[data-slot="text.light"] .model-facts dd')).toEqual(['local', 'gemma-4', 'low']);

    // Saving one of them still needs the acknowledgement of its new class.
    press('[data-slot="text.standard"] [data-save]');
    await until(fixture, () => root.querySelector('[data-slot="text.standard"] [data-acknowledge]') !== null, 'held class change');
    expect(server.slots[1]['backend']).toBe('codex');
    // Applying another set withdraws the held request, like any edit.
    press('[data-preset="hybrid"] button');
    expect(root.querySelector('[data-acknowledge]')).toBeNull();
  });

  it('keeps what was typed when a set names only the backend', /** A null model leaves the choice to the owner. */ async () => {
    await mount();
    type(field('text.deliberate', 'model'), 'my-model');
    type(field('text.deliberate', 'effort'), 'high');
    press('[data-preset="cloud-first"] button');
    expect(draft('text.deliberate')).toEqual(['codex', 'my-model', 'high']);
    // The stored assignment on the same backend stays with its fallback; a slot that changes backend starts empty.
    expect(draft('text.standard')).toEqual(['codex', 'model-one', 'medium']);
    expect(root.querySelectorAll('[data-slot="text.standard"] [data-fallback]')).toHaveLength(1);
    expect(draft('text.light')).toEqual(['codex', '', '']);
  });

  it('suggests the names the chosen backend offers and accepts any other', /** Native lists, no restriction. */ async () => {
    await mount();
    expect(suggestions('text.light', 'model')).toEqual([LOCAL_TEXT]);
    // The stored name is not among the offers, so no effort is suggested for it.
    expect(suggestions('text.light', 'effort')).toBeNull();
    type(field('text.light', 'model'), LOCAL_TEXT);
    fixture.detectChanges();
    expect(suggestions('text.light', 'effort')).toEqual(['none', 'low']);
    choose(field('text.light', 'backend'), 'codex');
    fixture.detectChanges();
    expect(suggestions('text.light', 'model')).toEqual(['model-one', 'model-five']);
    choose(field('text.light', 'backend'), 'claude');
    fixture.detectChanges();
    expect(suggestions('text.light', 'model')).toBeNull();
    expect(suggestions('image', 'model')).toEqual(['anima-aesthetic-v1.1']);
  });

  it('explains a set this computer cannot run and a note it does not know', /** Raw codes never reach the page. */ async () => {
    const advice = initialAdvice();
    const sets = (advice['presets'] as Record<string, unknown>[]).map((preset) => preset['name'] === 'local-only' ? { ...preset, available: false, slots: [] } : preset);
    await mount({ presets: sets, hostNotes: ['a-later-note', 'constructor'] });
    expect(text('[data-preset="local-only"]')).toBe('Everything on this computer: Needs a local text model that fits this computer.');
    expect(root.querySelector('[data-preset="local-only"] button')).toBeNull();
    expect(lines('[data-host-notes] li')).toEqual(Array(2).fill('The advisor added a note this page does not know.'));
    expect(root.textContent).not.toContain('a-later-note');
  });

  it('leaves the four slots working when the advice cannot be read', /** Advice is optional. */ async () => {
    await mount(null);
    expect(text('[data-advice-state]')).toBe('The advice could not be read. The slots below still work.');
    expect(root.querySelectorAll('[data-slot]')).toHaveLength(4);
    expect(suggestions('text.light', 'model')).toBeNull();
    type(field('text.light', 'model'), 'gemma-4-large');
    press('[data-slot="text.light"] [data-save]');
    await until(fixture, () => text('[data-slot="text.light"] [data-notice]') === 'The assignment was saved.', 'saved');
  });
});

describe('Models panel keys and budgets', /** Register checks of hosted services (P21.3-E.7). */ () => {
  let server: ModelsServer;
  let fixture: ComponentFixture<ModelsPanel>;
  let root: HTMLElement;

  afterEach(/** Destroying the fixture aborts requests still in flight. */ () => TestBed.resetTestingModule());

  /** Mount the panel against a server the test can change first, and wait for the outcome of the keys section. */
  async function mount(change: (server: ModelsServer) => void = () => undefined): Promise<void> {
    server = new ModelsServer();
    change(server);
    TestBed.configureTestingModule({ providers: [{ provide: LIBRARY_FETCH, useValue: server.fetch }] });
    fixture = TestBed.createComponent(ModelsPanel);
    root = fixture.nativeElement as HTMLElement;
    fixture.detectChanges();
    await until(fixture, () => !['', 'Reading keys and budgets…'].includes(text('[data-keys-state]')), 'keys and budgets');
  }

  const text = (selector: string): string => normalize(root.querySelector(selector)?.textContent);
  const lines = (selector: string): string[] => Array.from(root.querySelectorAll(selector), (item) => normalize(item.textContent));
  const facts = (service: string): string[] => lines(`[data-service="${service}"] [data-facts] li`);
  const press = (selector: string): void => { (root.querySelector(selector) as HTMLButtonElement).click(); fixture.detectChanges(); };
  /** The initial report with fields of one backend replaced. */
  const report = (backend: string, over: Record<string, unknown>): Record<string, unknown> => ({ gateway: 'ready',
    backends: (initialBackends()['backends'] as Record<string, unknown>[]).map((entry) => entry['backend'] === backend ? { ...entry, ...over } : entry) });
  /** Store an assignment of a hosted text backend in the light slot. */
  const hosted = (fake: ModelsServer): void => {
    fake.slots[0] = wireSlot('text.light', { source: 'settings', backend: 'openai-compatible', model: 'model-six', effort: 'default', class: CLASS_BADGES.metered, updatedAt: AT });
  };

  it('shows the key, the calls and the commands of every hosted service', /** Only the four behind the gateway. */ async () => {
    await mount();
    expect(text('[data-keys-state]')).toBe('The gateway for hosted models is running.');
    expect(Array.from(root.querySelectorAll('[data-service]'), (item) => item.getAttribute('data-service')))
      .toEqual(['openai-compatible', 'anthropic-api', 'openai-images', 'a1111-http']);
    expect(facts('openai-compatible')).toEqual(['Key loaded', 'Today: 3 of 200 calls', 'This month: 1,041 of 2,000 calls']);
    expect(facts('anthropic-api')).toEqual(['Key missing or unreadable', 'Today: 0 of 200 calls', 'This month: 0 of 2,000 calls']);
    expect(facts('openai-images')).toEqual(['Not set up']);
    expect(facts('a1111-http')).toEqual(['No key needed', 'No call limit is set.']);
    expect(lines('[data-service="openai-compatible"] [data-commands] code')).toEqual(['./start.sh --models key set openai', './start.sh --models key set compatible --url URL']);
    expect(lines('[data-service="anthropic-api"] [data-commands] code')).toEqual(['./start.sh --models key set anthropic']);
    expect(lines('[data-service="openai-images"] [data-commands] code')).toEqual(['./start.sh --models key set openai', './start.sh --models key set images-compatible --url URL']);
    expect(lines('[data-service="a1111-http"] [data-commands] code')).toEqual(['./start.sh --models key set a1111 --url URL']);
    expect(lines('[data-keys] > ul:not([data-services]) code')).toEqual(['./start.sh --with-api', './start.sh --models budget BACKEND --daily N --monthly N']);
    // It reports and asks for nothing.
    expect(root.querySelector('[data-keys]')!.querySelector('a, button, input, select, textarea')).toBeNull();
    expect(server.of('GET', '/api/v1/models/backends')).toHaveLength(1);
  });

  it('does not call a service missing while the gateway gives no answer', /** Only the gateway knows. */ async () => {
    const silent = ['codex', 'claude', 'local', 'openai-compatible', 'anthropic-api', 'local-image', 'a1111-http', 'openai-images']
      .map((backend) => wireBackend(backend, backend === 'openai-compatible' ? { state: 'unavailable', code: 'gateway-unreachable' } : {}));
    const states: [string, string][] = [['not-configured', 'The gateway for hosted models is not part of this start.'], ['unreachable', 'The gateway for hosted models does not answer.']];
    for (const [gateway, sentence] of states) {
      await mount((fake) => { fake.backends = { gateway, backends: silent }; });
      expect(text('[data-keys-state]')).toBe(sentence);
      for (const service of ['openai-compatible', 'anthropic-api', 'openai-images', 'a1111-http']) expect(facts(service), service).toEqual(['Not known without the gateway']);
      expect(lines('[data-keys] code')).toContain('./start.sh --with-api');
      TestBed.resetTestingModule();
    }
  });

  it('names a refused key, wrong gateway settings and a count that cannot be read', /** Known problems beside the key state. */ async () => {
    const budget = { daily: { cap: 200, used: null }, monthly: { cap: 2000, used: null } };
    await mount((fake) => { fake.backends = report('openai-compatible', { state: 'unavailable', code: 'key-rejected', budget }); });
    expect(facts('openai-compatible')).toEqual(['Key loaded', 'The provider refused the key.', 'The number of calls used cannot be read, so calls to this service are refused.']);
    TestBed.resetTestingModule();
    await mount((fake) => { fake.backends = report('anthropic-api', { state: 'unavailable', code: 'destination-protocol-mismatch', key: null, budget: null }); });
    expect(facts('anthropic-api')).toEqual(['Not set up', 'The gateway settings for this backend are wrong.']);
  });

  it('leaves the slots and the advice working when the state cannot be read', /** The section is optional. */ async () => {
    await mount((fake) => { fake.backends = null; });
    expect(text('[data-keys-state]')).toBe('The state of keys and budgets could not be read. The slots below still work.');
    expect(root.querySelector('[data-service]')).toBeNull();
    await until(fixture, () => root.querySelector('[data-model]') !== null, 'advice');
    press('[data-slot="text.light"] [data-save]');
    await until(fixture, () => text('[data-slot="text.light"] [data-notice]') === 'The assignment was saved.', 'saved');
  });

  it('offers the live test only for a stored hosted text backend and says what it costs', /** Never for images, a runtime or a local model. */ async () => {
    await mount((fake) => {
      hosted(fake);
      fake.slots[3] = wireSlot('image', { source: 'settings', backend: 'openai-images', model: 'picture-one', effort: 'none', class: CLASS_BADGES.metered, updatedAt: AT });
    });
    expect(Array.from(root.querySelectorAll('[data-live-probe-button]'), (button) => button.closest('[data-slot]')!.getAttribute('data-slot'))).toEqual(['text.light']);
    const button = root.querySelector('[data-live-probe-button]') as HTMLButtonElement;
    expect(normalize(button.textContent)).toBe('Test with one request');
    expect(text(`#${button.getAttribute('aria-describedby')}`)).toBe('Sends one short request with no game content. It counts against your call limit and may be billed.');
    // Choosing a hosted backend in the form is not enough: the test uses the stored assignment.
    choose(root.querySelector('#model-text-standard-backend'), 'anthropic-api');
    fixture.detectChanges();
    expect(root.querySelectorAll('[data-live-probe-button]')).toHaveLength(1);
  });

  it('sends one live request, shows its result and counts the calls again', /** The one paid action of the panel. */ async () => {
    await mount(hosted);
    press('[data-live-probe-button]');
    await until(fixture, () => text('[data-slot="text.light"] [data-notice]') === 'The model answered the test request.', 'live test');
    expect(server.of('POST', '/api/v1/models/probe').map((call) => JSON.parse(call.body!))).toEqual([{ slot: 'text.light', live: true }]);
    expect(text('[data-slot="text.light"] [data-probe]')).toBe(`Ready · Checked ${WHEN} in 900 ms.`);
    await until(fixture, () => facts('openai-compatible')[1] === 'Today: 4 of 200 calls', 'new count');
    expect(facts('openai-compatible')[2]).toBe('This month: 1,042 of 2,000 calls');

    // The ordinary check stays free and does not read the counts again.
    const reads = server.of('GET', '/api/v1/models/backends').length;
    press('[data-probe-button]');
    await until(fixture, () => text('[data-slot="text.light"] [data-notice]') === 'The check finished.', 'free check');
    expect(JSON.parse(server.of('POST', '/api/v1/models/probe')[1].body!)).toEqual({ slot: 'text.light' });
    expect(server.of('GET', '/api/v1/models/backends')).toHaveLength(reads);
  });

  it('explains every way a live test can fail', /** No known code may fall back to the generic text. */ async () => {
    const form = 'The model answered, but not in the required form.';
    const silence = 'No answer arrived, so the result is not known. The request may still be billed.';
    const reasons: Readonly<Record<string, string>> = {
      'model-unknown': 'The provider does not know this model.', 'turn-rejected': 'The provider rejected the request. Check the model and the effort.',
      'provider-refused': 'The model refused the test request.', 'response-refused': 'The gateway refused the answer of the provider.',
      'gateway-busy': 'The gateway is busy. Try again shortly.', 'budget-exhausted-daily': 'The call limit of today is used up.',
      'budget-exhausted-monthly': 'The call limit of this month is used up.', 'budget-unavailable': 'The call counts cannot be read, so calls with a limit are refused.',
      'live-reply-invalid': form, 'malformed-completion': form, 'output-truncated': form, 'empty-output': form, 'unexpected-finish': form, 'tool-call-refused': form,
      'connection-lost': silence, timeout: silence,
    };
    await mount(hosted);
    for (const [code, sentence] of Object.entries(reasons)) {
      server.liveCode = code;
      press('[data-live-probe-button]');
      // Two codes can share a sentence, so wait for the request as well.
      const sent = server.of('POST', '/api/v1/models/probe').length;
      await until(fixture, () => server.of('POST', '/api/v1/models/probe').length >= sent && text('[data-slot="text.light"] [data-notice]') === 'The check finished.', code);
      expect(text('[data-slot="text.light"] [data-probe]'), code).toBe(`Not ready · ${sentence} Checked ${WHEN} in 900 ms.`);
    }
    expect(server.of('POST', '/api/v1/models/probe')).toHaveLength(Object.keys(reasons).length);
  });

  it('explains the effort of a hosted backend beside its field', /** The word `default` is not guessable. */ async () => {
    await mount();
    const hint = (): string => (root.querySelector('#model-text-light-effort') as HTMLElement).getAttribute('aria-describedby')!
      .split(' ').map((id) => text(`#${id}`)).join(' ');
    expect(hint()).toBe('Lowercase letters only, as the backend names it.');
    choose(root.querySelector('#model-text-light-backend'), 'anthropic-api');
    fixture.detectChanges();
    expect(hint()).toBe('Lowercase letters only, as the backend names it. Write default to let the provider choose.');
  });
});

describe('Models panel failures', /** Register failure checks. */ () => {
  afterEach(/** Destroying the fixture aborts requests still in flight. */ () => TestBed.resetTestingModule());

  /** Mount the panel and wait for the failure state. */
  async function failed(configure: (server: ModelsServer) => void): Promise<{ fixture: ComponentFixture<ModelsPanel>; server: ModelsServer }> {
    const server = new ModelsServer();
    configure(server);
    TestBed.configureTestingModule({ providers: [{ provide: LIBRARY_FETCH, useValue: server.fetch }] });
    const fixture = TestBed.createComponent(ModelsPanel);
    fixture.detectChanges();
    await until(fixture, () => (fixture.nativeElement as HTMLElement).querySelector('[data-retry]') !== null, 'failure');
    return { fixture, server };
  }

  it('explains an outage and loads the slots when the owner retries', /** A retry recovers. */ async () => {
    const { fixture, server } = await failed((fake) => { fake.outage = 503; });
    const root = fixture.nativeElement as HTMLElement;
    expect(normalize(root.querySelector('[data-models-state]')?.textContent)).toBe('Model settings could not be reached. Nothing was changed; try again.');
    expect(root.querySelector('[data-slot]')).toBeNull();
    server.outage = null;
    (root.querySelector('[data-retry]') as HTMLButtonElement).click();
    await until(fixture, () => root.querySelectorAll('[data-slot]').length === 4, 'recovered');
    expect(root.querySelector('[data-retry]')).toBeNull();
  });

  it('tells a non-owner session that model settings are for the owner', /** Owner-only, seen from the page. */ async () => {
    const { fixture } = await failed((fake) => { fake.denyNext = 2; });
    const root = fixture.nativeElement as HTMLElement;
    expect(normalize(root.querySelector('[data-models-state]')?.textContent))
      .toBe('This browser session is not allowed to use model settings. Reload the page; only the installation owner can open them.');
    expect(root.querySelector('[data-slot]')).toBeNull();
  });
});
