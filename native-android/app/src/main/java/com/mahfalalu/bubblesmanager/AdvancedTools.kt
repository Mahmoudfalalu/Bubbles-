package com.mahfalalu.bubblesmanager

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.graphics.Paint
import android.graphics.BitmapFactory
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.work.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedWriter
import java.io.OutputStreamWriter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Reusable offline utilities for user-controlled exports, backup, app lock and reminders.
 * File access is always mediated by the Android Storage Access Framework URI supplied by the UI.
 */
object AdvancedTools {
    private const val PREFS = "bubbles_security"
    private const val PIN_SALT = "pin_salt"
    private const val PIN_HASH = "pin_hash"
    private const val REMINDER_CHANNEL = "bubbles_reminders"

    suspend fun saveNoteImage(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
        val mime = context.contentResolver.getType(uri) ?: error("Unable to identify the selected file type")
        require(mime.startsWith("image/")) { "Please select an image file" }
        val directory = java.io.File(context.filesDir, "notes").apply { mkdirs() }
        val destination = java.io.File(directory, "note-" + java.util.UUID.randomUUID() + ".jpg")
        try {
            // Limit compressed source bytes before decoding to avoid unbounded memory use.
            val source = java.io.ByteArrayOutputStream()
            context.contentResolver.openInputStream(uri)?.use { input ->
                val buffer = ByteArray(8192)
                var total = 0L
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= 12L * 1024L * 1024L) { "Image is larger than 12 MB" }
                    source.write(buffer, 0, count)
                }
            } ?: error("Unable to read the selected image")
            val bytes = source.toByteArray()
            require(bytes.isNotEmpty()) { "The selected image is empty" }

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            require(bounds.outWidth > 0 && bounds.outHeight > 0) { "The selected file is not a supported image" }
            var sample = 1
            while (bounds.outWidth / sample > 1600 || bounds.outHeight / sample > 1600) sample *= 2
            val options = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
            }
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                ?: error("Unable to decode the selected image")
            try {
                destination.outputStream().use { output ->
                    require(bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 84, output)) {
                        "Unable to compress the selected image"
                    }
                }
            } finally {
                bitmap.recycle()
            }
            require(destination.length() > 0L) { "The optimized image could not be saved" }
            destination.absolutePath
        } catch (failure: Throwable) {
            destination.delete()
            throw failure
        }
    }

    suspend fun exportProductionCsv(context: Context, uri: Uri, rows: List<Production>) = withContext(Dispatchers.IO) {
        context.contentResolver.openOutputStream(uri)?.use { stream ->
            BufferedWriter(OutputStreamWriter(stream, Charsets.UTF_8)).use { out ->
                out.write("Date,Bottle size,Bottles produced,Damaged,Good bottles,Duration minutes,Note\n")
                rows.forEach { p ->
                    val values = listOf(
                        java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date(p.date)),
                        csvSafeText(p.size), p.bottles.toString(), p.damaged.toString(),
                        (p.bottles - p.damaged).coerceAtLeast(0).toString(),
                        p.durationMinutes.toString(), csvSafeText(p.note)
                    )
                    out.write(values.joinToString(",") { csvEscape(it) })
                    out.newLine()
                }
                out.flush()
            }
        } ?: error("Unable to open the selected file")
    }

    suspend fun exportProductionPdf(
        context: Context, uri: Uri, rows: List<Production>, notes: List<BusinessNote> = emptyList(),
        periodInventory: List<InventoryEntry> = emptyList(), periodFinance: List<FinanceEntry> = emptyList(),
        materials: List<MaterialStock> = emptyList(), materialMovements: List<MaterialMovement> = emptyList(),
        periodLabel: String = "Selected period", allInventory: List<InventoryEntry> = periodInventory
    ) = withContext(Dispatchers.IO) {
        context.contentResolver.openOutputStream(uri)?.use { output ->
            writeProductionPdf(output, rows, notes, periodInventory, periodFinance, materials, materialMovements, periodLabel, allInventory)
        } ?: error("Unable to open the selected file")
    }

    suspend fun createProductionPdfFile(
        context: Context, rows: List<Production>, notes: List<BusinessNote> = emptyList(),
        periodInventory: List<InventoryEntry> = emptyList(), periodFinance: List<FinanceEntry> = emptyList(),
        materials: List<MaterialStock> = emptyList(), materialMovements: List<MaterialMovement> = emptyList(),
        periodLabel: String = "Selected period", allInventory: List<InventoryEntry> = periodInventory
    ): java.io.File = withContext(Dispatchers.IO) {
        val directory = java.io.File(context.cacheDir, "shared-reports").apply { mkdirs() }
        val file = java.io.File(directory, "bubbles-production-report-${System.currentTimeMillis()}.pdf")
        file.outputStream().use { writeProductionPdf(it, rows, notes, periodInventory, periodFinance, materials, materialMovements, periodLabel, allInventory) }
        file
    }

    private fun writeProductionPdf(
        output: java.io.OutputStream, rows: List<Production>, notes: List<BusinessNote>,
        periodInventory: List<InventoryEntry>, periodFinance: List<FinanceEntry>,
        materials: List<MaterialStock>, materialMovements: List<MaterialMovement>,
        periodLabel: String, allInventory: List<InventoryEntry>
    ) {
        val doc = PdfDocument()
        try {
            val pageWidth = 595
            val pageHeight = 842
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 10f }
            var pageNumber = 1
            var page = doc.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create())
            var canvas = page.canvas
            var y = 48f
            fun nextPageIfNeeded(height: Float = 18f) {
                if (y + height > pageHeight - 48f) {
                    doc.finishPage(page)
                    pageNumber++
                    page = doc.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create())
                    canvas = page.canvas
                    y = 48f
                    paint.textSize = 10f
                    paint.isFakeBoldText = true
                    canvas.drawText("BUBBLES O² MANAGER • CONTINUED", 36f, y, paint)
                    paint.isFakeBoldText = false
                    y += 24f
                }
            }
            paint.textSize = 18f
            paint.isFakeBoldText = true
            canvas.drawText("BUBBLES O² MANAGER", 36f, y, paint)
            y += 22f
            paint.textSize = 10f
            paint.isFakeBoldText = false
            canvas.drawText("Production report • $periodLabel", 36f, y, paint)
            y += 14f
            canvas.drawText("Generated " + java.text.SimpleDateFormat("dd MMM yyyy HH:mm", java.util.Locale.getDefault()).format(java.util.Date()), 36f, y, paint)
            y += 24f
            val total = rows.sumOf { it.bottles }
            val damaged = rows.sumOf { it.damaged }
            val good = (total - damaged).coerceAtLeast(0)
            paint.isFakeBoldText = true
            canvas.drawText("SUMMARY", 36f, y, paint)
            paint.isFakeBoldText = false
            y += 16f
            canvas.drawText("Records: ${rows.size}   Produced: $total   Good: $good   Damaged: $damaged", 36f, y, paint)
            y += 24f
            paint.isFakeBoldText = true
            canvas.drawText("PRODUCTION RECORDS", 36f, y, paint)
            paint.isFakeBoldText = false
            y += 18f
            if (rows.isEmpty()) { canvas.drawText("No production records in the selected date range.", 36f, y, paint); y += 18f }
            rows.sortedBy { it.date }.forEach { p ->
                nextPageIfNeeded(if (p.note.isNotBlank()) 34f else 18f)
                val line = "${java.text.SimpleDateFormat("dd MMM yyyy HH:mm", java.util.Locale.getDefault()).format(java.util.Date(p.date))} | ${p.size} | ${p.bottles} bottles | ${p.damaged} damaged | ${(p.bottles-p.damaged).coerceAtLeast(0)} good | ${p.durationMinutes} min"
                canvas.drawText(line.take(110), 36f, y, paint)
                y += 16f
                if (p.note.isNotBlank()) { nextPageIfNeeded(); canvas.drawText(("Note: " + p.note).take(110), 48f, y, paint); y += 16f }
            }
            val periodDamage = periodInventory.filter { it.kind.contains("damage", ignoreCase = true) && it.quantity < 0 }.sumOf { -it.quantity }
            val periodDispatch = periodInventory.filter { it.kind.contains("dispatch", ignoreCase = true) && it.quantity < 0 }.sumOf { -it.quantity }
            val income = periodFinance.filter { it.kind.equals("Income", true) }.sumOf { it.amount }
            val expenses = periodFinance.filter { it.kind.equals("Expense", true) }.sumOf { it.amount }
            nextPageIfNeeded(130f)
            y += 6f
            paint.isFakeBoldText = true
            canvas.drawText("BUSINESS OPERATIONS • $periodLabel", 36f, y, paint)
            paint.isFakeBoldText = false
            y += 17f
            listOf(
                "Finished-stock damage recorded: $periodDamage bottles",
                "Dispatch recorded: $periodDispatch bottles",
                "Income recorded: " + String.format(java.util.Locale.getDefault(), "%.2f", income),
                "Expenses recorded: " + String.format(java.util.Locale.getDefault(), "%.2f", expenses),
                "Net recorded cash movement: " + String.format(java.util.Locale.getDefault(), "%.2f", income - expenses)
            ).forEach { line -> nextPageIfNeeded(); canvas.drawText(line, 36f, y, paint); y += 15f }
            nextPageIfNeeded(40f)
            y += 6f
            paint.isFakeBoldText = true
            canvas.drawText("MATERIAL MOVEMENTS • $periodLabel", 36f, y, paint)
            paint.isFakeBoldText = false
            y += 17f
            if (materialMovements.isEmpty()) {
                canvas.drawText("No material movements recorded in this period.", 36f, y, paint)
                y += 15f
            } else {
                materialMovements.groupBy { it.materialName }.toSortedMap().forEach { (name, movements) ->
                    val received = movements.filter { it.quantityDelta > 0 }.sumOf { it.quantityDelta }
                    val used = movements.filter { it.quantityDelta < 0 && (it.movementType.contains("consumption", true) || it.movementType.contains("usage", true)) }.sumOf { -it.quantityDelta }
                    val waste = movements.filter { it.quantityDelta < 0 && it.movementType.contains("damage", true) }.sumOf { -it.quantityDelta }
                    nextPageIfNeeded()
                    canvas.drawText("$name • received: $received • used: $used • damaged/waste: $waste", 36f, y, paint)
                    y += 15f
                }
            }
            nextPageIfNeeded(40f)
            y += 6f
            paint.isFakeBoldText = true
            canvas.drawText("CURRENT FINISHED STOCK • ALL-TIME LEDGER", 36f, y, paint)
            paint.isFakeBoldText = false
            y += 17f
            val stockBalances = allInventory.groupBy { it.bottleSize }.mapValues { (_, movements) -> movements.sumOf { it.quantity } }.toSortedMap()
            if (stockBalances.isEmpty()) { canvas.drawText("No finished-stock movements recorded.", 36f, y, paint); y += 15f }
            stockBalances.forEach { (size, balance) ->
                nextPageIfNeeded()
                canvas.drawText("$size: $balance bottles", 36f, y, paint)
                y += 15f
            }
            nextPageIfNeeded(40f)
            y += 6f
            paint.isFakeBoldText = true
            canvas.drawText("CURRENT MATERIAL BALANCES", 36f, y, paint)
            paint.isFakeBoldText = false
            y += 17f
            if (materials.isEmpty()) { canvas.drawText("No material balances configured.", 36f, y, paint); y += 15f }
            materials.sortedBy { it.name }.forEach { material ->
                nextPageIfNeeded()
                val balance = material.opening + material.received - material.used - material.damaged
                canvas.drawText("${material.name}: $balance ${material.unit} (damaged: ${material.damaged})", 36f, y, paint)
                y += 15f
            }
            if (notes.isNotEmpty()) {
                nextPageIfNeeded(40f)
                y += 8f
                paint.isFakeBoldText = true
                canvas.drawText("MANAGER'S DAILY NOTES", 36f, y, paint)
                paint.isFakeBoldText = false
                y += 18f
                notes.sortedBy { it.createdAt }.forEach { note ->
                    nextPageIfNeeded(36f)
                    val stamp = java.text.SimpleDateFormat("dd MMM yyyy HH:mm", java.util.Locale.getDefault()).format(java.util.Date(note.createdAt))
                    paint.isFakeBoldText = true
                    canvas.drawText("$stamp • ${note.title}".take(105), 36f, y, paint)
                    paint.isFakeBoldText = false
                    y += 15f
                    note.body.lines().forEach { line ->
                        nextPageIfNeeded()
                        canvas.drawText(line.take(110), 48f, y, paint)
                        y += 14f
                    }
                    val photoPath = note.attachmentPath
                    if (!photoPath.isNullOrBlank()) {
                        val photoFile = java.io.File(photoPath)
                        if (photoFile.isFile) {
                            runCatching {
                                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                BitmapFactory.decodeFile(photoFile.absolutePath, bounds)
                                if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                                    var sample = 1
                                    while (bounds.outWidth / sample > 1200 || bounds.outHeight / sample > 1000) sample *= 2
                                    val options = BitmapFactory.Options().apply { inSampleSize = sample }
                                    val bitmap = BitmapFactory.decodeFile(photoFile.absolutePath, options)
                                    if (bitmap != null) {
                                        try {
                                            val maxWidth = 500f
                                            val maxHeight = 230f
                                            val scale = minOf(maxWidth / bitmap.width, maxHeight / bitmap.height, 1f)
                                            val imageWidth = bitmap.width * scale
                                            val imageHeight = bitmap.height * scale
                                            nextPageIfNeeded(imageHeight + 24f)
                                            canvas.drawText("Attached photo:", 48f, y, paint)
                                            y += 10f
                                            val destination = RectF(48f, y, 48f + imageWidth, y + imageHeight)
                                            canvas.drawBitmap(bitmap, null, destination, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                                            y += imageHeight + 12f
                                        } finally { bitmap.recycle() }
                                    } else {
                                        nextPageIfNeeded()
                                        canvas.drawText("[Photo could not be decoded for this report]", 48f, y, paint)
                                        y += 14f
                                    }
                                }
                            }.onFailure {
                                nextPageIfNeeded()
                                canvas.drawText("[Photo could not be added to this report]", 48f, y, paint)
                                y += 14f
                            }
                        } else {
                            nextPageIfNeeded()
                            canvas.drawText("[Attached photo file is unavailable]", 48f, y, paint)
                            y += 14f
                        }
                    }
                    y += 5f
                }
            }
            doc.finishPage(page)
            doc.writeTo(output)
        } finally { doc.close() }
    }

    /**
     * Creates a portable offline backup containing the Room database, app preferences and
     * private note-photo attachments. The archive is not encrypted; users should store it safely.
     */
    suspend fun exportFullBackup(context: Context, uri: Uri) = withContext(Dispatchers.IO) {
        val db = BubblesDb.get(context)
        db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(FULL)").use { cursor ->
            require(cursor.moveToFirst()) { "Unable to checkpoint the production database" }
            val busy = cursor.getInt(0)
            val framesInWal = cursor.getInt(1)
            val framesCheckpointed = cursor.getInt(2)
            require(busy == 0 && framesInWal == framesCheckpointed) {
                "Database is busy. Wait for current updates to finish, then retry the backup."
            }
        }
        val databaseFile = context.getDatabasePath("bubbles_business.db")
        require(databaseFile.exists()) { "No local database exists yet" }
        val payload = mutableListOf<Pair<String, java.io.File>>()
        payload += "database/bubbles_business.db" to databaseFile
        val prefsDir = java.io.File(context.applicationInfo.dataDir, "shared_prefs")
        prefsDir.listFiles()?.filter { it.isFile && it.extension == "xml" }?.forEach {
            payload += ("shared_prefs/" + it.name) to it
        }
        val notesDir = java.io.File(context.filesDir, "notes")
        if (notesDir.exists()) notesDir.walkTopDown().filter { it.isFile }.forEach {
            payload += ("files/notes/" + it.relativeTo(notesDir).invariantSeparatorsPath) to it
        }
        val manifest = payload.sortedBy { it.first }.joinToString("\n", postfix = "\n") { (name, file) ->
            sha256File(file) + "  " + name
        }
        context.contentResolver.openOutputStream(uri)?.use { raw ->
            ZipOutputStream(raw).use { zip ->
                payload.forEach { (name, file) ->
                    zip.putNextEntry(ZipEntry(name))
                    file.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
                zip.putNextEntry(ZipEntry("BACKUP_MANIFEST.sha256"))
                zip.write(manifest.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("BACKUP_INFO.txt"))
                zip.write(("Bubbles O² Production Manager backup\nCreated: " +
                    java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date()) +
                    "\nIncludes: Room database, app shared preferences, and note photo attachments.\n" +
                    "Payload files are protected by SHA-256 checksums.\n" +
                    "This archive is not encrypted. Keep it in a private, trusted location.\n").toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        } ?: error("Unable to open the selected backup destination")
    }


    /**
     * Restores a previously exported full backup. The archive is staged and validated before
     * the live database/preferences/attachments are touched. Only app-owned archive paths are accepted.
     */
    suspend fun restoreFullBackup(context: Context, uri: Uri) = withContext(Dispatchers.IO) {
        val root = java.io.File(context.cacheDir, "restore-" + System.currentTimeMillis())
        val staged = java.io.File(root, "staged")
        val rollback = java.io.File(root, "rollback")
        staged.mkdirs(); rollback.mkdirs()
        var totalBytes = 0L
        var entries = 0
        val seenEntries = mutableSetOf<String>()
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                java.util.zip.ZipInputStream(input).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        entries++
                        require(entries <= 500) { "Backup contains too many files" }
                        val name = entry.name.replace('\\', '/')
                        require(!name.startsWith("/") && !name.split('/').any { it == ".." || it.isBlank() }) { "Unsafe backup path" }
                        require(seenEntries.add(name)) { "Backup contains a duplicate file entry: $name" }
                        val allowed = name == "BACKUP_INFO.txt" || name == "BACKUP_MANIFEST.sha256" ||
                            name == "database/bubbles_business.db" ||
                            (name.startsWith("shared_prefs/") && name.endsWith(".xml") && name.count { it == '/' } == 1) ||
                            name.startsWith("files/notes/")
                        require(allowed) { "Unexpected file in backup: $name" }
                        if (!entry.isDirectory) {
                            val out = java.io.File(staged, name)
                            out.parentFile?.mkdirs()
                            out.outputStream().use { output ->
                                val buffer = ByteArray(8192)
                                while (true) {
                                    val count = zip.read(buffer)
                                    if (count < 0) break
                                    totalBytes += count
                                    require(totalBytes <= 512L * 1024L * 1024L) { "Backup is larger than 512 MB" }
                                    output.write(buffer, 0, count)
                                }
                            }
                        }
                        zip.closeEntry()
                    }
                }
            } ?: error("Unable to read selected backup")
            val manifestFile = java.io.File(staged, "BACKUP_MANIFEST.sha256")
            if (manifestFile.isFile) {
                val expected = linkedMapOf<String, String>()
                manifestFile.readLines(Charsets.UTF_8).filter { it.isNotBlank() }.forEach { line ->
                    val split = line.split(Regex("\\s{2,}"), limit = 2)
                    require(split.size == 2 && split[0].matches(Regex("[a-fA-F0-9]{64}"))) { "Backup checksum manifest is malformed" }
                    val name = split[1]
                    require(!name.startsWith("/") && !name.split('/').any { it == ".." || it.isBlank() }) { "Unsafe checksum path" }
                    require(expected.put(name, split[0].lowercase()) == null) { "Duplicate checksum entry" }
                }
                val actualFiles = staged.walkTopDown().filter { it.isFile && it != manifestFile && it.name != "BACKUP_INFO.txt" }
                    .map { it.relativeTo(staged).invariantSeparatorsPath }.toSet()
                require(actualFiles == expected.keys) { "Backup contents do not match the checksum manifest" }
                expected.forEach { (name, digest) ->
                    require(sha256File(java.io.File(staged, name)) == digest) { "Backup file failed checksum verification: $name" }
                }
            }
            val info = java.io.File(staged, "BACKUP_INFO.txt")
            val dbFile = java.io.File(staged, "database/bubbles_business.db")
            require(info.isFile && dbFile.isFile) { "This is not a valid Bubbles O² full backup" }
            val checkDb = android.database.sqlite.SQLiteDatabase.openDatabase(dbFile.absolutePath, null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY)
            try {
                checkDb.rawQuery("PRAGMA integrity_check", null).use { cursor ->
                    require(cursor.moveToFirst() && cursor.getString(0) == "ok") { "Backup database failed integrity check" }
                }
                checkDb.rawQuery("PRAGMA user_version", null).use { cursor ->
                    require(cursor.moveToFirst() && cursor.getInt(0) in 2..7) { "Unsupported backup database version" }
                }
            } finally { checkDb.close() }

            val liveDb = context.getDatabasePath("bubbles_business.db")
            val livePrefs = java.io.File(context.applicationInfo.dataDir, "shared_prefs")
            val liveNotes = java.io.File(context.filesDir, "notes")
            val rollbackDb = java.io.File(rollback, "bubbles_business.db")
            val rollbackPrefs = java.io.File(rollback, "shared_prefs")
            val rollbackNotes = java.io.File(rollback, "notes")
            BubblesDb.closeInstance()
            if (liveDb.exists()) liveDb.copyTo(rollbackDb, overwrite = true)
            if (livePrefs.exists()) livePrefs.copyRecursively(rollbackPrefs, overwrite = true)
            if (liveNotes.exists()) liveNotes.copyRecursively(rollbackNotes, overwrite = true)
            try {
                liveDb.parentFile?.mkdirs()
                dbFile.copyTo(liveDb, overwrite = true)
                java.io.File(liveDb.absolutePath + "-wal").delete()
                java.io.File(liveDb.absolutePath + "-shm").delete()
                livePrefs.deleteRecursively()
                livePrefs.mkdirs()
                val prefsStage = java.io.File(staged, "shared_prefs")
                prefsStage.listFiles()?.forEach { it.copyTo(java.io.File(livePrefs, it.name), overwrite = true) }
                liveNotes.deleteRecursively()
                val notesStage = java.io.File(staged, "files/notes")
                if (notesStage.exists()) notesStage.copyRecursively(liveNotes, overwrite = true)
                // Re-open Room now so migration/schema validation occurs before reporting success.
                BubblesDb.get(context).openHelper.writableDatabase
            } catch (failure: Throwable) {
                liveDb.delete()
                // Never let a failed restore's WAL/SHM files replay into the recovered database.
                java.io.File(liveDb.absolutePath + "-wal").delete()
                java.io.File(liveDb.absolutePath + "-shm").delete()
                if (rollbackDb.exists()) rollbackDb.copyTo(liveDb, overwrite = true)
                livePrefs.deleteRecursively()
                if (rollbackPrefs.exists()) rollbackPrefs.copyRecursively(livePrefs, overwrite = true)
                liveNotes.deleteRecursively()
                if (rollbackNotes.exists()) rollbackNotes.copyRecursively(liveNotes, overwrite = true)
                BubblesDb.closeInstance()
                throw failure
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private fun sha256File(file: java.io.File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Copies the local Room database to a user-selected destination. Keep the app open only after copy completes. */
    suspend fun backupDatabase(context: Context, uri: Uri) = withContext(Dispatchers.IO) {
        val db = context.getDatabasePath("bubbles_business.db")
        require(db.exists()) { "No local database exists yet" }
        context.contentResolver.openOutputStream(uri)?.use { output ->
            db.inputStream().use { input -> input.copyTo(output) }
        } ?: error("Unable to open the selected backup destination")
    }

    fun setPin(context: Context, pin: CharArray) {
        require(pin.size in 4..8 && pin.all { it.isDigit() }) { "PIN must contain 4–8 digits" }
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val hash = derivePin(pin, salt)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(PIN_SALT, android.util.Base64.encodeToString(salt, android.util.Base64.NO_WRAP))
            .putString(PIN_HASH, android.util.Base64.encodeToString(hash, android.util.Base64.NO_WRAP))
            .apply()
        pin.fill('\u0000')
    }

    fun hasPin(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).contains(PIN_HASH)

    fun verifyPin(context: Context, pin: CharArray): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val saltText = prefs.getString(PIN_SALT, null) ?: return false
        val expectedText = prefs.getString(PIN_HASH, null) ?: return false
        val salt = android.util.Base64.decode(saltText, android.util.Base64.NO_WRAP)
        val expected = android.util.Base64.decode(expectedText, android.util.Base64.NO_WRAP)
        val actual = derivePin(pin, salt)
        pin.fill('\u0000')
        return MessageDigest.isEqual(expected, actual)
    }

    fun removePin(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(PIN_SALT).remove(PIN_HASH).apply()
    }

    private fun derivePin(pin: CharArray, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin, salt, 120_000, 256)
        return try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
        finally { spec.clearPassword() }
    }

    fun authenticateBiometric(activity: FragmentActivity, onResult: (Boolean) -> Unit) {
        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(activity, executor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onResult(true)
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) = onResult(false)
            override fun onAuthenticationFailed() { /* Prompt remains available for another attempt. */ }
        })
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Unlock Bubbles O² Manager")
            .setSubtitle("Authenticate to access business records")
            .setNegativeButtonText("Use PIN")
            .build()
        prompt.authenticate(info)
    }

    fun scheduleReminder(context: Context, title: String, delayMinutes: Long, uniqueName: String = "bubbles-reminder-${System.currentTimeMillis()}") {
        require(delayMinutes >= 1)
        val request = OneTimeWorkRequestBuilder<ReminderWorker>()
            .setInitialDelay(delayMinutes, TimeUnit.MINUTES)
            .setInputData(workDataOf("title" to title))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(uniqueName, ExistingWorkPolicy.REPLACE, request)
    }

    fun scheduleRecurringReminder(context: Context, title: String, intervalHours: Long, uniqueName: String) {
        require(intervalHours >= 1)
        val request = PeriodicWorkRequestBuilder<ReminderWorker>(intervalHours, TimeUnit.HOURS)
            .setInputData(workDataOf("title" to title))
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(uniqueName, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    private fun csvSafeText(value: String): String {
    // Prevent spreadsheet applications from interpreting manager-entered text as a formula.
    val firstMeaningful = value.trimStart().firstOrNull()
    return if (firstMeaningful == '=' || firstMeaningful == '+' || firstMeaningful == '-' || firstMeaningful == '@') "'$value" else value
}

private fun csvEscape(value: String): String = "\"" + value.replace("\"", "\"\"") + "\""
}

class ReminderWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(AdvancedToolsChannel.ID, "Business reminders", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val title = inputData.getString("title") ?: "Bubbles O² reminder"
        val notification = if (Build.VERSION.SDK_INT >= 26) {
            android.app.Notification.Builder(applicationContext, AdvancedToolsChannel.ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("Bubbles O² Manager")
                .setContentText(title).setAutoCancel(true).build()
        } else {
            @Suppress("DEPRECATION")
            android.app.Notification.Builder(applicationContext)
                .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("Bubbles O² Manager")
                .setContentText(title).setAutoCancel(true).build()
        }
        manager.notify((System.currentTimeMillis() % Int.MAX_VALUE).toInt(), notification)
        return Result.success()
    }
}

private object AdvancedToolsChannel { const val ID = "bubbles_reminders" }
