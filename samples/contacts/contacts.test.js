// Contacts tests: order and search with accents, and what is read from a shared text or card.
import { test, assert } from '/_barebone/v1/test.js';
import { sections, matches, letter, initials } from './names.js';
import { fromCard, fromText } from './shared.js';

const people = ['Zoltan', 'Ádám', 'Bela', 'Örs', 'Adel', '42 Taxi', 'Olga', 'Дмитрий'].map((name) => ({ name }));

test('accented names are under their letter, signs last', () => {
  assert.equal(sections(people).map((s) => s.letter), ['A', 'B', 'O', 'Z', 'Д', '#']);
  assert.equal(sections(people)[0].rows.length, 2);
  assert.equal([letter('Éva'), letter(''), initials('Örs Kiss')], ['E', '#', 'ÖK']);
});
test('search ignores accents, order and the spaces in a number', () => {
  const c = { name: 'Kovács Ádám', phones: ['+36 30 555 0100'], emails: [], org: '' };
  assert(matches(c, 'adam kov'));
  assert(matches(c, '305550'));
  assert(!matches(c, 'adam nagy'));
});
test('a contact card', () => {
  const card = 'BEGIN:VCARD\r\nVERSION:2.1\r\nN:Kiss;Eva\r\nFN;CHARSET=UTF-8;ENCODING=QUOTED-PRINTABLE:Kiss =C3=89va\r\nTEL;CELL:+36305550100\r\nitem1.EMAIL;TYPE=INTERNET:eva@exam\r\n ple.com\r\nORG:Example\\, Ltd;Sales\r\nEND:VCARD';
  assert.equal(fromCard(card), { name: 'Kiss Éva', phone: '+36305550100', email: 'eva@example.com', org: 'Example, Ltd Sales' });
});
test('a plain text', () => {
  assert.equal(fromText('Anna Kovacs\n+36 30 555 0100\nanna@example.com'), { name: 'Anna Kovacs', phone: '+36 30 555 0100', email: 'anna@example.com' });
  assert.equal(fromText('0630 555 0100'), { name: '', phone: '0630 555 0100', email: '' });
});
