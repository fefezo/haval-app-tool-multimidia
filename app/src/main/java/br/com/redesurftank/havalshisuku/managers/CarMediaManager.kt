package br.com.redesurftank.havalshisuku.managers

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.util.Base64
import android.util.Log
import br.com.redesurftank.havalshisuku.models.ServiceManagerEventType
import br.com.redesurftank.havalshisuku.services.CarMediaListenerService
import br.com.redesurftank.havalshisuku.services.CarPlayNowPlayingMonitor
import br.com.redesurftank.havalshisuku.services.CarPlayNowPlayingUpdate
import br.com.redesurftank.havalshisuku.utils.ShizukuUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.ByteArrayOutputStream

/**
 * Ponte entre o cluster e a sessão de mídia do sistema (CarPlay, Bluetooth ou
 * qualquer app que publique uma MediaSession).
 *
 * O Android só entrega as sessões para um NotificationListenerService habilitado
 * (ou para apps com MEDIA_CONTENT_CONTROL). O app declara [CarMediaListenerService]
 * e, como o root já é usado no resto do projeto, habilita o acesso via settings
 * quando ainda não estiver concedido — sem pedir nada na tela.
 *
 * O widget do cluster é alimentado por [ServiceManagerEventType.MEDIA_STATUS_CHANGED]
 * (snapshot) e [ServiceManagerEventType.MEDIA_FOCUS_CHANGED] (qual botão está focado).
 */
object CarMediaManager {

    private const val TAG = "CarMediaManager"
    private const val ENABLED_LISTENERS = "enabled_notification_listeners"
    private const val ART_MAX_PX = 300
    private const val ART_QUALITY = 85

    private val handler = Handler(Looper.getMainLooper())

    private var appContext: Context? = null
    private var sessionManager: MediaSessionManager? = null
    private var listenerComponent: ComponentName? = null
    private var controller: MediaController? = null
    private var controllerCallback: MediaController.Callback? = null
    private var listenerRegistered = false
    private var started = false
    private var lastSnapshot: Snapshot? = null
    private var grantRetryInFlight = false
    private var accessRetryCount = 0
    private var rootMode = false

    // Fonte real do CarPlay neste head unit: o serviço do próprio app com.ts.carplay.
    // (O MediaSession/MediaCenter não expõem a metadata do CarPlay para terceiros.)
    private var carPlayMonitor: CarPlayNowPlayingMonitor? = null
    @Suppress("unused")
    private var carPlayScope: CoroutineScope? = null
    private var carPlayActive = false
    private var carPlayPlaying = false
    private var lastCarPlaySnapshot: Snapshot? = null
    private var lastCarPlayLogKey: String? = null

    private var lastArtKey: String? = null
    private var lastArt: String? = null

    @Volatile
    private var statusOverride: String? = null

    /**
     * @param status null = tudo certo; "no_access" = acesso a notificações negado;
     *               "no_session" = nenhum player ativo.
     */
    data class Snapshot(
        val status: String?,
        val title: String?,
        val artist: String?,
        val album: String?,
        val playlist: String?,
        val art: String?,
        val playing: Boolean
    )

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { sessions ->
        bindBestController(sessions.orEmpty())
    }

    /**
     * No carro, o sistema removeu nosso componente de
     * `enabled_notification_listeners` minutos depois do boot. O watchdog
     * reafirma a concessão e relê as sessões a cada 30 s; também destrava o
     * limite de retries quando o usuário abre a tela Mídia.
     */
    private val accessWatchdog = object : Runnable {
        override fun run() {
            if (!started) return
            accessRetryCount = 0
            registerSessionListener()
            handler.postDelayed(this, 30_000L)
        }
    }

    /**
     * Quando o backend é root, não há callback confiável de mudança de faixa em
     * todas as sessões; relê a metadata a cada 5 s. Também refaz o getSessions
     * se a sessão atual morreu.
     */
    private val rootPoll = object : Runnable {
        override fun run() {
            if (!started) return
            if (rootMode) {
                val context = appContext
                val current = controller
                if (context != null) {
                    if (current == null || current.playbackState == null) {
                        tryRootBackend(context)
                    } else {
                        publish()
                    }
                }
            }
            handler.postDelayed(this, 5_000L)
        }
    }

