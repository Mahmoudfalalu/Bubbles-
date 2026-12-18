package com.mahfalalu.bubblesmanager

import java.util.Calendar

/**
 * Derived production KPIs. These values are calculated from saved production rows;
 * they are not persisted, so correcting a source record automatically refreshes insights.
 */
data class ProductionInsights(
    val totalBottles: Int,
    val goodBottles: Int,
    val damagedBottles: Int,
    val damageRatePercent: Double,
    val totalDurationMinutes: Long,
    val bottlesPerHour: Double?,
    val averageBottlesPerRecord: Double,
    val recordsToday: Int,
    val goodBottlesToday: Int,
    val recordsThisWeek: Int,
    val goodBottlesThisWeek: Int,
    val recordsThisMonth: Int,
    val goodBottlesThisMonth: Int,
    val targetBottles: Int?,
    val targetAchievementPercent: Double?,
    val stockBalances: Map<String, Int>
)

fun calculateProductionInsights(
    productions: List<Production>,
    materials: List<MaterialStock>,
    dailyTarget: Int? = null,
    nowMillis: Long = System.currentTimeMillis()
): ProductionInsights {
    val todayStart = Calendar.getInstance().apply {
        timeInMillis = nowMillis
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    val weekStart = Calendar.getInstance().apply {
        timeInMillis = todayStart
        set(Calendar.DAY_OF_WEEK, firstDayOfWeek)
    }.timeInMillis
    val monthStart = Calendar.getInstance().apply {
        timeInMillis = todayStart
        set(Calendar.DAY_OF_MONTH, 1)
    }.timeInMillis

    val total = productions.sumOf { it.bottles.coerceAtLeast(0) }
    val damaged = productions.sumOf { it.damaged.coerceIn(0, it.bottles.coerceAtLeast(0)) }
    val good = (total - damaged).coerceAtLeast(0)
    val duration = productions.sumOf { it.durationMinutes.coerceAtLeast(0L) }
    val today = productions.filter { it.date >= todayStart }
    val week = productions.filter { it.date >= weekStart }
    val month = productions.filter { it.date >= monthStart }

    return ProductionInsights(
        totalBottles = total,
        goodBottles = good,
        damagedBottles = damaged,
        damageRatePercent = if (total == 0) 0.0 else damaged * 100.0 / total,
        totalDurationMinutes = duration,
        bottlesPerHour = if (duration <= 0) null else good * 60.0 / duration,
        averageBottlesPerRecord = if (productions.isEmpty()) 0.0 else total.toDouble() / productions.size,
        recordsToday = today.size,
        goodBottlesToday = today.sumOf { (it.bottles - it.damaged).coerceAtLeast(0) },
        recordsThisWeek = week.size,
        goodBottlesThisWeek = week.sumOf { (it.bottles - it.damaged).coerceAtLeast(0) },
        recordsThisMonth = month.size,
        goodBottlesThisMonth = month.sumOf { (it.bottles - it.damaged).coerceAtLeast(0) },
        targetBottles = dailyTarget?.takeIf { it > 0 },
        targetAchievementPercent = dailyTarget?.takeIf { it > 0 }?.let {
            today.sumOf { row -> (row.bottles - row.damaged).coerceAtLeast(0) } * 100.0 / it
        },
        stockBalances = materials.associate { it.name to (it.opening + it.received - it.used - it.damaged) }
    )
}

/** Human-readable prompts are deliberately conservative and only use recorded facts. */
fun productionDecisionPrompts(insights: ProductionInsights): List<String> = buildList {
    if (insights.totalBottles > 0 && insights.damageRatePercent >= 2.0) {
        add("Review today's damaged-product causes: the recorded damage rate is %.1f%%.".format(insights.damageRatePercent))
    }
    insights.stockBalances.filterValues { it <= 0 }.keys.forEach {
        add("$it has no recorded balance. Verify stock before the next production run.")
    }
    if (insights.targetAchievementPercent != null && insights.targetAchievementPercent < 100.0) {
        add("Daily target is %.1f%% complete. %.0f good bottles remain to reach it.".format(
            insights.targetAchievementPercent,
            ((insights.targetBottles ?: 0) - insights.goodBottlesToday).coerceAtLeast(0).toDouble()
        ))
    }
    if (isEmpty()) add("No immediate warning from the available records. Keep production and stock records up to date.")
}
