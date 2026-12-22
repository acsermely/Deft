// When a finished turn's changes must wait for the user although every check passed.

export const WEB = 'The agent read a web page before it made this. Apply only if it is what you asked for.';
export const PERMISSION = 'It needs a new permission.';
export const UNKNOWN = 'It needs your OK.';

/** The capability ids a manifest's text declares, or null when it cannot be read. */
function idsOf(text) {
  try { const list = JSON.parse(text).capabilities; return (Array.isArray(list) ? list : []).map((c) => c?.id ?? c); } catch (e) { return null; }
}

/**
 * Why the changes wait, all reasons together, or ''. `problem` is one already known. `live` and `next` are manifest.json as it is live and as it is staged.
 * - A new permission opens the launcher's Apply screen, which takes any recent tap in this page as the go-ahead. The
 *   user may be tapping in another chat, so it only opens from the bar's own button.
 * - A web page the agent read can hold instructions. It is named beside any other reason too: the user is about to decide. Code that lands in an app with permissions can use what the user
 *   gave that app, so it waits for the user, who can look at it under Details.
 */
export function whyHold(live, next, web, problem = '') {
  const had = idsOf(live);
  const has = idsOf(next);
  const why = problem ? [problem] : [];
  if (had && has) { if (has.some((id) => !had.includes(id))) why.push(PERMISSION); } else if (!problem) why.push(UNKNOWN);
  if (web && (why.length || had.length)) why.push(WEB);
  return why.join(' ');
}

/** True when a web page's text is or was in this chat. The flag stays when compaction drops the page itself. */
export const readWeb = (chat) => !!chat.webRead || chat.messages.some((m) => m._name === 'web_fetch' && m._status === 'ok');
