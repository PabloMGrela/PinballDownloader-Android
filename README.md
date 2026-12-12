# Pinball Downloader (Android)

Search the [VPSdb](https://virtualpinballspreadsheet.github.io/) catalog of Visual Pinball X tables and download them straight to your phone: the table, the exact PinMAME ROM its script asks for, and its backglass. It logs in with your own VPUniverse / VPForums accounts, so you don't need a browser.

Android companion to [Pinball Manager](https://github.com/PabloMGrela/PinballManager) for Steam Deck. The app's interface is in Spanish.

## What it does

- **Search and filters**: by name, manufacturer, author or year. Filter by site (VPUniverse, VPForums, GitHub, direct downloads), VPW tables only, tables without ROM, and tables without a PuP-Pack.
- **One-tap download** of table + ROM + backglass:
  - Reads `cGameName` from the table script to fetch the **exact ROM**. ROMs bundled in the pack, or downloaded earlier for another table, are reused.
  - Renames the backglass to match the table (`Table.directb2s`), which is how VPX finds it.
  - Unpacks `.zip`, `.7z` and `.rar` (RAR4) archives.
- **Saves in the usual VPX folder layout** under `Download/Pinball/<Table>/`:
  ```
  Download/Pinball/Medieval Madness (Williams 1997)/
  ├── Medieval Madness VPW.vpx
  ├── Medieval Madness VPW.directb2s
  └── pinmame/roms/mm_109c.zip
  ```
- **Share**: send the downloaded files, or one ZIP that keeps the folder structure, to any app through Android's share menu.
- Downloads run in the background with a notification. You can cancel or retry them.

## Accounts and privacy

VPUniverse and VPForums only allow downloads when you're logged in. Your username and password are encrypted with an Android Keystore key and stored only on the phone. They are sent only to the site they belong to. Accounts with two-factor authentication (2FA) can't log in automatically. VPForums needs your forum username, not your email.

## Install

Download the APK from [Releases](../../releases), or build it yourself:

```bash
./gradlew assembleDebug
adb install app/build/outputs/apk/debug/app-debug.apk
```

Requires Android 10 or later.

## Tests

`./gradlew testDebugUnitTest` checks the Kotlin port against the Steam Deck app's data when it's present on the build machine. That covers catalog parsing, ROM detection and archive classification. `PINBALL_LIVE=1` adds a real login and ROM download using the Deck app's saved accounts.

## Disclaimer

Unofficial project. It isn't affiliated with Visual Pinball, VPUniverse, VPForums or VPSdb. The app ships no tables or ROMs: it downloads only what you choose, from sites you have an account on. Respect each site's terms and ROM copyrights.

## License

[MIT](LICENSE)
