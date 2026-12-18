# Bubbles O² Manager

Offline-first Android production and business operations manager for Bubbles O² Table Water.

## Native Android rebuild (active)
The current Android app is being rebuilt in **Kotlin + Jetpack Compose + Room** under `native-android/`. It does not require Metro or a JavaScript bundle. The previous Expo/React Native implementation remains at the repository root as a reference; use the native project for Android builds.

## Native app features in this version
- Offline Room database for production records, tasks and business events
- Production start/stop timer; elapsed session time is attached to saved production logs
- Manual production records for 35cl, 50cl, 75cl, 1L and other sizes
- Damaged-bottle validation
- Configurable pack sizes and finished-stock movements recorded in bottle-equivalent units
- Finished-stock balances show full-pack equivalents while retaining an exact bottle ledger
- Material stock tracks custom units, consumption, damage/waste and movement history
- Notes support locally stored image attachments
- To-do list with completion and deletion
- Save business events locally and open the Android Calendar editor to add them to the device calendar
- Production summaries and Android share sheet
- Animated session cards and responsive Material 3 interface

## Build
Use JDK 17 and Gradle 8.9:
```bash
gradle -p native-android assembleDebug
```
APK: `native-android/app/build/outputs/apk/debug/app-debug.apk`.

GitHub Actions automatically builds the standalone native APK when files under `native-android/` change. Download the artifact from the workflow run after it succeeds.

## Compatibility
Minimum Android API: 23 (Android 6.0). Device compatibility and real-phone testing are still required before calling the app production-ready.

## Developer
Mahmoud Falalu · mahmudfalalumahfal@gmail.com · https://github.com/Mahmoudfalalu
