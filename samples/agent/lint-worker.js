// The linter's worker (lint.js).
self.importScripts('./barebone-lint.js');

self.onmessage = ({ data: { id, input } }) => {
  try { self.postMessage({ id, findings: self.bareboneLint.run(input) }); } catch (e) { self.postMessage({ id, error: String(e?.message || e) }); }
};
