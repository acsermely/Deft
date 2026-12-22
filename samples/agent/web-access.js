// Which sites web_fetch may open without asking. A page or file the agent reads can tell it to put what it knows into an
// address, so an address counts as the user's only when they typed its site themselves; any other one is shown first.

/** The site of an https address ("docs.example.com", with a port that is not the default), or '' when it is not one. */
export function siteOf(url) {
  try { const u = new URL(url); return u.protocol === 'https:' && !u.username && !u.password ? u.host : ''; } catch (e) { return ''; }
}

const ADDRESS = /(?:https?:\/\/)?((?:[a-z0-9-]+\.)+[a-z]{2,}(?::\d+)?)(?=$|[\s/?#,;:!"'<>()[\]]|\.(?:\s|$))/gi;

/** Sites named in text the user typed: full addresses and bare names such as "example.com/docs". */
export function sitesIn(text) {
  return [...String(text || '').matchAll(ADDRESS)].map((m) => siteOf(`https://${m[1].toLowerCase()}`)).filter(Boolean);
}

/**
 * True when the user typed this site in the chat, or allowed it there. Only `_text` counts: it is what they typed,
 * while `content` also holds the text of attached files and the harness's own nudges.
 */
export function mayOpen(chat, url) {
  const site = siteOf(url);
  if (!site) return false;
  if ((chat.sites || []).includes(site)) return true;
  return chat.messages.some((m) => m.role === 'user' && !m._nudge && sitesIn(m._text).includes(site));
}
