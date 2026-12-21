// Copy to the clipboard. The bridge has no clipboard write, so this is the web API, used from a tap.
import { toast } from '/_barebone/v1/app.js';

export async function copy(text) {
  try {
    await navigator.clipboard.writeText(text);
  } catch (e) {
    const t = document.createElement('textarea');
    t.value = text;
    document.body.append(t);
    t.select();
    const ok = document.execCommand('copy');
    t.remove();
    if (!ok) { toast('Could not copy', { tone: 'error' }); return false; }
  }
  toast('Copied');
  return true;
}
