package es.bootleague.tv.playback

import es.bootleague.tv.domain.SessionTelemetry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class TelemetryFormatTest {
    @Test
    fun nullTelemetryReturnsEmptyStringWithoutInventingData() {
        assertEquals("", TelemetryFormat.format(null))
    }

    @Test
    fun prebufWithAndWithoutProgress() {
        assertEquals(
            "Preparando señal 43 % · 3 pares",
            TelemetryFormat.format(SessionTelemetry(status = "prebuf", peers = 3, progress = 42.9)),
        )
        assertEquals(
            "Preparando señal",
            TelemetryFormat.format(SessionTelemetry(status = "prebuf", progress = 0.0)),
        )
        assertEquals(
            "Preparando señal",
            TelemetryFormat.format(SessionTelemetry(status = "prebuf", progress = null)),
        )
    }

    @Test
    fun dlWithSingularPeerAndSpeed() {
        assertEquals(
            "Recibiendo señal · 1 par · 850 KB/s",
            TelemetryFormat.format(SessionTelemetry(status = "dl", peers = 1, speedDown = 850.4)),
        )
    }

    @Test
    fun zeroSpeedIsOmitted() {
        assertEquals(
            "Recibiendo señal · 5 pares",
            TelemetryFormat.format(SessionTelemetry(status = "dl", peers = 5, speedDown = 0.0)),
        )
    }

    @Test
    fun idleIsOmittedAndNeverLeaked() {
        assertNull(TelemetryFormat.formatEngineStatus("idle"))
        assertNull(TelemetryFormat.formatEngineStatus("  IDLE  "))
        val formatted = TelemetryFormat.format(SessionTelemetry(status = "idle", peers = 2))
        assertEquals("2 pares", formatted)
        assertFalse(formatted.contains("idle", ignoreCase = true))
    }

    @Test
    fun checkBufWaitAndErrorVariantsAreTranslatedCleanly() {
        assertEquals("Comprobando fuente", TelemetryFormat.formatEngineStatus("check"))
        assertEquals("Comprobando fuente", TelemetryFormat.formatEngineStatus("  CHECK  "))
        assertEquals("Esperando buffer", TelemetryFormat.formatEngineStatus("buf"))
        assertEquals("Esperando velocidad suficiente", TelemetryFormat.formatEngineStatus("wait"))
        assertEquals("Error del motor", TelemetryFormat.formatEngineStatus("err"))
        assertEquals("Error del motor", TelemetryFormat.formatEngineStatus("err: timeout"))
        assertEquals("Error del motor", TelemetryFormat.formatEngineStatus("err detalle interno"))
        assertEquals("Error del motor", TelemetryFormat.formatEngineStatus("err;503"))

        val errFormatted = TelemetryFormat.format(SessionTelemetry(status = "err: timeout", peers = 0))
        assertEquals("Error del motor · 0 pares", errFormatted)
        assertFalse(errFormatted.contains("timeout", ignoreCase = true))
    }

    @Test
    fun unknownInternalStatusIsOmittedCompletely() {
        assertNull(TelemetryFormat.formatEngineStatus("raw_engine_state_42"))
        val formatted = TelemetryFormat.format(
            SessionTelemetry(status = "raw_engine_state_42", peers = 4, speedDown = 320.0),
        )
        assertEquals("4 pares · 320 KB/s", formatted)
        assertFalse(formatted.contains("raw_engine_state_42"))
    }
}
