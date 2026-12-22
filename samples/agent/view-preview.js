// Preview: the draft of an app, running in the sandboxed frame over the whole page (sandbox.js).
import { toast } from '/_barebone/v1/app.js';
import { showDraft } from './sandbox.js?v=23';
import { forget } from './draft.js?v=23';

const D = document;
const sheet = D.getElementById('sheet-preview');
const box = D.getElementById('preview-box');

export async function openPreview(slug) {
  D.getElementById('preview-title').textContent = `Preview of ${slug}`;
  const frame = D.createElement('iframe');
  frame.className = 'ag-preview-frame';
  frame.title = `Preview of ${slug}`;
  box.replaceChildren(frame);
  sheet.showModal();
  forget(slug);
  try { await showDraft(slug, frame); } catch (e) { if (frame.isConnected) toast(`Preview did not load. ${e.message}`, { tone: 'error' }); }
}

// Stops the app: its sound, timers and network go with the frame.
sheet.addEventListener('close', () => box.replaceChildren());