    /** Idempotente: chamado no boot do ServiceManager e a cada re-inicialização. */
    fun start(context: Context) {
        if (started) {
            refresh()
            return
        }
        val ctx = context.applicationContext
        appContext = ctx
        listenerComponent = ComponentName(ctx, CarMediaListenerService::class.java)

        // Fonte do CarPlay: serviço do com.ts.carplay (não depende de MediaSession).
        if (carPlayMonitor == null) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
            carPlayScope = scope
            carPlayMonitor = CarPlayNowPlayingMonitor(ctx, scope) { update ->
                handleCarPlayUpdate(update)
            }.also { it.start() }
            Log.w(TAG, "Monitor do CarPlay (com.ts.carplay) iniciado")
        }

        sessionManager = ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
        if (sessionManager == null) {
            Log.e(TAG, "MediaSessionManager indisponível neste sistema")
            return
        }
        started = true
        Log.w(TAG, "Iniciando leitura de mídia do cluster")
        handler.postDelayed(accessWatchdog, 30_000L)
        handler.postDelayed(rootPoll, 5_000L)

        // A habilitação do listener pode bloquear (settings/Shizuku) — nunca no main.
        // No boot a central pode ainda não aceitar a escrita; tenta de novo com backoff.
        Thread({
            var enabled = ensureNotificationAccess(ctx)
            var waitMs = 10_000L
            var attempt = 0
            while (!enabled && attempt < 3) {
                Thread.sleep(waitMs)
                attempt++
                enabled = ensureNotificationAccess(ctx)
                waitMs = (waitMs * 2).coerceAtMost(60_000L)
            }
            if (!enabled) {
                Log.e(TAG, "Ainda sem acesso a notificações após as tentativas de boot")
            }
            // Mesmo se a nossa leitura do setting falhar, tenta falar com o
            // MediaSessionManager: pode estar concedido de fato.
            handler.post { registerSessionListener() }
        }, "car-media-init").start()
    }

    /** Tenta (re)ler as sessões — usado ao abrir a tela e quando o listener conecta. */
    fun refresh() {
        if (!started) return
        // Ao abrir a tela, recomeça o orçamento de retries: o sistema pode ter
        // removido o componente do setting desde a última tentativa.
        accessRetryCount = 0
        handler.post { registerSessionListener() }
    }

    /**
     * Tenta falar com o MediaSessionManager ANTES de confiar na nossa leitura de
     * `enabled_notification_listeners`. Em algumas centrais a leitura do setting
     * falha ou usa outro formato, mas o acesso está concedido — nesse caso a
     * checagem antiga marcava "no_access" sem nunca tentar.
     */
    private fun registerSessionListener() {
        val manager = sessionManager ?: return
        val component = listenerComponent ?: return
        val context = appContext ?: return
        try {
            if (!listenerRegistered) {
                manager.addOnActiveSessionsChangedListener(sessionsListener, component, handler)
                listenerRegistered = true
            }
            val sessions = manager.getActiveSessions(component)
            statusOverride = null
            accessRetryCount = 0
            rootMode = false
            Log.w(TAG, "Acesso às sessões de mídia OK. enabled_notification_listeners=${readEnabledListenersDirect(context).take(300)}")
            bindBestController(sessions)
        } catch (t: SecurityException) {
            Log.w(TAG, "MediaSessionManager sem acesso. enabled_notification_listeners=${readEnabledListenersDirect(context).take(300)}", t)
            // A central não vincula NotificationListenerService; tenta via root.
            if (tryRootBackend(context)) return
            statusOverride = "no_access"
            publish(force = true)
            scheduleAccessRetry()
        } catch (t: Throwable) {
            Log.e(TAG, "Falha ao ler as sessões de mídia", t)
            if (tryRootBackend(context)) return
            statusOverride = "no_access"
            publish(force = true)
            scheduleAccessRetry()
        }
    }

    /**
     * Backend alternativo (Android 9 GWM): obtém os controllers via Shizuku/root.
     * @return true se o media_session respondeu (mesmo que não haja sessão).
     */
    private fun tryRootBackend(context: Context): Boolean {
        val controllers = RootMediaSessionBridge.getControllers(context) ?: return false
        statusOverride = null
        accessRetryCount = 0
        rootMode = true
        if (controllers.isEmpty()) {
            Log.w(TAG, "Root: acesso ok, nenhuma sessão ativa")
            bindController(null)
            return true
        }
        Log.w(TAG, "Usando MediaSession via root: ${controllers.size} sessão(ões)")
        bindBestController(controllers)
        return true
    }

    /** Reforça o acesso em background e, se conseguiu, relê as sessões. */
    private fun scheduleAccessRetry() {
        if (grantRetryInFlight || accessRetryCount >= 4) return
        val context = appContext ?: return
        grantRetryInFlight = true
        Thread({
            val ok = ensureNotificationAccess(context)
            handler.post {
                grantRetryInFlight = false
                if (ok) {
                    accessRetryCount++
                    registerSessionListener()
                }
            }
        }, "car-media-grant").start()
    }

    private fun bindBestController(sessions: List<MediaController>) {
        if (sessions.isEmpty()) {
            Log.w(TAG, "Nenhuma sessão de mídia ativa")
            bindController(null)
            return
        }
        // Diagnóstico no logcat (WARN aparece no log do carro): qual player está ativo.
        Log.w(TAG, "Sessões: " + sessions.joinToString { c ->
            "${c.packageName}[${c.playbackState?.state}] \"${c.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)}\""
        })

        val best = sessions.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: sessions.firstOrNull {
                !it.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).isNullOrBlank()
            }
            ?: sessions.first()
        bindController(best)
    }

    private fun bindController(next: MediaController?) {
        if (controller?.sessionToken == next?.sessionToken) {
            publish(force = true)
            return
        }
        controllerCallback?.let { callback ->
            try {
                controller?.unregisterCallback(callback)
            } catch (t: Throwable) {
                Log.w(TAG, "unregisterCallback falhou", t)
            }
        }
        controllerCallback = null
        controller = next

        if (next != null) {
            Log.w(TAG, "Player selecionado: ${next.packageName}")
            val callback = object : MediaController.Callback() {
                override fun onMetadataChanged(metadata: MediaMetadata?) {
                    publish(includeArt = true)
                }

                override fun onPlaybackStateChanged(state: PlaybackState?) {
                    publish()
                }

                override fun onQueueChanged(queue: MutableList<MediaSession.QueueItem>?) {
                    publish()
                }

                override fun onSessionDestroyed() {
                    bindController(null)
                }
            }
            try {
                next.registerCallback(callback, handler)
                controllerCallback = callback
            } catch (t: Throwable) {
                Log.w(TAG, "registerCallback falhou", t)
            }
        }
        publish(includeArt = true, force = true)
    }

    /** Envia o snapshot atual ao widget do cluster. */
    fun publish(includeArt: Boolean = false, force: Boolean = false) {
        if (!started) return
        if (carPlayActive) {
            lastCarPlaySnapshot?.let { dispatchSnapshot(it, force) }
            return
        }
        dispatchSnapshot(buildSnapshot(includeArt), force)
    }

    private fun dispatchSnapshot(snapshot: Snapshot, force: Boolean) {
        if (!force && snapshot == lastSnapshot) return
        lastSnapshot = snapshot
        ServiceManager.getInstance()
            .dispatchServiceManagerEvent(ServiceManagerEventType.MEDIA_STATUS_CHANGED, snapshot)
    }

    /**
     * Atualização do CarPlay vinda do [CarPlayNowPlayingMonitor]. Ela tem
     * prioridade sobre o MediaSession: o CarPlay deste head unit não publica
     * uma sessão de mídia acessível, então a metadata vem do com.ts.carplay.
     */
    private fun handleCarPlayUpdate(update: CarPlayNowPlayingUpdate) {
        if (update.clear) {
            carPlayActive = false
            carPlayPlaying = false
            lastCarPlaySnapshot = null
            Log.w(TAG, "CarPlay: now playing limpo")
            dispatchSnapshot(
                Snapshot("no_session", null, null, null, null, null, false),
                force = true
            )
            return
        }
        carPlayActive = true
        carPlayPlaying = update.isPlaying
        val snapshot = Snapshot(
            status = null,
            title = update.title?.takeIf { it.isNotBlank() },
            artist = update.artist?.takeIf { it.isNotBlank() },
            album = null,
            playlist = null,
            art = update.artwork?.let { encodeArt(it) },
            playing = update.isPlaying
        )
        lastCarPlaySnapshot = snapshot
        val logKey = "${snapshot.title}|${snapshot.artist}|${snapshot.art != null}|${snapshot.playing}"
        if (logKey != lastCarPlayLogKey) {
            lastCarPlayLogKey = logKey
            Log.w(
                TAG,
                "CarPlay update: title=${snapshot.title} artist=${snapshot.artist} " +
                    "art=${snapshot.art != null} playing=${snapshot.playing}"
            )
        }
        dispatchSnapshot(snapshot, force = false)
    }

    private fun buildSnapshot(includeArt: Boolean): Snapshot {
        val player = controller
            ?: return Snapshot(statusOverride ?: "no_session", null, null, null, null, null, false)

        val metadata = player.metadata
        val title = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() }
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)?.takeIf { it.isNotBlank() }
        val artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)?.takeIf { it.isNotBlank() }
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)?.takeIf { it.isNotBlank() }
        val album = metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM)?.takeIf { it.isNotBlank() }
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION)?.takeIf { it.isNotBlank() }

        // Nome da playlist: a fila nem sempre é publicada (CarPlay costuma, BT nem sempre).
        val playlist = try {
            player.queueTitle?.toString()?.takeIf { it.isNotBlank() }
        } catch (t: Throwable) {
            null
        }

        val playing = player.playbackState?.state == PlaybackState.STATE_PLAYING

        val bitmap = metadata?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)

        // Sessão vazia (ex.: a sessão residual do com.android.bluetooth sem
        // metadata nem estado): não mostrar "Sem título".
        if (title == null && artist == null && bitmap == null &&
            player.playbackState == null
        ) {
            return Snapshot("no_session", null, null, null, null, null, false)
        }

        // A capa só é recomprimida quando a faixa/arte muda; play/pause reusa o base64.
        val artKey = listOf(
            title,
            album,
            metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION),
            bitmap?.width,
            bitmap?.height,
            bitmap?.let { System.identityHashCode(it) }
        ).joinToString("|")
        if (includeArt || artKey != lastArtKey) {
            lastArt = encodeArt(bitmap)
            lastArtKey = artKey
        }

        return Snapshot(null, title, artist, album, playlist, lastArt, playing)
    }

    /** Reduz a capa para no máximo 300 px e devolve um data URI JPEG. */
    private fun encodeArt(bitmap: Bitmap?): String? {
        if (bitmap == null || bitmap.width <= 0 || bitmap.height <= 0) return null
        return try {
            val scale = minOf(
                ART_MAX_PX.toFloat() / bitmap.width,
                ART_MAX_PX.toFloat() / bitmap.height,
                1f
            )
            val scaled = if (scale < 1f) {
                Bitmap.createScaledBitmap(
                    bitmap,
                    (bitmap.width * scale).toInt().coerceAtLeast(1),
                    (bitmap.height * scale).toInt().coerceAtLeast(1),
                    true
                )
            } else {
                bitmap
            }
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, ART_QUALITY, out)
            if (scaled !== bitmap) scaled.recycle()
            "data:image/jpeg;base64," +
                Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } catch (t: Throwable) {
            Log.w(TAG, "Falha ao converter a capa", t)
            null
        }
    }

    fun togglePlayPause() {
        if (carPlayActive) {
            val monitor = carPlayMonitor
            if (monitor != null && monitor.playPause(carPlayPlaying)) return
        }
        val player = controller ?: return
        try {
            if (player.playbackState?.state == PlaybackState.STATE_PLAYING) {
                player.transportControls.pause()
            } else {
                player.transportControls.play()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Falha ao alternar play/pause", t)
        }
    }

    fun next() {
        if (carPlayActive) {
            val monitor = carPlayMonitor
            if (monitor != null && monitor.next()) return
        }
        try {
            controller?.transportControls?.skipToNext()
        } catch (t: Throwable) {
            Log.w(TAG, "Falha ao avançar a faixa", t)
        }
    }

    fun previous() {
        if (carPlayActive) {
            val monitor = carPlayMonitor
            if (monitor != null && monitor.previous()) return
        }
        try {
            controller?.transportControls?.skipToPrevious()
        } catch (t: Throwable) {
            Log.w(TAG, "Falha ao voltar a faixa", t)
        }
    }

    // ------------------------------------------------------------------ acesso

    private fun ensureNotificationAccess(context: Context): Boolean {
        val component = listenerComponent ?: return false
        if (isNotificationAccessEnabled()) return true

        val flat = component.flattenToString()
        val current = readEnabledListeners(context)
        Log.w(TAG, "Acesso a notificações desligado — habilitando. listener=$flat atual=${current.take(300)}")
        val newValue = when {
            current.isBlank() || current == "null" -> flat
            current.split(':').contains(flat) -> current
            else -> "$current:$flat"
        }

        var written = false
        try {
            // Se o app já tem WRITE_SECURE_SETTINGS, não precisa de root.
            written = Settings.Secure.putString(
                context.contentResolver, ENABLED_LISTENERS, newValue
            )
        } catch (t: Throwable) {
            Log.w(TAG, "Escrita direta do setting falhou; usando Shizuku", t)
        }
        if (!written || !isNotificationAccessEnabled()) {
            try {
                ShizukuUtils.runCommandAndGetOutput(
                    arrayOf("settings", "put", "secure", ENABLED_LISTENERS, newValue)
                )
            } catch (t: Throwable) {
                Log.e(TAG, "Falha ao habilitar via Shizuku", t)
            }
        }

        // O Settings provider pode propagar com atraso; confere por até ~1s.
        var enabled = isNotificationAccessEnabled()
        var checks = 0
        while (!enabled && checks < 6) {
            Thread.sleep(150)
            checks++
            enabled = isNotificationAccessEnabled()
        }
        if (enabled) {
            try {
                NotificationListenerService.requestRebind(component)
            } catch (t: Throwable) {
                Log.w(TAG, "requestRebind falhou", t)
            }
        }
        Log.w(TAG, "Acesso a notificações habilitado=$enabled (checks=$checks, atual=${readEnabledListeners(context).take(300)})")
        return enabled
    }

    private fun isNotificationAccessEnabled(): Boolean {
        val context = appContext ?: return false
        val component = listenerComponent ?: return false
        return readEnabledListeners(context).split(':').any { raw ->
            val parsed = ComponentName.unflattenFromString(raw.trim())
            parsed != null &&
                parsed.packageName == component.packageName &&
                parsed.className == component.className
        }
    }

    /** Leitura direta, sem Shizuku — segura em qualquer thread (só para logs). */
    private fun readEnabledListenersDirect(context: Context): String {
        return try {
            Settings.Secure.getString(context.contentResolver, ENABLED_LISTENERS) ?: ""
        } catch (t: Throwable) {
            ""
        }
    }

    private fun readEnabledListeners(context: Context): String {
        val direct = try {
            Settings.Secure.getString(context.contentResolver, ENABLED_LISTENERS)
        } catch (t: Throwable) {
            null
        }
        if (!direct.isNullOrBlank()) return direct
        return try {
            ShizukuUtils.runCommandAndGetOutput(
                arrayOf("settings", "get", "secure", ENABLED_LISTENERS)
            )
        } catch (t: Throwable) {
            ""
        }.trim()
    }
}
