<!-- doc: storage -->
- files: `write` takes `content` (UTF-8 text) or `base64`, at most 5 MB. `rename` gives `path` a new `name` in the same folder; `move` and `copy` take full `from` and `to` paths.
- files (`files.write`): `saveAs` opens the system "Save as" dialog. `<a download>` links (blob:, data:, same-origin) use it automatically.
- files (`files.pickMedia` `{mime?}`): the picker takes `image/*`, `video/*`, `audio/*` or one concrete type under them (`image/png`); any other `mime`, SVG included, is `invalid_args`. The picked file is served at `url` on your origin only for such types (anything else is a 404), with a sandbox policy, so it never runs as a page. The pick is forgotten when the `files.pick` grant is revoked.
