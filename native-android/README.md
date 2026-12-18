# Bubbles O² Manager — Native Android

Native Kotlin + Jetpack Compose rebuild. Offline-first local Room database; no Metro server or JavaScript bundle is required.

## Features
- Production sessions with start/stop timer and duration saved to the production log
- Manual production records, bottle sizes and damaged-bottle validation
- Local to-do list with completion and deletion
- Save business events locally and open the Android Calendar event editor to add them to the device calendar
- Production summaries and share sheet
- Animated session card and responsive Compose UI
- Android 6.0+ baseline (API 23); test compatibility on target devices before release

## Build
From this directory, use Gradle 8.9 and JDK 17:
```bash
gradle assembleDebug
```
APK: `app/build/outputs/apk/debug/app-debug.apk`

Developer: Mahmoud Falalu • mahmudfalalumahfal@gmail.com
