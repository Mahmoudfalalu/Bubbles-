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
        periodLabel: String = "Selected period", allInventory: List<InventoryEntry> = periodInventory,
        teamMembers: List<Pair<String, String>> = emptyList()
    ) = withContext(Dispatchers.IO) {
        context.contentResolver.openOutputStream(uri)?.use { output ->
            writeProductionPdf(output, rows, notes, periodInventory, periodFinance, materials, materialMovements, periodLabel, allInventory, teamMembers)
        } ?: error("Unable to open the selected file")
    }

    suspend fun createProductionPdfFile(
        context: Context, rows: List<Production>, notes: List<BusinessNote> = emptyList(),
        periodInventory: List<InventoryEntry> = emptyList(), periodFinance: List<FinanceEntry> = emptyList(),
        materials: List<MaterialStock> = emptyList(), materialMovements: List<MaterialMovement> = emptyList(),
        periodLabel: String = "Selected period", allInventory: List<InventoryEntry> = periodInventory,
        teamMembers: List<Pair<String, String>> = emptyList()
    ): java.io.File = withContext(Dispatchers.IO) {
        val directory = java.io.File(context.cacheDir, "shared-reports").apply { mkdirs() }
        val file = java.io.File(directory, "bubbles-production-report-${System.currentTimeMillis()}.pdf")
        file.outputStream().use { writeProductionPdf(it, rows, notes, periodInventory, periodFinance, materials, materialMovements, periodLabel, allInventory, teamMembers) }
        file
    }

    private fun writeProductionPdf(
        output: java.io.OutputStream, rows: List<Production>, notes: List<BusinessNote>,
        periodInventory: List<InventoryEntry>, periodFinance: List<FinanceEntry>,
        materials: List<MaterialStock>, materialMovements: List<MaterialMovement>,
        periodLabel: String, allInventory: List<InventoryEntry>, teamMembers: List<Pair<String, String>>
    ) {
        val document = PdfDocument()
        val pageWidth = 595
        val pageHeight = 842
        val left = 38f
        val right = 557f
        val contentWidth = right - left
        val ink = android.graphics.Color.BLACK
        val muted = android.graphics.Color.DKGRAY
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink; textSize = 19f
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        }
        val headingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink; textSize = 9f
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        }
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; textSize = 8f }
        val mutedPaint = Paint(bodyPaint).apply { color = muted; textSize = 7.5f }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.LTGRAY; style = Paint.Style.STROKE; strokeWidth = 0.7f
        }
        val headerFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.rgb(235, 239, 239); style = Paint.Style.FILL
        }
        var pageNumber = 0
        var page: PdfDocument.Page? = null
        var canvas: android.graphics.Canvas? = null
        var y = 0f
        fun startPage() {
            pageNumber++
            page = document.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create())
            canvas = page!!.canvas
            y = 42f
            canvas!!.drawText("BUBBLES O² PRODUCTION MANAGER", left, y, headingPaint)
            canvas!!.drawLine(left, y + 9f, right, y + 9f, borderPaint)
            y += 28f
        }
        fun finishPage() {
            val c = canvas ?: return
            c.drawLine(left, 810f, right, 810f, borderPaint)
            c.drawText("Bubbles O² Production Manager • Confidential business report", left, 824f, mutedPaint)
            val label = "Page " + pageNumber
            c.drawText(label, right - mutedPaint.measureText(label), 824f, mutedPaint)
            document.finishPage(page!!)
            page = null; canvas = null
        }
        fun ensureSpace(height: Float) {
            if (canvas == null) startPage()
            if (y + height > 790f) { finishPage(); startPage() }
        }
        fun section(label: String) {
            ensureSpace(25f)
            canvas!!.drawText(label.uppercase(java.util.Locale.getDefault()), left, y, headingPaint)
            y += 7f
            canvas!!.drawLine(left, y, right, y, borderPaint)
            y += 14f
        }
        fun textLine(value: String, x: Float = left, paint: Paint = bodyPaint) {
            ensureSpace(14f)
            val clean = value.replace("\\n", " ").replace("\\r", " ")
            var shown = clean
            while (shown.isNotEmpty() && paint.measureText(shown) > contentWidth - (x - left)) shown = shown.dropLast(1)
            if (shown != clean && shown.isNotEmpty()) shown = shown.dropLast(1) + "…"
            canvas!!.drawText(shown, x, y, paint)
            y += 13f
        }
        fun table(headers: List<String>, values: List<List<String>>, weights: List<Float>, numeric: Set<Int> = emptySet()) {
            val widths = weights.map { contentWidth * it / weights.sum() }
            fun row(cells: List<String>, isHeader: Boolean) {
                ensureSpace(21f)
                var x = left
                val top = y - 13f
                cells.forEachIndexed { index, cell ->
                    val width = widths[index]
                    if (isHeader) canvas!!.drawRect(RectF(x, top - 3f, x + width, top + 18f), headerFill)
                    canvas!!.drawRect(RectF(x, top - 3f, x + width, top + 18f), borderPaint)
                    val p = if (isHeader) headingPaint else bodyPaint
                    var shown = cell
                    while (shown.isNotEmpty() && p.measureText(shown) > width - 10f) shown = shown.dropLast(1)
                    if (shown != cell && shown.isNotEmpty()) shown = shown.dropLast(1) + "…"
                    val tx = if (!isHeader && index in numeric) x + width - 5f - p.measureText(shown) else x + 5f
                    canvas!!.drawText(shown, tx, y + 1f, p)
                    x += width
                }
                y += 21f
            }
            row(headers, true)
            if (values.isEmpty()) row(listOf("No records for this period") + List(headers.size - 1) { "" }, false)
            else values.forEach { row(it, false) }
            y += 7f
        }

        val produced = rows.sumOf { it.bottles }
        val damaged = rows.sumOf { it.damaged }
        val good = (produced - damaged).coerceAtLeast(0)
        val income = periodFinance.filter { it.kind.equals("Income", true) }.sumOf { it.amount }
        val expenses = periodFinance.filter { it.kind.equals("Expense", true) }.sumOf { it.amount }
        val net = income - expenses
        fun naira(amount: Double) = "₦" + String.format(java.util.Locale.US, "%,.2f", amount)
        val stamp = java.text.SimpleDateFormat("dd MMM yyyy HH:mm", java.util.Locale.getDefault())

        try {
            startPage()
            canvas!!.drawText("PRODUCTION & OPERATIONS REPORT", left, y, titlePaint)
            y += 21f
            textLine("Reporting period: " + periodLabel, paint = headingPaint)
            textLine("Generated: " + stamp.format(java.util.Date()), paint = mutedPaint)
            if (teamMembers.isNotEmpty()) {
                section("Team members")
                table(listOf("Team member", "Role"), teamMembers.map { listOf(it.first, it.second) }, listOf(0.62f, 0.38f))
            }
            y += 7f

            val gap = 9f
            val boxWidth = (contentWidth - gap * 2f) / 3f
            val kpis = listOf(
                Triple("TOTAL PRODUCED", String.format(java.util.Locale.US, "%,d bottles", produced), left),
                Triple("TOTAL REVENUE", naira(income), left + boxWidth + gap),
                Triple("NET BALANCE", naira(net), left + (boxWidth + gap) * 2f)
            )
            kpis.forEach { item ->
                val rect = RectF(item.third, y, item.third + boxWidth, y + 54f)
                canvas!!.drawRect(rect, headerFill); canvas!!.drawRect(rect, borderPaint)
                canvas!!.drawText(item.first, item.third + 8f, y + 17f, mutedPaint)
                val valuePaint = Paint(headingPaint).apply { textSize = 11f }
                var value = item.second
                while (value.isNotEmpty() && valuePaint.measureText(value) > boxWidth - 16f) value = value.dropLast(1)
                canvas!!.drawText(value, item.third + 8f, y + 39f, valuePaint)
            }
            y += 67f

            section("Production register")
            table(
                listOf("Date / time", "Size", "Produced", "Damaged", "Good", "Duration"),
                rows.sortedBy { it.date }.map { p ->
                    listOf(stamp.format(java.util.Date(p.date)), p.size, p.bottles.toString(),
                        p.damaged.toString(), (p.bottles - p.damaged).coerceAtLeast(0).toString(),
                        p.durationMinutes.toString() + " min")
                },
                listOf(2.0f, 1.0f, 0.9f, 0.9f, 0.8f, 1.1f), setOf(2, 3, 4, 5)
            )
            rows.filter { it.note.isNotBlank() }.forEach { p ->
                textLine("Production note (" + stamp.format(java.util.Date(p.date)) + "): " + p.note)
            }

            section("Financial summary")
            table(listOf("Description", "Amount (NGN)"), listOf(
                listOf("Recorded income / revenue", naira(income)),
                listOf("Recorded expenses", naira(expenses)),
                listOf("Net recorded balance", naira(net))
            ), listOf(2.2f, 1.0f), setOf(1))

            val stockDamage = periodInventory.filter { it.kind.contains("damage", true) && it.quantity < 0 }.sumOf { -it.quantity }
            val dispatch = periodInventory.filter { it.kind.contains("dispatch", true) && it.quantity < 0 }.sumOf { -it.quantity }
            section("Finished goods movements")
            table(listOf("Movement", "Quantity (bottles)"), listOf(
                listOf("Dispatches recorded in period", dispatch.toString()),
                listOf("Finished-stock damage in period", stockDamage.toString())
            ), listOf(2.2f, 1.0f), setOf(1))

            section("Material movement register")
            val movementRows = materialMovements.groupBy { it.materialName }.toSortedMap().map { entry ->
                val movements = entry.value
                val received = movements.filter { it.quantityDelta > 0 }.sumOf { it.quantityDelta }
                val used = movements.filter { it.quantityDelta < 0 && (it.movementType.contains("consumption", true) || it.movementType.contains("usage", true)) }.sumOf { -it.quantityDelta }
                val waste = movements.filter { it.quantityDelta < 0 && it.movementType.contains("damage", true) }.sumOf { -it.quantityDelta }
                listOf(entry.key, received.toString(), used.toString(), waste.toString())
            }
            table(listOf("Material", "Received", "Used", "Damaged / waste"), movementRows,
                listOf(2.2f, 0.9f, 0.9f, 1.1f), setOf(1, 2, 3))

            section("Current finished stock")
            val finishedRows = allInventory.groupBy { it.bottleSize }.toSortedMap().map { entry ->
                listOf(entry.key, entry.value.sumOf { it.quantity }.toString())
            }
            table(listOf("Bottle size", "Current balance (bottles)"), finishedRows, listOf(1.2f, 1.0f), setOf(1))

            section("Current material balances")
            table(listOf("Material", "Unit", "Available", "Damaged"), materials.sortedBy { it.name }.map { material ->
                listOf(material.name, material.unit,
                    (material.opening + material.received - material.used - material.damaged).toString(),
                    material.damaged.toString())
            }, listOf(2.0f, 0.8f, 1.0f, 0.9f), setOf(2, 3))

            if (notes.isNotEmpty()) {
                section("Manager notes")
                notes.sortedBy { it.createdAt }.forEach { note ->
                    textLine(stamp.format(java.util.Date(note.createdAt)) + " • " + note.title, paint = headingPaint)
                    note.body.lines().forEach { line -> textLine(line, left + 10f) }
                    val path = note.attachmentPath
                    if (!path.isNullOrBlank()) {
                        val file = java.io.File(path)
                        if (file.isFile) runCatching {
                            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeFile(file.absolutePath, bounds)
                            if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                                var sample = 1
                                while (bounds.outWidth / sample > 1200 || bounds.outHeight / sample > 1000) sample *= 2
                                val bitmap = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
                                if (bitmap != null) try {
                                    val scale = minOf(500f / bitmap.width, 220f / bitmap.height, 1f)
                                    val width = bitmap.width * scale
                                    val height = bitmap.height * scale
                                    ensureSpace(height + 24f)
                                    canvas!!.drawText("Attached photo:", left + 10f, y, mutedPaint)
                                    y += 9f
                                    canvas!!.drawBitmap(bitmap, null, RectF(left + 10f, y, left + 10f + width, y + height),
                                        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                                    y += height + 10f
                                } finally { bitmap.recycle() }
                            }
                        }.onFailure { textLine("[Photo attachment could not be included]") }
                        else textLine("[Photo attachment is unavailable]")
                    }
                    y += 4f
                }
            }

            ensureSpace(82f)
            y += 17f
            val signatureY = y
            val signatureWidth = (contentWidth - 50f) / 2f
            canvas!!.drawLine(left, signatureY + 20f, left + signatureWidth, signatureY + 20f, borderPaint)
            canvas!!.drawLine(left + signatureWidth + 50f, signatureY + 20f, right, signatureY + 20f, borderPaint)
            canvas!!.drawText("Production Manager", left, signatureY + 34f, bodyPaint)
            canvas!!.drawText("Auditor / Accountant", left + signatureWidth + 50f, signatureY + 34f, bodyPaint)
            canvas!!.drawText("Name / signature / date", left, signatureY + 47f, mutedPaint)
            canvas!!.drawText("Name / signature / date", left + signatureWidth + 50f, signatureY + 47f, mutedPaint)
            finishPage()
            document.writeTo(output)
        } finally { document.close() }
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
            require(manifestFile.isFile && manifestFile.length() > 0L) {
                "Backup checksum manifest is missing or empty"
            }
            run {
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
                    require(cursor.moveToFirst() && cursor.getInt(0) in 2..10) { "Unsupported backup database version" }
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
