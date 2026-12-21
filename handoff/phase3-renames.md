# Phase 3 renames

## Capabilities

| Old | New |
|---|---|
| `bluetooth.serial` | `android.bluetooth.serial` |
| `bluetooth.ble.central` | `ble.central` |
| `bluetooth.ble.peripheral` | `ble.peripheral` |
| `accounts.read` | `android.accounts.read` |
| `accounts.own` | `android.accounts.own` |
| `device.admin` | `android.admin` |
| `intents.open` | `android.intents.open` |
| `intents.start` | `android.intents.start` |
| `nfc.hce.payment` | `android.nfc.payment` |
| `notifications.listen` | `android.notifications.listen` |
| `role.assistant` | `android.role.assistant` |
| `role.browser` | `android.role.browser` |
| `sms.read` | `android.sms.read` |
| `sms.write` | `android.sms.write` |
| `sms.send` | `android.sms.send` |
| `calls.place` | `android.calls.place` |
| `calls.block` | `android.calls.block` |
| `calls.control` | `android.calls.control` |
| `calls.screen` | `android.calls.screen` |
| `telephony.ussd` | `android.telephony.ussd` |
| `calllog.read` | `android.calllog.read` |
| `calllog.write` | `android.calllog.write` |
| `usage.read` | `android.usage.read` |
| `network.open` | `net.open` |
| `network.user` | `net.user` |
| `accessibility` | `android.a11y` |
| `ime` | `android.ime` |
| `tiles` | `android.tiles` |
| `wallpaper` | `android.wallpaper` |
| `webauthn` | `passkeys` |

## Methods and events

