// One job at a time, in order: the app checks and the linter are heavy, and several builds may want them at once.

/** Returns run(job, signal?). When the signal fires the caller is let go at once; a job that already began still finishes first. */
export function serial() {
  let tail = Promise.resolve();
  return (job, signal) => {
    const mine = tail.then(() => { if (signal?.aborted) throw new Error('Stopped'); return job(); });
    tail = mine.catch(() => undefined);
    if (!signal) return mine;
    return new Promise((resolve, reject) => {
      const stop = () => reject(new Error('Stopped'));
      if (signal.aborted) stop();
      signal.addEventListener('abort', stop, { once: true });
      mine.then(resolve, reject).finally(() => signal.removeEventListener('abort', stop));
    });
  };
}
