<!-- doc: connectivity -->
- nfc (`nfc.read`): `read` waits for one tag; `scanStart` / `scanStop` read tags while the app is on screen, each tap emitting `nfc.tag`, whose `ndef.records` are `[{tnf, type, payloadBase64, recordType?, text?, lang?, url?}]`.
- nfc write (`nfc.write`): `writeNdef` `records` take `recordType` `text`, `url`, `mime` (with `mediaType`), `external` (with `type` `domain:name`) or `empty`; a blank tag is formatted first. `makeReadOnly` always asks first and cannot be undone.
- nfc raw (`nfc.tech`): `transceive` `tech` is `IsoDep`, `NfcA`, `NfcB`, `NfcF`, `NfcV`, `MifareUltralight` or `MifareClassic`; works while the tag stays in the field.
- nfc card emulation (`nfc.hce`, one app at a time): `aids` are hex. Answer each `nfc.hceCommand` within 1.5 s with `hceRespond` (ending in a status word such as `9000`); a closed or slow app means the reader gets `6F00`. `nfc.hceDeactivated` when the reader leaves.
