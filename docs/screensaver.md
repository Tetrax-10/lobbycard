# Use Lobbycard as your TV screensaver

1. Generate at least two wallpapers in Lobbycard. The screensaver uses your rotation, including family rating and exclusion filters. In Server mode with [On demand](../android/README.md#on-demand-server-playback), it fetches images as needed and uses cached images offline. It works independently of Projectivy.
2. Open **Screensaver**, choose a duration, transition and shuffle setting, then select **Preview screensaver**. Press Back to return.
3. Select **Set up on TV → TV screensaver settings**. If your TV lists **Lobbycard**, select it. Use **Start now** if available, or leave the TV idle.

If you only see **Google Photos**, **Art gallery** and **Custom AI Art**, those are sources for [Google Ambient Mode](https://support.google.com/googletv/answer/10070821). Lobbycard runs as a separate Android screensaver. Some TVs hide the app picker.

## Google TV: select Lobbycard from a computer

These optional steps use Android Debug Bridge (ADB) to change the active screensaver for the current TV profile. The change stays in effect until you change it back. Some manufacturers or managed devices restrict this setting. If access is denied, use the in-app preview.

### Connect to your own TV

Use a trusted private network. Install [Android SDK Platform Tools](https://developer.android.com/tools/releases/platform-tools) and open a terminal in the platform-tools folder. On Windows PowerShell use `.\adb` in place of `adb`; on macOS and Linux use `./adb` if needed.

1. In **Settings → System → About**, select **Android TV OS build** seven times to enable developer options. Menu names vary by device.
2. In **Developer options**, enable **Wireless debugging**. Choose **Pair device with pairing code**. Run `adb pair IP:PAIRING_PORT` using the values shown on the TV, and enter the code when prompted. Then run `adb connect IP:PORT` with the address and port on the main Wireless debugging screen. The two ports usually differ.
3. On older TVs with **Network debugging**, use `adb connect IP:PORT` with the address shown there and approve the connection on the TV. See [Android’s ADB guide](https://developer.android.com/tools/adb#wireless) for connection help.
4. Run `adb devices` and confirm only your intended TV is connected and listed as `device`.

### Save the current choice

Run this first and **keep the result** so you can restore it later. `null` means the TV uses its default.

```sh
adb shell settings --user current get secure screensaver_components
```

### Choose your installed app

Run **one** of the following commands. The two apps have separate wallpaper libraries.

**Lobbycard** (regular release):

```sh
adb shell settings --user current put secure screensaver_components tv.lobbycard/tv.lobbycard.LobbycardDreamService
```

**Lobbycard Test** (beta only):

```sh
adb shell settings --user current put secure screensaver_components tv.lobbycard.test/tv.lobbycard.LobbycardDreamService
```

Repeat the `get` command to verify the saved choice. Leave the TV idle on the home screen with playback stopped. The TV’s idle timer controls when the screensaver starts. **Show each wallpaper** controls how often the image changes once it is running.

If it doesn’t start, check that screensavers are enabled, **Stay awake** is off in Developer options, and the TV’s energy saver isn’t turning off the display first. Firmware can override the selected screensaver. You can still use **Screensaver → Preview screensaver** at any time.

### Restore your previous screensaver

Restore the previous choice before uninstalling Lobbycard or switching between Test and the regular release.

If the original result was **`null`**, remove the override to use the TV default:

```sh
adb shell settings --user current delete secure screensaver_components
```

If the result was a component name or list, replace `PREVIOUS_VALUE` with that exact result:

```sh
adb shell settings --user current put secure screensaver_components PREVIOUS_VALUE
```

After setup or restoration, run `adb disconnect`, turn off debugging on the TV and forget the paired computer if you no longer need it.
