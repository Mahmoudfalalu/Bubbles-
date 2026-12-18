# Bubbles O² Production Manager — Product & Implementation Specification

## Approved product direction
- Business: Bubbles O² Table Water
- App: Bubbles O² Production Manager
- Branding: generated professional 75cl bottle mark; deep teal, warm orange and white.
- UI inspiration: the user's two uploaded productivity/calendar references: rounded cards, spacious layouts, clear typography, soft surfaces, calendar/task patterns and restrained animations.
- Navigation: bottom navigation for primary destinations plus a More hub for secondary tools.
- Profile: first-launch manager name, saved locally and used for greetings.
- Theme: follow system light/dark mode.
- Platform: native Kotlin + Jetpack Compose, Room, Android 6.0+ declared minimum; phone and tablet layouts.
- Offline-first. Cloud/Google Drive backup and multi-device sync are optional extensions, never prerequisites for core work.

## Production
- Configurable bottle sizes beginning at 35cl; manager can add/edit sizes.
- Per-size pack quantities: 12, 24 or custom.
- Record bottles and packs together or independently; all input fields optional where sensible, with validation and clear unit labels.
- Manager-configured targets: daily, shift, machine, size-specific and custom.
- Manual and automatic timing; start, pause, resume, stop, optional manual duration.
- Optional machines/lines, shifts and staff assignments.
- Record good output, damaged/rejected items, bottles/caps/labels/packaging consumed and notes.
- Production records editable/correctable with audit history.

## Inventory and dispatch
- Manager-defined categories/items, units and conversion factors.
- Opening + received - used - damaged +/- adjustments = on-hand balance.
- Configurable production recipes/material usage; production can post stock consumption and finished goods only after the manager enables/configures the rules.
- Manual adjustments require a reason and create an audit event.
- Finished goods dispatch/transfer log for the separate distribution management; no sales ledger or customer CRM.

## Productivity
- Tasks, normal default priority with selectable priority, due dates and recurring reminders.
- Calendar events, production schedules and maintenance reminders.
- Android notifications with runtime permission handling.
- Notes with text, images, attachments, categories and search.

## Reports and data ownership
- Daily, weekly, monthly and custom date-range reports.
- Production totals by size, good/damaged output, material usage, time, target attainment, inventory and dispatch.
- PDF, CSV/XLSX-compatible export where implemented, image report cards, Android share sheet.
- Full CRUD and correction authority for the manager, Recently Deleted/recovery, and audit trail.
- Manual and scheduled local backup; validated restore; optional Google Drive backup.
- Export/import/transfer to another phone; optional multi-device sync.

## Manager decision-support statistics
Calculate from source records, not manually duplicated totals:
- Total bottles, good bottles, damaged/rejected bottles and damage rate.
- Daily/weekly/monthly output and trends against previous comparable periods.
- Daily/shift/machine/size target attainment and remaining units.
- Production duration, average session duration and good bottles per production hour.
- Output by bottle size, shift, machine and (if recorded) operator.
- Materials used per good bottle and estimated stock coverage when usage history supports it.
- Current stock, low/zero-stock warnings and stock adjustment variance.
- Dispatch quantity and finished-goods balance.
- Record completeness indicators (missing time, missing material usage, missing size/pack mapping).
- Highlight actionable anomalies, but distinguish measured facts from estimates and never invent missing data.

## Explicit exclusions
- No sales/customer/accounting system; distribution remains handled by another management.
- Finance module is not in the approved scope unless the manager later requests it.

## Data integrity principles
- No destructive Room migration fallback.
- Every schema change requires a tested migration.
- Backups must be consistent SQLite snapshots and integrity-checked before restore.
- Synchronization must resolve conflicts explicitly; it must not silently overwrite newer records.
- Export, backup and delete actions must be transparent and manager-controlled.
