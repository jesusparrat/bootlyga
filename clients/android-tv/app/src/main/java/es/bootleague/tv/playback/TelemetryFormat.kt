package es.bootleague.tv.playback

import es.bootleague.tv.domain.SessionTelemetry
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Formatea telemetría del motor sin exponer estados internos en crudo.
 * Equivalente a apps/web/src/format-telemetry.ts.
 */
object TelemetryFormat {
    fun formatEngineStatus(status: String?, progress: Double? = null): String? {
        if (status.isNullOrBlank()) return null
        val normalized = status.trim().lowercase(Locale.ROOT)
        if (normalized.isEmpty() || normalized == "idle") return null
        return when {
            normalized == "check" -> "Comprobando fuente"
            normalized == "prebuf" -> {
                if (progress != null && progress > 0.0) {
                    "Preparando señal ${progress.roundToInt()} %"
                } else {
                    "Preparando señal"
                }
            }
            normalized == "dl" -> "Recibiendo señal"
            normalized == "buf" -> "Esperando buffer"
            normalized == "wait" -> "Esperando velocidad suficiente"
            normalized == "err" ||
                normalized.startsWith("err ") ||
                normalized.startsWith("err:") ||
                normalized.startsWith("err;") -> "Error del motor"
            else -> null
        }
    }

    fun format(telemetry: SessionTelemetry?): String {
        if (telemetry == null) return ""
        val parts = mutableListOf<String>()
        formatEngineStatus(telemetry.status, telemetry.progress)?.let { statusLabel ->
            parts += statusLabel
        }
        telemetry.peers?.let { peers ->
            parts += if (peers == 1) "1 par" else "$peers pares"
        }
        telemetry.speedDown?.let { speed ->
            if (speed > 0.0) parts += "${speed.toInt()} KB/s"
        }
        return parts.joinToString(separator = " · ")
    }
}