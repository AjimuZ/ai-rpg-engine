/**
 * Checks of the downloads section in Settings → Models (P21.3-F.11): what each start shows, the acceptance of a license before
 * a download, its progress, its ends and its cancellation, the refusals, and the advice that is read again after a finished
 * download. A simulated owner server replaces `fetch`; nothing is downloaded.
 */
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { afterEach, describe, expect, it } from 'vitest';
import { LIBRARY_FETCH } from '../library/saved-library-client';
import { MODEL_DOWNLOAD_POLL_MS } from './models-downloads';
import { LOCAL_IMAGE, LOCAL_TEXT, ModelsServer, readyDownloads, wireJob } from './models-fixtures';
import { ModelsPanel } from './models-panel';

const OTHER_TEXT = 'qwen3.5-9b-q4_k_m';
const LARGE_TEXT = 'gemma-4-26b-a4b-it-qat-q4_0';

/** Collapse whitespace runs so template indentation does not affect comparisons. */
function normalize(value: string | null | undefined): string {
  return (value ?? '').replace(/\s+/g, ' ').trim();
}

describe('Models panel downloads', /** Register download checks. */ () => {
  let server: ModelsServer;
  let fixture: ComponentFixture<ModelsPanel>;
  let root: HTMLElement;

  afterEach(/** Destroying the fixture ends the reads. */ () => TestBed.resetTestingModule());

  /** Wait in real time until a predicate holds; polls are 5 ms apart here. */
  async function until(ready: () => boolean, label: string): Promise<void> {
    for (let attempt = 0; attempt < 400 && !ready(); attempt++) {
      await new Promise<void>((accept) => setTimeout(accept, 2));
      fixture.detectChanges();
    }
    expect(ready(), label).toBe(true);
  }

  /** Mount the panel over a downloads body, or over no such route at all, and wait for the first answer. */
  async function mount(downloads: Record<string, unknown> | null = readyDownloads()): Promise<void> {
    server = new ModelsServer();
    server.downloads = downloads;
    TestBed.configureTestingModule({ providers: [{ provide: LIBRARY_FETCH, useValue: server.fetch }, { provide: MODEL_DOWNLOAD_POLL_MS, useValue: 5 }] });
    fixture = TestBed.createComponent(ModelsPanel);
    root = fixture.nativeElement as HTMLElement;
    fixture.detectChanges();
    await until(() => !['', 'Reading the list of models…'].includes(text('[data-downloads-state]')) && root.querySelector('[data-advice] [data-model]') !== null, 'downloads');
  }

  const text = (selector: string): string => normalize(root.querySelector(selector)?.textContent);
  const lines = (selector: string): string[] => Array.from(root.querySelectorAll(selector), (item) => normalize(item.textContent));
  const row = (id: string): HTMLElement => root.querySelector(`[data-download="${id}"]`) as HTMLElement;
  const facts = (id: string): string[] => Array.from(row(id).querySelector('ul')!.children, (item) => normalize(item.textContent));
  const button = (id: string): HTMLButtonElement => row(id).querySelector('[data-download-start]') as HTMLButtonElement;
  const box = (id: string): HTMLInputElement => row(id).querySelector('input[type="checkbox"]') as HTMLInputElement;
  const notice = (): string => text('[data-download-notice]');
  const starts = () => server.of('POST', '/api/v1/models/downloads');
  const reads = () => server.of('GET', '/api/v1/models/downloads').length;
  /** Accept the license of a model and press its button. */
  const request = (id: string): void => { box(id).click(); fixture.detectChanges(); button(id).click(); fixture.detectChanges(); };
  /** Replace the download that the service reports. */
  const report = (over: Record<string, unknown>): void => { server.downloads = { ...server.downloads!, job: wireJob(over) }; };

  it('lists the catalog and the start commands when this start has no local backend', /** A plain start downloads nothing. */ async () => {
    server = new ModelsServer();
    await mount(server.downloads);
    expect(text('[data-downloads-state]')).toBe('Downloads are not part of this start. To use local text or image models, start the game with one of these commands:');
    expect(lines('[data-start-commands] code')).toEqual(['./start.sh --with-models', './start.sh --with-images']);
    expect(root.querySelectorAll('[data-download]')).toHaveLength(2);
    expect(root.querySelector('[data-downloads] input, [data-download-start], [data-download-cancel], [data-downloads-retry]')).toBeNull();
    expect((root.querySelector('[data-download-kind="text"]') as HTMLDetailsElement).open).toBe(false);
    // The state of the files is not known, so nothing calls a model missing.
    expect(facts(LOCAL_TEXT)).toEqual(['Size: 7.0 GB', 'Fits in the GPU memory', 'License: apache-2.0', 'The license allows commercial use.', 'Published by an example laboratory.']);
  });

  it('shows size, fit, files, license and notes, and offers only what can be downloaded', /** Everything before the consent. */ async () => {
    await mount();
    expect(text('[data-downloads-state]')).toBe('The download service is ready. Free disk space: 12.0 GB.');
    expect(lines('[data-download-kind] > summary')).toEqual(['Text models', 'Image models']);
    expect((root.querySelector('[data-download-kind="image"]') as HTMLDetailsElement).open).toBe(true);
    expect(facts(LOCAL_IMAGE)).toEqual(['Size: 5.6 GB', 'Fits in the GPU memory', 'Some of its files are missing', 'License: circlestone-labs-non-commercial-1.2',
      'The license has extra limits, such as no commercial use. Read it first.', 'Can produce explicit content; safe defaults apply.',
      'Use in paid services is not allowed.', 'Published by an example laboratory.']);
    expect(facts(LARGE_TEXT).slice(0, 4)).toEqual(['Size: 14.4 GB', 'Too large for this computer', 'Not installed', 'There is not enough free disk space for it.']);
    expect(facts(LOCAL_TEXT)).toContain('Installed');
    expect(facts('conflicting')).toContain('Cannot be downloaded: another file in the model folder has the name of one of its files');
    expect(Array.from(root.querySelectorAll('[data-downloads] .badge'), (badge) => badge.closest('[data-download]')!.getAttribute('data-download'))).toEqual([LOCAL_TEXT, LOCAL_IMAGE]);
    expect(lines('[data-download-start]')).toEqual(['Download Gemma 4 26B', 'Download Qwen3.5 9B', 'Download Anima Aesthetic v1.1']);
    const link = row(LOCAL_IMAGE).querySelector('a')!;
    expect(link.getAttribute('href')).toBe('https://example.org/anima');
    expect(link.rel).toBe('noopener noreferrer');
    expect(row(LOCAL_IMAGE).querySelector('label')!.htmlFor).toBe(box(LOCAL_IMAGE).id);
  });

  it('asks for the license before it sends anything', /** No consent, no request. */ async () => {
    await mount();
    button(LOCAL_IMAGE).click();
    fixture.detectChanges();
    expect(notice()).toBe('Read the license and tick its box before you start the download.');
    // An acceptance that is taken back, and one for another model, do not count.
    box(LOCAL_IMAGE).click();
    box(LOCAL_IMAGE).click();
    box(OTHER_TEXT).click();
    fixture.detectChanges();
    button(LOCAL_IMAGE).click();
    fixture.detectChanges();
    expect(notice()).toContain('Read the license');
    expect(starts()).toHaveLength(0);
  });

  it('starts one download, follows it to its end and reads the advice again', /** The whole path. */ async () => {
    await mount();
    request(LOCAL_IMAGE);
    await until(() => notice().startsWith('Downloading'), 'running');
    expect(notice()).toBe('Downloading Anima Aesthetic v1.1. You can leave this page.');
    expect(starts().map((call) => JSON.parse(call.body!))).toEqual([{ model: LOCAL_IMAGE, license: 'circlestone-labs-non-commercial-1.2' }]);
    // A second one is not requested while the first runs.
    request(OTHER_TEXT);
    expect(button(OTHER_TEXT).getAttribute('aria-disabled')).toBe('true');
    expect(starts()).toHaveLength(1);

    report({ receivedBytes: 2_814_085_999 });
    await until(() => text('[data-download-progress]') === '2.8 of 5.6 GB received (50%)', 'progress');
    const bar = root.querySelector('[data-downloads] progress') as HTMLProgressElement;
    expect([bar.getAttribute('value'), bar.getAttribute('max')]).toEqual(['2814085999', '5628171998']);
    expect(root.querySelector(`#${bar.getAttribute('aria-labelledby')}`)).not.toBeNull();

    const advice = server.of('GET', '/api/v1/models/advice').length;
    const image = (server.downloads!['models'] as Record<string, unknown>[]).map((model) => model['id'] === LOCAL_IMAGE ? { ...model, state: 'installed' } : model);
    server.downloads = { ...server.downloads!, models: image, job: wireJob({ state: 'completed', receivedBytes: 5_628_171_998 }) };
    await until(() => notice() === 'Anima Aesthetic v1.1 was downloaded. Assign it to a slot below to use it.', 'completed');
    expect(root.querySelector('[data-downloads] progress, [data-download-cancel]')).toBeNull();
    expect(button(LOCAL_IMAGE)).toBeNull();
    await until(() => server.of('GET', '/api/v1/models/advice').length === advice + 1, 'advice read again');
    // Nothing runs, so the reads stop, and the finished download is announced once.
    const settled = reads();
    await new Promise<void>((accept) => setTimeout(accept, 60));
    expect(reads()).toBe(settled);
    expect(server.of('GET', '/api/v1/models/advice')).toHaveLength(advice + 1);
    expect(server.of('PUT', '/api/v1/settings/models')).toHaveLength(0);
  });

  it('asks the running download to stop once and says that nothing was installed', /** Cancelling is safe. */ async () => {
    await mount({ ...readyDownloads(), job: wireJob({ receivedBytes: 1_000_000_000 }) });
    // A download that runs already is followed when the page opens.
    await until(() => root.querySelector('[data-download-cancel]') !== null, 'followed');
    const stop = root.querySelector('[data-download-cancel]') as HTMLButtonElement;
    stop.click();
    stop.click();
    await until(() => notice() === 'Stopping the download of Anima Aesthetic v1.1…', 'stopping');
    expect(stop.getAttribute('aria-disabled')).toBe('true');
    expect(server.of('POST', '/api/v1/models/downloads/cancel')).toHaveLength(1);
    report({ state: 'cancelled', receivedBytes: 1_000_000_000 });
    await until(() => notice() === 'The download of Anima Aesthetic v1.1 was cancelled. Nothing was installed.', 'cancelled');
  });

  it('explains every way a download can fail', /** No known code may fall back to the generic text. */ async () => {
    const sentences = new Set<string>();
    for (const error of ['source-refused', 'source-unreachable', 'size-mismatch', 'digest-mismatch', 'file-conflict', 'no-space', 'directory-failure', 'internal-error']) {
      await mount({ ...readyDownloads(), job: wireJob({ state: 'failed', error }) });
      expect(notice(), error).toMatch(/^Anima Aesthetic v1\.1 was not downloaded\. ./);
      expect(notice(), error).not.toContain('one this page does not know');
      expect(root.querySelector('[data-download-notice]')!.classList.contains('error'), error).toBe(true);
      sentences.add(notice());
      TestBed.resetTestingModule();
    }
    expect(sentences.size, 'the two wrong files share a sentence').toBe(7);
    await mount({ ...readyDownloads(), job: wireJob({ state: 'failed', error: 'something-new' }) });
    expect(notice()).toBe('Anima Aesthetic v1.1 was not downloaded. The reason is one this page does not know.');
    expect(root.textContent).not.toContain('something-new');
  });

  it('shows the reason of a refusal and reads the list again', /** Fixed codes only. */ async () => {
    await mount();
    server.downloadRefusal = { status: 409, code: 'MODEL_DOWNLOAD_LICENSE_CHANGED' };
    const before = reads();
    request(LOCAL_IMAGE);
    await until(() => notice() !== '', 'refused');
    expect(notice()).toBe('The license of this model is not the one shown here. Nothing was downloaded. Reload the page and read it again.');
    expect(reads()).toBe(before + 1);
    expect(root.textContent).not.toContain('MODEL_DOWNLOAD');
  });

  it('follows a download that started although its answer was lost', /** The list decides, not the lost reply. */ async () => {
    await mount();
    server.downloadRefusal = { status: 503, code: 'MODEL_DOWNLOAD_UNAVAILABLE' };
    server.downloads = { ...readyDownloads(), job: wireJob({ receivedBytes: 1 }) };
    request(LOCAL_IMAGE);
    await until(() => notice().startsWith('Downloading'), 'running after all');
    expect(root.querySelector('[data-download-cancel]')).not.toBeNull();
  });

  it('keeps a running download on the page while the service gives no answer', /** One lost read is not an end. */ async () => {
    await mount({ ...readyDownloads(), job: wireJob({ receivedBytes: 1_000_000_000 }) });
    const known = server.downloads!;
    server.downloads = { ...known, service: 'unreachable', freeBytes: null, job: null,
      models: (known['models'] as Record<string, unknown>[]).map((model) => ({ ...model, state: null })) };
    await until(() => text('[data-downloads-state]') === 'The download service does not answer.', 'unreachable');
    expect(notice()).toBe('Downloading Anima Aesthetic v1.1. You can leave this page.');
    server.downloads = { ...known, job: wireJob({ state: 'cancelled' }) };
    await until(() => notice().endsWith('Nothing was installed.'), 'the end is still seen');
  });

  it('leaves the other sections working when the list cannot be read, and reads it on request', /** The section is optional. */ async () => {
    await mount(null);
    expect(text('[data-downloads-state]')).toBe('The list of models could not be read. The slots below still work.');
    expect(root.querySelectorAll('[data-download]')).toHaveLength(0);
    expect(root.querySelectorAll('[data-slot]')).toHaveLength(4);
    server.downloads = readyDownloads();
    (root.querySelector('[data-downloads-retry]') as HTMLButtonElement).click();
    await until(() => root.querySelectorAll('[data-download]').length === 5, 'list after the retry');
    expect(root.querySelector('[data-downloads-retry]')).toBeNull();
  });

  it('stops reading when the owner leaves Settings', /** The download itself goes on. */ async () => {
    await mount({ ...readyDownloads(), job: wireJob() });
    await until(() => reads() > 1, 'followed');
    TestBed.resetTestingModule();
    const left = reads();
    await new Promise<void>((accept) => setTimeout(accept, 40));
    expect(reads()).toBe(left);
    expect(server.of('POST', '/api/v1/models/downloads/cancel')).toHaveLength(0);
  });
});
