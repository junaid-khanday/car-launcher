# CarLauncher Lite — a lightweight home screen for the Topway T5

A from-scratch, bloat-free Android car launcher. Plain Java + platform Views/Canvas only, no AndroidX, no Kotlin, no Gradle, no ads, no analytics, no accounts. The APK is **~177 KB**; an offline build with no `INTERNET` permission is also available. Steady-state memory use is **~19 MB PSS**, well inside the T5's 500 MB RAM budget.

Every screen and dialog has a visible **`<  BACK`** button (in addition to Android's Back key), plus an optional **floating `< BACK` chip over other apps** so you can always tap your way back to the launcher.

## Features

- **Animated car / speed gauge** — sedan, SUV, hatchback, coupe or your own photo (plain background removed automatically), 8 colours, drives in on start-up (skippable) and hands over to live GPS speed once moving; speed-limit warning, trip distance, average/max speed and drive time.
- **Big touch-friendly tiles** for the head unit's existing Radio, Music, Bluetooth, Maps, CarPlay/ZLink, EQ/DSP and Settings apps, plus an **All Apps drawer** (long-press an app to hide/unhide). Long-press any tile or custom button to reassign it; long-press the clock for quick theme/brightness/trip actions.
- **Maps + Home + Work + Android Auto / projection shortcuts** and **4 customizable app buttons** (long-press to assign any app or shortcut, including Fuel Log).
- **Now playing card** with album art, title, artist, progress, play/pause/prev/next, plus a **big Mute button** on the top bar.
- **Clock, date, optional GPS time, weather, air quality & driving alerts** (rain, snow, ice, fog, storms, unhealthy AQI) from Open-Meteo — no API key, cached 45 min, off in the `-Offline` build.
- **Auto day/night theme** following the head unit's illumination (ILL) signal or Android night mode, with configurable night screen dimming; adapts to wide and upright screens.
- **Read-only OBD-II engine data** via Wi-Fi or classic Bluetooth ELM327: RPM, coolant temp, battery voltage, engine load, speed, fuel rate, estimated km/l warnings (hot engine / low or high voltage), and **stored fault codes with plain-language explanations and safety advice**.
- **Steering wheel media/volume keys** handled automatically when the MCU sends standard Android key events; configurable broadcast adapter for gear, RPM and ILL.
- **Optional welcome voice** (system TTS or your own local recording), **open at every head-unit start**, and **foreground location service** so GPS speed/trip keeps tracking while Maps or music is in front.
- **Guided setup checklist, diagnostics screen and optional recommended-apps list** (nothing auto-installed; no new permissions requested just to view it).
- **Stock Home entry** on the home bar and in the drawer, and a full undo path; nothing is disabled or removed by the launcher.

## Quick start (Windows)

1. **Enable ADB** on your T5: [tools/enable-adb.md](tools/enable-adb.md). No root required.
2. **Discover your unit** (recommended before anything else):

   ```powershell
   .\tools\inspect-t5.ps1 -Ip <T5_IP>
   ```

   This writes `tools/device-report.txt` with Android version, resolution, installed apps, default home, serial devices and notification listeners. Send that file back so we can tune tile detection and the MCU bridge for your exact firmware.

3. **Install, grant permissions, set as Home:**

   ```powershell
   .\tools\install.ps1 -Ip <T5_IP>
   ```

   Wait ~10 seconds before rebooting so Android saves the Home choice. To test without changing your default Home, use `.\tools\install.ps1 -NoHome` and open CarLauncher Lite from the app drawer.

4. **Undo at any time:**

   ```powershell
   .\tools\install.ps1 -Undo
   ```

   Or on the unit: Settings → Apps → Default apps → Home app → stock launcher.

## Build from source

Requires JDK 17 and Android SDK (platform 37, build-tools 37) — no Gradle download needed.

```powershell
.\build.ps1                 # car-launcher.apk (with optional weather)
.\build.ps1 -Offline        # car-launcher-offline.apk (no INTERNET permission)
.\tools\test-emulator.ps1   # quick visual test on a 1024x576 landscape AVD
```

The build script runs `aapt2` → `javac --release 8` → `d8` → `zipalign` → `apksigner` with a persistent local signing key at `%USERPROFILE%\.carlauncher\debug.keystore`, so new builds install as updates over previous ones.

## Steering wheel buttons, gear, RPM and CAN bus

There are two paths, both supported:

1. **Standard Android key events** — many Topway MCUs inject `KEYCODE_MEDIA_*` and `KEYCODE_VOLUME_*` for steering wheel buttons. `MainActivity.dispatchKeyEvent()` routes these to the active media session automatically, with no configuration.
2. **Vendor MCU broadcasts** — gear, RPM, illumination and non-standard wheel keys arrive in Topway-specific broadcasts whose action and extras differ between T5 firmware versions. We don't guess them. Capture the real ones on your unit:

   ```powershell
   .\tools\inspect-t5.ps1 -WatchMcu
   ```

   While it is waiting, press every steering wheel button, shift gears / change gear selection, and toggle the headlights. Then open **CarLauncher Settings → Topway T5 MCU / steering wheel / CAN** and enter the broadcast action and extra key names from `tools/mcu-capture.txt`. Once we see that capture, we can add a dedicated `TopwayT5Bridge` adapter in `app/java/com/carlauncher/VehicleBridge.java` for native CAN data.

Note: most aftermarket head units do not receive engine RPM/gear over CAN unless a CAN decoder box is wired to the car. If your T5 has no CAN data, GPS speed/trip still works and RPM/gear stays hidden.

## Debloating

See [tools/debloat.md](tools/debloat.md) for reversible `pm disable-user` guidance and the never-touch list (stock launcher, MCU, radio, SystemUI). Do **not** remove the stock launcher — it is your safety net.

## Project layout

```
app/AndroidManifest.xml             Home intent filter, permissions, components
app/java/com/carlauncher/
  MainActivity.java                Activity lifecycle, key routing, Home actions
  HomeView.java                    Canvas UI, gauge, tiles, media card, drawer
  CarGauge.java / CarArt.java      Start-up animation, car silhouettes & photo cut-out
  Apps.java / Shortcuts.java       Head-unit app detection, Maps/Home/Work/AA/buttons
  MediaHub.java / MediaListenerService.java
  TripTracker.java / DriveService.java
  WeatherClient.java               Open-Meteo weather, AQI & alerts + cache
  ObdClient.java / Faults.java / EngineActivity.java
  VehicleBridge.java               MCU broadcast adapter + steering key routing
  BootReceiver.java / Welcome.java Open-at-start + optional voice greeting
  Prefs.java / SettingsActivity.java / AppPickerActivity.java
  SetupActivity.java / DiagnosticsActivity.java / AppStoreActivity.java
build.ps1                          Zero-Gradle APK build
tools/enable-adb.md                Topway ADB over Wi-Fi guide
tools/inspect-t5.ps1               Device report + MCU broadcast capture
tools/install.ps1                  Install / grant permissions / set Home / undo
tools/debloat.md                   Reversible debloat guide
```

## Safety

Use only on a unit you own, while parked. Disabling vendor apps or changing system properties can make a head unit unstable; every step here is reversible and the stock launcher is never removed. Do not operate the head unit while driving.
