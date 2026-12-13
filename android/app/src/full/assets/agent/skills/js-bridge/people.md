<!-- GENERATED from android/app/bridge/js-bridge/people.md. Do not edit. -->
# JS bridge: contacts, SMS, calls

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
- `sms.read` (high, full build only): Read SMS.
  - `sms.listThreads` `{limit?: number, offset?: number}` → `{threadId, snippet, count}[]`
  - `sms.listMessages` `{threadId?, limit?: number, offset?: number}` → `{id, address, body, date, type, read, threadId, isMms}[]`
  - event `sms.received` `{from, body, timestamp: number}`
  - event `sms.mmsReceived` `{from, subject, timestamp: number}`
  - event `sms.composeRequested` `{to, body}`
- `sms.write` (high, full build only): Change SMS.
  - `sms.markRead` `{id}`
  - `sms.delete` `{id}`
- `sms.send` (high, full build only): Send SMS.
  - `sms.send` `{to, body, subscriptionId?: number}`
  - `sms.sendMms` `{to, body?, base64?, mime?}`
- `calls.place` (high, full build only): Place a call, choosing the SIM.
  - `telephony.call` `{e164, subscriptionId?: number}`
  - `telephony.listSims` `{}` → `{subscriptionId, displayName, carrierName, slot}[]`
- `calls.block` (high, full build only): Read and change blocked numbers.
  - `telephony.blockedList` `{}` → `{number}[]`
  - `telephony.block` `{e164}`
  - `telephony.unblock` `{e164}`
- `calls.control` (high, full build only): Control a call.
  - `telephony.answer` `{}`
  - `telephony.reject` `{}`
  - `telephony.end` `{}`
  - `telephony.hold` `{hold: boolean}`
  - `telephony.dtmf` `{digit}`
  - event `telephony.incoming` `{handle, e164}`
  - event `telephony.state` `{state}`
  - event `telephony.ended` `{}`
- `telephony.ussd` (high, full build only): Send carrier codes such as *100#, after you confirm each one.
  - `telephony.ussd` `{code, subscriptionId?: number}` → `{response}`
- `calllog.read` (high, full build only): Read the call log.
  - `telephony.listCalls` `{limit?: number, offset?: number}` → `{id, number, type, date, duration}[]`
- `calllog.write` (high, full build only): Change the call log.
  - `telephony.deleteCall` `{id}`
<!-- /generated -->

## Behaviour

Errors and events: `skill.read name=js-bridge/basics`. Arguments and payloads are listed above.

- sms: `listThreads` (default 100 rows) and `listMessages` (default 50) are newest first; `limit` 1 to 50 000, `offset` 0 to 50 000. A read above 500 rows asks the user first ("Read up to N messages at once"), and a no gives `cancelled`; paging counts too: once an app has read 500 rows within 10 minutes, the next page asks once for that stretch (a background run gets `needs_foreground` instead). For `listMessages`, `offset + limit` must be at most 10 000, else `invalid_args`. The audit log keeps the number of rows returned, not the content. `sendMms` needs `body` or `base64`.
- telephony: `listSims` gives display and carrier names and slot only ( never the phone number, IMSI or ICCID; needs READ_PHONE_STATE, else `os_permission_missing`), `hold` `{hold: true}` holds the active call and `{hold: false}` resumes it; `dtmf` `digit` is one of `0`-`9`, `*`, `#`, sent to the active call; `listCalls` (default 50; `limit` 1 to 50 000, `offset` 0 to 50 000; above 500 rows asks the user first, a no gives `cancelled`; pages past 500 rows within 10 minutes ask once, as for `sms`), `blockedList` needs the dialer role; `block` / `unblock` take the same number text as `blockedList`; `ussd` (`code` like `*100#` or `*123*1#`; codes that change call settings — starting with `**`, `##` or `*#`, or a forwarding, barring, waiting, caller id or PIN code such as `*21*…#` or `#31#` — give `invalid_args`; confirmed every time; `response` is the carrier's reply text, or `unsupported` if the carrier does not answer within 30 seconds)
