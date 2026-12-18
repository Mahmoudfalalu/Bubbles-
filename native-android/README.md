# Bubbles O² Manager — Native Android

Native Kotlin + Jetpack Compose rebuild. Offline-first Room database; no Metro server or JavaScript bundle is required.

## Available in the current native UI
- Production sessions with start/stop timer and duration saved to production logs
- Manager-configurable bottle sizes, starting with 35cl and supporting custom sizes
- Configurable pack quantities (12, 24 and custom) with pack-to-bottle calculations
- Manager-configurable daily good-bottle target with target-progress insights
- Production records can combine full packs and loose bottles
- Damaged-bottle validation and recent production history
- Local to-do list with completion and deletion
- Save business events locally and open the Android Calendar event editor
- Packaging materials ledger for caps, stickers and custom materials (opening + received - used - damaged/wasted)
- Record actual material quantities consumed for each production session or manual batch, with insufficient-stock checks
- Link every production consumption movement to its production record; inspect consumed materials from production history
- Save material stock, consumption movements, production records and finished-goods stock together in a Room transaction
- Bottle stock movement ledger (opening, produced, dispatch, sale, adjustment categories)
- Income and expense entries with a live net balance
- Staff directory with active/inactive status
- Production, packaging and finance summary cards
- Android share sheet for production summary
- Daily and custom date-range production reports (start/end dates, today and all-records controls)
- PDF exports include selected-period production records, totals, damage, manager notes and attached note photos (when the source image is available)
- Save/download report PDFs through Android's system file picker and share generated PDFs with other apps
- CSV production exports through Android's system file picker
- Animated session card, Material 3 components and responsive Compose layout

## Additional native utilities (not yet wired into the UI)
- Hashed optional PIN creation/verification helpers
- Biometric prompt helper
- One-time and recurring WorkManager reminder helpers
- Full backup/restore utilities with database integrity checks, app preferences and note-photo attachments

These utilities are not presented as finished user-facing features until the corresponding setup, recovery, permission and error-handling screens are integrated and tested.

## Required work before production release
- Integrate PIN setup, lock screen, lock-on-resume and biometric fallback into app navigation
- Add task due dates, reminder scheduling/cancellation UI and Android 13+ runtime notification permission handling
- Add recurring business events and calendar rescheduling/cancellation
- Implement validated backup **and restore** with a consistent SQLite snapshot, integrity check and schema/version metadata
- Add editing/deletion and audit-safe correction flows for production, finance, stock and event records
- Implement per-bottle-size stock reconciliation; prevent negative balances and duplicate dispatch/sales counting
- Add persisted production configuration migration and export/import of manager settings
- Add period comparisons, expense categories and downloadable full business reports
- Add Room migrations and automated database, calculation, export and UI tests
- Test on physical Android devices and API levels 23–35

## Current configuration controls
Bottle-size options, pack quantities and the daily target are currently stored in Android app preferences on the device. They are separate from Room production records; include a settings export in the planned backup/export workflow before device migration.

## Data safety
Room is configured without destructive migration fallback. This intentionally prefers a visible migration error over silently deleting business records. Any future database schema change must ship with a tested migration.

## Build
Use JDK 17 and Gradle 8.9:
```bash
gradle -p native-android assembleDebug
```
APK: `native-android/app/build/outputs/apk/debug/app-debug.apk`.

GitHub Actions builds a standalone native APK when native project files change. Download the artifact only after the workflow succeeds.

## Compatibility
Minimum Android API: 23 (Android 6.0). This is a declared minimum, not a claim of completed device certification. Physical-device testing remains required.

Developer: Mahmoud Falalu · mahmudfalalumahfal@gmail.com