| Old | New |
|---|---|
| `a11y.windowTree` | `android.a11y.windowTree` |
| `a11y.perform` | `android.a11y.perform` |
| `a11y.gesture` | `android.a11y.gesture` |
| `a11y.global` | `android.a11y.global` |
| `a11y.event` | `android.a11y.event` |
| `accounts.listAll` | `android.accounts.listAll` |
| `accounts.add` | `android.accounts.add` |
| `accounts.list` | `android.accounts.list` |
| `accounts.remove` | `android.accounts.remove` |
| `accounts.requestSync` | `android.accounts.requestSync` |
| `accounts.setPeriodicSync` | `android.accounts.setPeriodicSync` |
| `admin.lockNow` | `android.admin.lockNow` |
| `admin.status` | `android.admin.status` |
| `fgs.start` | `foreground.start` |
| `fgs.update` | `foreground.update` |
| `fgs.stop` | `foreground.stop` |
| `fgs.stopped` | `foreground.stopped` |
| `bluetooth.sppConnect` | `android.bluetooth.serial.connect` |
| `bluetooth.sppWrite` | `android.bluetooth.serial.write` |
| `bluetooth.sppClose` | `android.bluetooth.serial.close` |
| `bluetooth.sppStatus` | `android.bluetooth.serial.status` |
| `bluetooth.sppListen` | `android.bluetooth.serial.listen` |
| `bluetooth.sppListenStop` | `android.bluetooth.serial.listenStop` |
| `bluetooth.sppData` | `android.bluetooth.serial.data` |
| `bluetooth.sppConnection` | `android.bluetooth.serial.connection` |
| `bluetooth.bleState` | `ble.state` |
| `bluetooth.bleEnable` | `android.ble.enable` |
| `bluetooth.bleScanStart` | `ble.scanStart` |
| `bluetooth.bleScanStop` | `ble.scanStop` |
| `bluetooth.bleBonded` | `android.ble.bonded` |
| `bluetooth.bleCreateBond` | `android.ble.createBond` |
| `bluetooth.bleRemoveBond` | `android.ble.removeBond` |
| `bluetooth.bleConnect` | `ble.connect` |
| `bluetooth.bleDisconnect` | `ble.disconnect` |
| `bluetooth.bleDiscover` | `ble.discover` |
| `bluetooth.bleServices` | `ble.services` |
| `bluetooth.bleRead` | `ble.read` |
| `bluetooth.bleWrite` | `ble.write` |
| `bluetooth.bleReadDescriptor` | `ble.readDescriptor` |
| `bluetooth.bleWriteDescriptor` | `ble.writeDescriptor` |
| `bluetooth.bleNotifyStart` | `ble.notifyStart` |
| `bluetooth.bleNotifyStop` | `ble.notifyStop` |
| `bluetooth.bleRequestMtu` | `android.ble.requestMtu` |
| `bluetooth.bleReadRssi` | `ble.readRssi` |
| `bluetooth.bleConnectionPriority` | `android.ble.connectionPriority` |
| `bluetooth.bleSetPhy` | `android.ble.setPhy` |
| `bluetooth.bleRefreshCache` | `android.ble.refreshCache` |
| `bluetooth.bleReliableWriteBegin` | `android.ble.reliableWriteBegin` |
| `bluetooth.bleReliableWriteExecute` | `android.ble.reliableWriteExecute` |
| `bluetooth.bleReliableWriteAbort` | `android.ble.reliableWriteAbort` |
| `bluetooth.bleAdvertiseStart` | `ble.advertiseStart` |
| `bluetooth.bleAdvertiseStop` | `ble.advertiseStop` |
| `bluetooth.bleServerAddService` | `ble.serverAddService` |
| `bluetooth.bleServerRemoveService` | `ble.serverRemoveService` |
| `bluetooth.bleServerClear` | `ble.serverClear` |
| `bluetooth.bleServerNotify` | `ble.serverNotify` |
| `bluetooth.bleServerRespond` | `ble.serverRespond` |
| `bluetooth.bleScanResult` | `ble.scanResult` |
| `bluetooth.bleConnection` | `ble.connection` |
| `bluetooth.bleCharacteristic` | `ble.characteristic` |
| `bluetooth.bleMtu` | `ble.mtu` |
| `bluetooth.blePhy` | `android.ble.phy` |
| `bluetooth.bleAdapter` | `ble.adapter` |
| `bluetooth.bleBond` | `android.ble.bond` |
| `bluetooth.bleAdvertise` | `ble.advertise` |
| `bluetooth.bleServerConnection` | `ble.serverConnection` |
| `bluetooth.bleServerService` | `ble.serverService` |
| `bluetooth.bleServerReadRequest` | `ble.serverReadRequest` |
| `bluetooth.bleServerWriteRequest` | `ble.serverWriteRequest` |
| `bluetooth.bleServerSubscription` | `ble.serverSubscription` |
| `bluetooth.bleServerExecuteWrite` | `ble.serverExecuteWrite` |
| `bluetooth.bleServerMtu` | `ble.serverMtu` |
| `ime.commitText` | `android.ime.commitText` |
| `ime.deleteBefore` | `android.ime.deleteBefore` |
| `ime.sendKey` | `android.ime.sendKey` |
| `ime.setComposing` | `android.ime.setComposing` |
| `ime.finishComposing` | `android.ime.finishComposing` |
| `ime.hide` | `android.ime.hide` |
| `ime.switchKeyboard` | `android.ime.switchKeyboard` |
| `ime.setHeight` | `android.ime.setHeight` |
| `ime.start` | `android.ime.start` |
| `ime.finish` | `android.ime.finish` |
| `intents.share` | `android.intents.share` |
| `intents.startForResult` | `android.intents.startForResult` |
| `intents.readShare` | `share.read` |
| `intents.shareReceived` | `share.received` |
| `intents.viewReceived` | `share.viewReceived` |
| `nfc.paymentRegister` | `android.nfc.payment.register` |
| `nfc.paymentUnregister` | `android.nfc.payment.unregister` |
| `nfc.paymentRespond` | `android.nfc.payment.respond` |
| `nfc.paymentCommand` | `android.nfc.payment.command` |
| `nfc.paymentDeactivated` | `android.nfc.payment.deactivated` |
| `notifications.active` | `android.notifications.active` |
| `notifications.dismiss` | `android.notifications.dismiss` |
| `notifications.reply` | `android.notifications.reply` |
| `notifications.open` | `android.notifications.open` |
| `notifications.posted` | `android.notifications.posted` |
| `notifications.removed` | `android.notifications.removed` |
| `notify.post` | `notifications.post` |
| `notify.update` | `notifications.update` |
| `notify.cancel` | `notifications.cancel` |
| `notify.list` | `notifications.list` |
| `notify.createChannel` | `notifications.createChannel` |
| `notify.deleteChannel` | `notifications.deleteChannel` |
| `notify.listChannels` | `notifications.listChannels` |
| `notify.action` | `notifications.action` |
| `assist.invoked` | `android.role.assistant.invoked` |
| `sms.listThreads` | `android.sms.listThreads` |
| `sms.listMessages` | `android.sms.listMessages` |
| `sms.markRead` | `android.sms.markRead` |
| `sms.delete` | `android.sms.delete` |
| `sms.sendMms` | `android.sms.sendMms` |
| `sms.received` | `android.sms.received` |
| `sms.mmsReceived` | `android.sms.mmsReceived` |
| `sms.composeRequested` | `android.sms.composeRequested` |
| `telephony.call` | `android.calls.place` |
| `telephony.listSims` | `android.calls.listSims` |
| `telephony.blockedList` | `android.calls.blockedList` |
| `telephony.block` | `android.calls.block` |
| `telephony.unblock` | `android.calls.unblock` |
| `telephony.answer` | `android.calls.answer` |
| `telephony.reject` | `android.calls.reject` |
| `telephony.end` | `android.calls.end` |
| `telephony.hold` | `android.calls.hold` |
| `telephony.dtmf` | `android.calls.dtmf` |
| `telephony.incoming` | `android.calls.incoming` |
| `telephony.state` | `android.calls.state` |
| `telephony.ended` | `android.calls.ended` |
| `telephony.listCalls` | `android.calllog.list` |
| `telephony.deleteCall` | `android.calllog.delete` |
| `calls.screenRespond` | `android.calls.screenRespond` |
| `calls.screening` | `android.calls.screening` |
| `tiles.request` | `android.tiles.request` |
| `tiles.update` | `android.tiles.update` |
| `tiles.release` | `android.tiles.release` |
| `tile.clicked` | `android.tiles.clicked` |
| `usage.stats` | `android.usage.stats` |
| `wallpaper.touch` | `android.wallpaper.touch` |
| `wallpaper.offsets` | `android.wallpaper.offsets` |
| `display.secure` | `android.display.secure` |
| `display.hideOverlays` | `android.display.hideOverlays` |

