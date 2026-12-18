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
    val stockBalances: Map<String, Int>,
    val lowStockMaterials: List<String> = emptyList()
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
        stockBalances = materials.associate { it.name to (it.opening + it.received - it.used - it.damaged) },
        lowStockMaterials = materials.filter { it.minimumStock > 0 && (it.opening + it.received - it.used - it.damaged) <= it.minimumStock }.map { it.name }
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
    insights.lowStockMaterials.filter { (insights.stockBalances[it] ?: 0) > 0 }.forEach { name ->
        add("$name is at or below its manager-set reorder level. Plan replenishment before the next production run.")
    }
    if (insights.targetAchievementPercent != null && insights.targetAchievementPercent < 100.0) {
        add("Daily target is %.1f%% complete. %.0f good bottles remain to reach it.".format(
            insights.targetAchievementPercent,
            ((insights.targetBottles ?: 0) - insights.goodBottlesToday).coerceAtLeast(0).toDouble()
        ))
    }
    if (isEmpty()) add("No immediate warning from the available records. Keep production and stock records up to date.")
}

/**
 * A conservative, explainable next-day forecast. Holt's linear exponential smoothing is
 * used only after a useful history exists; shorter histories use a seven-calendar-day
 * baseline. Forecasts are estimates, never recorded production facts.
 */
data class ProductionForecast(
    val expectedGoodBottles: Int?,
    val method: String,
    val confidencePercent: Int?,
    val historyDays: Int,
    val productionDays: Int,
    val explanation: String
)

fun forecastNextProductionDay(
    productions: List<Production>,
    nowMillis: Long = System.currentTimeMillis()
): ProductionForecast {
    val today = Calendar.getInstance().apply {
        timeInMillis = nowMillis
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }
    val start = (today.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -27) }
    val daily = (0 until 28).map { offset ->
        val day = (start.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, offset) }
        val dayStart = day.timeInMillis
        day.add(Calendar.DAY_OF_YEAR, 1)
        val dayEnd = day.timeInMillis
        productions.asSequence()
            .filter { it.date >= dayStart && it.date < dayEnd }
            .sumOf { (it.bottles - it.damaged).coerceAtLeast(0) }
            .toDouble()
    }
    val activeDays = daily.count { it > 0.0 }
    if (activeDays < 7) {
        return ProductionForecast(
            expectedGoodBottles = null,
            method = "Building production history",
            confidencePercent = null,
            historyDays = 28,
            productionDays = activeDays,
            explanation = "At least 7 days with recorded production are needed before a useful forecast can be shown."
        )
    }

    // For a short history, avoid fitting a trend to too few observations.
    if (activeDays < 10) {
        val recentSevenDayAverage = daily.takeLast(7).average()
        return ProductionForecast(
            expectedGoodBottles = recentSevenDayAverage.toInt().coerceAtLeast(0),
            method = "7-day baseline average",
            confidencePercent = 35,
            historyDays = 28,
            productionDays = activeDays,
            explanation = "Early estimate from the last seven calendar days; accuracy may be low."
        )
    }

    // Holt's additive linear trend: level and trend are updated one observation at a time.
    val alpha = 0.45
    val beta = 0.20
    var level = daily.first()
    var trend = daily.take(7).zipWithNext().map { (a, b) -> b - a }.average()
    val errors = mutableListOf<Double>()
    for (index in 1 until daily.size) {
        val actual = daily[index]
        val predicted = level + trend
        if (index >= 7) errors += kotlin.math.abs(actual - predicted)
        val previousLevel = level
        level = alpha * actual + (1.0 - alpha) * (level + trend)
        trend = beta * (level - previousLevel) + (1.0 - beta) * trend
    }
    val forecast = (level + trend).coerceAtLeast(0.0)
    val meanLevel = daily.average().coerceAtLeast(1.0)
    val meanAbsoluteError = if (errors.isEmpty()) meanLevel else errors.average()
    val confidence = (90.0 - (meanAbsoluteError / meanLevel * 100.0)).toInt().coerceIn(35, 90)

    return ProductionForecast(
        expectedGoodBottles = forecast.toInt(),
        method = "Holt trend smoothing",
        confidencePercent = confidence,
        historyDays = 28,
        productionDays = activeDays,
        explanation = "Uses the latest 28 calendar days of recorded good bottles. Confidence is a rough historical-fit indicator, not a guarantee."
    )
}

