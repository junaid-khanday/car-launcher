# Reversible debloating on the Topway T5

CarLauncher Lite itself does not disable or remove anything. If you want to reduce bloat on the head unit, use `pm disable-user` rather than `pm uninstall -k --user 0` or deleting APKs: **disable-user is reversible with one command and survives a reboot.**

## 1. See what is installed

```powershell
.\tools\inspect-t5.ps1
```

Look at `User-installed packages (pm list packages -3)` and `Vendor / car packages` in `device-report.txt`. Identify junk by package name before disabling anything.

## 2. Disable a package (reversible)

```powershell
adb shell pm disable-user --user 0 <package.name>
```

To re-enable:

```powershell
adb shell pm enable <package.name>
```

To confirm state:

```powershell
adb shell pm list packages -d
```

## Never disable

These are tied to the head unit's hardware or Android itself. Disabling them can break steering wheel keys, audio, reverse camera, Bluetooth, or boot:

- The stock launcher (`BBALauncher`, `com.tw.*launcher*`, any `CATEGORY_HOME` app) — keep it as your fallback
- MCU / CAN / car settings / vehicle service apps (`*mcu*`, `*carsetting*`, `*factory*`, `*systemui*`, `*input*`)
- Radio / tuner / DSP / amplifier / Bluetooth / phone apps
- Android core: `com.android.settings`, `com.android.systemui`, `com.android.inputmethod*`, `com.android.phone`, `com.android.bluetooth`, `com.android.media*`, `com.android.providers.*`, `com.google.android.gms*` (if CarPlay/Android Auto/ZLink depends on it)

Typical safe-to-disable candidates (verify they exist on **your** T5 first, and disable one at a time, rebooting/testing between changes):

- Third-party app stores / update pushers / ad frameworks
- Bundled games, news, video, or shopping apps you never use
- Duplicate browsers or file managers

## 3. If something breaks

Reboot first. If a feature stops working (e.g. steering wheel buttons or radio), re-enable everything you disabled:

```powershell
adb shell pm list packages -d | ForEach-Object { $_ -replace '^package:','' } | ForEach-Object { adb shell pm enable $_ }
```

Then re-disable items one by one to find the culprit.

## 4. Going back completely

```powershell
.\tools\install.ps1 -Undo
```

Your stock launcher is still installed and becomes the default home again automatically.
