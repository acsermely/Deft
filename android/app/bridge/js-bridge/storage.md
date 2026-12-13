# JS bridge: files and media

<!-- generated:methods -->
<!-- /generated -->

## Behaviour

Errors and events: `skill.read name=js-bridge/basics`. Arguments and payloads are listed above.

- files: `write` takes `content` (UTF-8 text) or `base64`, at most 5 MB. `rename` gives `path` a new `name` in the same folder; `move` and `copy` take full `from` and `to` paths.
- files (`files.write`): `saveAs` opens the system "Save as" dialog. `<a download>` links (blob:, data:, same-origin) use it automatically.
- files (`files.pickMedia` `{mime?}`): the picker takes `image/*`, `video/*`, `audio/*` or one concrete type under them (`image/png`); any other `mime`, SVG included, is `invalid_args`. The picked file is served at `url` on your origin only for such types (anything else is a 404), with a sandbox policy, so it never runs as a page. The pick is forgotten when the `files.pick` grant is revoked.
<!-- full -->
- media (`media.read`): `query` (`kind` `images`, `video` or `audio`; `since` epoch ms, keeps items added at or after it; `limit` 1 to 500, default 100; `offset` default 0), newest first; `thumbnail` `size` 64 to 512, default 256, a square JPEG; `read` up to 7 MB (bigger gives `invalid_args`; use `files.*` for big files). Foreground only. Photos and videos the user picked with Android 14's "selected photos" are the only ones returned in that case. No access gives `os_permission_missing`.
<!-- /full -->
- media controls (`media.session`, medium; needs a running `fgs.start {type: "mediaPlayback"}`, else `unsupported` "start fgs type mediaPlayback first"): with the grant, `navigator.mediaSession` works system-wide (`metadata`, `playbackState`, `setActionHandler`, `setPositionState`); re-set them after `fgs.start` or let the shim resend them. Bridge methods: `setMetadata` (`artwork` true when the artwork loaded; `artworkUrl` must be an `https` file on the app's own origin or a `data:image/png|jpeg|webp|gif;base64,` URL, at most 512 KiB, else `invalid_args`); `setState` `state` is `playing`, `paused`, `stopped` or `none`; `setActions` from `play`, `pause`, `stop`, `next`, `previous`, `seekto`, `seekforward`, `seekbackward` (only these buttons show and fire). The notification of the running service becomes a media notification (lock screen, quick settings) with the app's buttons and Stop. `media.action` (`seekTime` in seconds, for `seekto`) fires when the user presses a button on the lock screen, the notification, a headset or a Bluetooth device; it reaches only a running page. The session ends with the service.
