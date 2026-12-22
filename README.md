# OriginSnow

Modern **libxposed (API 101/102)** module that renders interactive falling snow directly over app icons, 2x2 large folders, Atomic Components, widgets, and dock items on **vivo / iQOO OriginOS 7 (Android 17)** (`com.bbk.launcher2`), tuned for the **iQOO Neo9** (1260x2800 LTPO AMOLED up to 144 Hz, Snapdragon 8 Gen 2).

## Highlights

- **Modern libxposed only**: `io.github.libxposed:api:102.0.0` + `service:102.0.0`, `META-INF/xposed/*` descriptors (`minApiVersion=101`, `targetApiVersion=102`, `exceptionMode=protective`), zero legacy rovo89 APIs.
- **Obfuscation-resilient**: hooks standard `android.app.Activity` lifecycle and `Activity.dispatchTouchEvent` instead of fragile obfuscated `com.bbk.launcher2` class names.
- **Zero-allocation render loop**: primitive `FloatArray`/`IntArray` particle pools, per-shelf smoothed heightMaps with rounded squircle shoulder tapering, Choreographer FPS pacing (30/60/90/120/144 Hz), `LAYER_TYPE_NONE` (no redundant offscreen buffer), and full halt when paused, unfocused, or screen-off.
- **Interactive**: tap/long-press a shelf to burst its snow cap, swipe horizontally to drive wind and shed snow, tilt/shake via `TYPE_GRAVITY` & `TYPE_LINEAR_ACCELERATION` (unregistered on pause), and live scroll tracking via `getLocationOnScreen()`.

---

## Building with GitHub Actions

Push this repository to GitHub on `main` or `master` (or trigger **Actions -> Build OriginSnow APK -> Run workflow**):

1. `.github/workflows/build.yml` installs **Temurin JDK 17** and **Android SDK API 36**, ensures the Gradle 8.13 wrapper is present, and runs `./gradlew assembleDebug`.
2. Download the compiled APK from the workflow run's **Artifacts -> `OriginSnow-debug-apk`**.
3. *(Optional Signed Release APK)* Add the following four **Repository Secrets** in **Settings -> Secrets and variables -> Actions** to also build and upload `OriginSnow-release-apk`:
   - `ORIGINSNOW_KEYSTORE_BASE64` — base64-encoded `.jks`/`.keystore` file (`base64 -w 0 release.keystore`)
   - `ORIGINSNOW_KEYSTORE_PASSWORD`
   - `ORIGINSNOW_KEY_ALIAS`
   - `ORIGINSNOW_KEY_PASSWORD`

---

## Enabling in Vector (`JingMatrix/Vector`)

1. Install the built `OriginSnow` APK on your iQOO / vivo device running **Vector** (or any libxposed API 101/102 framework).
2. Open **Vector Manager -> Modules -> OriginSnow** and enable the module.
3. Verify the target scope includes **`com.bbk.launcher2`** (pre-declared in `META-INF/xposed/scope.list`).
4. Force-stop or restart the launcher so hooks attach cleanly:

```bash
adb shell am force-stop com.bbk.launcher2
```

5. Open the **OriginSnow** companion app and confirm the top status card shows **Connected** with `Live RemotePreferences active for com.bbk.launcher2`. All slider and toggle changes sync live without restarting the launcher.

---

## Calibrating Shelves on OriginOS 7 (Debug Mode + `OriginSnowDump`)

Because OriginOS 7 updates can adjust launcher padding, Atomic Component wrappers, or folder containers, OriginSnow includes a built-in visual debugger and hierarchy dumper:

1. In the **OriginSnow** app, enable **Debug Mode Overlay**, then return to your home screen:
   - **Translucent boxes** show every detected view (`ICON` cyan, `FOLDER` amber, `WIDGET` violet, `DOCK` green, `CUSTOM` pink).
   - **Bright cyan horizontal lines** mark the exact computed snow landing edge (`landingY`).
   - **Labels** display `ShortClassName [TYPE] y±Xdp`.
2. Adjust **Icon Top Offset (dp)** and **Widget Top Offset (dp)** if the cyan line sits slightly above or below the visible icon/card edge.
3. To inspect missed widgets, custom Atomic Components, or false-positive containers:
   - Start logcat on your computer:

```bash
adb logcat -s OriginSnowDump
```

   - Open the **OriginSnow** app and tap **Dump Launcher View Tree** (or trigger directly while on the home screen via ADB):

```bash
adb shell am broadcast -a com.originsnow.ACTION_DUMP_VIEW_TREE -p com.bbk.launcher2
```

   - The full sanitized hierarchy (class name, superclass, resource ID, screen bounds, alpha, scale, background, `TextView` compound drawable bounds, and `appWidgetId`) prints to `OriginSnowDump` and is also saved to the launcher's cache directory (`originsnow_view_dump.txt`).
4. Feed discovered class or view ID substrings back into **Shelf Calibration & Filters**:
   - **Included View Filters**: force-include a custom card with an optional per-rule vertical offset in dp, e.g. `AtomicCard:2, LargeFolderBox:-1.5`.
   - **Excluded View Filters**: suppress false positives (transparent clock layers, scrims, page indicators).
   - **Excluded Activity Class Substrings**: hide the overlay on OriginOS sub-screens (wallpaper picker, widget drawer, launcher settings).
5. Tap **Refresh Shelves** to verify immediately, then disable **Debug Mode Overlay**.
