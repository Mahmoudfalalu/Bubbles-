package com.mahfalalu.bubblesmanager

import android.content.ContentValues
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Bundle
import android.provider.CalendarContract
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.room.*
import androidx.room.migration.Migration
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.*

@Entity(tableName = "production")
data class Production(@PrimaryKey(autoGenerate = true) val id: Long = 0, val date: Long, val size: String, val bottles: Int, val damaged: Int, val durationMinutes: Long, val note: String = "", val deletedAt: Long? = null)
@Entity(tableName = "notes")
data class BusinessNote(@PrimaryKey(autoGenerate = true) val id: Long = 0, val title: String, val body: String, val attachmentPath: String? = null, val createdAt: Long = System.currentTimeMillis(), val updatedAt: Long = System.currentTimeMillis())
@Entity(tableName = "todos")
data class Todo(@PrimaryKey(autoGenerate = true) val id: Long = 0, val title: String, val done: Boolean = false, val dueAt: Long? = null)
@Entity(tableName = "material_movements", indices = [Index(value = ["productionId"])])
data class MaterialMovement(@PrimaryKey(autoGenerate = true) val id: Long = 0, val materialName: String, val quantityDelta: Int, val movementType: String, val note: String = "", val createdAt: Long = System.currentTimeMillis(), val productionId: Long? = null)
@Entity(tableName = "materials")
data class MaterialStock(@PrimaryKey val name: String, val opening: Int = 0, val received: Int = 0, val used: Int = 0, val unit: String = "pcs", val damaged: Int = 0, val minimumStock: Int = 0)
@Entity(tableName = "finance")
data class FinanceEntry(@PrimaryKey(autoGenerate = true) val id: Long = 0, val kind: String, val category: String, val amount: Double, val memo: String, val createdAt: Long)
@Entity(tableName = "staff")
data class StaffMember(@PrimaryKey(autoGenerate = true) val id: Long = 0, val name: String, val role: String, val phone: String = "", val active: Boolean = true)
@Entity(tableName = "inventory")
data class InventoryEntry(@PrimaryKey(autoGenerate = true) val id: Long = 0, val bottleSize: String, val quantity: Int, val kind: String, val memo: String, val createdAt: Long)

@Entity(tableName = "production_session_receipts")
data class ProductionSessionReceipt(@PrimaryKey val sessionToken: String, val productionId: Long)

@Entity(tableName = "production_audit", indices = [Index(value = ["productionId"]), Index(value = ["changedAt"])])
data class ProductionAudit(@PrimaryKey(autoGenerate = true) val id: Long = 0, val productionId: Long, val action: String, val beforeSnapshot: String, val afterSnapshot: String, val changedAt: Long = System.currentTimeMillis(), val actor: String = "Manager")

@Entity(tableName = "events")
data class BusinessEvent(@PrimaryKey(autoGenerate = true) val id: Long = 0, val title: String, val details: String, val startsAt: Long, val endsAt: Long)

@Dao interface BusinessDao {
    @Query("SELECT * FROM production WHERE deletedAt IS NULL ORDER BY date DESC") fun production(): kotlinx.coroutines.flow.Flow<List<Production>>
    @Query("SELECT * FROM production WHERE deletedAt IS NOT NULL ORDER BY deletedAt DESC") fun deletedProduction(): kotlinx.coroutines.flow.Flow<List<Production>>
    @Query("UPDATE production SET deletedAt = :deletedAt WHERE id = :id AND deletedAt IS NULL") suspend fun moveProductionToTrash(id: Long, deletedAt: Long = System.currentTimeMillis())
    @Query("UPDATE production SET deletedAt = NULL WHERE id = :id AND deletedAt IS NOT NULL") suspend fun restoreProduction(id: Long)
    @Query("DELETE FROM production WHERE id = :id AND deletedAt IS NOT NULL") suspend fun permanentlyDeleteProduction(id: Long)
    @Insert suspend fun addProduction(row: Production): Long
    @Query("SELECT * FROM production_session_receipts WHERE sessionToken = :token LIMIT 1") suspend fun productionReceipt(token: String): ProductionSessionReceipt?
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun addProductionReceipt(receipt: ProductionSessionReceipt)
    @Transaction suspend fun recordProductionSessionOnce(sessionToken: String, row: Production, updatedMaterials: List<MaterialStock>, movements: List<MaterialMovement>, finishedStock: InventoryEntry): Long {
        require(sessionToken.isNotBlank()) { "Production session token is required." }
        productionReceipt(sessionToken)?.let { return it.productionId }
        val productionId = addProduction(row)
        updatedMaterials.forEach { saveMaterial(it) }
        movements.forEach { addMaterialMovement(it.copy(productionId = productionId)) }
        addInventory(finishedStock)
        addProductionReceipt(ProductionSessionReceipt(sessionToken, productionId))
        return productionId
    }
    @Transaction suspend fun recordProductionAndConsume(row: Production, updatedMaterials: List<MaterialStock>, movements: List<MaterialMovement>, finishedStock: InventoryEntry): Long {
        val productionId = addProduction(row)
        updatedMaterials.forEach { saveMaterial(it) }
        movements.forEach { addMaterialMovement(it.copy(productionId = productionId)) }
        addInventory(finishedStock)
        return productionId
    }
    @Query("SELECT * FROM material_movements WHERE productionId = :productionId ORDER BY createdAt ASC")
    suspend fun materialMovementsForProduction(productionId: Long): List<MaterialMovement>
    @Query("SELECT * FROM notes ORDER BY updatedAt DESC") fun notes(): kotlinx.coroutines.flow.Flow<List<BusinessNote>>
    @Insert suspend fun addNote(note: BusinessNote): Long
    @Query("UPDATE notes SET title=:title, body=:body, attachmentPath=:attachmentPath, updatedAt=:updatedAt WHERE id=:id") suspend fun updateNote(id:Long,title:String,body:String,attachmentPath:String?,updatedAt:Long=System.currentTimeMillis())
    @Query("DELETE FROM notes WHERE id=:id") suspend fun deleteNote(id:Long)
    @Query("SELECT * FROM todos ORDER BY done ASC, id DESC") fun todos(): kotlinx.coroutines.flow.Flow<List<Todo>>
    @Insert suspend fun addTodo(row: Todo)
    @Query("UPDATE todos SET done = :done WHERE id = :id") suspend fun setTodo(id: Long, done: Boolean)
    @Query("DELETE FROM todos WHERE id = :id") suspend fun deleteTodo(id: Long)
    @Query("SELECT * FROM events ORDER BY startsAt ASC") fun events(): kotlinx.coroutines.flow.Flow<List<BusinessEvent>>
    @Insert suspend fun addEvent(row: BusinessEvent)
    @Query("SELECT * FROM production WHERE id = :id AND deletedAt IS NULL LIMIT 1") suspend fun productionById(id: Long): Production?
    @Insert suspend fun addProductionAudit(row: ProductionAudit)
    @Query("SELECT * FROM production_audit WHERE productionId = :productionId ORDER BY changedAt DESC") suspend fun productionAudit(productionId: Long): List<ProductionAudit>
    @Query("DELETE FROM production WHERE id = :id") suspend fun deleteProduction(id: Long)
    @Query("UPDATE production SET bottles=:bottles, damaged=:damaged, size=:size, note=:note WHERE id=:id AND deletedAt IS NULL") suspend fun updateProduction(id:Long,bottles:Int,damaged:Int,size:String,note:String)
    @Query("SELECT COALESCE(SUM(quantity), 0) FROM inventory WHERE bottleSize = :size")
    suspend fun finishedStockBalance(size: String): Int
    @Transaction suspend fun updateProductionWithStock(id:Long,bottles:Int,damaged:Int,size:String,note:String,adjustments:List<InventoryEntry>) {
        val deltas = adjustments.groupBy { it.bottleSize }.mapValues { (_, rows) -> rows.sumOf { it.quantity } }
        for ((affectedSize, delta) in deltas) {
            val balance = finishedStockBalance(affectedSize)
            check(balance + delta >= 0) { "Correction would make $affectedSize finished stock negative (available: $balance)." }
        }
        val before = productionById(id) ?: error("Production record no longer exists.")
        updateProduction(id,bottles,damaged,size,note)
        val after = before.copy(bottles=bottles, damaged=damaged, size=size, note=note)
        addProductionAudit(ProductionAudit(productionId=id, action="CORRECTED",
            beforeSnapshot="date=${before.date};size=${before.size};bottles=${before.bottles};damaged=${before.damaged};durationMinutes=${before.durationMinutes};note=${before.note}",
            afterSnapshot="date=${after.date};size=${after.size};bottles=${after.bottles};damaged=${after.damaged};durationMinutes=${after.durationMinutes};note=${after.note}"))
        adjustments.forEach { addInventory(it) }
    }
    @Query("SELECT * FROM materials ORDER BY name") fun materials(): kotlinx.coroutines.flow.Flow<List<MaterialStock>>
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun saveMaterial(row:MaterialStock)
    @Query("SELECT * FROM material_movements ORDER BY createdAt DESC") fun materialMovements(): kotlinx.coroutines.flow.Flow<List<MaterialMovement>>
    @Query("SELECT * FROM material_movements WHERE (:startAt IS NULL OR createdAt >= :startAt) AND (:endAt IS NULL OR createdAt < :endAt) ORDER BY createdAt ASC")
    suspend fun materialMovementsForReport(startAt: Long?, endAt: Long?): List<MaterialMovement>
    @Insert suspend fun addMaterialMovement(row: MaterialMovement)
    @Query("SELECT * FROM finance ORDER BY createdAt DESC") fun finance(): kotlinx.coroutines.flow.Flow<List<FinanceEntry>>
    @Insert suspend fun addFinance(row:FinanceEntry)
    @Query("SELECT * FROM staff ORDER BY active DESC, name") fun staff(): kotlinx.coroutines.flow.Flow<List<StaffMember>>
    @Insert suspend fun addStaff(row:StaffMember)
    @Query("UPDATE staff SET active=:active WHERE id=:id") suspend fun setStaffActive(id:Long,active:Boolean)
    @Query("DELETE FROM staff WHERE id=:id") suspend fun deleteStaff(id:Long)
    @Query("SELECT * FROM inventory ORDER BY createdAt DESC") fun inventory(): kotlinx.coroutines.flow.Flow<List<InventoryEntry>>
    @Insert suspend fun addInventory(row:InventoryEntry)
    @Query("DELETE FROM production WHERE note LIKE 'DEMO • %'") suspend fun deleteDemoProduction()
    @Query("DELETE FROM materials WHERE name LIKE 'DEMO • %'") suspend fun deleteDemoMaterials()
    @Query("DELETE FROM materials WHERE name = :name") suspend fun deleteMaterial(name:String)
    @Query("SELECT COUNT(*) FROM materials WHERE name = :name") suspend fun materialCountByName(name:String):Int
    @Transaction suspend fun ensureDefaultMaterials(){
        if(materialCountByName("Bottles")==0)saveMaterial(MaterialStock(name="Bottles",unit="pcs"))
        if(materialCountByName("Caps")==0)saveMaterial(MaterialStock(name="Caps",unit="pcs"))
        if(materialCountByName("Stickers")==0)saveMaterial(MaterialStock(name="Stickers",unit="pcs"))
    }
    @Query("DELETE FROM material_movements WHERE note LIKE 'DEMO • %'") suspend fun deleteDemoMaterialMovements()
    @Query("DELETE FROM finance WHERE memo LIKE 'DEMO • %'") suspend fun deleteDemoFinance()
    @Query("DELETE FROM staff WHERE name LIKE 'DEMO • %'") suspend fun deleteDemoStaff()
    @Query("DELETE FROM inventory WHERE memo LIKE 'DEMO • %'") suspend fun deleteDemoInventory()
    @Query("DELETE FROM todos WHERE title LIKE 'DEMO • %'") suspend fun deleteDemoTodos()
    @Query("DELETE FROM events WHERE title LIKE 'DEMO • %'") suspend fun deleteDemoEvents()
    @Query("DELETE FROM notes WHERE title LIKE 'DEMO • %'") suspend fun deleteDemoNotes()
    @Transaction suspend fun removeDemoData() {
        deleteDemoProduction()
        deleteDemoMaterialMovements()
        deleteDemoMaterials()
        deleteDemoFinance()
        deleteDemoStaff()
        deleteDemoInventory()
        deleteDemoTodos()
        deleteDemoEvents()
        deleteDemoNotes()
    }
    @Transaction suspend fun insertDemoData(
        productionRows: List<Production>,
        materialRows: List<MaterialStock>,
        movementRows: List<MaterialMovement>,
        financeRows: List<FinanceEntry>,
        staffRows: List<StaffMember>,
        inventoryRows: List<InventoryEntry>,
        todoRows: List<Todo>,
        noteRows: List<BusinessNote>,
        eventRows: List<BusinessEvent>
    ) {
        productionRows.forEach { addProduction(it) }
        materialRows.forEach { saveMaterial(it) }
        movementRows.forEach { addMaterialMovement(it) }
        financeRows.forEach { addFinance(it) }
        staffRows.forEach { addStaff(it) }
        inventoryRows.forEach { addInventory(it) }
        todoRows.forEach { addTodo(it) }
        noteRows.forEach { addNote(it) }
        eventRows.forEach { addEvent(it) }
    }
    @Transaction suspend fun saveMaterialAndMovements(row: MaterialStock, movements: List<MaterialMovement>) {
        saveMaterial(row)
        movements.forEach { addMaterialMovement(it) }
    }
}
@Database(entities = [Production::class, Todo::class, BusinessNote::class, BusinessEvent::class, MaterialStock::class, MaterialMovement::class, FinanceEntry::class, StaffMember::class, InventoryEntry::class, ProductionAudit::class, ProductionSessionReceipt::class], version = 10, exportSchema = false)
abstract class BubblesDb : RoomDatabase() {
    abstract fun dao(): BusinessDao
    companion object {
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS material_movements (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, materialName TEXT NOT NULL, quantityDelta INTEGER NOT NULL, movementType TEXT NOT NULL, note TEXT NOT NULL, createdAt INTEGER NOT NULL)")
            }
        }
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE production ADD COLUMN deletedAt INTEGER")
            }
        }
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS notes (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, title TEXT NOT NULL, body TEXT NOT NULL, attachmentPath TEXT, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL)")
            }
        }
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE materials ADD COLUMN unit TEXT NOT NULL DEFAULT 'pcs'")
                db.execSQL("ALTER TABLE materials ADD COLUMN damaged INTEGER NOT NULL DEFAULT 0")
            }
        }
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE material_movements ADD COLUMN productionId INTEGER")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_material_movements_productionId ON material_movements(productionId)")
            }
        }
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE materials ADD COLUMN minimumStock INTEGER NOT NULL DEFAULT 0")
            }
        }
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS production_audit (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, productionId INTEGER NOT NULL, action TEXT NOT NULL, beforeSnapshot TEXT NOT NULL, afterSnapshot TEXT NOT NULL, changedAt INTEGER NOT NULL, actor TEXT NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_production_audit_productionId ON production_audit(productionId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_production_audit_changedAt ON production_audit(changedAt)")
            }
        }
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS production_session_receipts (sessionToken TEXT NOT NULL PRIMARY KEY, productionId INTEGER NOT NULL)")
            }
        }
        @Volatile private var INSTANCE: BubblesDb? = null
        fun closeInstance() = synchronized(this) { INSTANCE?.close(); INSTANCE = null }
        fun get(context: android.content.Context) = INSTANCE ?: synchronized(this) {
            INSTANCE ?: Room.databaseBuilder(context.applicationContext, BubblesDb::class.java, "bubbles_business.db").addMigrations(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10).build().also { INSTANCE = it }
        }
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val db = BubblesDb.get(this)
        setContent { BubblesApp(db) }
    }
}

