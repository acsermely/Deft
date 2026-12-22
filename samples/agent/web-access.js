// Which sites web_fetch may open without asking. A page or file the agent reads can tell it to put what it knows into an
// address, so an address counts as the user's only when they typed its site themselves; any other one is shown first.

/** The site of an https address ("docs.example.com", with a port that is not the default), or '' when it is not one. */
export function siteOf(url) {
  try { const u = new URL(url); return u.protocol === 'https:' && !u.username && !u.password ? u.host : ''; } catch (e) { return ''; }
}

// Names like these are far more often files ("notes.md", "deploy.sh:12") than sites, although their endings are real top
// domains. Whoever owns notes.md would get what a hidden instruction in that file puts in the address, so such a name
// counts only when it is written as an address: with https:// or with a path after it.
const FILE = /\.(?:md|mdx|py|sh|zip|mov|rs|ps|pl|pm|cc|so|mk|mm|ml|tf|cab|pub|java|bz)(?::\d+)?$/i;
const ADDRESS = /(https?:\/\/)?((?:[a-z0-9-]+\.)+[a-z]{2,}(?::\d+)?)(?=$|[\s/?#,;:!"'<>()[\]]|\.(?:\s|$))/gi;

/** Sites named in text the user typed: full addresses and bare names such as "example.com/docs". */
export function sitesIn(text) {
  return [...String(text || '').matchAll(ADDRESS)]
    .filter((m) => m[1] || !FILE.test(m[2]) || m.input[m.index + m[0].length] === '/')
    .map((m) => siteOf(`https://${m[2].toLowerCase()}`)).filter(Boolean);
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
