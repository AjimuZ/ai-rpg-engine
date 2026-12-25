/** A wait that ends early when its work is aborted, so leaving a screen never leaves a timer behind. */

/** Resolve after `ms` milliseconds or as soon as `signal` aborts; it never rejects, so the caller checks the signal itself. */
export function pause(ms: number, signal: AbortSignal): Promise<void> {
  return new Promise<void>((resolve) => {
    if (signal.aborted) return resolve();
    const timer = setTimeout(resolve, ms);
    signal.addEventListener('abort', () => { clearTimeout(timer); resolve(); }, { once: true });
  });
}
