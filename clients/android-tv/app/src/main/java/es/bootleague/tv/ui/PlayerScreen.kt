package es.bootleague.tv.ui

import android.os.SystemClock
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.ui.PlayerView
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import es.bootleague.tv.ActivePlayback
import es.bootleague.tv.AppViewModel
import es.bootleague.tv.domain.HealthTier
import es.bootleague.tv.domain.SessionTelemetry
import es.bootleague.tv.domain.Source
import es.bootleague.tv.domain.SourceHealthLabel
import es.bootleague.tv.gateway.GatewayClient
import es.bootleague.tv.gateway.GatewayException
import es.bootleague.tv.playback.BootLeagueLoadErrorHandlingPolicy
import es.bootleague.tv.playback.PlayerBackAction
import es.bootleague.tv.playback.PlayerHudState
import es.bootleague.tv.playback.PlayerHudStateMachine
import es.bootleague.tv.playback.StatPoll
import es.bootleague.tv.playback.TelemetryFormat
import es.bootleague.tv.runSuspendCatchingSuspend
import es.bootleague.tv.ui.components.BootLeagueMark
import es.bootleague.tv.ui.components.TvButton
import es.bootleague.tv.ui.components.TvButtonVariant
import es.bootleague.tv.ui.components.TvChip
import es.bootleague.tv.ui.components.TvShape
import es.bootleague.tv.ui.components.rememberReducedMotion
import es.bootleague.tv.ui.theme.BootLeagueThemeTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

