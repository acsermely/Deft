// Preview: the draft of an app, running in the sandboxed frame over the whole page (sandbox.js). The frame asks the user for
// outcomes (payment succeeded or failed ...) in a dialog that says it comes from the Preview, not the phone.
import { toast } from '/_barebone/v1/app.js';
import { closeDraft, showDraft } from './sandbox.js?v=39';
import { forget } from './draft.js?v=39';
import { choiceQueue } from './preview-phone.js?v=39';

const D = document;
const sheet = D.getElementById('sheet-preview');
const box = D.getElementById('preview-box');
const note = D.getElementById('preview-note');
const choice = D.getElementById('choice');
const choiceTitle = D.getElementById('choice-subject');
const choiceDetail = D.getElementById('choice-detail');
const choiceOptions = D.getElementById('choice-options');

// The dialog on screen: its question and the answer it gives. Escape and closing answer the last option.
let open = null;
let queue = null;
let frame = null;

function showChoice(c, answer) {
  open = { c, answer };
  choiceTitle.textContent = c.title;
  choiceDetail.textContent = c.detail;
  choiceDetail.hidden = !c.detail;
  choiceOptions.replaceChildren(...c.options.map((o, i) => {
    const b = D.createElement('button');
    b.type = 'button';
    b.className = i === c.options.length - 1 ? 'bb-btn bb-btn-ghost' : 'bb-btn';
    b.textContent = o.label;
    b.addEventListener('click', () => { closeChoice(); answer(o.id); });
    return b;
  }));
  if (choice.open) choice.close();
  choice.showModal();
  choiceOptions.querySelector('button')?.focus();
}

// Closes the dialog without an answer: used when the Preview closes, or when a question is answered by a tap.
function closeChoice() {
  open = null;
  if (choice.open) choice.close();
}

// Escape counts as closing: the last option answers, as the frame expects.
choice.addEventListener('cancel', (e) => {
  e.preventDefault();
  if (!open) return;
  const { c, answer } = open;
  closeChoice();
  answer(c.options[c.options.length - 1].id);
});

// Focus goes back to the Preview once no question is left on screen (a question waiting behind it opens at once).
choice.addEventListener('close', () => {
  // A second Escape closes a dialog without asking first: that is an answer too, or the next question would never open.
  if (!choice.open && open) {
    const { c, answer } = open;
    open = null;
    answer(c.options[c.options.length - 1].id);
  }
  if (!choice.open && sheet.open && !open) frame?.focus();
});

function endChoices() {
  queue?.close();
  queue = null;
  closeChoice();
}

export async function openPreview(slug) {
  endChoices();
  D.getElementById('preview-title').textContent = `Preview of ${slug}`;
  const f = D.createElement('iframe');
  f.className = 'ag-preview-frame';
  f.title = `Preview of ${slug}`;
  frame = f;
  box.replaceChildren(f);
  note.hidden = true;
  note.textContent = '';
  const q = choiceQueue(showChoice);
  queue = q;
  sheet.showModal();
  forget(slug);
  try {
    await showDraft(slug, f, {
      choose: (c) => q.ask(c),
      note: (text) => { note.textContent = text; note.hidden = !text; },
    });
  } catch (e) { if (f.isConnected) toast(`Preview did not load. ${e.message}`, { tone: 'error' }); }
}

// Stops the app: its sound, timers and network go with the frame. Its questions go, and its real Bluetooth is undone.
sheet.addEventListener('close', () => {
  endChoices();
  closeDraft();
  frame = null;
  box.replaceChildren();
});
