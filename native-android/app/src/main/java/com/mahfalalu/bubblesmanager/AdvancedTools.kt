package com.mahfalalu.bubblesmanager

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.graphics.Paint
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
        val extension = when (mime.lowercase()) {
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            else -> "jpg"
        }
        val destination = java.io.File(directory, "note-" + java.util.UUID.randomUUID() + "." + extension)
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                destination.outputStream().use { output ->
                    val buffer = ByteArray(8192)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= 12L * 1024L * 1024L) { "Image is larger than 12 MB" }
                        output.write(buffer, 0, count)
                    }
                }
            } ?: error("Unable to read the selected image")
            require(destination.length() > 0L) { "The selected image is empty" }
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
                        p.size, p.bottles.toString(), p.damaged.toString(),
                        (p.bottles - p.damaged).coerceAtLeast(0).toString(),
                        p.durationMinutes.toString(), p.note
                    )
                    out.write(values.joinToString(",") { csvEscape(it) })
                    out.newLine()
                }
                out.flush()
            }
        } ?: error("Unable to open the selected file")
    }

    suspend fun exportProductionPdf(context: Context, uri: Uri, rows: List<Production>) = withContext(Dispatchers.IO) {
        val doc = PdfDocument()
        val pageWidth = 595
        val pageHeight = 842
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 10f }
        var pageNumber = 1
        var page = doc.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create())
        var canvas = page.canvas
        var y = 48f
        fun header() {
            paint.textSize = 18f; paint.isFakeBoldText = true
            canvas.drawText("BUBBLES O² MANAGER", 36f, y, paint)
            y += 22f; paint.textSize = 10f; paint.isFakeBoldText = false
            canvas.drawText("Production report • Generated " + java.text.SimpleDateFormat("dd MMM yyyy HH:mm", java.util.Locale.getDefault()).format(java.util.Date()), 36f, y, paint)
            y += 26f
        }
        header()
        rows.forEach { p ->
            if (y > pageHeight - 50) {
                doc.finishPage(page)
                pageNumber++
                page = doc.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create())
                canvas = page.canvas; y = 48f; header()
            }
            val line = "${java.text.SimpleDateFormat("dd MMM yyyy HH:mm", java.util.Locale.getDefault()).format(java.util.Date(p.date))} | ${p.size} | ${p.bottles} bottles | ${p.damaged} damaged | ${p.durationMinutes} min"
            canvas.drawText(line.take(105), 36f, y, paint)
            y += 17f
            if (p.note.isNotBlank()) { canvas.drawText(("Note: " + p.note).take(105), 48f, y, paint); y += 15f }
        }
        doc.finishPage(page)
        context.contentResolver.openOutputStream(uri)?.use { doc.writeTo(it) } ?: error("Unable to open the selected file")
        doc.close()
    }

    /**
     * Creates a portable offline backup containing the Room database, app preferences and
     * private note-photo attachments. The archive is not encrypted; users should store it safely.
     */
    suspend fun exportFullBackup(context: Context, uri: Uri) = withContext(Dispatchers.IO) {
        val db = BubblesDb.get(context)
        db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(FULL)").use { }
        val databaseFile = context.getDatabasePath("bubbles_business.db")
        require(databaseFile.exists()) { "No local database exists yet" }
        context.contentResolver.openOutputStream(uri)?.use { raw ->
            ZipOutputStream(raw).use { zip ->
                fun addFile(file: java.io.File, entryName: String) {
                    if (!file.isFile) return
                    zip.putNextEntry(ZipEntry(entryName))
                    file.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
                addFile(databaseFile, "database/bubbles_business.db")
                val prefsDir = java.io.File(context.applicationInfo.dataDir, "shared_prefs")
                prefsDir.listFiles()?.filter { it.isFile && it.extension == "xml" }?.forEach {
                    addFile(it, "shared_prefs/" + it.name)
                }
                val notesDir = java.io.File(context.filesDir, "notes")
                notesDir.walkTopDown().filter { it.isFile }.forEach {
                    addFile(it, "files/notes/" + it.relativeTo(notesDir).invariantSeparatorsPath)
                }
                zip.putNextEntry(ZipEntry("BACKUP_INFO.txt"))
                zip.write(("Bubbles O² Production Manager backup\nCreated: " +
                    java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date()) +
                    "\nIncludes: Room database, app shared preferences, and note photo attachments.\n" +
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
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                java.util.zip.ZipInputStream(input).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        entries++
                        require(entries <= 500) { "Backup contains too many files" }
                        val name = entry.name.replace('\\', '/')
                        require(!name.startsWith("/") && !name.split('/').any { it == ".." || it.isBlank() }) { "Unsafe backup path" }
                        val allowed = name == "BACKUP_INFO.txt" ||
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
            val info = java.io.File(staged, "BACKUP_INFO.txt")
            val dbFile = java.io.File(staged, "database/bubbles_business.db")
            require(info.isFile && dbFile.isFile) { "This is not a valid Bubbles O² full backup" }
            val checkDb = android.database.sqlite.SQLiteDatabase.openDatabase(dbFile.absolutePath, null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY)
            try {
                checkDb.rawQuery("PRAGMA integrity_check", null).use { cursor ->
                    require(cursor.moveToFirst() && cursor.getString(0) == "ok") { "Backup database failed integrity check" }
                }
                checkDb.rawQuery("PRAGMA user_version", null).use { cursor ->
                    require(cursor.moveToFirst() && cursor.getInt(0) in 2..6) { "Unsupported backup database version" }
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