## Background triggers

| Old | New |
|---|---|
| `notify.action` | `notifications.action` |

## Arguments, results and event fields

Binary fields are bytes: `Uint8Array` / `ArrayBuffer` in JS, `{"$bytes": "<base64>"}` on the wire.

| Where | Old | New |
|---|---|---|
| `files.write`, `files.saveAs`, `android.intents.share` `files[]`, `android.bluetooth.serial.write`, `ble.write`, `ble.writeDescriptor`, `ble.serverNotify`, `ble.serverRespond`, `keystore.sign`, `keystore.encrypt`, `net.tcpSend`, `net.udpSend`, `nfc.transceive`, `nfc.hceRespond`, `android.nfc.payment.respond`, `android.sms.sendMms`, `usb.controlTransfer`, `usb.bulkTransfer`, `usb.interruptTransfer` (args) | `base64` (string) | `data` (bytes) |
| `files.read`, `media.thumbnail`, `media.read`, `share.read`, `keystore.decrypt`, `ble.read`, `ble.readDescriptor`, `nfc.transceive`, `usb.*Transfer` (results) | `base64` | `data` (bytes) |
| `android.bluetooth.serial.data`, `ble.characteristic`, `ble.serverWriteRequest`, `net.data`, `nfc.hceCommand`, `android.nfc.payment.command`, `push.message`, `push` trigger payload (events) | `base64` | `data` (bytes) |
| `ble.scanStart` `filters[]`, `ble.advertiseStart` | `manufacturerDataBase64` | `manufacturerData` (bytes) |
| `ble.scanResult` | `advertisementBase64` | `advertisement` (bytes); `serviceData` / `manufacturerData` map values are bytes |
| `ble.advertiseStart` `serviceData` values | base64 strings | bytes |
| `ble.serverAddService` `characteristics[]` | `valueBase64` | `value` (bytes) |
| `nfc.tag` `ndef.records[]`, `nfc.write` `records[]` | `payloadBase64`, `id` (base64) | `payload`, `id` (bytes) |
| `keystore.generate` / `sign` / `encrypt` results; `keystore.decrypt` args | `publicKeySpki`, `signature`, `iv`, `ciphertext` (base64) | same names, bytes |
| `notifications.post` / `update` | `image` (base64) | `image` (bytes) |
| `apps.icon` result | base64 PNG string | PNG bytes |
| `net.fetch` | `as: 'base64'` | `as: 'bytes'` (`body` is bytes) |
| `files.pickTree` result | `{uri}` | `{handle}` |
| `files.pickMedia` result | `{uri, mime, url}` | `{mime, url}` |
| `files.listVolumes` rows | `uri?` | `handle?` |

## Error codes

| Old | New |
|---|---|
| `cancelled` for a no on the confirm sheet | `denied` |
| `unsupported` for hardware or a service that is off, missing or busy, or a method that needs the app on screen | `unavailable` |
| `unsupported` for an operation that ran and failed or a precondition | `failed` |
