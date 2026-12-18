package com.mahfalalu.bubblesmanager

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProductionSessionTransactionTest {
    private lateinit var db: BubblesDb
    private lateinit var dao: BusinessDao

    @Before
    fun createDatabase() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, BubblesDb::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.dao()
    }

    @After
    fun closeDatabase() {
        db.close()
    }

    @Test
    fun migration9To10CreatesPrimaryKeyReceiptTableWithoutChangingExistingData() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(null)
                .callback(object : SupportSQLiteOpenHelper.Callback(9) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) = Unit
                    override fun onUpgrade(
                        db: androidx.sqlite.db.SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int
                    ) = Unit
                })
                .build()
        )

        try {
            val legacyDb = helper.writableDatabase
            legacyDb.execSQL("CREATE TABLE legacy_probe (id INTEGER PRIMARY KEY NOT NULL, value TEXT NOT NULL)")
            legacyDb.execSQL("INSERT INTO legacy_probe (id, value) VALUES (7, 'preserved')")

            BubblesDb.MIGRATION_9_10.migrate(legacyDb)
            // The migration is deliberately idempotent.
            BubblesDb.MIGRATION_9_10.migrate(legacyDb)

            legacyDb.query("PRAGMA table_info(production_session_receipts)").use { cursor ->
                val columns = mutableMapOf<String, Pair<Int, Int>>()
                while (cursor.moveToNext()) {
                    columns[cursor.getString(cursor.getColumnIndexOrThrow("name"))] =
                        cursor.getInt(cursor.getColumnIndexOrThrow("notnull")) to
                            cursor.getInt(cursor.getColumnIndexOrThrow("pk"))
                }
                assertEquals(1 to 1, columns["sessionToken"])
                assertEquals(1 to 0, columns["productionId"])
            }
            legacyDb.query("SELECT value FROM legacy_probe WHERE id = 7").use { cursor ->
                check(cursor.moveToFirst())
                assertEquals("preserved", cursor.getString(0))
            }
            legacyDb.execSQL(
                "INSERT INTO production_session_receipts (sessionToken, productionId) VALUES ('migration-check', 42)"
            )
            legacyDb.query(
                "SELECT productionId FROM production_session_receipts WHERE sessionToken = 'migration-check'"
            ).use { cursor ->
                check(cursor.moveToFirst())
                assertEquals(42L, cursor.getLong(0))
            }
        } finally {
            helper.close()
        }
    }

    @Test
    fun retryingCommittedSessionDoesNotDuplicateProductionOrStock() = runBlocking {
        val token = "session-test-token"
        val production = Production(
            date = 1_800_000_000_000L,
            size = "500ml",
            bottles = 100,
            damaged = 5,
            durationMinutes = 30
        )
        val material = MaterialStock(name = "Bottles", opening = 1000, used = 100)
        val movement = MaterialMovement(
            materialName = "Bottles",
            quantityDelta = -100,
            movementType = "PRODUCTION",
            note = "Production session"
        )
        val finishedStock = InventoryEntry(
            bottleSize = "500ml",
            quantity = 95,
            kind = "PRODUCTION",
            memo = "Production session",
            createdAt = production.date
        )

        val firstId = dao.recordProductionSessionOnce(
            token, production, listOf(material), listOf(movement), finishedStock
        )
        val retryId = dao.recordProductionSessionOnce(
            token, production, listOf(material), listOf(movement), finishedStock
        )

        assertEquals(firstId, retryId)
        assertEquals(1, countRows("production"))
        assertEquals(1, countRows("inventory"))
        assertEquals(1, countRows("material_movements"))
        assertEquals(1, countRows("production_session_receipts"))
        assertEquals(firstId, dao.productionReceipt(token)?.productionId)
        assertEquals(firstId, dao.materialMovementsForProduction(firstId).single().productionId)
    }

    @Test
    fun blankSessionTokenIsRejectedBeforeAnyDatabaseWrites() = runBlocking {
        val production = Production(
            date = 1_800_000_000_000L,
            size = "500ml",
            bottles = 10,
            damaged = 0,
            durationMinutes = 1
        )

        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                dao.recordProductionSessionOnce(
                    " ",
                    production,
                    emptyList(),
                    emptyList(),
                    InventoryEntry(
                        bottleSize = "500ml",
                        quantity = 10,
                        kind = "PRODUCTION",
                        memo = "Test",
                        createdAt = production.date
                    )
                )
            }
        }
        assertEquals(0, countRows("production"))
        assertEquals(0, countRows("inventory"))
        assertEquals(0, countRows("production_session_receipts"))
    }

    private fun countRows(table: String): Int {
        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table").use { cursor ->
            check(cursor.moveToFirst())
            return cursor.getInt(0)
        }
    }
}
