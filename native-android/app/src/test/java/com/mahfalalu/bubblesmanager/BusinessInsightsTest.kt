package com.mahfalalu.bubblesmanager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class BusinessInsightsTest {
    @Test fun materialEfficiencyUsesOnlyProductionLinkedConsumption() {
        val production = Production(id=7, date=1_000L, size="50cl", bottles=120, damaged=5, durationMinutes=60)
        val movements = listOf(
            MaterialMovement(materialName="Caps", quantityDelta=-120, movementType="consumption", productionId=7),
            MaterialMovement(materialName="Caps", quantityDelta=-8, movementType="waste", productionId=7),
            MaterialMovement(materialName="Caps", quantityDelta=-50, movementType="consumption", productionId=null)
        )
        val result = calculateMaterialEfficiency(listOf(production), movements).single()
        assertEquals(120, result.consumed)
        assertEquals(8, result.recordedWaste)
        assertEquals(115, result.goodBottles)
        assertEquals(120.0 / 115.0, result.usagePerGoodBottle!!, 0.0001)
    }

    @Test fun throughputHandlesMissingDurationWithoutDivisionByZero() {
        val rows = listOf(Production(id=1, date=1_000L, size="50cl", bottles=50, damaged=2, durationMinutes=0))
        val result = analyzeThroughput(rows)
        assertEquals(48, result.goodBottles)
        assertNull(result.bottlesPerRunHour)
        assertEquals(1, result.sessionCount)
    }

    @Test fun replenishmentRequiresReliableUsageHistory() {
        val stock = MaterialStock(name="Caps", opening=2, received=0, used=0, unit="pcs")
        val movements = listOf(
            MaterialMovement(materialName="Caps", quantityDelta=-10, movementType="consumption", createdAt=10_000L),
            MaterialMovement(materialName="Caps", quantityDelta=-10, movementType="consumption", createdAt=86_410_000L),
            MaterialMovement(materialName="Caps", quantityDelta=-10, movementType="consumption", createdAt=172_810_000L)
        )
        val recommendations = recommendMaterialReplenishment(listOf(stock), movements, leadTimeDays=7, safetyDays=7, nowMillis=172_820_000L)
        assertEquals(1, recommendations.size)\n        assertEquals(13, recommendations.single().suggestedOrderQuantity)
    }

    @Test fun productionForecastDoesNotInventAnEstimateFromSparseHistory() {
        val rows = listOf(Production(id=1, date=1_000L, size="50cl", bottles=100, damaged=0, durationMinutes=30))
        val result = forecastNextProductionDay(rows, nowMillis=2_000L)
        assertNull(result.expectedGoodBottles)
        assertEquals("Building production history", result.method)
    }
}