@OptIn(ExperimentalTvMaterial3Api::class, UnstableApi::class)
@Composable
fun PlayerScreen(
    client: GatewayClient,
    appViewModel: AppViewModel,
    active: ActivePlayback,
    onClose: () -> Unit,
    onSourceChanged: (ActivePlayback) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val palette = BootLeagueThemeTokens.palette
    val reducedMotion = rememberReducedMotion()
    val currentActive by rememberUpdatedState(active)
    val currentOnSourceChanged by rememberUpdatedState(onSourceChanged)
    val currentOnClose by rememberUpdatedState(onClose)

    val rootFocus = remember { FocusRequester() }
    val hudPrimaryFocus = remember { FocusRequester() }
    val sourcePickerFocus = remember { FocusRequester() }
    val rebufferNextSourceFocus = remember { FocusRequester() }

    var statusMessage by remember { mutableStateOf("El motor está buscando pares.") }
    var telemetry by remember { mutableStateOf<SessionTelemetry?>(null) }
    var stablePolls by remember { mutableIntStateOf(0) }
    var pollPaused by remember { mutableStateOf(false) }
    var sessionId by remember { mutableStateOf<String?>(null) }
    var playbackId by remember { mutableStateOf<String?>(null) }
    var sessionReleasedOnStop by remember { mutableStateOf(false) }
    var startPlaybackJob by remember { mutableStateOf<Job?>(null) }
    var hudState by remember { mutableStateOf(PlayerHudState()) }

    val hasAlternativeSource = active.sources.size > 1 && appViewModel.pickNextAlternativeSource(active) != null

    val httpFactory = remember(client) {
        DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(false)
            .setDefaultRequestProperties(
                mapOf("Authorization" to client.authorizationHeader()),
            )
    }

    val exoPlayer = remember(context) {
        ExoPlayer.Builder(context).build()
    }

    DisposableEffect(exoPlayer, appViewModel) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                statusMessage = "Señal en marcha."
                hudState = PlayerHudStateMachine.onFirstFrame(hudState)
                val playback = currentActive
                appViewModel.reportSourceHealthBestEffort(playback.source.id, ok = true)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                hudState = PlayerHudStateMachine.onBufferingChanged(
                    state = hudState,
                    buffering = playbackState == Player.STATE_BUFFERING,
                    nowMs = SystemClock.elapsedRealtime(),
                )
            }

            override fun onPlayerError(error: PlaybackException) {
                statusMessage = "Error de reproducción."
                hudState = PlayerHudStateMachine.onDpadInteraction(hudState)
                val playback = currentActive
                handlePlaybackFailure(
                    appViewModel = appViewModel,
                    active = playback,
                    failedSourceId = playback.source.id,
                    onSourceChanged = currentOnSourceChanged,
                    onStatus = { statusMessage = it },
                )
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
        }
    }

    // Auto-ocultado del HUD tras iniciar vídeo (nunca se queda atrapado en pantalla)
    LaunchedEffect(
        hudState.autoHideToken,
        hudState.hudVisible,
        hudState.hasRenderedFirstFrame,
        hudState.sourcePickerOpen,
    ) {
        if (PlayerHudStateMachine.shouldAutoHide(hudState)) {
            delay(PlayerHudStateMachine.AUTO_HIDE_MS)
            hudState = PlayerHudStateMachine.onAutoHideTimeout(hudState)
        }
    }

    // Temporizador de 4,5 s para ofrecer "Probar siguiente fuente" en rebuffering prolongado.
    // Se cancela al recuperar, cambiar de fuente, salir o entrar en ON_STOP.
    LaunchedEffect(
        hudState.isBuffering,
        hudState.hasRenderedFirstFrame,
        hudState.rebufferStartedAtMs,
        active.source.id,
        hasAlternativeSource,
    ) {
        val startedAt = hudState.rebufferStartedAtMs
        if (hudState.isBuffering && hudState.hasRenderedFirstFrame && hasAlternativeSource && startedAt != null) {
            delay(PlayerHudStateMachine.NEXT_SOURCE_AFTER_MS)
            hudState = PlayerHudStateMachine.onRebufferElapsed(
                state = hudState,
                nowMs = SystemClock.elapsedRealtime(),
                hasAlternativeSource = hasAlternativeSource,
            )
        }
    }

    // Gestión explícita del foco entre vídeo, HUD, selector de fuentes y botón de rebuffering
    LaunchedEffect(
        hudState.hudVisible,
        hudState.sourcePickerOpen,
        hudState.showNextSourceAction,
        active.source.id,
    ) {
        when {
            hudState.hudVisible && hudState.sourcePickerOpen -> {
                runCatching { sourcePickerFocus.requestFocus() }
            }
            hudState.hudVisible -> {
                runCatching { hudPrimaryFocus.requestFocus() }
            }
            hudState.showNextSourceAction && hasAlternativeSource -> {
                runCatching { rebufferNextSourceFocus.requestFocus() }
            }
            else -> {
                runCatching { rootFocus.requestFocus() }
            }
        }
    }

    suspend fun releaseSessionAsync(clearLocal: Boolean = true) {
        val sid = sessionId
        val pid = playbackId
        if (clearLocal) {
            sessionId = null
            playbackId = null
        }
        if (sid != null && pid != null) {
            withContext(Dispatchers.IO) {
                runSuspendCatchingSuspend { client.releaseViewer(sid, pid) }
            }
        }
    }

    fun releaseSessionFireAndForget() {
        val sid = sessionId
        val pid = playbackId
        sessionId = null
        playbackId = null
        if (sid != null && pid != null) {
            appViewModel.releaseViewerBestEffort(sid, pid)
        }
    }

    fun closePlayerCleanly() {
        hudState = PlayerHudStateMachine.onStopOrExit(hudState)
        scope.launch {
            releaseSessionAsync()
            exoPlayer.stop()
            currentOnClose()
        }
    }

    fun tryNextSourceFromRebuffer() {
        val playback = currentActive
        appViewModel.playerRound.failedSourceIds.add(playback.source.id)
        val next = appViewModel.pickNextAlternativeSource(playback) ?: return
        statusMessage = "Cambiando a otra fuente del canal."
        hudState = PlayerHudStateMachine.onSourcePicked(hudState)
        currentOnSourceChanged(playback.copy(source = next))
    }

    suspend fun startPlayback(source: Source) {
        releaseSessionAsync()
        appViewModel.markAttempt(source.id)
        statusMessage = "El motor está buscando pares."
        telemetry = null
        stablePolls = 0
        sessionReleasedOnStop = false
        hudState = PlayerHudStateMachine.onSourcePicked(hudState)
        val session = withContext(Dispatchers.IO) {
            client.openSession(source.acestreamId)
        }
        sessionId = session.sessionId
        playbackId = session.playbackId
        val manifest = client.resolveManifestUrl(session.manifestUrl)
        val mediaSource = HlsMediaSource.Factory(httpFactory)
            .setLoadErrorHandlingPolicy(BootLeagueLoadErrorHandlingPolicy())
            .createMediaSource(MediaItem.fromUri(manifest))
        exoPlayer.setMediaSource(mediaSource)
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
    }

    suspend fun handleStartPlaybackError(source: Source, error: Exception) {
        if (error is CancellationException) throw error
        statusMessage = when (error) {
            is GatewayException -> error.message ?: "No se ha abierto la sesión."
            else -> "No se ha abierto la sesión."
        }
        hudState = PlayerHudStateMachine.onDpadInteraction(hudState)
        handlePlaybackFailure(
            appViewModel = appViewModel,
            active = currentActive,
            failedSourceId = source.id,
            onSourceChanged = currentOnSourceChanged,
            onStatus = { statusMessage = it },
        )
    }

    LaunchedEffect(active.source.id) {
        val job = coroutineContext[Job]!!
        startPlaybackJob = job
        try {
            startPlayback(active.source)
        } catch (error: GatewayException) {
            handleStartPlaybackError(active.source, error)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            handleStartPlaybackError(active.source, error)
        } finally {
            if (startPlaybackJob === job) {
                startPlaybackJob = null
            }
        }
    }

    LaunchedEffect(sessionId, pollPaused, exoPlayer.playbackState) {
        val sid = sessionId ?: return@LaunchedEffect
        var playingStable = false
        while (isActive && sid == sessionId) {
            if (pollPaused) {
                delay(500)
                continue
            }
            val playing = exoPlayer.playbackState == Player.STATE_READY && exoPlayer.playWhenReady
            val delayMs = StatPoll.intervalMs(playing, stablePolls)
            delay(delayMs)
            val stat = withContext(Dispatchers.IO) {
                runSuspendCatchingSuspend { client.sessionStat(sid).stat }.getOrNull()
            }
            if (stat != null) {
                telemetry = stat
                if (playing && stat.status == "dl") {
                    stablePolls += 1
                    playingStable = true
                } else if (!playingStable) {
                    stablePolls = 0
                }
            }
        }
    }

    DisposableEffect(lifecycleOwner, exoPlayer) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    startPlaybackJob?.cancel()
                    startPlaybackJob = null
                    pollPaused = true
                    hudState = PlayerHudStateMachine.onStopOrExit(hudState)
                    exoPlayer.pause()
                    exoPlayer.playWhenReady = false
                    releaseSessionFireAndForget()
                    sessionReleasedOnStop = true
                }
                Lifecycle.Event.ON_START -> {
                    pollPaused = false
                    if (sessionReleasedOnStop && sessionId == null && playbackId == null) {
                        sessionReleasedOnStop = false
                        startPlaybackJob?.cancel()
                        val source = currentActive.source
                        startPlaybackJob = scope.launch {
                            try {
                                startPlayback(source)
                            } catch (error: GatewayException) {
                                handleStartPlaybackError(source, error)
                            } catch (error: Exception) {
                                if (error is CancellationException) throw error
                                handleStartPlaybackError(source, error)
                            } finally {
                                if (startPlaybackJob === coroutineContext[Job]) {
                                    startPlaybackJob = null
                                }
                            }
                        }
                    } else {
                        sessionReleasedOnStop = false
                        if (sessionId != null) {
                            exoPlayer.playWhenReady = true
                        }
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            hudState = PlayerHudStateMachine.onStopOrExit(hudState)
            exoPlayer.stop()
            releaseSessionFireAndForget()
            exoPlayer.release()
        }
    }

    BackHandler {
        val (next, action) = PlayerHudStateMachine.onBackPressed(hudState)
        hudState = next
        if (action == PlayerBackAction.ExitPlayer) {
            closePlayerCleanly()
        }
    }

    val fadeDuration = if (reducedMotion) 0 else 180
    val telemetryLine = TelemetryFormat.format(telemetry)
    val showRebufferPill = PlayerHudStateMachine.shouldShowRebufferPill(hudState)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(rootFocus)
            .focusable()
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown && event.key != Key.Back) {
                    val isWakeKey = event.key == Key.DirectionCenter ||
                        event.key == Key.DirectionUp ||
                        event.key == Key.DirectionDown ||
                        event.key == Key.DirectionLeft ||
                        event.key == Key.DirectionRight ||
                        event.key == Key.Enter ||
                        event.key == Key.Menu ||
                        event.key == Key.Info
                    if (isWakeKey) {
                        // Si la píldora ofrece "Probar siguiente fuente" con el HUD oculto,
                        // dejar pasar OK/Enter para activar el botón enfocado sin taparlo.
                        val isSelectKey = event.key == Key.DirectionCenter || event.key == Key.Enter
                        if (!hudState.hudVisible && hudState.showNextSourceAction && hasAlternativeSource && isSelectKey) {
                            return@onPreviewKeyEvent false
                        }
                        val wasHidden = !hudState.hudVisible
                        hudState = PlayerHudStateMachine.onDpadInteraction(hudState)
                        // Si el HUD estaba oculto, consumir la pulsación para solo mostrarlo
                        // sin disparar accidentalmente ningún botón del HUD.
                        return@onPreviewKeyEvent wasHidden
                    }
                }
                false
            },
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                PlayerView(ctx).apply {
                    player = exoPlayer
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    useController = false
                }
            },
        )

        // Píldora discreta de rebuffering (mantiene último fotograma, visible con o sin HUD)
        AnimatedVisibility(
            visible = showRebufferPill,
            enter = fadeIn(animationSpec = tween(fadeDuration)),
            exit = fadeOut(animationSpec = tween(fadeDuration)),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(28.dp),
        ) {
            Row(
                modifier = Modifier
                    .clip(TvShape)
                    .background(palette.surface.copy(alpha = 0.92f))
                    .border(1.dp, palette.lineStrong, TvShape)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                BootLeagueMark(
                    palette = palette,
                    barWidth = 3.dp,
                    barGap = 2.dp,
                    shortBarHeight = 8.dp,
                    tallBarHeight = 14.dp,
                )
                Text(
                    text = "Esperando buffer...",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.ink,
                )
                if (hudState.showNextSourceAction && hasAlternativeSource) {
                    TvButton(
                        text = "Probar siguiente fuente",
                        variant = TvButtonVariant.Primary,
                        onClick = { tryNextSourceFromRebuffer() },
                        modifier = Modifier.focusRequester(rebufferNextSourceFocus),
                    )
                }
            }
        }

        // HUD inferior que se oculta solo tras AUTO_HIDE_MS
        AnimatedVisibility(
            visible = hudState.hudVisible,
            enter = fadeIn(animationSpec = tween(fadeDuration)),
            exit = fadeOut(animationSpec = tween(fadeDuration)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 36.dp, vertical = 28.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // Selector de fuentes desplegable (solo si el usuario lo abre)
                if (hudState.sourcePickerOpen && active.sources.size > 1) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(TvShape)
                            .background(palette.surface.copy(alpha = 0.94f))
                            .border(1.dp, palette.lineStrong, TvShape)
                            .padding(horizontal = 18.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Fuentes",
                            style = MaterialTheme.typography.labelLarge,
                            color = palette.ink2,
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        active.sources.forEachIndexed { index, source ->
                            val isSelected = source.id == active.source.id
                            val health = SourceHealthLabel.format(source.health)
                            val labelBase = source.label ?: source.quality ?: "Alt"
                            val chipModifier = if (isSelected || (index == 0 && active.sources.none { it.id == active.source.id })) {
                                Modifier.focusRequester(sourcePickerFocus)
                            } else {
                                Modifier
                            }
                            TvChip(
                                text = "$labelBase · ${health.label}",
                                selected = isSelected,
                                onClick = {
                                    appViewModel.playerRound.reset(manual = true)
                                    appViewModel.playerRound.manualSourcePick = true
                                    hudState = PlayerHudStateMachine.onSourcePicked(hudState)
                                    onSourceChanged(active.copy(source = source))
                                },
                                modifier = chipModifier,
                            )
                        }
                    }
                }

                // Barra principal compacta
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(TvShape)
                        .background(palette.surface.copy(alpha = 0.92f))
                        .border(1.dp, palette.lineStrong, TvShape)
                        .padding(horizontal = 24.dp, vertical = 16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        BootLeagueMark(
                            palette = palette,
                            barWidth = 4.dp,
                            barGap = 2.dp,
                            shortBarHeight = 10.dp,
                            tallBarHeight = 18.dp,
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            val sourceLabel = active.source.label ?: active.source.quality ?: "Fuente"
                            val health = SourceHealthLabel.format(active.source.health)
                            val dotColor = when (health.tier) {
                                HealthTier.Ok -> palette.tierOk
                                HealthTier.Warn -> palette.tierWarn
                                HealthTier.Bad -> palette.tierBad
                                HealthTier.Idle -> palette.tierIdle
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = active.channel.name,
                                    style = MaterialTheme.typography.titleLarge,
                                    color = palette.ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(TvShape)
                                        .background(dotColor),
                                )
                                Text(
                                    text = sourceLabel,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.ink2,
                                )
                            }
                            val detailLine = if (telemetryLine.isNotEmpty()) {
                                "$statusMessage · $telemetryLine"
                            } else {
                                statusMessage
                            }
                            Text(
                                text = detailLine,
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.ink2,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(start = 16.dp),
                    ) {
                        if (active.sources.size > 1) {
                            TvButton(
                                text = if (hudState.sourcePickerOpen) "Cerrar fuentes" else "Fuentes (${active.sources.size})",
                                variant = TvButtonVariant.Secondary,
                                selected = hudState.sourcePickerOpen,
                                onClick = {
                                    hudState = PlayerHudStateMachine.onToggleSourcePicker(hudState)
                                },
                                modifier = Modifier.focusRequester(hudPrimaryFocus),
                            )
                        }
                        TvButton(
                            text = if (hudState.hasRenderedFirstFrame) "Salir" else "Cancelar",
                            variant = TvButtonVariant.Secondary,
                            onClick = { closePlayerCleanly() },
                            modifier = if (active.sources.size <= 1) {
                                Modifier.focusRequester(hudPrimaryFocus)
                            } else {
                                Modifier
                            },
                        )
                    }
                }
            }
        }
    }
}

private fun handlePlaybackFailure(
    appViewModel: AppViewModel,
    active: ActivePlayback,
    failedSourceId: String,
    onSourceChanged: (ActivePlayback) -> Unit,
    onStatus: (String) -> Unit,
) {
    val round = appViewModel.playerRound
    if (round.failoverInFlight) return
    round.failoverInFlight = true
    appViewModel.reportSourceHealthFailureBestEffort(failedSourceId)
    round.failedSourceIds.add(failedSourceId)

    if (round.manualSourcePick) {
        onStatus("El motor no ha entregado vídeo.")
        round.failoverInFlight = false
        return
    }

    val next = appViewModel.pickFailover(active)
    if (next == null) {
        onStatus("Ninguna fuente de este canal ha respondido.")
        round.failoverInFlight = false
        return
    }
    onStatus("Cambiando a otra fuente del canal.")
    round.failoverInFlight = false
    onSourceChanged(active.copy(source = next))
}