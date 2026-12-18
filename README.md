# Bubbles O² Manager

Offline-first Android production and operations manager for Bubbles O² Table Water.

## Features
- Daily production entry by bottle size (35cl, 50cl, 75cl, 1L and custom sizes)
- Bottle output, damaged bottles, caps and stickers consumption
- Opening stock, dispatch and sales recording with calculated closing balance
- Local SQLite storage; no account or internet connection required for daily use
- Notepad with create, edit, search, delete and native Android sharing (WhatsApp and other installed apps)
- PDF production reports with structured tables and developer attribution
- JSON backup export and additive import
- Dashboard, production history and basic production insights

## Development
```bash
npm install
npx expo start
```

## Android build
Configure an Expo/EAS project, connect the Git repository, then run an Android preview build with EAS. The app uses package ID `com.mahfalalu.bubblesmanager`.

## Important stock convention
Closing stock = opening finished-goods stock + good production - dispatches - sales. Enter the actual opening balance for each reporting period. Do not record the same outgoing bottles as both dispatch and sales.

## Developer
Mahmoud Falalu · mahmudfalalumahfal@gmail.com · https://github.com/Mahmoudfalalu


## Automated APK builds

Every push to `main` and every manual workflow dispatch runs the Android debug build.
When the workflow completes, download `app-debug.apk` from the **Actions → Build Android APK → Artifacts** section of this repository. The first build may take several minutes.
