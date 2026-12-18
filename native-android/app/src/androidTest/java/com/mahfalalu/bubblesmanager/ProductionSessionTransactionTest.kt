package com.mahfalalu.bubblesmanager

import android.content.Context
import androidx.room.Room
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
