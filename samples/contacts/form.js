// The new or edit contact sheet. Save creates or updates; Delete removes the open contact.
import { call } from '/_barebone/v1/bridge.js';
import { confirm, toast } from '/_barebone/v1/app.js';

const $ = (id) => document.getElementById(id);
let editId = null;
let before = {};

const fields = () => ({ name: $('fName').value.trim(), phone: $('fPhone').value.trim(), email: $('fEmail').value.trim(), org: $('fOrg').value.trim() });
function fill(v) {
  $('fName').value = v.name || '';
  $('fPhone').value = v.phone || '';
  $('fEmail').value = v.email || '';
  $('fOrg').value = v.org || '';
}
// Opens the sheet: filled for an edit (`c` given), else for a new contact with the fields in `start`.
export function openForm(c, start = {}) {
  editId = c ? c.id : null;
  $('formTitle').textContent = c ? 'Edit contact' : 'New contact';
  fill(c ? { name: c.name, phone: c.phones?.[0], email: c.emails?.[0], org: c.org } : start);
  before = fields();
  // The bridge changes the first number and the first address; the others stay as they are.
  const others = c ? Math.max(0, (c.phones?.length || 0) - 1) + Math.max(0, (c.emails?.length || 0) - 1) : 0;
  $('more').hidden = !others;
  $('more').textContent = `This contact has ${others} more ${others === 1 ? 'number or address' : 'numbers and addresses'}. They stay as they are.`;
  $('deleteRow').hidden = !c;
  if (!$('sheet').open) $('sheet').showModal();
}
async function save() {
  // An edit sends only what changed (an emptied field as ''), so saving a name never touches the numbers.
  const now = fields();
  if (!now.name) { toast('Type a name', { tone: 'error' }); return false; }
  const payload = Object.fromEntries(Object.entries(now).filter(([k, v]) => (editId ? v !== before[k] : v)));
  if (!editId) await call('contacts.create', payload);
  else if (Object.keys(payload).length) await call('contacts.update', { id: editId, ...payload });
  return true;
}
async function remove() {
  if (!(await confirm(`Delete ${before.name || 'this contact'}?`, { destructive: true, ok: 'Delete' }))) return false;
  await call('contacts.delete', { id: editId });
  return true;
}
// done(): the address book changed.
export function wireForm(done) {
  // The sheet covers the page, so a failure is a toast; one save or delete at a time.
  let busy = false;
  const run = async (work) => {
    if (busy) return;
    busy = true;
    try {
      if (await work()) { $('sheet').close(); await done(); }
    } catch (e) { toast(e.message, { tone: 'error' }); } finally { busy = false; }
  };
  $('form').onsubmit = (ev) => { ev.preventDefault(); run(save); };
  $('del').onclick = () => run(remove);
}
