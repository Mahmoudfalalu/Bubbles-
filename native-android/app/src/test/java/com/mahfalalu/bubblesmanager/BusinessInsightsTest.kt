package com.mahfalalu.bubblesmanager

import org.junit.Assert.assertEquals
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
        assertEquals(1, recommendations.size)
        assertEquals(13, recommendations.single().suggestedOrderQuantity)
    }

    @Test fun productionForecastDoesNotInventAnEstimateFromSparseHistory() {
        val rows = listOf(Production(id=1, date=1_000L, size="50cl", bottles=100, damaged=0, durationMinutes=30))
        val result = forecastNextProductionDay(rows, nowMillis=2_000L)
        assertNull(result.expectedGoodBottles)
        assertEquals("Building production history", result.method)
    }

    @Test fun throughputAndMaterialEfficiencyIgnoreTrashedProduction() {
        val active = Production(id=1, date=2_000L, size="50cl", bottles=100, damaged=5, durationMinutes=30)
        val trashed = Production(id=2, date=1_000L, size="50cl", bottles=500, damaged=0, durationMinutes=120, deletedAt=3_000L)
        val movements = listOf(
            MaterialMovement(materialName="Caps", quantityDelta=-100, movementType="consumption", productionId=1),
            MaterialMovement(materialName="Caps", quantityDelta=-500, movementType="consumption", productionId=2)
        )

        val throughput = analyzeThroughput(listOf(active, trashed))
        val efficiency = calculateMaterialEfficiency(listOf(active, trashed), movements).single()

        assertEquals(95, throughput.goodBottles)
        assertEquals(30L, throughput.recordedRunMinutes)
        assertEquals(1, throughput.sessionCount)
        assertEquals(100, efficiency.consumed)
        assertEquals(95, efficiency.goodBottles)
    }

    @Test fun emptyProductionInsightsAreSafeAndRejectNonPositiveTargets() {
        val result = calculateProductionInsights(
            productions=emptyList(),
            materials=emptyList(),
            dailyTarget=0,
            nowMillis=1_700_000_000_000L
        )

        assertEquals(0, result.totalBottles)
        assertEquals(0, result.goodBottles)
        assertEquals(0.0, result.damageRatePercent, 0.0)
        assertNull(result.bottlesPerHour)
        assertNull(result.targetBottles)
        assertNull(result.targetAchievementPercent)
        assertEquals(0.0, result.averageBottlesPerRecord, 0.0)
    }

}