private val Navy = BubblesDesign.navy
private val Teal = BubblesDesign.teal
private val Orange = BubblesDesign.orange
private val Canvas = BubblesDesign.canvas
private val dateFmt = SimpleDateFormat("EEE, dd MMM yyyy • HH:mm", Locale.getDefault())

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun BubblesApp(db: BubblesDb) {
    val dao = db.dao()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val profilePrefs = remember { context.getSharedPreferences("bubbles_manager_profile", android.content.Context.MODE_PRIVATE) }
    var darkMode by remember { mutableStateOf(profilePrefs.getBoolean("dark_mode", false)) }
    var managerName by remember { mutableStateOf(profilePrefs.getString("manager_name", "") ?: "") }
    var profileNameDraft by remember { mutableStateOf(managerName) }
    var showProfileSetup by remember { mutableStateOf(managerName.isBlank()) }
    var showProfileEditor by remember { mutableStateOf(false) }
    var showExitConfirm by remember { mutableStateOf(false) }
    var confirmDeleteMaterial by remember { mutableStateOf<MaterialStock?>(null) }
    var profileImagePath by remember { mutableStateOf(profilePrefs.getString("manager_photo",null)) }
    var editingProduction by remember { mutableStateOf<Production?>(null) }
    var correctionHistory by remember { mutableStateOf<List<ProductionAudit>?>(null) }
    var productionUsageDialog by remember { mutableStateOf<Pair<Production, List<MaterialMovement>>?>(null) }
    var editBottleSize by remember { mutableStateOf("") }
    var editBottleTotal by remember { mutableStateOf("") }
    var editDamagedTotal by remember { mutableStateOf("") }
    var editProductionNote by remember { mutableStateOf("") }
    val productions by dao.production().collectAsState(initial = emptyList())
    val reportToday = remember { java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date()) }
    var reportStartDate by remember { mutableStateOf(reportToday) }
    var reportEndDate by remember { mutableStateOf(reportToday) }
    var reportAllDates by remember { mutableStateOf(false) }
    var showReportStartPicker by remember { mutableStateOf(false) }
    var showReportEndPicker by remember { mutableStateOf(false) }
    val reportStartPickerState = rememberDatePickerState()
    val reportEndPickerState = rememberDatePickerState()
    val reportTeamSelection = remember { mutableStateListOf<Long>() }
    fun reportDateMillis(value: String): Long? = runCatching {
        java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { isLenient = false }.parse(value)?.time
    }.getOrNull()
    fun reportPickerMillis(value: String): Long? = runCatching {
        java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            isLenient = false
            timeZone = TimeZone.getTimeZone("UTC")
        }.parse(value)?.time
    }.getOrNull()
    fun reportPickerDate(value: Long): String =
        java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date(value))
    val reportStartMillis = if (reportAllDates) null else reportDateMillis(reportStartDate)
    val reportEndMillis = if (reportAllDates) null else reportDateMillis(reportEndDate)?.let { end ->
        java.util.Calendar.getInstance().apply { timeInMillis = end; add(java.util.Calendar.DAY_OF_YEAR, 1) }.timeInMillis
    }
    fun reportDateString(offsetDays: Int = 0): String {
        val calendar = java.util.Calendar.getInstance()
        calendar.add(java.util.Calendar.DAY_OF_YEAR, offsetDays)
        return java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).format(calendar.time)
    }
    fun applyReportPreset(preset: String) {
        val today = reportDateString()
        when (preset) {
            "Today" -> { reportStartDate = today; reportEndDate = today; reportAllDates = false }
            "Yesterday" -> { val d = reportDateString(-1); reportStartDate = d; reportEndDate = d; reportAllDates = false }
            "7 days" -> { reportStartDate = reportDateString(-6); reportEndDate = today; reportAllDates = false }
            "Monthly" -> {
                val c = java.util.Calendar.getInstance()
                c.set(java.util.Calendar.DAY_OF_MONTH, 1)
                reportStartDate = java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).format(c.time)
                reportEndDate = today
                reportAllDates = false
            }
            "All records" -> reportAllDates = true
        }
    }
    val reportProductions = remember(productions, reportStartMillis, reportEndMillis, reportAllDates) {
        productions.filter { row -> reportAllDates || (reportStartMillis != null && reportEndMillis != null && row.date >= reportStartMillis && row.date < reportEndMillis) }
    }
    val materials by dao.materials().collectAsState(initial=emptyList())
    val materialMovements by dao.materialMovements().collectAsState(initial=emptyList())
    val finance by dao.finance().collectAsState(initial=emptyList())
    val staff by dao.staff().collectAsState(initial=emptyList())
    val inventory by dao.inventory().collectAsState(initial=emptyList())
    var materialHistorySearch by remember { mutableStateOf("") }
    var materialHistoryDirection by remember { mutableStateOf("All") }
    var materialHistoryPeriod by remember { mutableStateOf("All time") }
    var stockLedgerSearch by remember { mutableStateOf("") }
    var stockLedgerDirection by remember { mutableStateOf("All") }
    var stockLedgerPeriod by remember { mutableStateOf("All time") }
    fun movementCutoff(period: String): Long? = when (period) {
        "7 days" -> System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000
        "30 days" -> System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000
        else -> null
    }
    val filteredMaterialMovements = remember(materialMovements, materialHistorySearch, materialHistoryDirection, materialHistoryPeriod) {
        val query = materialHistorySearch.trim().lowercase(Locale.ROOT)
        val cutoff = movementCutoff(materialHistoryPeriod)
        materialMovements.filter { row ->
            val directionMatches = materialHistoryDirection == "All" || (materialHistoryDirection == "In" && row.quantityDelta > 0) || (materialHistoryDirection == "Out" && row.quantityDelta < 0)
            val queryMatches = query.isBlank() || listOf(row.materialName, row.movementType, row.note, row.productionId?.toString().orEmpty()).any { it.lowercase(Locale.ROOT).contains(query) }
            directionMatches && queryMatches && (cutoff == null || row.createdAt >= cutoff)
        }
    }
    val filteredStockLedger = remember(inventory, stockLedgerSearch, stockLedgerDirection, stockLedgerPeriod) {
        val query = stockLedgerSearch.trim().lowercase(Locale.ROOT)
        val cutoff = movementCutoff(stockLedgerPeriod)
        inventory.filter { row ->
            val directionMatches = stockLedgerDirection == "All" || (stockLedgerDirection == "In" && row.quantity > 0) || (stockLedgerDirection == "Out" && row.quantity < 0)
            val queryMatches = query.isBlank() || listOf(row.bottleSize, row.kind, row.memo).any { it.lowercase(Locale.ROOT).contains(query) }
            directionMatches && queryMatches && (cutoff == null || row.createdAt >= cutoff)
        }
    }
    val reportInventory = remember(inventory, reportStartMillis, reportEndMillis, reportAllDates) {
        inventory.filter { row -> reportAllDates || (reportStartMillis != null && reportEndMillis != null && row.createdAt >= reportStartMillis && row.createdAt < reportEndMillis) }
    }
    val reportFinance = remember(finance, reportStartMillis, reportEndMillis, reportAllDates) {
        finance.filter { row -> reportAllDates || (reportStartMillis != null && reportEndMillis != null && row.createdAt >= reportStartMillis && row.createdAt < reportEndMillis) }
    }

    val todos by dao.todos().collectAsState(initial = emptyList())
    val notes by dao.notes().collectAsState(initial = emptyList())
    val reportNotes = remember(notes, reportStartMillis, reportEndMillis, reportAllDates) {
        notes.filter { note -> reportAllDates || (reportStartMillis != null && reportEndMillis != null && note.createdAt >= reportStartMillis && note.createdAt < reportEndMillis) }
    }
    val pdfExportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) scope.launch {
            runCatching {
                val periodMovements = dao.materialMovementsForReport(if (reportAllDates) null else reportStartMillis, if (reportAllDates) null else reportEndMillis)
                AdvancedTools.exportProductionPdf(context, uri, reportProductions, reportNotes, reportInventory, reportFinance, materials, periodMovements, if (reportAllDates) "All records" else "$reportStartDate to $reportEndDate", inventory, staff.filter { it.id in reportTeamSelection }.map { it.name to it.role })
            }
                .onSuccess { android.widget.Toast.makeText(context, "PDF report saved", android.widget.Toast.LENGTH_SHORT).show() }
                .onFailure { android.widget.Toast.makeText(context, "Export failed: " + it.message, android.widget.Toast.LENGTH_LONG).show() }
        }
    }
    val deletedProductions by dao.deletedProduction().collectAsState(initial = emptyList())
    var confirmRestoreBackup by remember { mutableStateOf(false) }
    val restoreBackupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            runCatching { AdvancedTools.restoreFullBackup(context, uri) }
                .onSuccess {
                    android.widget.Toast.makeText(context, "Backup restored. Reopening app…", android.widget.Toast.LENGTH_LONG).show()
                    val restart = context.packageManager.getLaunchIntentForPackage(context.packageName)
                    if (restart != null) { restart.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK); context.startActivity(restart); android.os.Process.killProcess(android.os.Process.myPid()) }
                }
                .onFailure { android.widget.Toast.makeText(context, "Restore failed: " + it.message, android.widget.Toast.LENGTH_LONG).show() }
        }
    }
    val fullBackupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) scope.launch {
            runCatching { AdvancedTools.exportFullBackup(context, uri) }
                .onSuccess { android.widget.Toast.makeText(context, "Full backup saved", android.widget.Toast.LENGTH_LONG).show() }
                .onFailure { android.widget.Toast.makeText(context, "Backup failed: " + it.message, android.widget.Toast.LENGTH_LONG).show() }
        }
    }
    val csvExportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) scope.launch {
            runCatching { AdvancedTools.exportProductionCsv(context, uri, reportProductions) }
                .onSuccess { android.widget.Toast.makeText(context, "CSV report saved", android.widget.Toast.LENGTH_SHORT).show() }
                .onFailure { android.widget.Toast.makeText(context, "Export failed: " + it.message, android.widget.Toast.LENGTH_LONG).show() }
        }
    }
    var noteTitle by remember { mutableStateOf("") }
    var noteBody by remember { mutableStateOf("") }
    var noteAttachment by remember { mutableStateOf<String?>(null) }
    var editingNoteId by remember { mutableStateOf<Long?>(null) }
    val profileImagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if(uri!=null) scope.launch { runCatching{AdvancedTools.saveNoteImage(context,uri)}.onSuccess{saved->val old=profileImagePath;profileImagePath=saved;profilePrefs.edit().putString("manager_photo",saved).apply();if(old!=null&&old!=saved)java.io.File(old).delete()}.onFailure{android.widget.Toast.makeText(context,"Profile photo failed: ${it.message}",android.widget.Toast.LENGTH_LONG).show()} }
    }
    val noteImagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            runCatching {
                noteAttachment = AdvancedTools.saveNoteImage(context, uri)
            }.onFailure { android.widget.Toast.makeText(context, "Image attachment failed: ${it.message}", android.widget.Toast.LENGTH_LONG).show() }
        }
    }
    val events by dao.events().collectAsState(initial = emptyList())
    var tab by remember { mutableStateOf("Home") }
    var showMoreMenu by remember { mutableStateOf(false) }
    val configPrefs = remember { context.getSharedPreferences("bubbles_production_config", android.content.Context.MODE_PRIVATE) }
    var bottleSizes by remember { mutableStateOf(configPrefs.getString("bottle_sizes", "35cl,50cl,75cl,1L").orEmpty().split(",").filter { it.isNotBlank() }) }
    var packOptions by remember { mutableStateOf(configPrefs.getString("pack_options", "12,24").orEmpty().split(",").mapNotNull { it.toIntOrNull() }.filter { it > 0 }) }
    var dailyTarget by remember { mutableStateOf(configPrefs.getInt("daily_target", 0).toString()) }
    var newBottleSize by remember { mutableStateOf("") }
    var newPackSize by remember { mutableStateOf("") }
    var packCount by remember { mutableStateOf("0") }
    var selectedPackSize by remember { mutableIntStateOf(12) }
    var materialName by remember { mutableStateOf("Caps") }
    var materialOpening by remember { mutableStateOf("0") }
    var materialReceived by remember { mutableStateOf("0") }
    var materialUsed by remember { mutableStateOf("0") }
    var materialDamaged by remember { mutableStateOf("0") }
    var materialUnit by remember { mutableStateOf("pcs") }
    var materialMinimum by remember { mutableStateOf("0") }
    var materialMovementNote by remember { mutableStateOf("") }
    var productionConsumption by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var financeKind by remember { mutableStateOf("Expense") }
    var financeCategory by remember { mutableStateOf("") }
    var financeAmount by remember { mutableStateOf("") }
    var financeMemo by remember { mutableStateOf("") }
    var staffName by remember { mutableStateOf("") }
    var staffRole by remember { mutableStateOf("") }
    var staffPhone by remember { mutableStateOf("") }
    var inventorySize by remember { mutableStateOf("35cl") }
    var inventoryQty by remember { mutableStateOf("") }
    var inventoryKind by remember { mutableStateOf("Stock adjustment") }
    var inventoryDirection by remember { mutableStateOf("In") }
    var inventoryMemo by remember { mutableStateOf("") }
    var inventoryQuantityUnit by remember { mutableStateOf("Bottles") }
    var inventoryPackSize by remember { mutableStateOf(12) }
    var runningSince by remember { mutableStateOf<Long?>(null) }
    var sessionStartedAt by remember { mutableStateOf<Long?>(null) }
    var sessionToken by remember { mutableStateOf<String?>(null) }
    var elapsed by remember { mutableLongStateOf(0L) }
    var bottleCount by remember { mutableStateOf("0") }
    var damaged by remember { mutableStateOf("0") }
    var sessionHydrated by remember { mutableStateOf(false) }
    var sessionSaving by remember { mutableStateOf(false) }
    var manualDurationMinutes by remember { mutableStateOf("0") }
    var size by remember { mutableStateOf("35cl") }
    var todoText by remember { mutableStateOf("") }
    var eventTitle by remember { mutableStateOf("") }
    var eventDetails by remember { mutableStateOf("") }
    var eventDate by remember { mutableStateOf("") }
    var eventTime by remember { mutableStateOf("09:00") }
    var eventDuration by remember { mutableStateOf("60") }
    var showEventForm by remember { mutableStateOf(false) }
    var showRemoveDemoConfirm by remember { mutableStateOf(false) }
    val demoDataPresent = productions.any { it.note.startsWith("DEMO •") } || materials.any { it.name.startsWith("DEMO •") } || todos.any { it.title.startsWith("DEMO •") } || notes.any { it.title.startsWith("DEMO •") } || events.any { it.title.startsWith("DEMO •") }
    LaunchedEffect(Unit) {
        val saved = profilePrefs.getString("active_production_session", null)
        if (!saved.isNullOrBlank()) runCatching {
            val json = org.json.JSONObject(saved)
            runningSince = json.optLong("runningSince").takeIf { it > 0L }
            sessionStartedAt = json.optLong("sessionStartedAt").takeIf { it > 0L }
            sessionToken = json.optString("sessionToken").takeIf { it.isNotBlank() } ?: java.util.UUID.randomUUID().toString()
            bottleCount = json.optString("bottleCount", "0")
            damaged = json.optString("damaged", "0")
            size = json.optString("size", "35cl")
            val usage = json.optJSONObject("consumption")
            productionConsumption = if (usage == null) emptyMap() else usage.keys().asSequence().associateWith { usage.optString(it, "0") }
            runningSince?.let { elapsed = ((System.currentTimeMillis() - it) / 1000).coerceAtLeast(0L) }
        }
        sessionHydrated = true
        scope.launch { dao.ensureDefaultMaterials() }
    }
    LaunchedEffect(sessionHydrated, runningSince, sessionStartedAt, sessionToken, bottleCount, damaged, size, productionConsumption) {
        if (sessionHydrated) {
            if (runningSince == null) profilePrefs.edit().remove("active_production_session").apply()
            else {
                val usage = org.json.JSONObject()
                productionConsumption.forEach { (name, quantity) -> usage.put(name, quantity) }
                val snapshot = org.json.JSONObject()
                    .put("runningSince", runningSince)
                    .put("sessionStartedAt", sessionStartedAt ?: runningSince)
                    .put("sessionToken", sessionToken ?: java.util.UUID.randomUUID().toString().also { sessionToken = it })
                    .put("bottleCount", bottleCount)
                    .put("damaged", damaged)
                    .put("size", size)
                    .put("consumption", usage)
                profilePrefs.edit().putString("active_production_session", snapshot.toString()).apply()
            }
        }
    }
    BackHandler(enabled=true) { when { showProfileSetup -> showExitConfirm=true; showMoreMenu -> showMoreMenu=false; showProfileEditor -> showProfileEditor=false; tab!="Home" -> tab="Home"; else -> showExitConfirm=true } }
    LaunchedEffect(runningSince) {
        while (runningSince != null) { elapsed = (System.currentTimeMillis() - runningSince!!) / 1000; kotlinx.coroutines.delay(1000) }
    }
    val totalGood = productions.sumOf { (it.bottles - it.damaged).coerceAtLeast(0) }
    val insights = remember(productions, materials, dailyTarget) { calculateProductionInsights(productions, materials, dailyTarget.toIntOrNull()) }
    val productionForecast = remember(productions) { forecastNextProductionDay(productions) }
    val productionQualityAlert = remember(productions) { detectProductionQualityAlert(productions) }
    val materialRunway = remember(materials, materialMovements) { estimateMaterialRunway(materials, materialMovements) }
    val materialEfficiency = remember(productions, materialMovements) { calculateMaterialEfficiency(productions, materialMovements) }
    val throughput = remember(productions) { analyzeThroughput(productions) }
    val replenishment = remember(materials, materialMovements) { recommendMaterialReplenishment(materials, materialMovements) }
    val scale by animateFloatAsState(if (runningSince != null) 1.04f else 1f, label = "sessionPulse")

    MaterialTheme(
        colorScheme = if (darkMode) BubblesDesign.darkColors else BubblesDesign.colors,
        shapes = BubblesDesign.shapes
    ) {
        if (showProfileSetup || showProfileEditor) {
            AlertDialog(
                onDismissRequest = { if (!showProfileSetup) showProfileEditor = false },
                title = { Text(if (showProfileSetup) "Welcome to Bubbles O²" else "Manager profile") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(if(showProfileSetup)"Set your manager name and optional profile photo." else "Update your manager name and profile photo.")
                        val photoPreview=remember(profileImagePath){profileImagePath?.let{runCatching{BitmapFactory.decodeFile(it)?.asImageBitmap()}.getOrNull()}}
                        if(photoPreview!=null)Image(bitmap=photoPreview,contentDescription="Manager profile",modifier=Modifier.size(88.dp),contentScale=androidx.compose.ui.layout.ContentScale.Crop)
                        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){OutlinedButton(onClick={profileImagePicker.launch("image/*")}){Icon(Icons.Default.AddPhotoAlternate,null);Text(if(profileImagePath==null)"Add photo" else "Change photo")};if(profileImagePath!=null)TextButton(onClick={val old=profileImagePath;profileImagePath=null;profilePrefs.edit().remove("manager_photo").apply();if(old!=null)java.io.File(old).delete()}){Text("Remove")}}
                        OutlinedTextField(value = profileNameDraft, onValueChange = { profileNameDraft = it }, label = { Text("Manager's name") }, singleLine = true)
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        val cleanName = profileNameDraft.trim()
                        if (cleanName.isNotEmpty()) {
                            managerName = cleanName
                            profilePrefs.edit().putString("manager_name", cleanName).apply()
                            showProfileSetup = false
                            showProfileEditor = false
                        }
                    }, enabled = profileNameDraft.isNotBlank()) { Text("Save profile") }
                },
                dismissButton = {
                    if (!showProfileSetup) TextButton(onClick = { profileNameDraft = managerName; showProfileEditor = false }) { Text("Cancel") }
                }
            )
        }
        if(showExitConfirm) AlertDialog(onDismissRequest={showExitConfirm=false},title={Text("Leave Bubbles O²?")},text={Text(if(runningSince!=null)"A production session is still active. Leaving will discard it." else "Do you want to close the app?")},confirmButton={TextButton(onClick={showExitConfirm=false;if(runningSince!=null){runningSince=null;sessionStartedAt=null;sessionToken=null;elapsed=0};(context as? android.app.Activity)?.finish()}){Text("Leave")}},dismissButton={TextButton(onClick={showExitConfirm=false}){Text("Stay")}})
        if(confirmDeleteMaterial!=null) AlertDialog(onDismissRequest={confirmDeleteMaterial=null},title={Text("Delete material?")},text={Text("Delete ${confirmDeleteMaterial!!.name}? Historical movement records are retained. Only zero-balance materials can be removed.")},confirmButton={TextButton(onClick={val m=confirmDeleteMaterial;confirmDeleteMaterial=null;if(m!=null)scope.launch{if(m.opening+m.received-m.used-m.damaged==0){dao.deleteMaterial(m.name);android.widget.Toast.makeText(context,"Material deleted; history retained",android.widget.Toast.LENGTH_LONG).show()}else android.widget.Toast.makeText(context,"Adjust balance to zero before deleting",android.widget.Toast.LENGTH_LONG).show()}}){Text("Delete",color=Color.Red)}},dismissButton={TextButton(onClick={confirmDeleteMaterial=null}){Text("Cancel")}})
        if (showRemoveDemoConfirm) {
            AlertDialog(
                onDismissRequest = { showRemoveDemoConfirm = false },
                title = { Text("Remove sample data?") },
                text = { Text("This removes only records marked DEMO •. Your actual production, stock, notes, tasks, staff and financial records will remain unchanged.") },
                confirmButton = {
                    TextButton(onClick = {
                        showRemoveDemoConfirm = false
                        scope.launch {
                            runCatching { dao.removeDemoData() }
                                .onSuccess { android.widget.Toast.makeText(context, "Sample data removed. Your real records were kept.", android.widget.Toast.LENGTH_LONG).show() }
                                .onFailure { android.widget.Toast.makeText(context, "Could not remove sample data: ${it.message}", android.widget.Toast.LENGTH_LONG).show() }
                        }
                    }) { Text("Remove sample data", color = Color(0xFFB45353)) }
                },
                dismissButton = { TextButton(onClick = { showRemoveDemoConfirm = false }) { Text("Keep sample data") } }
            )
        }
        if (editingProduction != null) {
            val record = editingProduction!!
            AlertDialog(
                onDismissRequest = { editingProduction = null },
                title = { Text("Edit production record") },
                text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Finished-stock balances are corrected automatically. If this record has linked material consumption, bottle size and quantity are locked to protect the material ledger; you can still edit its note.", style=MaterialTheme.typography.bodySmall, color=Color.Gray)
                    TextButton(onClick={ scope.launch { correctionHistory = runCatching { dao.productionAudit(record.id) }.getOrDefault(emptyList()) } }) { Text("View correction history") }
                    OutlinedTextField(editBottleSize,{editBottleSize=it},label={Text("Bottle size")},singleLine=true)
                    OutlinedTextField(editBottleTotal,{editBottleTotal=it.filter(Char::isDigit)},label={Text("Total bottles")},keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),singleLine=true)
                    OutlinedTextField(editDamagedTotal,{editDamagedTotal=it.filter(Char::isDigit)},label={Text("Damaged bottles")},keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),singleLine=true)
                    OutlinedTextField(editProductionNote,{editProductionNote=it},label={Text("Note")},minLines=2)
                } },
                confirmButton = { TextButton(onClick={
                    val total=editBottleTotal.toIntOrNull(); val damagedCount=editDamagedTotal.toIntOrNull()
                    if(editBottleSize.isBlank() || total==null || total<=0 || damagedCount==null || damagedCount<0 || damagedCount>total) {
                        android.widget.Toast.makeText(context,"Enter valid production quantities and bottle size",android.widget.Toast.LENGTH_LONG).show()
                    } else {
                        val oldGood=(record.bottles-record.damaged).coerceAtLeast(0); val newGood=total-damagedCount
                        val sizeChanged = record.size != editBottleSize.trim()
                        val outputChanged = sizeChanged || newGood != oldGood
                        scope.launch {
                            runCatching {
                                val linkedUsage = dao.materialMovementsForProduction(record.id)
                                if (outputChanged && linkedUsage.isNotEmpty()) {
                                    error("This production record has linked material consumption. To protect the material ledger, only its note can be edited.")
                                }
                                val adjustments=mutableListOf<InventoryEntry>()
                                if(sizeChanged) {
                                    if(oldGood>0) adjustments.add(InventoryEntry(bottleSize=record.size,quantity=-oldGood,kind="Production correction",memo="Reverse previous output for record #${record.id}",createdAt=System.currentTimeMillis()))
                                    if(newGood>0) adjustments.add(InventoryEntry(bottleSize=editBottleSize.trim(),quantity=newGood,kind="Production correction",memo="Corrected output for record #${record.id}",createdAt=System.currentTimeMillis()))
                                } else {
                                    val delta=newGood-oldGood
                                    if(delta!=0) adjustments.add(InventoryEntry(bottleSize=record.size,quantity=delta,kind="Production correction",memo="Correction for production record #${record.id}",createdAt=System.currentTimeMillis()))
                                }
                                dao.updateProductionWithStock(record.id,total,damagedCount,editBottleSize.trim(),editProductionNote,adjustments)
                            }.onSuccess {
                                editingProduction=null
                                android.widget.Toast.makeText(context,"Production record updated",android.widget.Toast.LENGTH_SHORT).show()
                            }.onFailure {
                                android.widget.Toast.makeText(context,it.message ?: "Unable to update production record",android.widget.Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                },enabled=editBottleSize.isNotBlank() && (editBottleTotal.toIntOrNull() ?: 0)>0 && (editDamagedTotal.toIntOrNull() ?: -1)>=0 && (editDamagedTotal.toIntOrNull() ?: Int.MAX_VALUE)<=(editBottleTotal.toIntOrNull() ?: 0)) { Text("Save changes") } },
                dismissButton={ TextButton(onClick={editingProduction=null}) { Text("Cancel") } }
            )
        }
        if (correctionHistory != null) {
            AlertDialog(
                onDismissRequest = { correctionHistory = null },
                title = { Text("Correction history") },
                text = {
                    if (correctionHistory!!.isEmpty()) Text("No corrections have been recorded for this production entry.")
                    else Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        correctionHistory!!.forEach { audit ->
                            Card {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(dateFmt.format(Date(audit.changedAt)), style=MaterialTheme.typography.labelMedium, fontWeight=FontWeight.Bold)
                                    Text("Changed by: ${audit.actor}", style=MaterialTheme.typography.bodySmall)
                                    Text("Before: ${audit.beforeSnapshot}", style=MaterialTheme.typography.bodySmall)
                                    Text("After: ${audit.afterSnapshot}", style=MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick={ correctionHistory = null }) { Text("Close") } }
            )
        }
        Scaffold(containerColor = Canvas, bottomBar = {
            NavigationBar(
                containerColor = BubblesDesign.surface,
                contentColor = BubblesDesign.ink,
                tonalElevation = 8.dp
            ) {
                val primaryDestinations = listOf(
                    Triple("Home", Icons.Default.Home, "Home"),
                    Triple("Production", Icons.Default.Factory, "Production"),
                    Triple("Calendar", Icons.Default.CalendarMonth, "Events"),
                    Triple("Analytics", Icons.Default.Insights, "Reports")
                )
                primaryDestinations.forEach { (label, icon, destination) ->
                    NavigationBarItem(
                        selected = tab == destination,
                        onClick = { tab = destination },
                        icon = { Icon(icon, contentDescription = label) },
                        label = { Text(label, maxLines = 1) }
                    )
                }
                NavigationBarItem(
                    selected = showMoreMenu || tab in listOf("Stock", "Material history", "Stock ledger", "To-do", "Finance", "Team"),
                    onClick = { showMoreMenu = true },
                    icon = { Icon(Icons.Default.GridView, contentDescription = "More") },
                    label = { Text("More") }
                )
            }
        }) { padding ->
            if (showMoreMenu) {
                AlertDialog(
                    onDismissRequest = { showMoreMenu = false },
                    title = { Text("Business categories") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            listOf(
                                Triple("To-do", "✅", Icons.Default.CheckCircle),
                                Triple("Stock", "📦", Icons.Default.Inventory),
                                Triple("Material history", "🧾", Icons.Default.History),
                                Triple("Stock ledger", "📚", Icons.Default.ReceiptLong),
                                Triple("Team", "👥", Icons.Default.Groups),
                                Triple("Settings", "⚙️", Icons.Default.Settings),
                                Triple("Recycle bin", "🗑️", Icons.Default.Delete),
                                Triple("Notes", "📝", Icons.Default.Description)
                            ).forEach { (label, emoji, icon) ->
                                Card(modifier = Modifier.fillMaxWidth().animateContentSize(), shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                                    TextButton(onClick = { tab = label; showMoreMenu = false }, modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                                        Text(emoji, style = MaterialTheme.typography.titleMedium)
                                        Spacer(Modifier.width(10.dp))
                                        Icon(icon, contentDescription = null)
                                        Spacer(Modifier.width(12.dp))
                                        Text(label, modifier = Modifier.weight(1f))
                                        Icon(Icons.Default.ChevronRight, contentDescription = "Open $label")
                                    }
                                }
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { tab = "Reports"; showMoreMenu = false }) {
                            Text("Open reports")
                        }
                    }
                )
            }
            Column(Modifier.fillMaxSize().padding(padding)) {
                Row(
                    Modifier.fillMaxWidth()
                        .background(Brush.linearGradient(listOf(BubblesDesign.ink, BubblesDesign.navy, BubblesDesign.teal)))
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("BUBBLES O²", color = Color.White, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Black)
                        Text("PRODUCTION MANAGEMENT", color = Color(0xFFB9D8DA), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                    }
                    Surface(shape = RoundedCornerShape(50), color = Color.White.copy(alpha = .13f)) {
                        Row(Modifier.padding(horizontal = 10.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(7.dp).background(Color(0xFF77D7A5), RoundedCornerShape(50)))
                            Spacer(Modifier.width(6.dp))
                            Text("OFFLINE READY", color = Color.White, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Surface(shape = RoundedCornerShape(50), color = Color.White.copy(alpha = .16f)) {
                        IconButton(onClick = { darkMode = !darkMode; profilePrefs.edit().putBoolean("dark_mode", darkMode).apply() }) {
                            Icon(if (darkMode) Icons.Default.LightMode else Icons.Default.DarkMode, contentDescription = if (darkMode) "Switch to light mode" else "Switch to dark mode", tint = Color.White)
                        }
                    }
                    Spacer(Modifier.width(6.dp))
                    Surface(shape = RoundedCornerShape(50), color = Color.White.copy(alpha = .16f)) {
                        IconButton(onClick = { profileNameDraft = managerName; showProfileEditor = true }) {
                            val photo=remember(profileImagePath){profileImagePath?.let{runCatching{BitmapFactory.decodeFile(it)?.asImageBitmap()}.getOrNull()}}
                            if(photo!=null)Image(bitmap=photo,contentDescription="Manager profile photo",modifier=Modifier.size(36.dp),contentScale=androidx.compose.ui.layout.ContentScale.Crop)else Text(managerName.firstOrNull()?.uppercase() ?: "M", color = Color.White, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                when(tab) {
                    "Home" -> LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (!demoDataPresent && productions.isEmpty() && materials.isEmpty()) {
                            item {
                                Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFFE8F4F2))) {
                                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text("See what Bubbles O² can do", color = Navy, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                                        Text("Explore a ready-made example of production records, stock tracking, reports, tasks and business insights. Sample records are labelled and can be removed anytime.", color = Color.DarkGray, style = MaterialTheme.typography.bodySmall)
                                        OutlinedButton(onClick = { tab = "Settings" }, modifier = Modifier.fillMaxWidth()) {
                                            Icon(Icons.Default.PlayCircle, null); Spacer(Modifier.width(8.dp)); Text("Explore sample data")
                                        }
                                    }
                                }
                            }
                        }
                        item {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(22.dp),
                                colors = CardDefaults.cardColors(containerColor = BubblesDesign.surface)
                            ) {
                                Row(
                                    Modifier.fillMaxWidth().padding(16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Surface(shape = RoundedCornerShape(17.dp), color = BubblesDesign.teal.copy(alpha = .10f)) {
                                        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                                            Text(managerName.firstOrNull()?.uppercase() ?: "M", color = BubblesDesign.teal, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text("${greetingForNow()}, $managerName", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = BubblesDesign.ink)
                                        Text("Your operations at a glance", style = MaterialTheme.typography.bodySmall, color = BubblesDesign.muted)
                                    }
                                    Icon(Icons.Default.WbSunny, contentDescription = null, tint = BubblesDesign.orange)
                                }
                            }
                        }
                        if (demoDataPresent) {
                            item {
                                Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF2E2)), shape = RoundedCornerShape(16.dp)) {
                                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.Science, contentDescription = null, tint = Color(0xFFB96B16))
                                        Spacer(Modifier.width(8.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text("Sample workspace is active", color = Navy, fontWeight = FontWeight.Bold)
                                            Text("DEMO records are examples, not actual business activity.", color = Color.DarkGray, style = MaterialTheme.typography.bodySmall)
                                        }
                                        TextButton(onClick = { tab = "Settings" }) { Text("Manage") }
                                    }
                                }
                            }
                        }
                        item {
                            val targetValue = dailyTarget.toIntOrNull()?.coerceAtLeast(0) ?: 0
                            val targetProgress = if (targetValue > 0) (insights.goodBottlesToday.toFloat() / targetValue).coerceIn(0f, 1f) else 0f
                            Surface(
                                shape = RoundedCornerShape(28.dp),
                                color = BubblesDesign.navy,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    Modifier.background(Brush.linearGradient(listOf(BubblesDesign.navy, BubblesDesign.teal, Color(0xFF25858A))))
                                        .padding(20.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text("TODAY'S PRODUCTION", color = Color.White.copy(alpha = .72f), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                            Text(totalGood.toString(), color = Color.White, style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.Bold)
                                            Text("good bottles recorded • all production logs", color = Color.White.copy(alpha = .78f), style = MaterialTheme.typography.bodySmall)
                                        }
                                        Surface(shape = RoundedCornerShape(18.dp), color = Color.White.copy(alpha = .13f)) {
                                            Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                                Icon(Icons.Default.Factory, contentDescription = null, tint = BubblesDesign.orange)
                                                Text(if (runningSince != null) "RUNNING" else "READY", color = Color.White, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text("Daily target", color = Color.White.copy(alpha = .86f), style = MaterialTheme.typography.labelMedium)
                                            Text(if (targetValue > 0) "${insights.goodBottlesToday} / $targetValue" else "Not set", color = Color.White, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                        }
                                        androidx.compose.material3.LinearProgressIndicator(
                                            progress = { targetProgress },
                                            modifier = Modifier.fillMaxWidth().height(8.dp),
                                            color = BubblesDesign.orange,
                                            trackColor = Color.White.copy(alpha = .20f)
                                        )
                                        Text(
                                            if (targetValue > 0) "${(targetProgress * 100).toInt()}% of today's target" else "Set a daily target in Production settings to track progress.",
                                            color = Color.White.copy(alpha = .72f),
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Metric("Production logs", productions.size.toString())
                                        Metric("Tasks left", todos.count { !it.done }.toString())
                                        Metric("Events", events.size.toString())
                                    }
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(
                                            onClick = { tab = "Production" },
                                            modifier = Modifier.weight(1f),
                                            colors = ButtonDefaults.buttonColors(containerColor = BubblesDesign.orange, contentColor = BubblesDesign.ink)
                                        ) {
                                            Icon(Icons.Default.PlayArrow, contentDescription = null)
                                            Spacer(Modifier.width(6.dp))
                                            Text("Production")
                                        }
                                        OutlinedButton(
                                            onClick = { tab = "Reports" },
                                            modifier = Modifier.weight(1f),
                                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
                                        ) {
                                            Icon(Icons.Default.Insights, contentDescription = null)
                                            Spacer(Modifier.width(6.dp))
                                            Text("Insights")
                                        }
                                    }
                                }
                            }
                        }
                        item { Text("Production insights", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) }
                        item {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(20.dp),
                                colors = CardDefaults.cardColors(containerColor = Color(0xFFE8F4F2))
                            ) {
                                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.Insights, contentDescription = null, tint = Teal)
                                        Spacer(Modifier.width(8.dp))
                                        Text("Production forecast", color = Navy, fontWeight = FontWeight.Bold)
                                    }
                                    if (productionForecast.expectedGoodBottles != null) {
                                        Text(
                                            productionForecast.expectedGoodBottles.toString(),
                                            color = Teal,
                                            style = MaterialTheme.typography.headlineMedium,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text("Estimated good bottles for the next calendar day", color = Navy)
                                        Text(
                                            "${productionForecast.method} • ${productionForecast.confidencePercent}% historical-fit indicator",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = Color.DarkGray
                                        )
                                    } else {
                                        Text("Not enough history yet", color = Navy, fontWeight = FontWeight.SemiBold)
                                    }
                                    Text(productionForecast.explanation, style = MaterialTheme.typography.bodySmall, color = Color.DarkGray)
                                    Text(
                                        "${productionForecast.productionDays} production days found in the last ${productionForecast.historyDays} days. Forecasts are estimates, not recorded output.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color.DarkGray
                                    )
                                }
                            }
                        }
                        if (materialRunway.isNotEmpty()) {
                            item {
                                Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF2E2))) {
                                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(Icons.Default.Inventory, contentDescription = null, tint = Color(0xFFB96B16))
                                            Spacer(Modifier.width(8.dp))
                                            Text("Material stock runway", color = Navy, fontWeight = FontWeight.Bold)
                                        }
                                        materialRunway.take(4).forEach { runway ->
                                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                                Column(Modifier.weight(1f)) {
                                                    Text(runway.materialName, color = Navy, fontWeight = FontWeight.SemiBold)
                                                    Text("${runway.currentBalance} ${runway.unit} remaining • ${"%.1f".format(runway.averageDailyUsage)} ${runway.unit}/day estimated", color = Color.DarkGray, style = MaterialTheme.typography.bodySmall)
                                                }
                                                Text(if (runway.estimatedDaysRemaining < 1.0) "<1 day" else "~${runway.estimatedDaysRemaining.toInt()} days", color = if (runway.estimatedDaysRemaining <= 3.0) Color(0xFFB45353) else Teal, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                        Text("Estimate from recorded usage over 28 days; actual consumption and available stock may vary.", color = Color.DarkGray, style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                        item {
                            DashboardMetricPair(
                                "Good bottles today", insights.goodBottlesToday.toString(),
                                "Damage rate", "%.1f%%".format(insights.damageRatePercent),
                                Icons.Default.LocalDrink, Icons.Default.Verified
                            )
                        }
                        item {
                            DashboardMetricPair(
                                "Good bottles / hour", insights.bottlesPerHour?.let { "%.1f".format(it) } ?: "—",
                                "Good bottles this week", insights.goodBottlesThisWeek.toString(),
                                Icons.Default.Speed, Icons.Default.CalendarViewWeek
                            )
                        }
                        productionQualityAlert?.let { alert ->
                            item {
                                Card(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(18.dp),
                                    colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF2E2))
                                ) {
                                    Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.Top) {
                                        Icon(Icons.Default.WarningAmber, contentDescription = null, tint = Color(0xFFB96B16))
                                        Spacer(Modifier.width(10.dp))
                                        Column {
                                            Text("Production quality anomaly", fontWeight = FontWeight.Bold, color = Navy)
                                            Text(alert.message, color = Navy, style = MaterialTheme.typography.bodyMedium)
                                            Text("Statistical alert • verify the source records", color = Color.DarkGray, style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                }
                            }
                        }
                        item {
                            Card(Modifier.fillMaxWidth(), shape=RoundedCornerShape(18.dp)) {
                                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement=Arrangement.spacedBy(8.dp)) {
                                    Text("Throughput & recorded time", style=MaterialTheme.typography.titleMedium, fontWeight=FontWeight.Bold, color=Navy)
                                    DashboardMetricPair("Good bottles / run hour", throughput.bottlesPerRunHour?.let { "%.1f".format(it) } ?: "—",
                                        "Recorded run time", formatDuration(throughput.recordedRunMinutes * 60),
                                        Icons.Default.Speed, Icons.Default.Timer)
                                    Text("${throughput.sessionCount} production records • ${"%.1f".format(throughput.averageSessionMinutes)} min average session", style=MaterialTheme.typography.bodySmall, color=Color.DarkGray)
                                    Text("Observed gaps between recorded sessions: ${throughput.observedGapMinutes} min (longest ${throughput.longestObservedGapMinutes} min). These are not confirmed machine downtime.", style=MaterialTheme.typography.labelSmall, color=Color.DarkGray)
                                }
                            }
                        }
                        if (materialEfficiency.isNotEmpty()) {
                            item {
                                Card(Modifier.fillMaxWidth(), shape=RoundedCornerShape(18.dp), colors=CardDefaults.cardColors(containerColor=Color(0xFFE8F4F2))) {
                                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement=Arrangement.spacedBy(8.dp)) {
                                        Text("Material efficiency & waste", style=MaterialTheme.typography.titleMedium, fontWeight=FontWeight.Bold, color=Navy)
                                        materialEfficiency.take(5).forEach { row ->
                                            Column(verticalArrangement=Arrangement.spacedBy(2.dp)) {
                                                Text(row.materialName, fontWeight=FontWeight.SemiBold, color=Navy)
                                                Text("Consumed: ${row.consumed} • recorded waste: ${row.recordedWaste}", style=MaterialTheme.typography.bodySmall)
                                                Text(row.usagePerGoodBottle?.let { "${"%.4f".format(it)} units per good bottle" } ?: "Not enough linked good-bottle output",
                                                    style=MaterialTheme.typography.bodySmall, color=Teal)
                                                Text(row.wasteSharePercent?.let { "${"%.1f".format(it)}% of recorded material outflow marked waste" } ?: "No recorded waste ratio",
                                                    style=MaterialTheme.typography.labelSmall, color=Color.DarkGray)
                                            }
                                            if (row != materialEfficiency.take(5).last()) HorizontalDivider()
                                        }
                                        Text("Only production-linked material movements are included; missing or unlinked movements can make these figures incomplete.", style=MaterialTheme.typography.labelSmall, color=Color.DarkGray)
                                    }
                                }
                            }
                        }
                        if (replenishment.isNotEmpty()) {
                            item {
                                Card(Modifier.fillMaxWidth(), shape=RoundedCornerShape(18.dp), colors=CardDefaults.cardColors(containerColor=Color(0xFFFFF2E2))) {
                                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement=Arrangement.spacedBy(8.dp)) {
                                        Text("Replenishment recommendations", style=MaterialTheme.typography.titleMedium, fontWeight=FontWeight.Bold, color=Navy)
                                        replenishment.take(5).forEach { item ->
                                            Column(verticalArrangement=Arrangement.spacedBy(2.dp)) {
                                                Text(item.materialName, fontWeight=FontWeight.SemiBold, color=Navy)
                                                Text("Balance ${item.currentBalance} • estimated runway ${"%.1f".format(item.estimatedDaysRemaining)} days", style=MaterialTheme.typography.bodySmall)
                                                Text("Suggested order: ${item.suggestedOrderQuantity} • review within ${item.reorderWithinDays} days", color=Color(0xFF9A5B13), fontWeight=FontWeight.Bold)
                                                Text(item.reason, style=MaterialTheme.typography.labelSmall, color=Color.DarkGray)
                                            }
                                        }
                                        Text("Planning estimates only. Confirm supplier lead time, stock count and purchasing needs before ordering.", style=MaterialTheme.typography.labelSmall, color=Color.DarkGray)
                                    }
                                }
                            }
                        }
                        item { Text("Manager decision signals", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) }
                        items(productionDecisionPrompts(insights)) { message ->
                            Card(
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF2E2))
                            ) {
                                Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Lightbulb, contentDescription = null, tint = Color(0xFFB96B16))
                                    Spacer(Modifier.width(10.dp))
                                    Text(message, style = MaterialTheme.typography.bodyMedium, color = Navy)
                                }
                            }
                        }
                        item { Text("Your workday", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) }
                        item {
                            Card(Modifier.fillMaxWidth().animateContentSize(), shape = RoundedCornerShape(22.dp)) {
                                Column(Modifier.padding(18.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.Timer, null, tint = Orange)
                                        Spacer(Modifier.width(8.dp))
                                        Text(if (runningSince == null) "Production timer is ready" else "Production in progress", fontWeight = FontWeight.Bold)
                                    }
                                    Text(formatDuration(elapsed), Modifier.padding(vertical = 12.dp).scale(scale), style = MaterialTheme.typography.headlineLarge, color = Navy, fontWeight = FontWeight.Bold)
                                    Button(onClick = { if (runningSince == null) { runningSince = System.currentTimeMillis(); sessionStartedAt = runningSince; sessionToken = java.util.UUID.randomUUID().toString(); elapsed = 0 } else { tab = "Production" } }, modifier = Modifier.fillMaxWidth()) {
                                        Icon(if (runningSince == null) Icons.Default.PlayArrow else Icons.Default.Stop, null)
                                        Spacer(Modifier.width(8.dp))
                                        Text(if (runningSince == null) "Start production" else "Stop & record production")
                                    }
                                    if (runningSince != null) Text("Timer continues while you navigate in the app. Stop it in Production to save the session.", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                                }
                            }
                        }
                        item { Text("Coming up", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) }
                        items(events.take(3)) { EventRow(it) }
                        item { Text("Priority tasks", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) }
                        items(todos.filter { !it.done }.take(4)) { TodoRow(it, { scope.launch { dao.setTodo(it.id, true) } }, { scope.launch { dao.deleteTodo(it.id) } }) }
                    }
                    "Settings" -> LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        item {
                            Card(shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFFE8F4F2))) {
                                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.Science, contentDescription = null, tint = Teal)
                                        Spacer(Modifier.width(8.dp))
                                        Text("Explore with sample data", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = Navy)
                                    }
                                    Text("Load a realistic example workspace with production history, material stock and usage, finished stock, reports, tasks, notes, calendar events, staff and sample finance entries. Every example is clearly marked DEMO •.", color = Color.DarkGray, style = MaterialTheme.typography.bodySmall)
                                    if (!demoDataPresent) {
                                        Button(onClick = {
                                            scope.launch {
                                                runCatching {
                                                    val now = System.currentTimeMillis()
                                                    val productionRows = mutableListOf<Production>()
                                                    val inventoryRows = mutableListOf<InventoryEntry>()
                                                    val movementRows = mutableListOf<MaterialMovement>()
                                                    val base = Calendar.getInstance()
                                                    for (daysAgo in 13 downTo 0) {
                                                        if (daysAgo % 5 == 1) continue
                                                        val day = (base.clone() as Calendar).apply {
                                                            add(Calendar.DAY_OF_YEAR, -daysAgo)
                                                            set(Calendar.HOUR_OF_DAY, 9)
                                                            set(Calendar.MINUTE, 0)
                                                            set(Calendar.SECOND, 0)
                                                            set(Calendar.MILLISECOND, 0)
                                                        }
                                                        val bottles = if (daysAgo == 0) 5000 else 4200 + ((daysAgo * 137) % 800)
                                                        val damagedCount = if (daysAgo == 0) 230 else 42 + ((daysAgo * 7) % 16)
                                                        val producedAt = day.timeInMillis
                                                        productionRows.add(Production(date = producedAt, size = "35cl", bottles = bottles, damaged = damagedCount, durationMinutes = (170 + (daysAgo % 4) * 12).toLong(), note = "DEMO • Sample production history"))
                                                        inventoryRows.add(InventoryEntry(bottleSize = "35cl", quantity = bottles - damagedCount, kind = "Production completed", memo = "DEMO • Finished goods from sample production", createdAt = producedAt))
                                                        movementRows.add(MaterialMovement(materialName = "DEMO • Caps", quantityDelta = -bottles, movementType = "Production consumption", note = "DEMO • Sample production usage", createdAt = producedAt))
                                                        movementRows.add(MaterialMovement(materialName = "DEMO • Labels", quantityDelta = -bottles, movementType = "Production consumption", note = "DEMO • Sample production usage", createdAt = producedAt))
                                                        movementRows.add(MaterialMovement(materialName = "DEMO • Bottle preforms", quantityDelta = -bottles, movementType = "Production consumption", note = "DEMO • Sample production usage", createdAt = producedAt))
                                                        movementRows.add(MaterialMovement(materialName = "DEMO • Shrink film", quantityDelta = -((bottles + 11) / 12), movementType = "Production consumption", note = "DEMO • Sample production usage", createdAt = producedAt))
                                                    }
                                                    val capsUsed = productionRows.sumOf { it.bottles }
                                                    val filmUsed = productionRows.sumOf { (it.bottles + 11) / 12 }
                                                    val materialRows = listOf(
                                                        MaterialStock("DEMO • Caps", opening = capsUsed + 5000, received = 10000, used = capsUsed, unit = "pcs", minimumStock = 18000),
                                                        MaterialStock("DEMO • Labels", opening = capsUsed + 5000, received = 10000, used = capsUsed, unit = "pcs", minimumStock = 18000),
                                                        MaterialStock("DEMO • Bottle preforms", opening = capsUsed + 5000, received = 10000, used = capsUsed, unit = "pcs", minimumStock = 18000),
                                                        MaterialStock("DEMO • Shrink film", opening = filmUsed + 100, received = 50, used = filmUsed, unit = "packs", minimumStock = 180)
                                                    )
                                                    materialRows.forEach { material ->
                                                        val received = if (material.name == "DEMO • Shrink film") 50 else 10000
                                                        movementRows.add(MaterialMovement(materialName = material.name, quantityDelta = received, movementType = "Received", note = "DEMO • Sample stock receipt", createdAt = now - 5 * 86400000L))
                                                    }
                                                    inventoryRows.add(InventoryEntry(bottleSize = "35cl", quantity = -8500, kind = "Dispatch", memo = "DEMO • Sample finished-goods dispatch", createdAt = now - 2 * 86400000L))
                                                    inventoryRows.add(InventoryEntry(bottleSize = "35cl", quantity = -6200, kind = "Dispatch", memo = "DEMO • Sample finished-goods dispatch", createdAt = now - 86400000L))
                                                    val financeRows = listOf(
                                                        FinanceEntry(kind = "Income", category = "Production proceeds", amount = 185000.0, memo = "DEMO • Example recorded income", createdAt = now - 86400000L),
                                                        FinanceEntry(kind = "Expense", category = "Packaging materials", amount = 68500.0, memo = "DEMO • Example operating expense", createdAt = now - 2 * 86400000L),
                                                        FinanceEntry(kind = "Expense", category = "Utilities", amount = 22000.0, memo = "DEMO • Example utility expense", createdAt = now - 3 * 86400000L)
                                                    )
                                                    val staffRows = listOf(
                                                        StaffMember(name = "DEMO • Amina Yusuf", role = "Production operator"),
                                                        StaffMember(name = "DEMO • Musa Ibrahim", role = "Quality checker")
                                                    )
                                                    val todoRows = listOf(
                                                        Todo(title = "DEMO • Inspect filling machine", dueAt = now + 86400000L),
                                                        Todo(title = "DEMO • Reconcile packaging stock", dueAt = now + 2 * 86400000L),
                                                        Todo(title = "DEMO • Review daily production report")
                                                    )
                                                    val noteRows = listOf(
                                                        BusinessNote(title = "DEMO • Sample shift handover", body = "Morning shift completed the 35cl production run. Review the quality alert on the latest record, confirm cap and label balances, and schedule routine machine inspection.", createdAt = now - 86400000L, updatedAt = now)
                                                    )
                                                    val eventRows = listOf(
                                                        BusinessEvent(title = "DEMO • Routine machine maintenance", details = "Example calendar event. Check filling line, seals and safety guards.", startsAt = now + 2 * 86400000L, endsAt = now + 2 * 86400000L + 3600000L)
                                                    )
                                                    dao.insertDemoData(productionRows, materialRows, movementRows, financeRows, staffRows, inventoryRows, todoRows, noteRows, eventRows)
                                                }.onSuccess {
                                                    android.widget.Toast.makeText(context, "Sample workspace loaded. Open Home, Stock, Reports, Notes and Calendar to explore.", android.widget.Toast.LENGTH_LONG).show()
                                                }.onFailure {
                                                    android.widget.Toast.makeText(context, "Could not load sample data: ${it.message}", android.widget.Toast.LENGTH_LONG).show()
                                                }
                                            }
                                        }, modifier = Modifier.fillMaxWidth()) {
                                            Icon(Icons.Default.PlayCircle, null); Spacer(Modifier.width(8.dp)); Text("Load sample data")
                                        }
                                    } else {
                                        Text("Sample data is currently loaded.", color = Teal, fontWeight = FontWeight.SemiBold)
                                        OutlinedButton(onClick = { showRemoveDemoConfirm = true }, modifier = Modifier.fillMaxWidth()) {
                                            Icon(Icons.Default.DeleteSweep, null); Spacer(Modifier.width(8.dp)); Text("Remove sample data")
                                        }
                                    }
                                }
                            }
                        }
                        item { Text("Production setup", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold) }
                        item { Text("Configure bottle sizes and pack quantities. Settings are saved on this device.", color = Color.Gray) }
                        item { Text("Bottle sizes", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) }
                        items(bottleSizes) { bottle ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                AssistChip(onClick = { size = bottle }, label = { Text(bottle) }, leadingIcon = { Icon(Icons.Default.WaterDrop, null) })
                                Spacer(Modifier.weight(1f))
                                TextButton(onClick = {
                                    if (bottleSizes.size > 1) {
                                        bottleSizes = bottleSizes.filterNot { it == bottle }
                                        configPrefs.edit().putString("bottle_sizes", bottleSizes.joinToString(",")).apply()
                                    }
                                }) { Text("Remove") }
                            }
                        }
                        item {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(newBottleSize, { newBottleSize = it }, label = { Text("Add size (e.g. 1.5L)") }, modifier = Modifier.weight(1f), singleLine = true)
                                Spacer(Modifier.width(8.dp))
                                FilledIconButton(onClick = {
                                    val value = newBottleSize.trim()
                                    if (value.isNotEmpty() && bottleSizes.none { it.equals(value, true) }) {
                                        bottleSizes = bottleSizes + value
                                        configPrefs.edit().putString("bottle_sizes", bottleSizes.joinToString(",")).apply()
                                        newBottleSize = ""
                                    }
                                }, enabled = newBottleSize.isNotBlank()) { Icon(Icons.Default.Add, "Add bottle size") }
                            }
                        }
                        item { Divider(); Text("Pack quantities", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) }
                        item {
                            Column {
                                packOptions.forEach { pack ->
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        FilterChip(selected = selectedPackSize == pack, onClick = { selectedPackSize = pack }, label = { Text("$pack bottles per pack") })
                                        Spacer(Modifier.weight(1f))
                                        TextButton(onClick = {
                                            if (packOptions.size > 1) {
                                                packOptions = packOptions.filterNot { it == pack }
                                                if (selectedPackSize == pack) selectedPackSize = packOptions.first()
                                                configPrefs.edit().putString("pack_options", packOptions.joinToString(",")).apply()
                                            }
                                        }) { Text("Remove") }
                                    }
                                }
                            }
                        }
                        item {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(newPackSize, { newPackSize = it }, label = { Text("Custom pack quantity") }, modifier = Modifier.weight(1f), singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                                Spacer(Modifier.width(8.dp))
                                FilledIconButton(onClick = {
                                    val value = newPackSize.toIntOrNull()
                                    if (value != null && value > 0 && value !in packOptions) {
                                        packOptions = (packOptions + value).sorted()
                                        configPrefs.edit().putString("pack_options", packOptions.joinToString(",")).apply()
                                        newPackSize = ""
                                    }
                                }, enabled = (newPackSize.toIntOrNull() ?: 0) > 0) { Icon(Icons.Default.Add, "Add pack size") }
                            }
                        }
                        item { Divider(); Text("Daily production target", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) }
                        item { NumberField("Good bottles per day (0 = no target)", dailyTarget) { dailyTarget = it.filter(Char::isDigit) } }
                        item {
                            Button(onClick = {
                                val target = dailyTarget.toIntOrNull()?.coerceAtLeast(0) ?: 0
                                dailyTarget = target.toString()
                                configPrefs.edit().putInt("daily_target", target).apply()
                                android.widget.Toast.makeText(context, "Production settings saved", android.widget.Toast.LENGTH_SHORT).show()
                            }, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Default.Save, null); Spacer(Modifier.width(8.dp)); Text("Save production settings") }
                        }
                        item {
                            Divider()
                            Text("Data backup", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Text("Create a portable ZIP containing business records, app settings and note photo attachments. The archive is not encrypted; keep it private.", color=Color.Gray)
                            OutlinedButton(onClick={fullBackupLauncher.launch("bubbles-o2-backup-" + System.currentTimeMillis() + ".zip")},modifier=Modifier.fillMaxWidth()) {
                                Icon(Icons.Default.Backup,null); Spacer(Modifier.width(8.dp)); Text("Export full backup")
                            }
                            OutlinedButton(onClick={confirmRestoreBackup = true}, modifier=Modifier.fillMaxWidth()) {
                                Icon(Icons.Default.Restore,null); Spacer(Modifier.width(8.dp)); Text("Restore full backup")
                            }
                        }
                        item {
                            Divider()
                            Text("About this app", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Card(shape = RoundedCornerShape(18.dp)) {
                                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Bubbles O² Production Manager", fontWeight = FontWeight.Bold, color = Navy)
                                    Text("Developed by Mahmoud Falalu", color = Navy)
                                    Text("GitHub: Mahmoudfalalu", color = Teal)
                                    Text("Email: mahmudfalalumahfal@gmail.com", color = Teal)
                                    OutlinedButton(onClick = {
                                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://github.com/Mahmoudfalalu"))) }
                                    }, modifier = Modifier.fillMaxWidth()) {
                                        Icon(Icons.Default.Code, null); Spacer(Modifier.width(8.dp)); Text("View developer GitHub")
                                    }
                                    OutlinedButton(onClick = {
                                        val mail = Intent(Intent.ACTION_SENDTO, android.net.Uri.parse("mailto:mahmudfalalumahfal@gmail.com"))
                                            .putExtra(Intent.EXTRA_SUBJECT, "Bubbles O² Production Manager")
                                        runCatching { context.startActivity(mail) }
                                    }, modifier = Modifier.fillMaxWidth()) {
                                        Icon(Icons.Default.Email, null); Spacer(Modifier.width(8.dp)); Text("Contact developer")
                                    }
                                    Text("App version and support information", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                                }
                            }
                        }
                    }
                    "Production" -> LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        item { Text("Production session", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold) }
                        item {
                            Card(shape = RoundedCornerShape(22.dp)) { Column(Modifier.padding(16.dp)) {
                                Text(if(runningSince==null)"Ready when you are" else "Session running",color=Teal,fontWeight=FontWeight.Bold)
                                Text(formatDuration(elapsed),style=MaterialTheme.typography.displaySmall,color=Navy)
                                var sessionSizeMenu by remember{mutableStateOf(false)}
                                ExposedDropdownMenuBox(expanded=sessionSizeMenu,onExpandedChange={sessionSizeMenu=!sessionSizeMenu}){OutlinedTextField(size,{size=it},readOnly=true,label={Text("Bottle size")},trailingIcon={ExposedDropdownMenuDefaults.TrailingIcon(sessionSizeMenu)},modifier=Modifier.menuAnchor().fillMaxWidth());ExposedDropdownMenu(sessionSizeMenu,{sessionSizeMenu=false}){bottleSizes.forEach{v->DropdownMenuItem(text={Text(v)},onClick={size=v;sessionSizeMenu=false})}}}
                                NumberField("Total bottles produced",bottleCount){bottleCount=it.filter(Char::isDigit)}
                                NumberField("Damaged bottles",damaged){damaged=it.filter(Char::isDigit)}
                                Text("Good bottles added to stock: ${((bottleCount.toIntOrNull()?:0)-(damaged.toIntOrNull()?:0)).coerceAtLeast(0)}",color=Teal,fontWeight=FontWeight.SemiBold)
                                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                    Button(onClick={if(runningSince==null){sessionStartedAt=System.currentTimeMillis();elapsed=0;runningSince=sessionStartedAt}},enabled=runningSince==null){Icon(Icons.Default.PlayArrow,null);Text("Start")}
                                    OutlinedButton(onClick={val produced=bottleCount.toIntOrNull()?:0;val bad=damaged.toIntOrNull()?:0;val req=materials.associate{it.name to(productionConsumption[it.name]?.toIntOrNull()?:0)};val insufficient=materials.firstOrNull{(req[it.name]?:0)>(it.opening+it.received-it.used-it.damaged)}
                                        if(runningSince!=null&&!sessionSaving&&produced>0&&bad in 0..produced&&insufficient==null){val row=Production(date=System.currentTimeMillis(),size=size,bottles=produced,damaged=bad,durationMinutes=(elapsed/60).coerceAtLeast(1));val updated=materials.mapNotNull{m->val q=req[m.name]?:0;if(q>0)m.copy(used=m.used+q)else null};val moves=updated.map{m->MaterialMovement(materialName=m.name,quantityDelta=-(req[m.name]?:0),movementType="Production consumption",note="Consumed during production")};sessionSaving=true;scope.launch{runCatching{dao.recordProductionSessionOnce(sessionToken ?: error("Session recovery token is missing. Please discard and restart this session."),row,updated,moves,InventoryEntry(bottleSize=size,quantity=produced-bad,kind="Production completed",memo="Automatically added from production record",createdAt=row.date))}.onSuccess{runningSince=null;sessionStartedAt=null;sessionToken=null;elapsed=0;bottleCount="0";damaged="0";productionConsumption=emptyMap();android.widget.Toast.makeText(context,"Production session saved",android.widget.Toast.LENGTH_SHORT).show()}.onFailure{android.widget.Toast.makeText(context,"Save failed: ${it.message}",android.widget.Toast.LENGTH_LONG).show()}.also{sessionSaving=false}}}
                                        else if(insufficient!=null)android.widget.Toast.makeText(context,"Insufficient ${insufficient.name} stock",android.widget.Toast.LENGTH_LONG).show() else android.widget.Toast.makeText(context,"Enter valid total and damaged bottle quantities",android.widget.Toast.LENGTH_LONG).show()},enabled=runningSince!=null&&!sessionSaving){if(sessionSaving)CircularProgressIndicator(Modifier.size(18.dp),strokeWidth=2.dp)else Icon(Icons.Default.Stop,null);Text(if(sessionSaving)"Saving…" else "Stop & save")}
                                    OutlinedButton(onClick={runningSince=null;sessionStartedAt=null;sessionToken=null;elapsed=0;bottleCount="0";damaged="0";productionConsumption=emptyMap()},enabled=runningSince!=null&&!sessionSaving){Icon(Icons.Default.DeleteOutline,null);Text("Discard")}
                                }
                                Text("Stop & save records the session. Discard clears it without creating a production record.",style=MaterialTheme.typography.bodySmall,color=Color.Gray)
                                if (materials.isNotEmpty()) {
                                    Divider()
                                    Text("Materials consumed in this session", fontWeight = FontWeight.SemiBold)
                                    MaterialConsumptionFields(materials, productionConsumption) { name, value -> productionConsumption = productionConsumption + (name to value) }
                                }
                            } }
                        }
                        item { Text("Record production manually", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) }
                        item {
                            Card(shape = RoundedCornerShape(22.dp)) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                var expanded by remember { mutableStateOf(false) }
                                ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = !expanded }) {
                                    OutlinedTextField(size, { size=it }, readOnly=true, label={Text("Bottle size")}, trailingIcon={ExposedDropdownMenuDefaults.TrailingIcon(expanded)}, modifier=Modifier.menuAnchor().fillMaxWidth())
                                    ExposedDropdownMenu(expanded, {expanded=false}) { bottleSizes.forEach { DropdownMenuItem(text={Text(it)}, onClick={ size=it; expanded=false }) } }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    packOptions.forEach { pack ->
                                        FilterChip(selected = selectedPackSize == pack, onClick = { selectedPackSize = pack }, label = { Text("$pack / pack") })
                                    }
                                }
                                NumberField("Number of full packs", packCount) { packCount=it }
                                NumberField("Additional loose bottles", bottleCount) { bottleCount=it }
                                Text("Calculated total: " + (((packCount.toIntOrNull() ?: 0) * selectedPackSize) + (bottleCount.toIntOrNull() ?: 0)) + " bottles", color = Teal, fontWeight = FontWeight.Bold)
                                NumberField("Damaged bottles", damaged) { damaged=it }
                                NumberField("Production time (minutes, optional)", manualDurationMinutes) { manualDurationMinutes=it }
                                Text("Enter the actual production duration if you did not use the session timer.", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                                if (materials.isNotEmpty()) {
                                    Divider()
                                    Text("Materials consumed for this batch", fontWeight = FontWeight.SemiBold)
                                    MaterialConsumptionFields(materials, productionConsumption) { name, value -> productionConsumption = productionConsumption + (name to value) }
                                }
                                Button(onClick = {
                                    val n=(packCount.toIntOrNull() ?: 0) * selectedPackSize + (bottleCount.toIntOrNull() ?: 0)
                                    val d=damaged.toIntOrNull() ?: 0
                                    val requested=materials.associate { it.name to (productionConsumption[it.name]?.toIntOrNull() ?: 0) }
                                    val insufficient=materials.firstOrNull { (requested[it.name] ?: 0) > (it.opening+it.received-it.used-it.damaged) }
                                    if(n>0 && d in 0..n && insufficient==null) {
                                        val record=Production(date=System.currentTimeMillis(),size=size,bottles=n,damaged=d,durationMinutes=(manualDurationMinutes.toLongOrNull() ?: 0L).coerceAtLeast(0L))
                                        val updated=materials.mapNotNull { m -> val q=requested[m.name] ?: 0; if(q>0) m.copy(used=m.used+q) else null }
                                        val movements=updated.map { m -> MaterialMovement(materialName=m.name,quantityDelta=-(requested[m.name] ?: 0),movementType="Production consumption",note="Consumed during production") }
                                        scope.launch { dao.recordProductionAndConsume(record,updated,movements,InventoryEntry(bottleSize=size,quantity=n-d,kind="Production completed",memo="Automatically added from production record",createdAt=record.date)); bottleCount="0";packCount="0";damaged="0";manualDurationMinutes="0";productionConsumption=emptyMap() }
                                    } else if(insufficient!=null) android.widget.Toast.makeText(context,"Insufficient ${insufficient.name} stock",android.widget.Toast.LENGTH_LONG).show()
                                }, modifier=Modifier.fillMaxWidth(), enabled=((packCount.toIntOrNull() ?: 0) * selectedPackSize + (bottleCount.toIntOrNull() ?: 0))>0 && (damaged.toIntOrNull() ?: 0) <= ((packCount.toIntOrNull() ?: 0) * selectedPackSize + (bottleCount.toIntOrNull() ?: 0))) { Text("Save production record") }
                            } }
                        }
                        item { Text("Recent production", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) }
                        items(productions.take(30)) { p -> Card { Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment=Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Text("${p.size} • ${p.bottles} bottles • ${p.damaged} damaged", fontWeight=FontWeight.Bold); Text("${dateFmt.format(Date(p.date))} • ${p.durationMinutes} min"); if(p.note.isNotBlank()) Text(p.note, color=Color.Gray) }; IconButton(onClick={editBottleSize=p.size;editBottleTotal=p.bottles.toString();editDamagedTotal=p.damaged.toString();editProductionNote=p.note;editingProduction=p}) { Icon(Icons.Default.Edit, contentDescription="Edit production record", tint=Teal) }; IconButton(onClick={ scope.launch { productionUsageDialog = p to dao.materialMovementsForProduction(p.id) } }) { Icon(Icons.Default.Info, contentDescription="View consumed materials", tint=Teal) }; IconButton(onClick={ scope.launch { dao.moveProductionToTrash(p.id); android.widget.Toast.makeText(context,"Record moved to recycle bin",android.widget.Toast.LENGTH_SHORT).show() } }) { Icon(Icons.Default.DeleteOutline, contentDescription="Move to recycle bin", tint=Color(0xFFB45309)) } } } }
                    }
                    "Recycle bin" -> LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        item { Text("Recycle bin", style=MaterialTheme.typography.headlineSmall, fontWeight=FontWeight.Bold) }
                        item { Text("Deleted production records stay here until you restore or permanently delete them.", color=Color.Gray) }
                        if(deletedProductions.isEmpty()) item { Text("The recycle bin is empty.", color=Color.Gray, modifier=Modifier.padding(vertical=24.dp)) }
                        items(deletedProductions, key={it.id}) { p -> Card { Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment=Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Text("${p.size} • ${p.bottles} bottles • ${p.damaged} damaged", fontWeight=FontWeight.Bold); Text("${dateFmt.format(Date(p.date))} • Deleted ${p.deletedAt?.let { dateFmt.format(Date(it)) } ?: ""}") }; TextButton(onClick={scope.launch { dao.restoreProduction(p.id) }}) { Text("Restore") }; IconButton(onClick={scope.launch { dao.permanentlyDeleteProduction(p.id) }}) { Icon(Icons.Default.DeleteForever, contentDescription="Delete permanently", tint=Color.Red) } } } }
                    }
                    "Notes" -> LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        item { Text("Business notes", style=MaterialTheme.typography.headlineSmall, fontWeight=FontWeight.Bold) }
                        item { Text("Keep production observations, maintenance notes, reminders and attach photos. Attachments are copied into private app storage.", color=Color.Gray) }
                        item { OutlinedTextField(noteTitle,{noteTitle=it},label={Text("Note title")},modifier=Modifier.fillMaxWidth(),singleLine=true) }
                        item { OutlinedTextField(noteBody,{noteBody=it},label={Text("Write your note")},modifier=Modifier.fillMaxWidth(),minLines=4) }
                        item { Row(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically) {
                            OutlinedButton(onClick={noteImagePicker.launch("image/*")}) { Icon(Icons.Default.AddPhotoAlternate,null); Spacer(Modifier.width(6.dp)); Text(if(noteAttachment==null) "Attach photo" else "Change photo") }
                            if(noteAttachment!=null) Text("Photo attached",color=Teal)
                        } }
                        item { Button(onClick={
                            if(noteTitle.isNotBlank() || noteBody.isNotBlank()) scope.launch {
                                val title=noteTitle.trim().ifBlank { "Untitled note" }
                                val id=editingNoteId
                                if(id==null) dao.addNote(BusinessNote(title=title,body=noteBody.trim(),attachmentPath=noteAttachment))
                                else {
                                    val previous=notes.firstOrNull { it.id==id }?.attachmentPath
                                    dao.updateNote(id,title,noteBody.trim(),noteAttachment)
                                    if(previous!=null && previous!=noteAttachment) java.io.File(previous).delete()
                                }
                                noteTitle="";noteBody="";noteAttachment=null;editingNoteId=null
                            } else android.widget.Toast.makeText(context,"Enter a title or note",android.widget.Toast.LENGTH_SHORT).show()
                        },modifier=Modifier.fillMaxWidth()) { Text(if(editingNoteId==null) "Save note" else "Update note") } }
                        if(editingNoteId!=null) item { TextButton(onClick={editingNoteId=null;noteTitle="";noteBody="";noteAttachment=null}) { Text("Cancel editing") } }
                        item { Divider(); Text("Saved notes (${notes.size})",style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold) }
                        if(notes.isEmpty()) item { Text("No notes yet.",color=Color.Gray) }
                        items(notes,key={it.id}) { note -> Card(shape=RoundedCornerShape(16.dp)) { Column(Modifier.fillMaxWidth().padding(14.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                            Text(note.title,fontWeight=FontWeight.Bold,color=Navy,style=MaterialTheme.typography.titleMedium)
                            Text(dateFmt.format(Date(note.updatedAt)),color=Teal,style=MaterialTheme.typography.labelSmall)
                            if(note.body.isNotBlank()) Text(note.body)
                            val path=note.attachmentPath
                            if(path!=null) {
                                val bitmap=remember(path) { runCatching { BitmapFactory.decodeFile(path)?.asImageBitmap() }.getOrNull() }
                                if(bitmap!=null) Image(bitmap=bitmap,contentDescription="Attached note photo",modifier=Modifier.fillMaxWidth().heightIn(max=220.dp))
                                else Text("Photo attachment unavailable",color=Color.Gray)
                            }
                            Row(horizontalArrangement=Arrangement.End,modifier=Modifier.fillMaxWidth()) {
                                TextButton(onClick={editingNoteId=note.id;noteTitle=note.title;noteBody=note.body;noteAttachment=note.attachmentPath}) { Icon(Icons.Default.Edit,null); Text("Edit") }
                                TextButton(onClick={scope.launch { dao.deleteNote(note.id);note.attachmentPath?.let { java.io.File(it).delete() }; if(editingNoteId==note.id){editingNoteId=null;noteTitle="";noteBody="";noteAttachment=null} }}) { Icon(Icons.Default.DeleteOutline,null,tint=Color.Red); Text("Delete",color=Color.Red) }
                            }
                        } } }
                    }
                    "To-do" -> LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        item { Text("Your task list", style=MaterialTheme.typography.headlineSmall, fontWeight=FontWeight.Bold) }
                        item { OutlinedTextField(todoText,{todoText=it},label={Text("Add a task")},modifier=Modifier.fillMaxWidth(),singleLine=true,trailingIcon={ IconButton(onClick={ if(todoText.isNotBlank()) scope.launch { dao.addTodo(Todo(title=todoText.trim()));todoText="" } }) { Icon(Icons.Default.Add,"Add task") } }) }
                        item { Text("${todos.count{it.done}} completed • ${todos.count{!it.done}} remaining", color=Color.Gray) }
                        items(todos) { t -> TodoRow(t,{scope.launch{dao.setTodo(t.id,!t.done)}},{scope.launch{dao.deleteTodo(t.id)}}) }
                    }
                    "Events" -> LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement=Arrangement.spacedBy(10.dp)) {
                        item { Row(verticalAlignment=Alignment.CenterVertically) { Text("Business calendar",Modifier.weight(1f),style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold); FilledTonalIconButton(onClick={showEventForm=!showEventForm}) { Icon(Icons.Default.Add,null) } } }
                        item { AnimatedVisibility(showEventForm) { Card(shape=RoundedCornerShape(22.dp)) { Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(eventTitle,{eventTitle=it},label={Text("Event title")},modifier=Modifier.fillMaxWidth())
                            OutlinedTextField(eventDetails,{eventDetails=it},label={Text("Details")},modifier=Modifier.fillMaxWidth())
                            OutlinedTextField(eventDate,{eventDate=it},label={Text("Date: YYYY-MM-DD")},modifier=Modifier.fillMaxWidth())
                            OutlinedTextField(eventTime,{eventTime=it},label={Text("Start time: HH:MM")},modifier=Modifier.fillMaxWidth())
                            NumberField("Duration (minutes)",eventDuration){eventDuration=it}
                            Button(onClick={
                                val start=parseDateTime(eventDate,eventTime)
                                if(eventTitle.isNotBlank() && start!=null) {
                                    val end=start+(eventDuration.toLongOrNull() ?: 60L)*60000L
                                    scope.launch { dao.addEvent(BusinessEvent(title=eventTitle,details=eventDetails,startsAt=start,endsAt=end)) }
                                    val intent=Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI).putExtra(CalendarContract.Events.TITLE,eventTitle).putExtra(CalendarContract.Events.DESCRIPTION,eventDetails).putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME,start).putExtra(CalendarContract.EXTRA_EVENT_END_TIME,end)
                                    runCatching { context.startActivity(intent) }
                                    eventTitle="";eventDetails="";eventDate="";showEventForm=false
                                }
                            },modifier=Modifier.fillMaxWidth()) { Icon(Icons.Default.CalendarMonth,null); Text("Save event & add to calendar") }
                        } } } }
                        items(events) { EventRow(it) }
                    }
                    "Stock" -> LazyColumn(Modifier.fillMaxSize().padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                        item { Text("Stock & packaging",style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold) }
                        item { Text("Packaging balance = opening + received - used - damaged",color=Color.Gray) }
                        item { OutlinedTextField(materialName,{materialName=it},label={Text("Material name (e.g. Caps, Labels, Shrink wrap)")},modifier=Modifier.fillMaxWidth()) }
                        item { OutlinedTextField(materialUnit,{materialUnit=it},label={Text("Unit (pcs, rolls, kg, litres, packs)")},modifier=Modifier.fillMaxWidth()) }
                        item { NumberField("Minimum stock / reorder level",materialMinimum){materialMinimum=it} }
                        item { NumberField("Opening quantity",materialOpening){materialOpening=it} }
                        item { NumberField("Newly received",materialReceived){materialReceived=it} }
                        item { NumberField("Quantity used",materialUsed){materialUsed=it} }
                        item { NumberField("Damaged / wasted quantity",materialDamaged){materialDamaged=it} }
                        item { OutlinedTextField(materialMovementNote,{materialMovementNote=it},label={Text("Reason / reference (e.g. damaged caps)")},modifier=Modifier.fillMaxWidth()) }
                        item { Button(onClick={
                            val op=materialOpening.toIntOrNull()?:0
                            val rec=materialReceived.toIntOrNull()?:0
                            val use=materialUsed.toIntOrNull()?:0
                            val damage=materialDamaged.toIntOrNull()?:0
                            val minimum=materialMinimum.toIntOrNull()?:-1
                            val name=materialName.trim()
                            val previous=materials.firstOrNull { it.name.equals(name,true) }
                            if(name.isNotBlank() && materialUnit.isNotBlank() && op+rec>=use+damage && op>=0 && rec>=0 && use>=0 && damage>=0 && minimum>=0) scope.launch {
                                val openingDelta=op-(previous?.opening ?: 0)
                                val receivedDelta=rec-(previous?.received ?: 0)
                                val usedDelta=use-(previous?.used ?: 0)
                                val damagedDelta=damage-(previous?.damaged ?: 0)
                                val movements=buildList {
                                    if(openingDelta!=0) add(MaterialMovement(materialName=name,quantityDelta=openingDelta,movementType="Opening adjustment",note=materialMovementNote.ifBlank { "Stock balance entry" }))
                                    if(receivedDelta!=0) add(MaterialMovement(materialName=name,quantityDelta=receivedDelta,movementType="Received adjustment",note=materialMovementNote.ifBlank { "Stock received entry" }))
                                    if(usedDelta!=0) add(MaterialMovement(materialName=name,quantityDelta=-usedDelta,movementType="Usage adjustment",note=materialMovementNote.ifBlank { "Manual usage entry" }))
                                    if(damagedDelta!=0) add(MaterialMovement(materialName=name,quantityDelta=-damagedDelta,movementType="Damage / waste adjustment",note=materialMovementNote.ifBlank { "Damaged or wasted material" }))
                                }
                                dao.saveMaterialAndMovements(MaterialStock(name,op,rec,use,materialUnit.trim(),damage,minimum),movements)
                                materialReceived="0";materialUsed="0";materialDamaged="0";materialMovementNote=""
                            }
                        },modifier=Modifier.fillMaxWidth()) { Text("Save material balance") } }
                        item {
                            val reorderItems = materials.filter { it.minimumStock > 0 && (it.opening + it.received - it.used - it.damaged) <= it.minimumStock }
                            if (reorderItems.isNotEmpty()) {
                                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF1E2))) {
                                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text("Reorder alerts", color = Color(0xFF9A4D00), fontWeight = FontWeight.Bold)
                                        reorderItems.forEach { item ->
                                            val balance = item.opening + item.received - item.used - item.damaged
                                            Text("${item.name}: $balance ${item.unit} left • reorder level ${item.minimumStock} ${item.unit}", color = Color(0xFF7C3F08))
                                        }
                                    }
                                }
                            } else {
                                Text("No materials are at or below their configured reorder levels.", color = Color.Gray, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        items(materials) { m -> val balance=m.opening+m.received-m.used-m.damaged;val low=m.minimumStock>0&&balance<=m.minimumStock;Card{Row(Modifier.fillMaxWidth().padding(12.dp),verticalAlignment=Alignment.CenterVertically){Column(Modifier.weight(1f)){Text(m.name,fontWeight=FontWeight.Bold,color=Navy);Text("$balance ${m.unit} remaining"+(if(low)" • REORDER" else ""),color=if(low)Color(0xFFB45353)else Teal);if(balance!=0)Text("To remove this material, first reconcile its balance to zero.",style=MaterialTheme.typography.labelSmall,color=Color.Gray)};IconButton(onClick={confirmDeleteMaterial=m},enabled=balance==0){Icon(Icons.Default.DeleteOutline,contentDescription=if(balance==0)"Delete material" else "Deletion unavailable until balance is zero",tint=if(balance==0)Color(0xFFB45353)else Color.LightGray)}}}}
                        item { OutlinedButton(onClick={tab="Material history"},modifier=Modifier.fillMaxWidth()){Icon(Icons.Default.History,null);Spacer(Modifier.width(8.dp));Text("Open full material movement history")} }
                        item { Divider(); Text("Finished-product stock",style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold) }
                        items(bottleSizes) { bottle ->
                            val balance=inventory.filter { it.bottleSize.equals(bottle,true) }.sumOf { it.quantity }
                            Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
                                MetricCard("$bottle finished stock",balance.toString()+" bottles")
                                if(packOptions.isNotEmpty()) Text(packOptions.sorted().joinToString("  •  ") { pack -> "${balance / pack} full packs of $pack" },color=Color.Gray,style=MaterialTheme.typography.bodySmall)
                            }
                        }
                        item { OutlinedButton(onClick={tab="Stock ledger"},modifier=Modifier.fillMaxWidth()){Icon(Icons.Default.ReceiptLong,null);Spacer(Modifier.width(8.dp));Text("Open full stock movement ledger")} }
                        item { Text("Record a stock movement",style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold) }
                        item { Text("Production adds good bottles automatically. Use Stock out to record dispatches, damaged finished products or other removals. Choose a clear reason so reports can separate damage from dispatch.",color=Color.Gray) }
                        item { Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected=inventoryKind.equals("Damage",true),onClick={inventoryKind="Damage";inventoryDirection="Out"},label={Text("Record damage")})
                            FilterChip(selected=inventoryKind.equals("Dispatch",true),onClick={inventoryKind="Dispatch";inventoryDirection="Out"},label={Text("Record dispatch")})
                        } }
                        item { OutlinedTextField(inventorySize,{inventorySize=it},label={Text("Bottle size")},modifier=Modifier.fillMaxWidth()) }
                        item { Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected=inventoryQuantityUnit=="Bottles",onClick={inventoryQuantityUnit="Bottles"},label={Text("Bottles")})
                            FilterChip(selected=inventoryQuantityUnit=="Packs",onClick={inventoryQuantityUnit="Packs"},label={Text("Packs")})
                        } }
                        if(inventoryQuantityUnit=="Packs") item { Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
                            Text("Pack size",color=Color.Gray)
                            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) { packOptions.sorted().forEach { pack -> FilterChip(selected=inventoryPackSize==pack,onClick={inventoryPackSize=pack},label={Text("$pack bottles")}) } }
                        } }
                        item { NumberField(if(inventoryQuantityUnit=="Packs") "Number of packs" else "Bottle quantity",inventoryQty){inventoryQty=it} }
                        item { Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected=inventoryDirection=="In",onClick={inventoryDirection="In"},label={Text("Stock in")})
                            FilterChip(selected=inventoryDirection=="Out",onClick={inventoryDirection="Out"},label={Text("Stock out")})
                        } }
                        item { OutlinedTextField(inventoryKind,{inventoryKind=it},label={Text("Movement reason (e.g. Dispatch, Damage, Correction)")},modifier=Modifier.fillMaxWidth()) }
                        item { OutlinedTextField(inventoryMemo,{inventoryMemo=it},label={Text("Reference / note")},modifier=Modifier.fillMaxWidth()) }
                        item { Button(onClick={
                            val entered=inventoryQty.toIntOrNull()?:0
                            val safePackSize=inventoryPackSize.takeIf { it in packOptions } ?: packOptions.firstOrNull() ?: 12
                            val bottleQuantity=if(inventoryQuantityUnit=="Packs") entered.toLong()*safePackSize else entered.toLong()
                            val q=bottleQuantity.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                            val balance=inventory.filter { it.bottleSize.equals(inventorySize,true) }.sumOf { it.quantity }
                            val signed=if(inventoryDirection=="In") q else -q
                            val unitNote=if(inventoryQuantityUnit=="Packs") "$entered packs × $safePackSize bottles = $q bottles" else "$q bottles"
                            if(entered>0 && bottleQuantity in 1..Int.MAX_VALUE.toLong() && inventorySize.isNotBlank() && inventoryKind.isNotBlank() && (signed>=0 || balance+signed>=0)) scope.launch {
                                dao.addInventory(InventoryEntry(bottleSize=inventorySize,quantity=signed,kind=inventoryKind,memo=listOf(unitNote,inventoryMemo).filter{it.isNotBlank()}.joinToString(" • "),createdAt=System.currentTimeMillis()))
                                inventoryQty="";inventoryMemo=""
                            } else if(entered>0 && signed<0 && balance+signed<0) android.widget.Toast.makeText(context,"This movement would make finished stock negative",android.widget.Toast.LENGTH_LONG).show()
                        },modifier=Modifier.fillMaxWidth()) { Text("Record stock movement") } }
                        item { Text("Recent stock movements",fontWeight=FontWeight.Bold) }
                        items(inventory.take(8)) { e -> Card { Row(Modifier.fillMaxWidth().padding(12.dp),verticalAlignment=Alignment.CenterVertically){Icon(if(e.quantity>=0)Icons.Default.ArrowDownward else Icons.Default.ArrowUpward,null,tint=if(e.quantity>=0)Teal else Color(0xFFB45353));Spacer(Modifier.width(8.dp));Column(Modifier.weight(1f)){Text(e.bottleSize+" • "+(if(e.quantity>0)"+" else "")+e.quantity+" bottles",fontWeight=FontWeight.Bold);Text(e.kind+" • "+dateFmt.format(Date(e.createdAt)),color=Color.Gray);if(e.memo.isNotBlank())Text(e.memo,color=Color.Gray)}}} }
                    }
                    "Material history" -> LazyColumn(Modifier.fillMaxSize().padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                        item { Text("Material movement history",style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold) }
                        item { Text("Search by material, movement type, note or production ID. Filter by direction and date range.",color=Color.Gray) }
                        item { OutlinedTextField(value=materialHistorySearch,onValueChange={materialHistorySearch=it},modifier=Modifier.fillMaxWidth(),label={Text("Search material history")},leadingIcon={Icon(Icons.Default.Search,null)},singleLine=true,trailingIcon={if(materialHistorySearch.isNotBlank()) IconButton(onClick={materialHistorySearch=""}){Icon(Icons.Default.Close,"Clear search")} }) }
                        item { Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) { listOf("All","In","Out").forEach { v -> FilterChip(selected=materialHistoryDirection==v,onClick={materialHistoryDirection=v},label={Text(v)}) } } }
                        item { Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) { listOf("All time","7 days","30 days").forEach { v -> FilterChip(selected=materialHistoryPeriod==v,onClick={materialHistoryPeriod=v},label={Text(v)}) } } }
                        item { DashboardMetricPair("Materials",materials.size.toString(),"Matching movements",filteredMaterialMovements.size.toString(),Icons.Default.Inventory,Icons.Default.History) }
                        if(filteredMaterialMovements.isEmpty()) item { Text(if(materialMovements.isEmpty())"No material movements recorded yet." else "No movements match these filters.",color=Color.Gray) }
                        items(filteredMaterialMovements,key={it.id}) { m -> Card { Row(Modifier.fillMaxWidth().padding(12.dp),verticalAlignment=Alignment.CenterVertically) { Icon(if(m.quantityDelta>=0)Icons.Default.ArrowDownward else Icons.Default.ArrowUpward,null,tint=if(m.quantityDelta>=0)Teal else Color(0xFFB45353));Spacer(Modifier.width(10.dp));Column(Modifier.weight(1f)) { Text(m.materialName+" • "+(if(m.quantityDelta>0)"+" else "")+m.quantityDelta+" "+(materials.firstOrNull{it.name==m.materialName}?.unit?: ""),fontWeight=FontWeight.Bold);Text(m.movementType+" • "+dateFmt.format(Date(m.createdAt)),color=Color.Gray);if(m.note.isNotBlank())Text(m.note,color=Color.Gray);m.productionId?.let{Text("Production #$it",style=MaterialTheme.typography.labelSmall,color=Teal)} } } } }
                    }
                    "Stock ledger" -> LazyColumn(Modifier.fillMaxSize().padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                        item { Text("Finished-goods stock ledger",style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold) }
                        item { Text("Search movements and filter by stock direction and date range.",color=Color.Gray) }
                        item { OutlinedTextField(value=stockLedgerSearch,onValueChange={stockLedgerSearch=it},modifier=Modifier.fillMaxWidth(),label={Text("Search stock ledger")},leadingIcon={Icon(Icons.Default.Search,null)},singleLine=true,trailingIcon={if(stockLedgerSearch.isNotBlank()) IconButton(onClick={stockLedgerSearch=""}){Icon(Icons.Default.Close,"Clear search")} }) }
                        item { Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) { listOf("All","In","Out").forEach { v -> FilterChip(selected=stockLedgerDirection==v,onClick={stockLedgerDirection=v},label={Text(v)}) } } }
                        item { Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) { listOf("All time","7 days","30 days").forEach { v -> FilterChip(selected=stockLedgerPeriod==v,onClick={stockLedgerPeriod=v},label={Text(v)}) } } }
                        item { DashboardMetricPair("Matching movements",filteredStockLedger.size.toString(),"Current balance",inventory.sumOf{it.quantity}.toString()+" bottles",Icons.Default.ReceiptLong,Icons.Default.Inventory) }
                        if(filteredStockLedger.isEmpty()) item { Text(if(inventory.isEmpty())"No finished-stock movements recorded yet." else "No movements match these filters.",color=Color.Gray) }
                        items(filteredStockLedger,key={it.id}) { e -> Card { Row(Modifier.fillMaxWidth().padding(12.dp),verticalAlignment=Alignment.CenterVertically) { Icon(when { e.kind.contains("damage",true)->Icons.Default.WarningAmber;e.kind.contains("dispatch",true)->Icons.Default.LocalShipping;e.quantity>=0->Icons.Default.ArrowDownward;else->Icons.Default.ArrowUpward },null,tint=if(e.quantity>=0)Teal else Color(0xFFB45353));Spacer(Modifier.width(10.dp));Column(Modifier.weight(1f)) { Text(e.bottleSize+" • "+(if(e.quantity>0)"+" else "")+e.quantity+" bottles",fontWeight=FontWeight.Bold);Text(e.kind+" • "+dateFmt.format(Date(e.createdAt)),color=Color.Gray);if(e.memo.isNotBlank())Text(e.memo,color=Color.Gray) } } } }
                    }
                    "Finance" -> LazyColumn(Modifier.fillMaxSize().padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                        item { Text("Income & expenses",style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold) }
                        item { Text("Net balance: "+ "%.2f".format(finance.filter{it.kind=="Income"}.sumOf{it.amount}-finance.filter{it.kind=="Expense"}.sumOf{it.amount}),style=MaterialTheme.typography.titleLarge,color=Teal,fontWeight=FontWeight.Bold) }
                        item { Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) { FilterChip(financeKind=="Income",{financeKind="Income"},label={Text("Income")});FilterChip(financeKind=="Expense",{financeKind="Expense"},label={Text("Expense")}) } }
                        item { OutlinedTextField(financeCategory,{financeCategory=it},label={Text("Category")},modifier=Modifier.fillMaxWidth()) }
                        item { NumberField("Amount",financeAmount){financeAmount=it} }
                        item { OutlinedTextField(financeMemo,{financeMemo=it},label={Text("Description")},modifier=Modifier.fillMaxWidth()) }
                        item { Button(onClick={ val a=financeAmount.toDoubleOrNull()?:0.0;if(a>0 && financeCategory.isNotBlank()) scope.launch { dao.addFinance(FinanceEntry(kind=financeKind,category=financeCategory,amount=a,memo=financeMemo,createdAt=System.currentTimeMillis()));financeAmount="";financeMemo="" } },modifier=Modifier.fillMaxWidth()) { Text("Save "+financeKind) } }
                        items(finance) { e -> Card { Row(Modifier.fillMaxWidth().padding(14.dp),verticalAlignment=Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Text(e.category,fontWeight=FontWeight.Bold);Text(e.kind+" • "+dateFmt.format(Date(e.createdAt)),color=Color.Gray) };Text("%.2f".format(e.amount),color=if(e.kind=="Income") Teal else Color(0xFFB45353),fontWeight=FontWeight.Bold) } } }
                    }
                    "Team" -> LazyColumn(Modifier.fillMaxSize().padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                        item { Text("Staff & team",style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold) }
                        item { OutlinedTextField(staffName,{staffName=it},label={Text("Employee name")},modifier=Modifier.fillMaxWidth()) }
                        item { OutlinedTextField(staffRole,{staffRole=it},label={Text("Role / department")},modifier=Modifier.fillMaxWidth()) }
                        item { OutlinedTextField(staffPhone,{staffPhone=it},label={Text("Phone (optional)")},modifier=Modifier.fillMaxWidth()) }
                        item { Button(onClick={if(staffName.isNotBlank() && staffRole.isNotBlank()) scope.launch { dao.addStaff(StaffMember(name=staffName,role=staffRole,phone=staffPhone));staffName="";staffRole="";staffPhone="" }},modifier=Modifier.fillMaxWidth()) { Text("Add team member") } }
                        items(staff) { person -> Card { Row(Modifier.fillMaxWidth().padding(12.dp),verticalAlignment=Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Text(person.name,fontWeight=FontWeight.Bold);Text(person.role+" • "+person.phone,color=Color.Gray) };Switch(person.active,{scope.launch{dao.setStaffActive(person.id,it)}});IconButton(onClick={scope.launch{dao.deleteStaff(person.id)}}){Icon(Icons.Default.Delete,null)} } } }
                    }
                    else -> LazyColumn(Modifier.fillMaxSize().padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                    Text("Reports & insights", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Surface(color = Color(0xFFE4F3EA), shape = RoundedCornerShape(50)) {
                                            Text("LOCAL DATA", modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                                color = Color(0xFF176B45), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                        }
                                        Surface(color = Color(0xFFEAF3F2), shape = RoundedCornerShape(50)) {
                                            Text(if (reportAllDates) "ALL RECORDS" else "CUSTOM RANGE",
                                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                                color = Navy, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                        }
                                        Surface(color = Color(0xFFF1F2F3), shape = RoundedCornerShape(50)) {
                                            Text(reportProductions.size.toString() + " rows",
                                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                                color = Color.DarkGray, style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                }
                                IconButton(
                                    onClick = {
                                        if (!reportAllDates && (reportStartMillis == null || reportEndMillis == null || reportEndMillis <= reportStartMillis)) {
                                            android.widget.Toast.makeText(context, "Enter a valid report date range first", android.widget.Toast.LENGTH_SHORT).show()
                                        } else scope.launch {
                                            runCatching {
                                                val periodMovements = dao.materialMovementsForReport(
                                                    if (reportAllDates) null else reportStartMillis,
                                                    if (reportAllDates) null else reportEndMillis
                                                )
                                                val label = if (reportAllDates) "All records" else "$reportStartDate to $reportEndDate"
                                                val file = AdvancedTools.createProductionPdfFile(
                                                    context, reportProductions, reportNotes, reportInventory, reportFinance,
                                                    materials, periodMovements, label, inventory, staff.filter { it.id in reportTeamSelection }.map { it.name to it.role }
                                                )
                                                val contentUri = androidx.core.content.FileProvider.getUriForFile(
                                                    context, context.packageName + ".fileprovider", file
                                                )
                                                val send = Intent(Intent.ACTION_SEND).apply {
                                                    type = "application/pdf"
                                                    putExtra(Intent.EXTRA_SUBJECT, "Bubbles O² Production Report")
                                                    putExtra(Intent.EXTRA_TEXT, "Bubbles O² production report • " + label)
                                                    putExtra(Intent.EXTRA_STREAM, contentUri)
                                                    clipData = android.content.ClipData.newUri(
                                                        context.contentResolver, "Production report PDF", contentUri
                                                    )
                                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                }
                                                context.startActivity(Intent.createChooser(send, "Share production PDF"))
                                            }.onFailure {
                                                android.widget.Toast.makeText(context, "Unable to create PDF: " + it.message,
                                                    android.widget.Toast.LENGTH_LONG).show()
                                            }
                                        }
                                    },
                                    modifier = Modifier.size(52.dp)
                                ) {
                                    Icon(Icons.Default.PictureAsPdf, contentDescription = "Export and share PDF",
                                        tint = Teal, modifier = Modifier.size(29.dp))
                                }
                            }
                        }
                        item {
                            Card(colors=CardDefaults.cardColors(containerColor=Color(0xFFEAF3F2))) {
                                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement=Arrangement.spacedBy(8.dp)) {
                                    Text("📊 Report date control", fontWeight=FontWeight.Bold, color=MaterialTheme.colorScheme.onSurface)
                                    Text("Choose one day for a daily report or set a start and end date for a custom period. Production records and manager notes are filtered together.", color=Color.DarkGray, style=MaterialTheme.typography.bodySmall)
                                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp), verticalAlignment=Alignment.CenterVertically) {
                                        OutlinedButton(onClick={ reportStartPickerState.selectedDateMillis = reportPickerMillis(reportStartDate); showReportStartPicker = true }, modifier=Modifier.weight(1f)) {
                                            Icon(Icons.Default.CalendarMonth, null); Spacer(Modifier.width(6.dp)); Text("From\n$reportStartDate", maxLines=2)
                                        }
                                        OutlinedButton(onClick={ reportEndPickerState.selectedDateMillis = reportPickerMillis(reportEndDate); showReportEndPicker = true }, modifier=Modifier.weight(1f)) {
                                            Icon(Icons.Default.Event, null); Spacer(Modifier.width(6.dp)); Text("To\n$reportEndDate", maxLines=2)
                                        }
                                    }
                                    AnimatedVisibility(visible = showReportStartPicker || showReportEndPicker) {
                                        Text("📅 Select a date, then confirm below.", color=Teal, style=MaterialTheme.typography.bodySmall)
                                    }
                                    Row(horizontalArrangement=Arrangement.spacedBy(4.dp), modifier=Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                                        listOf("Today", "Yesterday", "7 days", "Monthly", "All records").forEach { preset ->
                                            FilterChip(selected = when(preset) {
                                                "Today" -> !reportAllDates && reportStartDate==reportToday && reportEndDate==reportToday
                                                "Yesterday" -> !reportAllDates && reportStartDate==reportDateString(-1) && reportEndDate==reportDateString(-1)
                                                "All records" -> reportAllDates
                                                else -> false
                                            }, onClick={ applyReportPreset(preset) }, label={ Text(when(preset) { "7 days" -> "7 days"; "Monthly" -> "Month"; "All records" -> "All"; else -> preset }, maxLines=1) })
                                        }
                                    }
                                    if (showReportStartPicker) {
                                        DatePickerDialog(onDismissRequest={showReportStartPicker=false}, confirmButton={TextButton(onClick={
                                            reportStartPickerState.selectedDateMillis?.let { reportStartDate = reportPickerDate(it); reportAllDates=false }
                                            showReportStartPicker=false
                                        }){Text("Apply")}}, dismissButton={TextButton(onClick={showReportStartPicker=false}){Text("Cancel")}}) { DatePicker(state=reportStartPickerState, showModeToggle=true) }
                                    }
                                    if (showReportEndPicker) {
                                        DatePickerDialog(onDismissRequest={showReportEndPicker=false}, confirmButton={TextButton(onClick={
                                            reportEndPickerState.selectedDateMillis?.let { reportEndDate = reportPickerDate(it); reportAllDates=false }
                                            showReportEndPicker=false
                                        }){Text("Apply")}}, dismissButton={TextButton(onClick={showReportEndPicker=false}){Text("Cancel")}}) { DatePicker(state=reportEndPickerState, showModeToggle=true) }
                                    }
                                    Text("👥 Add team members to the PDF (optional)", color=MaterialTheme.colorScheme.onSurface, fontWeight=FontWeight.SemiBold)
                                    staff.filter { it.active }.forEach { member ->
                                        Row(verticalAlignment=Alignment.CenterVertically) {
                                            Checkbox(checked=member.id in reportTeamSelection, onCheckedChange={ checked ->
                                                if (checked && member.id !in reportTeamSelection) reportTeamSelection.add(member.id)
                                                else reportTeamSelection.remove(member.id)
                                            })
                                            Text("${member.name} • ${member.role}", style=MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                    if (!reportAllDates && (reportStartMillis==null || reportEndMillis==null || reportEndMillis<=reportStartMillis)) {
                                        Text("Enter valid dates in YYYY-MM-DD format; the end date must not be before the start date.", color=Color(0xFFB42318), style=MaterialTheme.typography.bodySmall)
                                    } else {
                                        Text("${reportProductions.size} production records • ${reportNotes.size} notes", color=Teal, fontWeight=FontWeight.SemiBold)
                                    }
                                }
                            }
                        }
                        item { MetricCard("Selected-period bottles produced",reportProductions.sumOf{it.bottles}.toString()) }
                        item { MetricCard("Selected-period good bottles",reportProductions.sumOf{(it.bottles-it.damaged).coerceAtLeast(0)}.toString()) }
                        item { MetricCard("Selected-period damaged bottles",reportProductions.sumOf{it.damaged}.toString()) }
                        item { MetricCard("Manager notes in period",reportNotes.size.toString()) }
                        item { MetricCard("Total bottles produced",productions.sumOf{it.bottles}.toString()) }
                        item { MetricCard("Good bottles",totalGood.toString()) }
                        item { MetricCard("Damaged bottles",productions.sumOf{it.damaged}.toString()) }
                        item { MetricCard("Tracked production time",formatDuration(productions.sumOf{it.durationMinutes}*60)) }
                        item { MetricCard("All-time production damage rate", "%.1f%%".format(insights.damageRatePercent)) }
                        val recordedStockDamage=reportInventory.filter { it.kind.contains("damage",ignoreCase=true) && it.quantity<0 }.sumOf { -it.quantity }
                        val dispatchOut=reportInventory.filter { it.kind.contains("dispatch",ignoreCase=true) && it.quantity<0 }.sumOf { -it.quantity }
                        item { MetricCard("Selected-period finished stock damage", recordedStockDamage.toString()+" bottles") }
                        item { MetricCard("Selected-period dispatches", dispatchOut.toString()+" bottles") }
                        item { MetricCard("Good bottles per hour", insights.bottlesPerHour?.let { "%.1f".format(it) } ?: "Not enough timing data") }
                        item { MetricCard("Good bottles this week", insights.goodBottlesThisWeek.toString()) }
                        item { MetricCard("Good bottles this month", insights.goodBottlesThisMonth.toString()) }
                        item { MetricCard("Selected-period income", "%.2f".format(reportFinance.filter{it.kind=="Income"}.sumOf{it.amount})) }
                        item { MetricCard("Selected-period expenses", "%.2f".format(reportFinance.filter{it.kind=="Expense"}.sumOf{it.amount})) }
                        item { MetricCard("Caps balance",materials.firstOrNull{it.name.equals("Caps",true)}?.let{(it.opening+it.received-it.used-it.damaged).toString()} ?: "Not set") }
                        item { MetricCard("Stickers balance",materials.firstOrNull{it.name.equals("Stickers",true)}?.let{(it.opening+it.received-it.used-it.damaged).toString()} ?: "Not set") }
                        item { Button(onClick={
                            val lines = reportProductions.joinToString("\\n") { "${dateFmt.format(Date(it.date))}, ${it.size}, ${it.bottles}, damaged ${it.damaged}, ${it.durationMinutes} min" }
                            val noteLines = reportNotes.joinToString("\\n") { it.title + ": " + it.body }
                            val reportText = "BUBBLES O² MANAGER\\nProduction report\\n\\n$lines\\n\\nManager notes: ${reportNotes.size}\\n$noteLines\\n\\nDeveloper: Mahmoud Falalu"
                            val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                                .putExtra(Intent.EXTRA_SUBJECT, "Bubbles O² Production Report")
                                .putExtra(Intent.EXTRA_TEXT, reportText)
                            context.startActivity(Intent.createChooser(send,"Share report"))
                        },modifier=Modifier.fillMaxWidth()) { Icon(Icons.Default.Share,null); Text("Share production summary") } }
                        item { OutlinedButton(onClick={ csvExportLauncher.launch("bubbles-production-report-" + System.currentTimeMillis() + ".csv") },modifier=Modifier.fillMaxWidth()) { Icon(Icons.Default.TableChart,null); Spacer(Modifier.width(8.dp)); Text("Export production CSV") } }
                        item { OutlinedButton(onClick={ pdfExportLauncher.launch("bubbles-production-report-" + System.currentTimeMillis() + ".pdf") },modifier=Modifier.fillMaxWidth()) { Icon(Icons.Default.PictureAsPdf,null); Spacer(Modifier.width(8.dp)); Text("Save PDF copy") } }

                    }
                }
            }
        }
    }
    productionUsageDialog?.let { (record, usage) ->
        AlertDialog(
            onDismissRequest = { productionUsageDialog = null },
            title = { Text("Materials used • ${record.size} production") },
            text = {
                if (usage.isEmpty()) Text("No material consumption was recorded for this production entry.")
                else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    usage.forEach { movement ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(movement.materialName, modifier = Modifier.weight(1f))
                            Text("${kotlin.math.abs(movement.quantityDelta)} ${movement.note}", color = Teal, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    Text("Consumption is linked to this production record in the stock audit ledger.", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                }
            },
            confirmButton = { TextButton(onClick = { productionUsageDialog = null }) { Text("Close") } }
        )
    }
    if (confirmRestoreBackup) {
        AlertDialog(
            onDismissRequest = { confirmRestoreBackup = false },
            title = { Text("Replace current business data?") },
            text = { Text("Restoring replaces the current database, app settings and note photos with the selected backup. Export a fresh backup first if you may need the current records.") },
            confirmButton = { TextButton(onClick = { confirmRestoreBackup = false; restoreBackupLauncher.launch(arrayOf("application/zip")) }) { Text("Choose backup") } },
            dismissButton = { TextButton(onClick = { confirmRestoreBackup = false }) { Text("Cancel") } }
        )
    }
}

@Composable private fun DashboardMetricPair(
    firstLabel: String,
    firstValue: String,
    secondLabel: String,
    secondValue: String,
    firstIcon: androidx.compose.ui.graphics.vector.ImageVector,
    secondIcon: androidx.compose.ui.graphics.vector.ImageVector
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        listOf(Triple(firstLabel, firstValue, firstIcon), Triple(secondLabel, secondValue, secondIcon)).forEach { (label, value, icon) ->
            Card(
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = BubblesDesign.surface)
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    Surface(shape = RoundedCornerShape(11.dp), color = BubblesDesign.teal.copy(alpha = .10f)) {
                        Icon(icon, contentDescription = null, tint = BubblesDesign.teal, modifier = Modifier.padding(8.dp).size(19.dp))
                    }
                    Text(value, color = BubblesDesign.ink, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, maxLines = 1)
                    Text(label, color = BubblesDesign.muted, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable private fun Metric(label:String,value:String) { Surface(color=Color.White.copy(.13f),shape=RoundedCornerShape(14.dp)) { Column(Modifier.padding(10.dp)) { Text(value,color=Color.White,fontWeight=FontWeight.Bold,style=MaterialTheme.typography.titleLarge);Text(label,color=Color.White.copy(.8f),style=MaterialTheme.typography.labelSmall) } } }
@Composable private fun MetricCard(label:String,value:String) { Card(shape=RoundedCornerShape(18.dp)) { Row(Modifier.fillMaxWidth().padding(18.dp),verticalAlignment=Alignment.CenterVertically) { Text(label,Modifier.weight(1f),color=Color.Gray);Text(value,color=Navy,style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold) } } }
@Composable private fun NumberField(label:String,value:String,onChange:(String)->Unit) { OutlinedTextField(value,onChange,label={Text(label)},keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),modifier=Modifier.fillMaxWidth(),singleLine=true) }
@Composable private fun TodoRow(todo:Todo,onToggle:()->Unit,onDelete:()->Unit) { Card(shape=RoundedCornerShape(16.dp)) { Row(Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=4.dp),verticalAlignment=Alignment.CenterVertically) { Checkbox(todo.done,{onToggle()});Text(todo.title,Modifier.weight(1f),color=if(todo.done) Color.Gray else Navy);IconButton(onClick=onDelete){Icon(Icons.Default.Delete,null,tint=Color.Gray)} } } }
@Composable private fun EventRow(event:BusinessEvent) { Card(shape=RoundedCornerShape(16.dp)) { Column(Modifier.padding(14.dp)) { Text(event.title,fontWeight=FontWeight.Bold,color=Navy);Text(dateFmt.format(Date(event.startsAt)),color=Teal);if(event.details.isNotBlank()) Text(event.details,color=Color.Gray) } } }
private fun formatDuration(seconds:Long):String { val h=seconds/3600;val m=(seconds%3600)/60;val s=seconds%60;return "%02d:%02d:%02d".format(h,m,s) }
private fun parseDateTime(date:String,time:String):Long? = runCatching { SimpleDateFormat("yyyy-MM-dd HH:mm",Locale.US).apply{isLenient=false}.parse("$date $time")!!.time }.getOrNull()

private fun greetingForNow(): String = when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) { in 5..11 -> "Good morning"; in 12..16 -> "Good afternoon"; else -> "Good evening" }

@Composable private fun MaterialConsumptionFields(
    materials: List<MaterialStock>,
    values: Map<String, String>,
    onValueChange: (String, String) -> Unit
) {
    materials.forEach { material ->
        val balance = material.opening + material.received - material.used - material.damaged
        NumberField("${material.name} used (available: $balance)", values[material.name] ?: "0") {
            onValueChange(material.name, it)
        }
    }
}
