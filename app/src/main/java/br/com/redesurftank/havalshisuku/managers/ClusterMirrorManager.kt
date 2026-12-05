package br.com.redesurftank.havalshisuku.managers

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.Surface
import android.view.TextureView
import br.com.redesurftank.App
import br.com.redesurftank.havalshisuku.MirrorPermissionActivity
import br.com.redesurftank.havalshisuku.models.SharedPreferencesKeys
import java.lang.ref.WeakReference

/**
 * Espelha o display principal (CarPlay/Waze) no painel de instrumentos.
 *
 * O cluster é um display secundário atendido pelo Presentation do
 * [br.com.redesurftank.havalshisuku.projectors.InstrumentProjector2]. O
 * MediaProjection cria um VirtualDisplay que copia o Display 0 para a
 * SurfaceTexture de um TextureView em tela cheia nesse Presentation.
 *
 * Nada sai do aparelho: os frames são apenas compostos no cluster. O
 * consentimento do MediaProjection vale por sessão; depois de reiniciar a
 * central o usuário precisa autorizar de novo pelo botão das configurações ou
 * pela ação do volante.
 */
object ClusterMirrorManager {
    private const val TAG = "ClusterMirror"
    private val mainHandler = Handler(Looper.getMainLooper())

    private var viewRef: WeakReference<TextureView>? = null
    @Volatile
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var surface: Surface? = null
    private var surfaceTexture: SurfaceTexture? = null
    private var captureWidth = 0
    private var captureHeight = 0
    private var captureDensity = 0
    private var firstFramePending = false

    @Volatile
    private var active = false

    @Volatile
    private var screenOn = true

    val isProjectionAuthorized: Boolean
        get() = projection != null

    val isActive: Boolean
        get() = active

    private fun prefs() = App.getDeviceProtectedContext()
        .getSharedPreferences("haval_prefs", Context.MODE_PRIVATE)

    private fun isMirrorEnabled(): Boolean =
        prefs().getBoolean(SharedPreferencesKeys.ENABLE_CLUSTER_MIRROR.key, false)

