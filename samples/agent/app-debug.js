// app_debug: the errors of the real app on this device (develop.logs, since its last apply) and the errors of the last Preview,
// as two labelled parts. Everything in them is text the app wrote: clipped, and printed as data, never as instructions.
import { dev, hasLogs, appliedSince } from './develop.js?v=39';
import { previewFindings } from './sandbox.js?v=39';
import { tailRows, clipChars } from './read-page.js?v=39';

export const findingLine = (f) => `${String(f.level || 'error').toUpperCase()} ${f.source || ''}: ${clipChars(String(f.message || ''), 300)}${f.url ? ` (${f.url}${f.line ? `:${f.line}` : ''})` : ''}`;

// The errors the last Preview of this app logged (the frame's findings), oldest first.
function previewErrors(slug) {
  const list = previewFindings(slug);
  if (!list.length) return 'Nothing recorded: the last Preview had no errors, or this app was not previewed since the agent was opened.';
  const { rows, cut } = tailRows(list.map((x) => `${new Date(x.at).toISOString().slice(11, 19)} ${findingLine(x)}`));
  return `${list.length} entr${list.length === 1 ? 'y' : 'ies'}:${cut ? `\n[${cut} older entries not shown]` : ''}\n${rows.join('\n')}`;
}

// The errors of the app as the user runs it on this device, since its last apply (or since its last change or the launcher's
// start). A launcher that cannot show them says so, and the Agent asks the user instead of failing.
const NO_LOGS = "This launcher cannot show the real app's errors. Ask the user what they saw in the app, and make the app show its own errors.";
async function liveErrors(slug) {
  if (!hasLogs()) return NO_LOGS;
  const since = appliedSince(slug);
  let r;
  try { r = await dev('logs', since ? { slug, since } : { slug }); } catch (e) {
    if (e?.code === 'unsupported' || e?.code === 'unavailable') return NO_LOGS;
    return `Could not read the app's errors: ${clipChars(String(e?.message || e), 200)}`;
  }
  const entries = r.entries || [];
  const when = since ? `since its last apply, ${new Date(since).toISOString().slice(11, 19)}` : "since its last change or the launcher's start";
  if (!entries.length) return `None ${when}.`;
  const { rows, cut } = tailRows(entries.map((x) => `${Number.isFinite(x.at) ? new Date(x.at).toISOString().slice(11, 19) : '--:--:--'} ${findingLine(x)}`));
  const more = r.truncated || cut ? '\n[older entries not shown]' : '';
  return `${entries.length} entr${entries.length === 1 ? 'y' : 'ies'} ${when}:${more}\n${rows.join('\n')}`;
}

/** The whole app_debug answer for an app. */
export async function appDebugText(slug) {
  return `The real app on this device (its errors):\n${await liveErrors(slug)}\n\nThe last Preview (its errors):\n${previewErrors(slug)}`;
}
