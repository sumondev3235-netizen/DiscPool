# DiscPool Aim Helper (Android — Kotlin + OpenCV)

A **visual-only** Android helper app for **Carrom Disc Pool** running directly on an Android phone.

- Captures the screen in real time using **MediaProjection API**.
- Detects the board ROI, 4 corner pockets, glowing striker, white pucks, and black pucks using **OpenCV Android SDK (`org.opencv:opencv:4.9.0`)** with a hybrid **HSV + circular contour + brightness** pipeline.
- Uses **relative (0.0–1.0) coordinates** tuned from a `1080x2400` portrait reference so it auto-scales across phone screens.
- Predicts up to **3-step trajectories** (puck collision transfer, wall bounce reflection, pocket capture) and draws them on a **transparent, click-through overlay**.
- Includes a draggable **"Auto Aim ON/OFF"** floating pill button.
- **Strictly visual-only** — NO auto-touch, NO Accessibility Service click injection.

---

## Project Structure

```
E:\DiscPoolAimHelperAndroid\
├── settings.gradle.kts
├── build.gradle.kts
├── gradle.properties
├── README.md
└── app/
    ├── build.gradle.kts
    ├── proguard-rules.pro
    └── src/main/
        ├── AndroidManifest.xml
        ├── java/com/discpool/aimhelper/
        │   ├── Config.kt          # Relative coords, HSV ranges, physics weights
        │   ├── MainActivity.kt    # Permission prompts + Start/Stop UI
        │   ├── OverlayService.kt  # Foreground service + MediaProjection + floating button
        │   ├── ScreenCapturer.kt  # VirtualDisplay + ImageReader -> OpenCV RGBA Mat
        │   ├── Detector.kt        # Hybrid HSV + circular contour + brightness detector
        │   ├── Physics.kt         # rayCircleHit, wallHit, reflect, 3-step predict
        │   ├── BestShot.kt        # Scores every (puck, pocket) pair
        │   └── OverlayView.kt     # Click-through transparent Canvas renderer
        └── res/
            ├── drawable/
            │   ├── bg_floating_toggle_on.xml
            │   └── bg_floating_toggle_off.xml
            ├── layout/
            │   └── activity_main.xml
            └── values/
                ├── strings.xml
                └── themes.xml
```

---

## Exact Steps to Open in Android Studio & Build APK

1. **Install Android Studio** (latest stable, Koala/Ladybug or newer) with:
   - **Android SDK Platform 34**
   - **Android SDK Build-Tools 34**
   - **JDK 17** (bundled with Android Studio)
2. **Open the project:**
   - Open Android Studio → **File → Open...**
   - Select `E:\DiscPoolAimHelperAndroid` and click **OK**.
3. **Sync Gradle:**
   - Wait for Gradle Sync to finish automatically (it downloads `org.opencv:opencv:4.9.0` from Maven Central — no manual OpenCV ZIP needed).
   - If you ever see a Gradle Wrapper prompt, click **OK** or run **Build → Sync Project with Gradle Files**.
4. **Build the APK:**
   - Menu: **Build → Build Bundle(s) / APK(s) → Build APK(s)**.
   - Output APK location:
     `E:\DiscPoolAimHelperAndroid\app\build\outputs\apk\debug\app-debug.apk`
5. **Install on your phone:**
   - **Option A (USB):** Enable *Developer Options → USB Debugging* on your phone, plug in via USB, and click the green **Run ▶** button in Android Studio.
   - **Option B (APK file):** Copy `app-debug.apk` to your phone and install it (allow *Install unknown apps*).

---

## Running on Your Phone

1. Open **DiscPool Aim Helper**.
2. Tap **1. Grant Display Over Other Apps** → toggle it **ON** → press Back.
3. Tap **2. Allow Screen Capture (MediaProjection)** → select *Entire screen* (Android 14+) → tap **Start now**.
4. Tap **3. Start Auto Aim Overlay**.
5. Launch **Carrom Disc Pool**.
   - Lines draw visually over the board; all touches pass straight through to the game.
   - Drag the floating **Auto Aim ON** pill anywhere on screen.
   - Tap the pill to toggle **ON/OFF** (turning OFF clears guidelines and pauses CV to save battery).
6. To close completely, return to **DiscPool Aim Helper** and tap **Stop Overlay Service**.

---

## Tuning `Config.kt` (If Colors/Resolution Differ)

- **Board & Pockets:** Edit `BOARD_REL_*` and `POCKETS_REL`.
- **Puck Radii:** Edit `PUCK_MIN_R_REL` (`0.030`) and `PUCK_MAX_R_REL` (`0.038`).
- **Colors:** Edit `WHITE_HSV_*`, `BLACK_HSV_*`, `STRIKER_GLOW_HSV_*`, and `POCKET_HSV_*`.
- **Clean look (hide debug outlines):** Set `SHOW_DEBUG_DETECTIONS = false` to show only the bright `#00FF88` aim line and target highlight.

---

## Notes for Android 14 (targetSdk 34)

- The service calls `startForeground(..., FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)` **before** `getMediaProjection(...)`.
- `ScreenCapturer` registers a `MediaProjection.Callback` **before** `createVirtualDisplay(...)`.
- MediaProjection permission tokens are single-use on Android 14; if you stop the service, tap **Step 2** again before restarting.
