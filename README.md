<p align="center">
  <img src="docs/icon.png" width="120" alt="ADB Tile icon: the adb robot inside a scalloped badge">
</p>

# ADB Tile

A Wear OS tile with one big button that turns wireless debugging on and off.

Wireless debugging keeps your watch on Wi-Fi, and Wi-Fi keeps waking it up. Forget to turn it
off and a Pixel Watch 2 can go from full to flat in an afternoon. With this tile you swipe over and tap it
when you start working, and tap it again when you're done.

<p align="center">
  <img src="docs/screenshots/tile-on.png" width="260" alt="Preview of wireless debugging with the watch address, port and auto-off countdown">
</p>

## Using it

- **Tap the scallop to turn wireless debugging on.** It spins while the watch connects to Wi-Fi,
  then lights up and shows the watch's address and port, ready for `adb connect`. If your computer
  has connected before, adb usually finds the watch by itself.
- **Tap it again to turn it off.** Wi-Fi is released, so the watch goes back to talking to your
  phone over Bluetooth only.
- **If you forget, it turns itself off.** After five minutes without wireless ADB activity,
  the session ends and Wi-Fi is released. The **Auto-off** countdown below the port shows
  the time left. The watch checks for traffic every 30 seconds. Activity such as installs,
  shell commands or logcat can reset the countdown to five minutes. The timer only appears
  for sessions managed by ADB Tile.
- If debugging gets turned off some other way, like in Developer options or by Wi-Fi dropping,
  the tile notices and updates.

The first time you use it on a new Wi-Fi network, the watch asks whether to allow wireless
debugging there, the same as when you turn it on in Developer options.

## Installing

You need adb once, to grant a permission apps can't ask for themselves. Turn on wireless
debugging in Developer options for this one time, connect, and run:

```sh
./gradlew :app:assembleRelease
adb install app/build/outputs/apk/release/app-release.apk
adb shell pm grant xyz.draumaz.adbtile android.permission.WRITE_SECURE_SETTINGS
adb shell pm grant xyz.draumaz.adbtile android.permission.ACCESS_LOCAL_NETWORK
adb shell pm grant xyz.draumaz.adbtile android.permission.POST_NOTIFICATIONS
```

Then open **ADB Tile** on the watch once, add the **Wireless debugging** tile, and turn wireless
debugging off in Developer options. From then on, the tile does it.

Release builds are signed with the key in `keystore.properties` at the repo root (gitignored);
without one, `assembleRelease` makes an unsigned APK. Debug builds install as
`xyz.draumaz.adbtile.debug` and need the same three grants.

## How it works

- Wireless debugging is a system setting (`adb_wifi_enabled`), the same one Developer options
  changes. `WRITE_SECURE_SETTINGS` lets the app change it too.
- Wear OS keeps Wi-Fi off while your phone is connected, and wireless debugging switches itself
  off without Wi-Fi. So while it's on, a small foreground service asks for Wi-Fi and holds on to
  it. Turning it off lets Wi-Fi go again.
- The port isn't published anywhere an app can read, so the app finds adbd's own mDNS
  advertisement, the one `adb mdns services` lists, and keeps watching it in case the port
  changes.
- Updating the app picks the session back up if debugging was on, so reinstalling while you work
  on it doesn't drop your connection.

Needs Wear OS 5 (API 34) or newer. Tested on a Pixel Watch 2 (Wear OS 6, API 37).

## License

ADB Tile is free software, licensed under the GNU General Public License v3.0 or later. See
[LICENSE](LICENSE). The robot is the Material Symbols "adb" icon, under the Apache License 2.0.
