// The actions sheet of one file or folder: Open, Share, Copy (files only), Rename and Delete.
import { call } from '/_barebone/v1/bridge.js';
import { confirm, prompt, toast } from '/_barebone/v1/app.js';
import { problem, copyName, join } from './names.js';

const $ = (id) => document.getElementById(id);
let target = null;

export function openSheet(r) {
  target = r;
  $('sheetName').textContent = r.name;
  for (const id of ['open', 'share', 'copy']) $(id).hidden = r.isDir;
  $('sheet').showModal();
}

/** Asks for a name until it can be used in a folder holding `rows`; null when the user cancels. */
export async function askName(label, value, rows, own) {
  let typed = value;
  for (;;) {
    typed = await prompt(label, { value: typed });
    if (typed === null) return null;
    typed = typed.trim();
    const why = problem(typed, rows, own);
    if (!why) return typed;
    toast(why, { tone: 'error' });
  }
}

// ctx: { rows(), dir(), reload() }
export function wireSheet(ctx) {
  // One action at a time; the sheet covers the page, so a failure is a toast.
  let busy = false;
  const on = (id, work) => $(id).addEventListener('click', async () => {
    if (busy) return;
    busy = true;
    try { await work(target); } catch (e) { toast(e.message, { tone: 'error' }); } finally { busy = false; }
  });
  const done = async (text) => { $('sheet').close(); toast(text); await ctx.reload(); };
  on('open', (r) => call('files.openWith', { path: r.path }));
  on('share', (r) => call('files.share', { path: r.path }));
  on('rename', async (r) => {
    const name = await askName('New name', r.name, ctx.rows(), r.name);
    if (!name || name === r.name) return;
    await call('files.rename', { path: r.path, name });
    await done('Renamed');
  });
  on('copy', async (r) => {
    const name = await askName('Copy as', copyName(r.name, ctx.rows()), ctx.rows());
    if (!name) return;
    await call('files.copy', { from: r.path, to: join(ctx.dir(), name) });
    await done('Copied');
  });
  on('del', async (r) => {
    const ask = r.isDir ? `Delete the folder ${r.name} and everything in it?` : `Delete ${r.name}?`;
    if (!(await confirm(ask, { destructive: true, ok: 'Delete' }))) return;
    await call('files.delete', { path: r.path });
    await done('Deleted');
  });
}
