<!-- doc: system -->
- apps (`apps.list`, SPECIAL: the user grants it from the app's card on the dashboard, after the screen lock; foreground only): `list` → `[{package, label, system}]`, launchable apps only, one row per package, sorted by name, without the launcher itself; `icon` `{package}` → base64 PNG (96 px) of that app's icon.
- apps (`apps.launch`, foreground only): `launch` `{package}` opens that app. The launcher itself is refused (`unsupported`).
