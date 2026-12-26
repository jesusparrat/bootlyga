package es.bootleague.tv.domain

import kotlin.math.roundToInt

enum class HealthTier {
    Ok,
    Warn,
    Idle,
    Bad,
}

enum class SignalSegment {
    Ok,
    Fail,
    Unchecked,
}

data class SourceHealthBadge(
    val label: String,
    val tier: HealthTier,
)

/**
 * Formatea la salud real de una fuente sin inventar porcentajes.
 * Si el motor no ha contestado nunca (checks == 0), se indica "Sin datos".
 * Incluye la barra de señal de 8 segmentos igual que apps/web/src/agenda-helpers.ts.
 */
object SourceHealthLabel {
    const val SEGMENT_COUNT = 8

    fun format(health: SourceHealth?): SourceHealthBadge {
        if (health == null || health.checks <= 0) {
            return SourceHealthBadge(label = "Sin datos", tier = HealthTier.Idle)
        }
        val ok = health.ok.coerceIn(0, health.checks)
        val checks = health.checks
        val tier = when {
            ok == checks -> HealthTier.Ok
            ok == 0 -> HealthTier.Bad
            else -> HealthTier.Warn
        }
        return SourceHealthBadge(label = "$ok/$checks ok", tier = tier)
    }

    fun aggregateChannelHealth(sources: List<Source>): SourceHealth {
        val totalChecks = sources.sumOf { it.health.checks.coerceAtLeast(0) }
        val totalOk = sources.sumOf { it.health.ok.coerceIn(0, it.health.checks.coerceAtLeast(0)) }
        return SourceHealth(checks = totalChecks, ok = totalOk)
    }

    fun formatChannelSummary(sources: List<Source>): SourceHealthBadge {
        val aggregated = aggregateChannelHealth(sources)
        if (aggregated.checks <= 0) {
            return SourceHealthBadge(label = "Sin datos", tier = HealthTier.Idle)
        }
        return format(aggregated)
    }

    /**
     * Calcula 8 segmentos honestos: solo ilumina checks reales (1/1 pinta 1 segmento, no 8).
     * Con más de 8 checks, escala proporcionalmente con round(ok / checks * 8).
     */
    fun signalBarSegments(health: SourceHealth?): List<SignalSegment> {
        val checks = (health?.checks ?: 0).coerceAtLeast(0)
        val ok = (health?.ok ?: 0).coerceIn(0, checks)
        if (checks <= SEGMENT_COUNT) {
            return List(SEGMENT_COUNT) { index ->
                when {
                    index < ok -> SignalSegment.Ok
                    index < checks -> SignalSegment.Fail
                    else -> SignalSegment.Unchecked
                }
            }
        }
        val okCount = ((ok.toDouble() / checks.toDouble()) * SEGMENT_COUNT)
            .roundToInt()
            .coerceIn(0, SEGMENT_COUNT)
        return List(SEGMENT_COUNT) { index ->
            if (index < okCount) SignalSegment.Ok else SignalSegment.Fail
        }
    }
}