data class ProductionQualityAlert(
    val bottleSize: String,
    val currentDamageRatePercent: Double,
    val historicalMedianPercent: Double,
    val message: String
)

/**
 * Robust outlier check on the latest production record for a bottle size.
 * Requires at least 8 prior comparable records and 50 bottles in the latest record
 * to avoid reacting to tiny samples. It flags for review; it does not diagnose a cause.
 */
fun detectProductionQualityAlert(productions: List<Production>): ProductionQualityAlert? {
    val latest = productions.maxByOrNull { it.date } ?: return null
    if (latest.bottles < 50) return null
    val history = productions.asSequence()
        .filter { it.size.equals(latest.size, ignoreCase = true) && it.id != latest.id && it.date < latest.date }
        .sortedByDescending { it.date }
        .take(20)
        .toList()
    if (history.size < 8) return null

    fun damageRate(row: Production): Double =
        row.damaged.coerceIn(0, row.bottles.coerceAtLeast(0)) * 100.0 / row.bottles.coerceAtLeast(1)

    val rates = history.map(::damageRate).sorted()
    fun median(values: List<Double>): Double =
        if (values.size % 2 == 0) (values[values.size / 2 - 1] + values[values.size / 2]) / 2.0
        else values[values.size / 2]

    val baseline = median(rates)
    val deviations = rates.map { kotlin.math.abs(it - baseline) }.sorted()
    val mad = median(deviations)
    val current = damageRate(latest)
    val threshold = baseline + maxOf(2.0, mad * 3.0, baseline * 0.75)
    if (current <= threshold) return null

    return ProductionQualityAlert(
        bottleSize = latest.size,
        currentDamageRatePercent = current,
        historicalMedianPercent = baseline,
        message = "Recent ${latest.size} production has a ${"%.1f".format(current)}% damage rate, above its historical baseline of ${"%.1f".format(baseline)}%. Review the recorded causes and equipment before the next run."
    )
}
/** Estimated material runway from recorded consumption movements, not a stock guarantee. */
data class MaterialRunway(val materialName: String, val unit: String, val currentBalance: Int, val averageDailyUsage: Double, val estimatedDaysRemaining: Double, val usageEvents: Int)

/** Uses negative usage/consumption movements only; opening, received, damage and waste are excluded. */
fun estimateMaterialRunway(materials: List<MaterialStock>, movements: List<MaterialMovement>, nowMillis: Long = System.currentTimeMillis()): List<MaterialRunway> {
    val today = Calendar.getInstance().apply { timeInMillis = nowMillis; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
    val start = (today.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -27) }.timeInMillis
    val end = (today.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, 1) }.timeInMillis
    return materials.mapNotNull { material ->
        val usage = movements.filter { movement ->
            movement.materialName.equals(material.name, ignoreCase = true) && movement.quantityDelta < 0 &&
                (movement.movementType.contains("consumption", true) || movement.movementType.contains("usage", true)) &&
                movement.createdAt >= start && movement.createdAt < end
        }
        val usageDays = usage.map { movement -> Calendar.getInstance().apply { timeInMillis = movement.createdAt; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis }.distinct().size
        if (usage.size < 3 || usageDays < 2) return@mapNotNull null
        val dailyAverage = usage.sumOf { -it.quantityDelta }.toDouble() / 28.0
        if (dailyAverage <= 0.0) return@mapNotNull null
        val balance = (material.opening + material.received - material.used - material.damaged).coerceAtLeast(0)
        MaterialRunway(material.name, material.unit, balance, dailyAverage, balance / dailyAverage, usage.size)
    }.sortedBy { it.estimatedDaysRemaining }
}

/** Material efficiency uses only consumption/waste movements linked to active production rows. */
data class MaterialEfficiency(
    val materialName: String, val consumed: Int, val recordedWaste: Int,
    val goodBottles: Int, val usagePerGoodBottle: Double?, val wasteSharePercent: Double?
)

