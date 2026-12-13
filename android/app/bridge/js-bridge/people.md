<!-- full -->
# JS bridge: contacts, SMS, calls
<!-- /full -->
<!-- play -->
# JS bridge: contacts
<!-- /play -->

<!-- generated:methods -->
<!-- /generated -->

## Behaviour

Errors and events: `skill.read name=js-bridge/basics`. Arguments and payloads are listed above.

<!-- full -->
- sms: `listThreads` (default 100 rows) and `listMessages` (default 50) are newest first; `limit` 1 to 50 000, `offset` 0 to 50 000. A read above 500 rows asks the user first ("Read up to N messages at once"), and a no gives `cancelled`; paging counts too: once an app has read 500 rows within 10 minutes, the next page asks once for that stretch (a background run gets `needs_foreground` instead). For `listMessages`, `offset + limit` must be at most 10 000, else `invalid_args`. The audit log keeps the number of rows returned, not the content. `sendMms` needs `body` or `base64`.
- telephony: `listSims` gives display and carrier names and slot only ( never the phone number, IMSI or ICCID; needs READ_PHONE_STATE, else `os_permission_missing`), `hold` `{hold: true}` holds the active call and `{hold: false}` resumes it; `dtmf` `digit` is one of `0`-`9`, `*`, `#`, sent to the active call; `listCalls` (default 50; `limit` 1 to 50 000, `offset` 0 to 50 000; above 500 rows asks the user first, a no gives `cancelled`; pages past 500 rows within 10 minutes ask once, as for `sms`), `blockedList` needs the dialer role; `block` / `unblock` take the same number text as `blockedList`; `ussd` (`code` like `*100#` or `*123*1#`; codes that change call settings — starting with `**`, `##` or `*#`, or a forwarding, barring, waiting, caller id or PIN code such as `*21*…#` or `#31#` — give `invalid_args`; confirmed every time; `response` is the carrier's reply text, or `unsupported` if the carrier does not answer within 30 seconds)
<!-- /full -->
<!-- play -->
- Texts and calls are not bridge methods. To start a call or a text, use an `intents.open` link (`tel:` or `sms:`, see `skill.read name=js-bridge/intents`); the phone's own app takes it from there.
<!-- /play -->
