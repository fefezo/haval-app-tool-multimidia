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
import br.com.redesurftank.havalshisuku.utils.ShizukuUtils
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

    /** Idempotente: chamado no boot do ServiceManager e a cada re-inicialização. */
    fun start(context: Context) {
        if (started) {
            refresh()
            return
        }
        val ctx = context.applicationContext
        appContext = ctx
        listenerComponent = ComponentName(ctx, CarMediaListenerService::class.java)
        sessionManager = ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
        if (sessionManager == null) {
            Log.e(TAG, "MediaSessionManager indisponível neste sistema")
            return
        }
        started = true
        Log.w(TAG, "Iniciando leitura de mídia do cluster")

        // A habilitação do listener pode bloquear (settings/Shizuku) — nunca no main.
        Thread({
            val enabled = ensureNotificationAccess(ctx)
            if (!enabled) {
                statusOverride = "no_access"
                Log.e(TAG, "Sem acesso a notificações; a tela de mídia ficará indisponível")
            }
            handler.post { registerSessionListener() }
        }, "car-media-init").start()
    }

    /** Tenta (re)ler as sessões — usado ao abrir a tela e quando o listener conecta. */
    fun refresh() {
        if (!started) return
        handler.post { registerSessionListener() }
    }

    private fun registerSessionListener() {
        val manager = sessionManager ?: return
        val component = listenerComponent ?: return
        if (!isNotificationAccessEnabled()) {
            if (statusOverride == null) {
                statusOverride = "no_access"
                publish(force = true)
            }
            return
        }
        statusOverride = null
        try {
            if (!listenerRegistered) {
                manager.addOnActiveSessionsChangedListener(sessionsListener, component, handler)
                listenerRegistered = true
            }
            bindBestController(manager.getActiveSessions(component))
        } catch (t: Throwable) {
            Log.e(TAG, "Falha ao ler as sessões de mídia", t)
            statusOverride = "no_access"
            publish(force = true)
        }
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
        val snapshot = buildSnapshot(includeArt)
        if (!force && snapshot == lastSnapshot) return
        lastSnapshot = snapshot
        ServiceManager.getInstance()
            .dispatchServiceManagerEvent(ServiceManagerEventType.MEDIA_STATUS_CHANGED, snapshot)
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
        try {
            controller?.transportControls?.skipToNext()
        } catch (t: Throwable) {
            Log.w(TAG, "Falha ao avançar a faixa", t)
        }
    }

    fun previous() {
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

        Log.w(TAG, "Acesso a notificações desligado — habilitando listener de mídia")
        val flat = component.flattenToString()
        val current = readEnabledListeners(context)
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

        val enabled = isNotificationAccessEnabled()
        if (enabled) {
            try {
                NotificationListenerService.requestRebind(component)
            } catch (t: Throwable) {
                Log.w(TAG, "requestRebind falhou", t)
            }
        }
        Log.w(TAG, "Acesso a notificações habilitado=$enabled")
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
