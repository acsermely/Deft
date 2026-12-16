<!-- doc: device -->
- torch (`torch`): `set` turns the back camera flashlight on or off (`level` `1` to `maxLevel`, default the strongest); `state` `on` follows the flashlight even when the user or another app switched it). Foreground only: the light goes off when the app leaves the screen. Devices without a flash fail `set` with `unavailable`.
