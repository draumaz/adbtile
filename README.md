<p align="center">
  <img src="docs/icon.png" width="120" alt="ADB Tile icon: the adb robot inside a scalloped badge">
</p>

# ADB Tile

Toggle wireless ADB debugging from Android Quick Settings or a Wear OS tile.
Each app controls the device it runs on. You can use either one independently.

## One-time permissions

Install ADB Tile on each device you want to control. Use a computer with Android SDK
Platform-Tools installed and run `adb devices -l`. Check that your device is listed as
`device`. If more than one is connected, replace `adb shell` with `adb -s SERIAL shell`
and `adb install` with `adb -s SERIAL install`, using the serial from the first column.

- **WRITE_SECURE_SETTINGS** lets ADB Tile change protected system settings, including
  wireless debugging. Grant it only to an APK you trust. This requires ADB.
- **POST_NOTIFICATIONS** lets the app show the address, port and Auto-off countdown in a silent notification.
  Tap it to open the session controls or expand it and tap **Turn off**.
- **ACCESS_LOCAL_NETWORK** lets the app discover the wireless debugging port.
  **Skip this command on Android versions below API 37.** Check the device API level
  with `adb shell getprop ro.build.version.sdk`.

Use the commands for your device below. For a debug build, append `.debug` to the
package name in each grant command. Repeat the grants after uninstalling and reinstalling.

## Android phones

<p align="center">
  <img src="docs/screenshots/phone-on.png" width="260" alt="Phone app showing the ADB endpoint and remaining time">
  <img src="docs/screenshots/phone-quick-settings.png" width="260" alt="Wireless ADB in Android Quick Settings">
</p>

### Installing on a phone

Requires Android 14 or later. Enable **USB debugging** in Developer options, connect
the phone to your computer and approve the prompt. If the phone APK is already
installed, skip the installation command.

```sh
adb install -r adbtile-1.2.0-phone-release.apk
```

Grant the permissions for the phone release. Run the last line only on API 37 or newer.

```sh
adb shell pm grant xyz.draumaz.adbtile.phone android.permission.WRITE_SECURE_SETTINGS
adb shell pm grant xyz.draumaz.adbtile.phone android.permission.POST_NOTIFICATIONS
adb shell pm grant xyz.draumaz.adbtile.phone android.permission.ACCESS_LOCAL_NETWORK
```

To build from source, run `./gradlew :phone:assembleRelease` and use
`phone/build/outputs/apk/release/phone-release.apk`. For a debug build, run
`./gradlew :phone:assembleDebug`, install `phone/build/outputs/apk/debug/phone-debug.apk`
and use `xyz.draumaz.adbtile.phone.debug` for the grants.

Open **ADB Tile**, tap **Quick Settings** and approve adding **Wireless ADB**.
Tap the tile to toggle debugging or long-press to open the app. On Android 17 the robot
bounces on supporting devices with animations enabled. Older versions show the resting icons.

If wireless debugging is already on, open ADB Tile to see **Debugging on** and the
phone’s IP address and port. Sessions started in Developer options have no Auto-off timer.

To start a session with Auto-off, tap **Turn on** and approve any remaining notification or local network prompts.
Approve the Wi-Fi network and pair your computer in Developer options if necessary.
If the app still has no port after 10 seconds, check your Wi-Fi connection and tap
**Restart debugging** to start a fresh session.
Tap the address to copy the `adb connect` command. The countdown estimates inactivity
from Wi-Fi uploads every 30 seconds. Other apps can reset it, especially on a phone.

## Wear OS

Wireless debugging keeps your watch on Wi-Fi, and Wi-Fi keeps waking it up. Forget to turn it
off and a Pixel Watch 2 can go from full to flat in an afternoon. With this tile you swipe over and tap it
when you start working, and tap it again when you're done.

<p align="center">
  <img src="docs/screenshots/tile-on.png" width="260" alt="Preview of wireless debugging with the watch address, port and auto-off countdown">
</p>

### Using the watch tile

- **Tap the scallop to turn wireless debugging on.** It spins while the watch connects to Wi-Fi,
  then lights up and shows the watch's address and port, ready for `adb connect`. If your computer
  has connected before, adb usually finds the watch by itself.
- **Tap it again to turn it off.** Wi-Fi is released, so the watch goes back to talking to your
  phone over Bluetooth only.
- **Auto-off ends the session and releases Wi-Fi after five minutes.** Opening the
  watch app or viewing the tile also picks up wireless debugging enabled in Developer
  options. Reopening the app or tile doesn't restart the countdown.
- **Optional activity detection** lets ADB work extend the timer. With usage access,
  the watch checks incoming Wi-Fi traffic for Android's shell UID every 30 seconds and
  at the deadline. Ordinary app uploads and an idle connection don't extend the timer.
  This is an estimate. Other shell traffic can count, and Android may delay counters
  or alarm delivery. Without usage access, the five-minute limit applies even while
  debugging.
- If debugging gets turned off some other way, like in Developer options or by Wi-Fi dropping,
  the tile notices and updates.

The first time you use it on a new Wi-Fi network, the watch asks whether to allow wireless
debugging there, the same as when you turn it on in Developer options.

### Installing on a watch

Enable **Wireless debugging** in Developer options on the watch, then pair and connect
your computer. If the watch APK is already installed, skip the installation command.
Replace the filename with the name of the watch APK you downloaded.

```sh
adb install -r adbtile-1.2.0-release.apk
```

Grant the permissions for the watch release. Run the last line only on API 37 or newer.

```sh
adb shell pm grant xyz.draumaz.adbtile android.permission.WRITE_SECURE_SETTINGS
adb shell pm grant xyz.draumaz.adbtile android.permission.POST_NOTIFICATIONS
adb shell pm grant xyz.draumaz.adbtile android.permission.ACCESS_LOCAL_NETWORK
```

To let active debugging extend the timer, optionally grant **Usage access** on the
watch. This is a broad Android permission. ADB Tile only queries Wi-Fi counters for the
shell UID during managed sessions. Use `default` in place of `allow` to revoke the grant.

```sh
adb shell cmd appops set xyz.draumaz.adbtile GET_USAGE_STATS allow
```

To build from source, run `./gradlew :app:assembleRelease` and use
`app/build/outputs/apk/release/app-release.apk`.

Open **ADB Tile** on the watch once, then add the **Wireless debugging** tile.
If debugging is already on, check that the countdown appears.

Release builds are signed with the key in `keystore.properties` at the repo root (gitignored);
without one, `assembleRelease` makes an unsigned APK. Debug builds install as
`xyz.draumaz.adbtile.debug` and use the same grants for your API level.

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

The phone app bundles Google Sans Flex under the [SIL Open Font License](phone/src/main/assets/OFL-GoogleSans.txt).