fun calculateMaterialEfficiency(productions: List<Production>, movements: List<MaterialMovement>): List<MaterialEfficiency> {
    val active = productions.filter { it.deletedAt == null }.associateBy { it.id }
    return movements.filter { it.productionId != null && it.productionId in active }
        .groupBy { it.materialName.lowercase() }.mapNotNull { (_, rows) ->
            val good = rows.mapNotNull { it.productionId?.let(active::get) }.distinctBy { it.id }
                .sumOf { (it.bottles - it.damaged).coerceAtLeast(0) }
            val consumed = rows.filter { it.quantityDelta < 0 && (it.movementType.contains("consumption", true) || it.movementType.contains("usage", true)) }.sumOf { -it.quantityDelta }
            val waste = rows.filter { it.quantityDelta < 0 && (it.movementType.contains("waste", true) || it.movementType.contains("damage", true)) }.sumOf { -it.quantityDelta }
            if (consumed == 0 && waste == 0) return@mapNotNull null
            MaterialEfficiency(rows.first().materialName, consumed, waste, good,
                if (good == 0) null else consumed.toDouble() / good,
                if (consumed + waste == 0) null else waste * 100.0 / (consumed + waste))
        }.sortedByDescending { it.recordedWaste }
}

/** Session gaps are observable gaps between records, not proof of machine downtime. */
data class ThroughputAnalysis(
    val goodBottles: Int, val recordedRunMinutes: Long, val bottlesPerRunHour: Double?,
    val sessionCount: Int, val averageSessionMinutes: Double,
    val observedGapMinutes: Long, val longestObservedGapMinutes: Long
)

fun analyzeThroughput(productions: List<Production>): ThroughputAnalysis {
    val rows = productions.filter { it.deletedAt == null }.sortedBy { it.date }
    val good = rows.sumOf { (it.bottles - it.damaged).coerceAtLeast(0) }
    val runMinutes = rows.sumOf { it.durationMinutes.coerceAtLeast(0L) }
    val gaps = rows.zipWithNext().mapNotNull { (a, b) ->
        (((b.date - a.date) / 60_000L) - a.durationMinutes.coerceAtLeast(0L)).takeIf { it > 0L }
    }
    return ThroughputAnalysis(good, runMinutes, if (runMinutes == 0L) null else good * 60.0 / runMinutes,
        rows.size, if (rows.isEmpty()) 0.0 else runMinutes.toDouble() / rows.size,
        gaps.sum(), gaps.maxOrNull() ?: 0L)
}

data class ReplenishmentRecommendation(
    val materialName: String, val currentBalance: Int, val averageDailyUsage: Double,
    val estimatedDaysRemaining: Double, val suggestedOrderQuantity: Int,
    val reorderWithinDays: Int, val reason: String
)

/** Lead-time plus safety-stock recommendation; never changes inventory or places an order. */
fun recommendMaterialReplenishment(
    materials: List<MaterialStock>, movements: List<MaterialMovement>,
    leadTimeDays: Int = 7, safetyDays: Int = 7,
    nowMillis: Long = System.currentTimeMillis()
): List<ReplenishmentRecommendation> {
    val runway = estimateMaterialRunway(materials, movements, nowMillis).associateBy { it.materialName.lowercase() }
    return materials.mapNotNull { material ->
        val usage = runway[material.name.lowercase()] ?: return@mapNotNull null
        val lead = leadTimeDays.coerceAtLeast(0)
        val safety = safetyDays.coerceAtLeast(0)
        val desired = kotlin.math.ceil(usage.averageDailyUsage * (lead + safety)).toInt()
        val order = (desired - usage.currentBalance).coerceAtLeast(0)
        if (order == 0 && usage.estimatedDaysRemaining > lead) return@mapNotNull null
        ReplenishmentRecommendation(material.name, usage.currentBalance, usage.averageDailyUsage,
            usage.estimatedDaysRemaining, order, lead,
            "Based on recorded 28-day usage, $lead-day lead time and $safety safety days. Manager approval required.")
    }.sortedBy { it.estimatedDaysRemaining }
}
