# Bubbles O² backup and restore regression plan

This is a device-level acceptance checklist. A green CI build does not prove Android Storage Access Framework, filesystem rollback, or real-device restore behavior.

## Test setup
- Install the current debug APK on a test device or emulator.
- Create a non-demo production record, material receipt/consumption, note with photo, task, event, staff entry, and manager preferences.
- Export a full backup to a user-selected ZIP location.
- Record the app version and compare key values before and after each test.
- Keep a second independent backup outside the device before destructive tests.

## Backup checks
1. Export while idle; confirm ZIP contains database, optional preferences/photos, non-empty SHA-256 manifest, and backup information.
2. Export after production writes; verify the Room WAL checkpoint succeeds or the app clearly asks the manager to retry.
3. Re-open the ZIP and verify every manifest digest against the corresponding payload.
4. Confirm backup information clearly warns that the archive is not encrypted.

## Restore rejection checks
1. Missing manifest.
2. Empty manifest.
3. Malformed digest or path.
4. Duplicate manifest entry or duplicate ZIP entry.
5. Payload omitted from manifest or unexpected payload added.
6. Changed database/photo/preferences bytes causing checksum mismatch.
7. Truncated ZIP, unreadable URI, duplicate entries, traversal path, absolute path, and oversized archive.
8. Invalid SQLite database and unsupported Room schema version.

Expected: restore rejects the archive before changing the live database, preferences, or note attachments.

## Restore success and rollback checks
1. Restore a valid version-10 backup over a populated test profile.
2. Confirm production, audit history, materials, movement ledger, notes/photos, preferences, and other records match the backup.
3. Restore a supported older schema backup (versions 2–9) and verify Room migrations complete.
4. Simulate a failure after staging begins but during live-file replacement (test build/fault injection only).
5. Confirm rollback restores the original database, preferences, and note photos, and that no stale WAL/SHM file is replayed.
6. Force-stop/relaunch after restore; verify the app opens and Room integrity checks pass.

## Release gate
- All rejection tests leave live data unchanged.
- Successful restore passes PRAGMA integrity_check, opens Room at schema version 9, and preserves audit rows.
- Rollback restores all pre-restore files and the app remains launchable.
- Run on at least one Android 12 device and one newer Android version.
- Record device model, Android version, app build SHA, test result, and any failure evidence.

Do not treat backup/restore as fully device-verified until this matrix has been executed on physical devices or a representative emulator. CI covers compilation and JVM analytics tests only.
