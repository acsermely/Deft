<!-- GENERATED from android/app/bridge/js-bridge/people.md. Do not edit. -->
# JS bridge: contacts

<!-- generated:methods -->
Complete shapes: any other argument fails with `invalid_args`, and payloads have no other field. `?` optional; untyped means string.

- `contacts.read` (high): Read the address book.
  - `contacts.list` `{query?, limit?: number}` → `{id, name, phones: string[], emails: string[], org, photoUri?}[]`
  - `contacts.search` `{query, limit?: number}` → `{id, name, phones: string[], emails: string[], org, photoUri?}[]`
  - `contacts.get` `{id}` → `{id, name, phones: string[], emails: string[], org, photoUri?}`
  - event `contacts.changed` `{}`
- `contacts.write` (high): Change the address book.
  - `contacts.create` `{name, phone?, email?, org?}` → `{rawContactUri}`
  - `contacts.update` `{id, name?, phone?, email?, org?}`
  - `contacts.delete` `{id}`
<!-- /generated -->

## Behaviour

Errors and events: `skill.read name=js-bridge/basics`. Arguments and payloads are listed above.

- Texts and calls are not bridge methods. To start a call or a text, use an `intents.open` link (`tel:` or `sms:`, see `skill.read name=js-bridge/intents`); the phone's own app takes it from there.