    /**
     * Chamado pelo InstrumentProjector2 quando o Presentation do cluster cria o
     * TextureView (ou o recria). Pode ser chamado antes de existir autorização.
     */
    @JvmStatic
    fun attachView(view: TextureView) {
        mainHandler.post {
            val current = viewRef?.get()
            if (current === view) return@post
            // O Presentation pode ser recriado; qualquer Surface antiga deixa
            // de ser válida. Encerra o VirtualDisplay antes de trocar a view.
            if (current != null) {
                current.surfaceTextureListener = null
                current.alpha = 0f
            }
            stopVirtualDisplay()
            viewRef = WeakReference(view)
            view.alpha = 0f
            view.addOnLayoutChangeListener { changed, _, _, _, _, _, _, _, _ ->
                if (viewRef?.get() === changed) applyTransform(changed as TextureView)
            }
            view.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(
                    texture: SurfaceTexture,
                    width: Int,
                    height: Int
                ) {
                    if (viewRef?.get() !== view) return
                    applyTransform(view)
                    onTextureAvailable(view, texture)
                }

                override fun onSurfaceTextureSizeChanged(
                    texture: SurfaceTexture,
                    width: Int,
                    height: Int
                ) {
                    if (viewRef?.get() !== view) return
                    applyTransform(view)
                }

                override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                    if (viewRef?.get() === view) stopVirtualDisplay()
                    // A SurfaceTexture pertence ao framework; deixe-o liberar.
                    return true
                }

                override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {
                    if (viewRef?.get() !== view) return
                    if (firstFramePending) {
                        firstFramePending = false
                        active = true
                        view.alpha = 1f
                        Log.w(TAG, "Primeiro frame do espelhamento no cluster")
                    }
                }
            }
            if (view.isAvailable) {
                onTextureAvailable(view, view.surfaceTexture)
            }
        }
    }

    /** Reaplica o recorte depois que o TextureView muda de tamanho (mapa central/tela cheia). */
    @JvmStatic
    fun refreshTransform(view: TextureView) {
        mainHandler.post {
            if (viewRef?.get() === view) applyTransform(view)
        }
    }

    @JvmStatic
    fun detachView(view: TextureView?) {
        if (view == null) return
        mainHandler.post {
            if (viewRef?.get() !== view) return@post
            viewRef = null
            view.surfaceTextureListener = null
            stopVirtualDisplay()
            view.alpha = 0f
        }
    }

    /**
     * Recebe o resultado do diálogo de consentimento do Android. O Intent de
     * resultado só pode ser usado uma vez; guardamos o MediaProjection (que é
     * válido enquanto o processo viver).
     */
    @JvmStatic
    fun onProjectionResult(resultCode: Int, data: Intent?) {
        if (resultCode != Activity.RESULT_OK || data == null) {
            Log.w(TAG, "Captura de tela não autorizada (resultCode=$resultCode)")
            prefs().edit()
                .putBoolean(SharedPreferencesKeys.ENABLE_CLUSTER_MIRROR.key, false)
                .apply()
            refreshSystemApps()
            return
        }
        val context = App.getContext()
        val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE)
            as? MediaProjectionManager
        if (manager == null) {
            Log.e(TAG, "MediaProjectionManager indisponível")
            return
        }
        mainHandler.post {
            // Uma nova autorização substitui a antiga; o callback da antiga não
            // pode derrubar a nova por engano (ver identity check abaixo).
            val old = projection
            projection = null
            stopVirtualDisplay()
            try {
                old?.stop()
            } catch (t: Throwable) {
                Log.w(TAG, "Falha ao encerrar captura antiga", t)
            }

            val newProjection = try {
                manager.getMediaProjection(resultCode, data)
            } catch (t: Throwable) {
                Log.e(TAG, "getMediaProjection falhou", t)
                null
            }
            if (newProjection == null) {
                Log.e(TAG, "MediaProjection não criado")
                return@post
            }
            projection = newProjection
            newProjection.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    mainHandler.post {
                        if (projection !== newProjection) return@post
                        Log.w(TAG, "MediaProjection encerrado pelo sistema/usuário")
                        projection = null
                        stopVirtualDisplay()
                    }
                }
            }, mainHandler)

            val display = (context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)
                ?.getDisplay(Display.DEFAULT_DISPLAY)
            val metrics = DisplayMetrics()
            display?.getRealMetrics(metrics)
            captureWidth = metrics.widthPixels.takeIf { it > 0 } ?: 1920
            captureHeight = metrics.heightPixels.takeIf { it > 0 } ?: 720
            captureDensity = metrics.densityDpi.takeIf { it > 0 } ?: 160
            Log.w(
                TAG,
                "Captura autorizada ${captureWidth}x$captureHeight @${captureDensity}dpi"
            )
            // A preferência é ligada por quem pediu a captura. Se o usuário
            // desligou o espelhamento enquanto o diálogo estava aberto, não
            // reativamos a captura por trás dele; o token fica guardado para
            // quando ele ligar de novo.
            if (!isMirrorEnabled()) {
                Log.w(TAG, "Captura autorizada, mas o espelhamento está desligado")
                return@post
            }
            val view = viewRef?.get()
            if (view != null && view.isAvailable) {
                startVirtualDisplay(view)
            }
        }
    }

    /** Encerra a captura e desliga a preferência. */
    @JvmStatic
    fun stopCapture() {
        prefs().edit()
            .putBoolean(SharedPreferencesKeys.ENABLE_CLUSTER_MIRROR.key, false)
            .apply()
        refreshSystemApps()
        mainHandler.post {
            stopVirtualDisplay()
            val current = projection
            projection = null
            if (current != null) {
                try {
                    current.stop()
                } catch (t: Throwable) {
                    Log.w(TAG, "Falha ao parar MediaProjection", t)
                }
            }
        }
    }

    /**
     * Ação do volante: alterna a visibilidade sem pedir a captura de novo
     * quando o token já está autorizado. Sem token, abre a Activity de
     * consentimento.
     */
    @JvmStatic
    fun toggleFromBackground() {
        val prefs = prefs()
        val enabled = prefs.getBoolean(SharedPreferencesKeys.ENABLE_CLUSTER_MIRROR.key, false)
        if (enabled) {
            if (isProjectionAuthorized) {
                prefs.edit()
                    .putBoolean(SharedPreferencesKeys.ENABLE_CLUSTER_MIRROR.key, false)
                    .apply()
                refreshSystemApps()
                Log.w(TAG, "Espelhamento ocultado pelo volante")
                return
            }
            // Preferência ligada de um boot anterior, sem token nesta sessão:
            // pedir a autorização em vez de simplesmente apagar a preferência.
            launchPermissionActivity()
            return
        }
        prefs.edit()
            .putBoolean(SharedPreferencesKeys.ENABLE_CLUSTER_MIRROR.key, true)
            .apply()
        refreshSystemApps()
        if (isProjectionAuthorized) {
            Log.w(TAG, "Espelhamento exibido pelo volante")
            return
        }
        launchPermissionActivity()
    }

    private fun refreshSystemApps() {
        try {
            ServiceManager.getInstance().ensureSystemApps()
        } catch (t: Throwable) {
            Log.w(TAG, "Não foi possível ajustar o multidisplay nativo", t)
        }
    }

    private fun launchPermissionActivity() {
        val context = App.getContext()
        try {
            context.startActivity(
                Intent(context, MirrorPermissionActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            )
        } catch (t: Throwable) {
            Log.e(TAG, "Não foi possível abrir a autorização de captura", t)
        }
    }

    /**
     * O ProjectorManager avisa quando o painel principal liga/desliga. Parar o
     * VirtualDisplay com a tela desligada evita decodificar/copiar frames à toa;
     * o token do MediaProjection continua válido para religar quando o carro
     * voltar.
     */
    @JvmStatic
    fun setScreenOn(on: Boolean) {
        mainHandler.post {
            if (screenOn == on) return@post
            screenOn = on
            if (!on) {
                stopVirtualDisplay()
                return@post
            }
            val view = viewRef?.get()
            if (view != null && view.isAvailable && isMirrorEnabled() && projection != null) {
                startVirtualDisplay(view)
            }
        }
    }

    private fun onTextureAvailable(view: TextureView, texture: SurfaceTexture?) {
        if (texture == null) return
        if (viewRef?.get() !== view) return
        if (!screenOn) {
            view.alpha = 0f
            return
        }
        if (!isMirrorEnabled()) {
            view.alpha = 0f
            return
        }
        if (projection == null) {
            view.alpha = 0f
            return
        }
        if (virtualDisplay == null) startVirtualDisplay(view)
    }

    private fun startVirtualDisplay(view: TextureView) {
        if (!screenOn) return
        val texture = view.surfaceTexture ?: return
        val currentProjection = projection ?: return
        stopVirtualDisplay()
        try {
            texture.setDefaultBufferSize(captureWidth, captureHeight)
            val newSurface = Surface(texture)
            surface = newSurface
            surfaceTexture = texture
            firstFramePending = true
            active = false
            view.alpha = 0f
            virtualDisplay = currentProjection.createVirtualDisplay(
                "ImpulseClusterMirror",
                captureWidth,
                captureHeight,
                captureDensity,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                newSurface,
                null,
                null
            )
            applyTransform(view)
            Log.w(TAG, "VirtualDisplay iniciado ${captureWidth}x$captureHeight")
        } catch (t: Throwable) {
            Log.e(TAG, "Falha ao iniciar VirtualDisplay", t)
            stopVirtualDisplay()
        }
    }

    private fun stopVirtualDisplay() {
        firstFramePending = false
        active = false
        virtualDisplay?.let {
            try {
                it.release()
            } catch (_: Throwable) {
            }
        }
        virtualDisplay = null
        surface?.let {
            try {
                it.release()
            } catch (_: Throwable) {
            }
        }
        surface = null
        surfaceTexture = null
        viewRef?.get()?.alpha = 0f
    }

    /**
     * O TextureView estica o buffer para o tamanho da view. A matriz desfaz
     * esse esticamento e aplica um center-crop para preencher a tela do cluster
     * sem distorcer quando a proporção do Display 0 difere da do painel.
     */
    private fun applyTransform(view: TextureView) {
        val viewWidth = view.width
        val viewHeight = view.height
        if (viewWidth <= 0 || viewHeight <= 0 || captureWidth <= 0 || captureHeight <= 0) return
        val crop = maxOf(
            viewWidth.toFloat() / captureWidth,
            viewHeight.toFloat() / captureHeight
        )
        val matrix = Matrix()
        matrix.setScale(
            captureWidth * crop / viewWidth,
            captureHeight * crop / viewHeight,
            viewWidth / 2f,
            viewHeight / 2f
        )
        view.setTransform(matrix)
    }
}
