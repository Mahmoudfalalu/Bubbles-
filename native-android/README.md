# Bubbles O² Manager — Native Android

Native Kotlin + Jetpack Compose rebuild. Offline-first Room database; no Metro server or JavaScript bundle is required.

## Implemented in the native app
- Production sessions with start/stop timer and duration saved to production logs
- Manual production records, bottle sizes and damaged-bottle validation
- Local to-do list with completion and deletion
- Save business events locally and open the Android Calendar event editor
- Packaging materials ledger for caps/stickers (opening + received - used)
- Bottle stock movement ledger (opening, produced, dispatch, sale, adjustment categories)
- Income and expense entries with a live net balance
- Staff directory with active/inactive status
- Production, packaging and finance summary cards
- Android share sheet for production summary
- Animated session card, Material 3 components and responsive Compose layout

## Remaining work before production release
- Add/edit/delete flows for all record types and validated stock reconciliation
- Due-date task reminders, recurring event rules and notification permission flow
- Proper PDF and spreadsheet file exports; backup/restore with versioned schema
- Optional PIN and biometric lock
- Automated unit/UI tests, database migration tests and physical-device testing
- Confirm support across API levels and ARM device configurations

## Build
Use JDK 17 and Gradle 8.9:
```bash
gradle -p native-android assembleDebug
```
APK: `native-android/app/build/outputs/apk/debug/app-debug.apk`.

GitHub Actions builds the standalone native APK when native project files change. Download the artifact only after the workflow succeeds.

## Compatibility
Minimum Android API: 23 (Android 6.0). Device compatibility and real-phone testing are required before production use.

Developer: Mahmoud Falalu · mahmudfalalumahfal@gmail.com
