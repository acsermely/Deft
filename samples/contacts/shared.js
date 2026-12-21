// Text or a contact card another app shared, turned into the fields of a new contact.
import { call } from '/_barebone/v1/bridge.js';

/** The first contact of a vCard. Folded lines are joined; the fields may carry parameters (TEL;TYPE=CELL:...). */
export function fromCard(card) {
  const found = {};
  for (const line of card.replace(/\r?\n[ \t]/g, '').split(/\r?\n/)) {
    if (/^END:VCARD/i.test(line)) break;
    const m = /^(?:[\w-]+\.)?(FN|TEL|EMAIL|ORG)((?:;[^:]*)?):(.*)$/i.exec(line);
    if (!m) continue;
    let value = m[3];
    if (/QUOTED-PRINTABLE/i.test(m[2])) {
      try { value = decodeURIComponent(value.replace(/%/g, '%25').replace(/=([0-9A-F]{2})/gi, '%$1')); } catch (e) { continue; }
    }
    value = value.replace(/\\n/gi, ' ').replace(/\\([,;\\])/g, '$1').replace(/^tel:/i, '').trim();
    const key = { FN: 'name', TEL: 'phone', EMAIL: 'email', ORG: 'org' }[m[1].toUpperCase()];
    if (!found[key]) found[key] = key === 'org' ? value.replace(/;+/g, ' ').trim() : value;
  }
  return found;
}
/** A phone number and an address found in plain text; the first line that is neither is the name. */
export function fromText(text) {
  const email = /[^\s<>,;:]+@[^\s<>,;:]+\.[^\s<>,;:]+/.exec(text)?.[0] || '';
  const rest = text.replace(email, ' ');
  const phone = (/\+?\d[\d ()/.-]{5,}\d/.exec(rest)?.[0] || '').trim();
  const lines = rest.replace(phone, ' ').split(/\n|,|;/).map((l) => l.replace(/^[\s:<>-]+|[\s:<>-]+$/g, ''));
  return { name: (lines.find((l) => /\p{L}/u.test(l)) || '').slice(0, 80), phone, email };
}
/** The fields of a `share.received` event, or null when it holds nothing to save. */
export async function readShare(share) {
  const card = (share.items || []).find((i) => /vcard/i.test(i.mime) || /\.vcf$/i.test(i.name));
  if (card) {
    const { data } = await call('share.read', { id: card.id });
    return fromCard(typeof data === 'string' ? data : new TextDecoder().decode(data));
  }
  if (!share.text?.trim()) return null;
  return /BEGIN:VCARD/i.test(share.text) ? fromCard(share.text) : fromText(share.text);
}
