package br.com.redesurftank.havalshisuku.projectors

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Display
import android.view.Gravity
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.isVisible
import br.com.redesurftank.App
import br.com.redesurftank.havalshisuku.R
import br.com.redesurftank.havalshisuku.managers.CarMediaManager
import br.com.redesurftank.havalshisuku.managers.ClusterAlertsManager
import br.com.redesurftank.havalshisuku.managers.ClusterMirrorManager
import br.com.redesurftank.havalshisuku.managers.ServiceManager
import br.com.redesurftank.havalshisuku.models.CarConstants
import br.com.redesurftank.havalshisuku.models.ClusterOverlayMode
import br.com.redesurftank.havalshisuku.models.ServiceManagerEventType
import br.com.redesurftank.havalshisuku.models.SharedPreferencesKeys
import br.com.redesurftank.havalshisuku.models.SteeringWheelAcControlType
import br.com.redesurftank.havalshisuku.models.screens.GraphicsScreen
import br.com.redesurftank.havalshisuku.models.screens.MainMenu
import br.com.redesurftank.havalshisuku.models.screens.RegenScreen
import br.com.redesurftank.havalshisuku.models.screens.Screen
import br.com.redesurftank.havalshisuku.utils.ShizukuUtils
import org.json.JSONObject
import kotlin.math.roundToInt

class InstrumentProjector2(outerContext: Context, display: Display) : BaseProjector(outerContext, display) {
    private val preferences: SharedPreferences = App.getDeviceProtectedContext().getSharedPreferences("haval_prefs", Context.MODE_PRIVATE)
    private var webView: WebView? = null
    private val webViewsLoaded = mutableMapOf<WebView, Boolean>()
    private val pendingJsQueues = mutableMapOf<WebView, MutableList<String>>()
    private lateinit var root: FrameLayout;
    private var webContainer: FrameLayout? = null
    private var mirrorTextureView: TextureView? = null
    private var alertsWebView: WebView? = null
    private val alertsLoaded = mutableMapOf<WebView, Boolean>()
    private val alertsPendingJsQueues = mutableMapOf<WebView, MutableList<String>>()
    private var alertsPulseRunnable: Runnable? = null
    private val alertsUpdateRunnable = Runnable { sendAlertsToWebView() }
    private var overlayView: FrameLayout? = null
    private var overlayWindowManager: WindowManager? = null
    private var overlayType = 0
    private var overlayActive = false

    // v2.3: diagnóstico — linha de saúde periódica (30s) no logcat em Log.w de
    // propósito: o logcat deste head unit FILTRA INFO (só WARN+ é gravado — vimos
    // na prática que os Log.i da v2.2 nunca chegaram ao dump). O HEALTH roda
    // incondicionalmente enquanto o processo viver (não só enquanto isShowing,
    // para detectar também o caso da projeção parada). A Presentation não expõe
    // onDestroy nesta API do projeto, e a instância já é retida pelos listeners
    // globais do ServiceManager de qualquer forma — sem limpeza, sem leak novo.
    private val diagnosticsHandler = Handler(Looper.getMainLooper())
    private val healthLogRunnable = object : Runnable {
        override fun run() {
            try {
                // v2.7: `elapsed` de propósito. Esta linha roda na main thread, num
                // Handler próprio, e é o ÚNICO sinal de vida independente do
                // backgroundHandler do ServiceManager. Com o carro desligado, ela é o
                // que responde se a central continua viva e por quanto tempo — e o
                // relógio monotônico junto permite cruzar com as linhas [SECAGEM],
                // que usam o mesmo relógio.
                Log.w(
                    "InstrumentProjector2",
                    "HEALTH elapsed=${SystemClock.elapsedRealtime()} " +
                        "isShowing=${isShowing} " +
                        "card=${ServiceManager.getInstance().getClusterCardView()} " +
                        "mainScreenOn=${ServiceManager.getInstance().isMainScreenOn} " +
                        "rootVisible=${root.isVisible} circularVisible=${webContainer?.isVisible} " +
                        "webView=${if (webView == null) "null" else "alive"} loaded=${webViewsLoaded[webView] == true} " +
                        "alerts=${if (alertsWebView == null) "null" else "alive"} alertsLoaded=${alertsLoaded[alertsWebView] == true} " +
                        "overlay=$overlayActive " +
                        "mirrorActive=${ClusterMirrorManager.isActive} " +
                        "drying=${ServiceManager.getInstance().isDryingModeActive} " +
                        "shutdownDrying=${ServiceManager.getInstance().isShutdownDryingActive}"
                )
            } catch (t: Throwable) {
                Log.w("InstrumentProjector2", "HEALTH falhou ao coletar estado", t)
            }
            diagnosticsHandler.postDelayed(this, 30_000L)
        }
    }

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key in listOf(
                SharedPreferencesKeys.ENABLE_INSTRUMENT_CUSTOM_MEDIA_INTEGRATION.key,
                SharedPreferencesKeys.ENABLE_CLUSTER_MIRROR.key,
                SharedPreferencesKeys.ENABLE_CLUSTER_ALERTS.key,
                SharedPreferencesKeys.CLUSTER_OVERLAY_MODE.key,
                SharedPreferencesKeys.ENABLE_INSTRUMENT_PROJECTOR.key
            )
        ) {
            ensureUi {
                val projectorActive =
                    shouldShowProjector() && ServiceManager.getInstance().isMainScreenOn
                updateClusterOverlay()
                root.isVisible = projectorActive && !overlayActive
                overlayView?.isVisible = projectorActive && overlayActive
                val mirrorEnabled = preferences.getBoolean(
                    SharedPreferencesKeys.ENABLE_CLUSTER_MIRROR.key,
                    false
                )
                val alertsEnabled = preferences.getBoolean(
                    SharedPreferencesKeys.ENABLE_CLUSTER_ALERTS.key,
                    false
                )
                mirrorTextureView?.apply {
                    layoutParams = mirrorLayoutParams()
                    visibility = if (mirrorEnabled) View.VISIBLE else View.GONE
                    if (!mirrorEnabled) alpha = 0f
                    requestLayout()
                }
                if (alertsEnabled && alertsWebView == null) setupAlertsView()
                alertsWebView?.isVisible = alertsEnabled
                ClusterMirrorManager.setScreenOn(projectorActive)
                sendAlertsToWebView()
            }
        }
    }

    private fun shouldShowProjector(): Boolean {
        val projectorEnabled = preferences.getBoolean(
            SharedPreferencesKeys.ENABLE_INSTRUMENT_PROJECTOR.key,
            false
        )
        val customMediaEnabled = preferences.getBoolean(
            SharedPreferencesKeys.ENABLE_INSTRUMENT_CUSTOM_MEDIA_INTEGRATION.key,
            false
        )
        val mirrorEnabled = preferences.getBoolean(
            SharedPreferencesKeys.ENABLE_CLUSTER_MIRROR.key,
            false
        )
        val alertsEnabled = preferences.getBoolean(
            SharedPreferencesKeys.ENABLE_CLUSTER_ALERTS.key,
            false
        )
        return projectorEnabled && (customMediaEnabled || mirrorEnabled || alertsEnabled)
    }

    /**
     * Com os alertas ligados o mapa sai da tela cheia e fica no retângulo
     * central do protótipo, liberando as bordas para os testemunhos. Sem
     * alertas, mantém o espelhamento em tela cheia.
     */
    private fun mirrorLayoutParams(): FrameLayout.LayoutParams {
        if (overlayActive) {
            // Com a janela preta cobrindo o cluster nativo, o mapa usa a tela toda.
            return FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        val alertsEnabled = preferences.getBoolean(
            SharedPreferencesKeys.ENABLE_CLUSTER_ALERTS.key,
            false
        )
        if (!alertsEnabled) {
            return FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        val metrics = DisplayMetrics()
        display.getRealMetrics(metrics)
        val width = metrics.widthPixels
        val height = metrics.heightPixels
        val left = Math.round(width * 430f / 1920f)
        val top = Math.round(height * 100f / 860f)
        val mapWidth = Math.round(width * 1060f / 1920f)
        val mapHeight = Math.round(height * 596f / 860f)
        return FrameLayout.LayoutParams(mapWidth, mapHeight).apply {
            leftMargin = left
            topMargin = top
        }
    }

    /**
     * Cria/derruba a janela preta que fica ACIMA do cluster nativo. Sem ela o
     * carro continua desenhando velocímetro/avisos por cima (ou no buraco do
     * card) do espelhamento. A permissão de sobreposição é concedida via
     * Shizuku; se o WindowManager recusar, mantemos o comportamento antigo.
     */
    private fun updateClusterOverlay() {
        val mirrorEnabled = preferences.getBoolean(
            SharedPreferencesKeys.ENABLE_CLUSTER_MIRROR.key,
            false
        )
        val mode = ClusterOverlayMode.fromKey(
            preferences.getString(
                SharedPreferencesKeys.CLUSTER_OVERLAY_MODE.key,
                ClusterOverlayMode.APP.key
            )
        )
        if (!mirrorEnabled || mode == ClusterOverlayMode.NONE) {
            teardownClusterOverlay()
            if (mirrorEnabled) {
                // Volta o consumidor do MediaProjection para a Presentation.
                mirrorTextureView?.let { ClusterMirrorManager.attachView(it) }
            }
            return
        }
        if (mode == ClusterOverlayMode.ACTIVITY) {
            teardownClusterOverlay()
            launchClusterOverlayActivity()
            return
        }
        val type = if (mode == ClusterOverlayMode.SYSTEM) {
            WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
        } else {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        }
        if (overlayView != null && overlayType != type) teardownClusterOverlay()
        if (overlayView == null) setupClusterOverlay(type)
        mirrorTextureView?.let { ClusterMirrorManager.attachView(it) }
    }

    private fun launchClusterOverlayActivity() {
        val context = App.getContext()
        val component = "${context.packageName}/.ClusterOverlayActivity"
        try {
            ShizukuUtils.runCommandAndGetOutput(
                arrayOf(
                    "am", "start",
                    "--display", display.displayId.toString(),
                    "-n", component
                )
            )
            Log.w("InstrumentProjector2", "Overlay: Activity solicitada no display ${display.displayId}")
        } catch (t: Throwable) {
            Log.e("InstrumentProjector2", "Overlay: am start da Activity falhou", t)
        }
    }

    private fun ensureOverlayPermission(): Boolean {
        val context = App.getContext()
        if (Settings.canDrawOverlays(context)) return true
        return try {
            ShizukuUtils.runCommandAndGetOutput(
                arrayOf(
                    "appops", "set", context.packageName,
                    "SYSTEM_ALERT_WINDOW", "allow"
                )
            )
            Settings.canDrawOverlays(context)
        } catch (t: Throwable) {
            Log.w("InstrumentProjector2", "Overlay: falha ao conceder SYSTEM_ALERT_WINDOW", t)
            false
        }
    }

    private fun setupClusterOverlay(type: Int): Boolean {
        if (overlayView != null) return true
        if (!ensureOverlayPermission()) {
            Log.w("InstrumentProjector2", "Overlay: permissão de sobreposição ausente")
            return false
        }
        val displayContext = App.getContext().createDisplayContext(display)
        val windowManager = displayContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        if (windowManager == null) {
            Log.w("InstrumentProjector2", "Overlay: WindowManager indisponível")
            return false
        }
        val black = FrameLayout(displayContext).apply { setBackgroundColor(Color.BLACK) }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            title = "ImpulseClusterOverlay"
        }
        try {
            windowManager.addView(black, params)
        } catch (t: Throwable) {
            Log.e("InstrumentProjector2", "Overlay: addView falhou no display ${display.displayId}", t)
            return false
        }
        overlayView = black
        overlayWindowManager = windowManager
        overlayType = type
        overlayActive = true

        mirrorTextureView?.let { view ->
            (view.parent as? ViewGroup)?.removeView(view)
            black.addView(
                view,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
        }
        alertsWebView?.let { view ->
            (view.parent as? ViewGroup)?.removeView(view)
            black.addView(
                view,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
        }
        webContainer?.let { view ->
            (view.parent as? ViewGroup)?.removeView(view)
            black.addView(view, view.layoutParams)
        }
        root.isVisible = false
        black.isVisible = shouldShowProjector() && ServiceManager.getInstance().isMainScreenOn
        Log.w("InstrumentProjector2", "Overlay preto ativo no display ${display.displayId}")
        return true
    }

    private fun teardownClusterOverlay() {
        val overlay = overlayView ?: return
        overlayActive = false
        try {
            overlayWindowManager?.removeView(overlay)
        } catch (t: Throwable) {
            Log.w("InstrumentProjector2", "Overlay: removeView falhou", t)
        }
        overlayView = null
        overlayWindowManager = null
        overlayType = 0
        mirrorTextureView?.let { view ->
            (view.parent as? ViewGroup)?.removeView(view)
            root.addView(view, mirrorLayoutParams())
        }
        alertsWebView?.let { view ->
            (view.parent as? ViewGroup)?.removeView(view)
            root.addView(
                view,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
        }
        webContainer?.let { view ->
            (view.parent as? ViewGroup)?.removeView(view)
            root.addView(view, view.layoutParams)
        }
        root.isVisible = shouldShowProjector() && ServiceManager.getInstance().isMainScreenOn
        Log.w("InstrumentProjector2", "Overlay preto desativado")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        preferences.registerOnSharedPreferenceChangeListener(prefsListener)
        WebView.setWebContentsDebuggingEnabled(true)
        window?.setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
        window?.addFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)
        window?.addFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION)

        root = FrameLayout(context)
        setContentView(root)

        // Espelhamento da tela principal (CarPlay/Waze) em tela cheia no
        // cluster. Fica embaixo do widget circular do A/C: o mapa ocupa todo o
        // painel e o menu de A/C aparece por cima quando o card nativo está
        // ativo. alpha=0 enquanto não há frames, para não cobrir o cluster
        // nativo antes da captura começar.
        val mirrorEnabled = preferences.getBoolean(
            SharedPreferencesKeys.ENABLE_CLUSTER_MIRROR.key,
            false
        )
        val mirrorView = TextureView(context).apply {
            layoutParams = mirrorLayoutParams()
            isOpaque = false
            alpha = 0f
            visibility = if (mirrorEnabled) View.VISIBLE else View.GONE
        }
        root.addView(mirrorView)
        mirrorTextureView = mirrorView
        ClusterMirrorManager.attachView(mirrorView)

        if (preferences.getBoolean(SharedPreferencesKeys.ENABLE_CLUSTER_ALERTS.key, false)) {
            setupAlertsView()
        }

        val radius = 226
        val centerX = 1630
        val centerY = 430

        val circularView = FrameLayout(context)
        val params = FrameLayout.LayoutParams(radius * 2, radius * 2)
        params.leftMargin = centerX - radius
        params.topMargin = centerY - radius
        circularView.layoutParams = params
        circularView.setBackgroundColor(Color.TRANSPARENT)
        circularView.clipToOutline = true
        circularView.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setOval(0, 0, view.width, view.height)
            }
        }
        root.addView(circularView)
        circularView.isVisible = false
        webContainer = circularView
        setupAcControlView(circularView)
        updateClusterOverlay()
        Log.w("InstrumentProjector2", "onCreate — projector criado no display ${display.displayId}, shouldShow=${shouldShowProjector()}, overlay=$overlayActive")

        ServiceManager.getInstance().addDataChangedListener { key, value ->
            ensureUi {
                when (key) {
                    CarConstants.CAR_HVAC_FAN_SPEED.value -> {
                        evaluateJsIfReady(webView, "control('fan', $value)")
                    }

                    CarConstants.CAR_HVAC_DRIVER_TEMPERATURE.value -> {
                        evaluateJsIfReady(webView, "control('temp', $value)")
                    }

                    CarConstants.CAR_HVAC_POWER_MODE.value -> {
                        evaluateJsIfReady(webView, "control('power', $value)")
                    }

                    CarConstants.CAR_HVAC_CYCLE_MODE.value -> {
                        evaluateJsIfReady(webView, "control('recycle', $value)")
                    }

                    CarConstants.CAR_HVAC_AUTO_ENABLE.value -> {
                        evaluateJsIfReady(webView, "control('auto', $value)")
                    }

                    CarConstants.CAR_HVAC_ANION_ENABLE.value -> {
                        evaluateJsIfReady(webView, "control('aion', $value)")
                    }

                    CarConstants.CAR_BASIC_OUTSIDE_TEMP.value -> {
                        evaluateJsIfReady(webView, "control('outside_temp', ${value.toFloat().roundToInt()})")
                    }

                    CarConstants.CAR_BASIC_INSIDE_TEMP.value -> {
                        evaluateJsIfReady(webView, "control('inside_temp', ${value.toFloat().roundToInt()})")
                    }

                    CarConstants.CAR_EV_SETTING_POWER_MODEL_CONFIG.value -> {
                        evaluateJsIfReady(webView, "control('evMode', ${MainMenu.EvModeOptions.getLabel(value)})")
                    }

                    CarConstants.CAR_DRIVE_SETTING_DRIVE_MODE.value -> {
                        evaluateJsIfReady(webView, "control('drivingMode', ${MainMenu.DrivingModeOptions.getLabel(value)})")
                    }

                    CarConstants.CAR_DRIVE_SETTING_STEERING_WHEEL_ASSIST_MODE.value -> {
                        evaluateJsIfReady(webView, "control('steerMode', ${MainMenu.SteerModeOptions.getLabel(value)})")
                    }

                    CarConstants.CAR_DRIVE_SETTING_ESP_ENABLE.value -> {
                        evaluateJsIfReady (webView, "control('espStatus', ${MainMenu.EspOptions.getLabel(value)})")
                    }

                    CarConstants.CAR_CONFIGURE_PEDAL_CONTROL_ENABLE.value -> {
                        evaluateJsIfReady(webView, "control('onepedal', ${value == "1"})")                    }

                    CarConstants.CAR_EV_SETTING_ENERGY_RECOVERY_LEVEL.value -> {
                        evaluateJsIfReady (webView, "control('regenMode', ${RegenScreen.RegenOptions.getLabel(value)})")
                    }

                    CarConstants.CAR_EV_INFO_ENERGY_OUTPUT_PERCENTAGE.value -> {
                        val regenValue = kotlin.math.max(0.0f,-1 * (value).toFloat())
                        evaluateJsIfReady (webView, "control('${GraphicsScreen.GraphOptions.EV_CONSUMPTION}',$value)")
                        evaluateJsIfReady (webView, "control('${RegenScreen.RegenOptions.REGEN_GRAPH_STATE_NAME}', $regenValue)")

                    }

                    CarConstants.CAR_BASIC_INSTANT_FUEL_CONSUMPTION.value -> {
                        val stringValue = value.toString()
                        var metricValue = 0.0f
                        var consumptionValue = 0.0f
                        var consumptionMetric = "km/l"
                        var consumptionMetricIdle = "l/h"
                        var adjustedValue = 0.0f
                        var adjustedValueIdle = 0.0f
                        if (stringValue.startsWith("{") && stringValue.endsWith("}") && stringValue.contains(",")) {
                            try {
                                val cleanedString = stringValue.substring(1, stringValue.length - 1)
                                val parts = cleanedString.split(',')

                                if (parts.size >= 2) {
                                    metricValue = parts[0].trim().toFloat()
                                    consumptionValue = parts[1].trim().toFloat()
                                }
                            } catch (e: Exception) {
                                metricValue = 0.0f
                                consumptionValue = 0.0f
                            }
                        }
                        if (metricValue == 4.0f) {
                            if (consumptionValue > 0.0f) {
                                adjustedValueIdle = kotlin.math.truncate(consumptionValue * 10) / 10
                                adjustedValue = 0.0f
                                evaluateJsIfReady (webView, "control('${GraphicsScreen.GraphOptions.GAS_CONSUMPTION_MODE}', ${GraphicsScreen.GraphOptions.GAS_CONSUMPTION_METRIC_IDLE})")
                            } else {
                                adjustedValueIdle = 0.0f
                            }
                        } else if (metricValue == 1.0f) {
                            if (consumptionValue > 0.0f) {
                                adjustedValue = kotlin.math.truncate(10 * 100 / consumptionValue) / 10
                                adjustedValueIdle = 0.0f
                                evaluateJsIfReady(
                                    webView,
                                    "control('${GraphicsScreen.GraphOptions.GAS_CONSUMPTION_MODE}', ${GraphicsScreen.GraphOptions.GAS_CONSUMPTION_METRIC_IDLE})"
                                )
                            } else {
                                adjustedValue = 0.0f
                            }
                        }
                        evaluateJsIfReady (webView, "control('${GraphicsScreen.GraphOptions.GAS_CONSUMPTION_IDLE}', $adjustedValueIdle)")
                        evaluateJsIfReady (webView, "control('${GraphicsScreen.GraphOptions.GAS_CONSUMPTION}', $adjustedValue)")
                    }


                    CarConstants.CAR_BASIC_VEHICLE_SPEED.value -> {
                        evaluateJsIfReady (webView, "control('${GraphicsScreen.GraphOptions.CAR_SPEED}',$value)")
                    }

                    else -> {}
                }
            }
        }

        // Camada de alertas: qualquer propriedade que alimenta um testemunho
        // reenvia o estado completo (são 32 booleanos; o JSON é pequeno).
        ServiceManager.getInstance().addDataChangedListener { key, _ ->
            if (ClusterAlertsManager.relevantKeys.contains(key)) {
                ensureUi {
                    // O carro manda vários ipk_light juntos; coalesce para não
                    // atravessar o WebView uma vez por chave.
                    handler.removeCallbacks(alertsUpdateRunnable)
                    handler.postDelayed(alertsUpdateRunnable, 80L)
                }
            }
        }

        ServiceManager.getInstance().addServiceManagerEventListener { event, args ->
            ensureUi {
                when (event) {
                    ServiceManagerEventType.TEST_CLUSTER_ALERTS -> {
                        pulseAlerts()
                    }

                    ServiceManagerEventType.CLUSTER_CARD_CHANGED -> {
                        val card = args[0] as Int
                        Log.w("InstrumentProjector2", "CLUSTER_CARD_CHANGED card=$card | isShowing=${isShowing} rootVisible=${root.isVisible} | circular.isVisible=${circularView.isVisible} | webView=${if (webView == null) "null" else "alive, loaded=${webViewsLoaded[webView] == true}"}")
                        circularView.isVisible = card != 0
                        webView?.isVisible = false;
                        when (card) {
                            1 -> {
                                Log.w("InstrumentProjector2", "Card 1 ativo — chamando showWebView()")
                                showWebView()
                            }

                            else -> {
                                Log.w("InstrumentProjector2", "Card $card — widget oculto")
                            }
                        }
                    }

                    ServiceManagerEventType.STEERING_WHEEL_AC_CONTROL -> {
                        when (args[0] as SteeringWheelAcControlType) {
                            SteeringWheelAcControlType.FAN_SPEED -> {
                                evaluateJsIfReady(webView, "focus('fan')")
                            }


                            SteeringWheelAcControlType.TEMPERATURE -> {
                                evaluateJsIfReady(webView, "focus('temp')")
                            }

                            SteeringWheelAcControlType.POWER -> {
                                evaluateJsIfReady(webView, "focus('power')")
                            }

                            SteeringWheelAcControlType.CIRCULATION -> {
                                evaluateJsIfReady(webView, "focus('recycle')")
                            }

                            // v2.0: zona "Modo padrão" na tela de A/C (fica ao lado da circulação)
                            SteeringWheelAcControlType.DEFAULT_AC -> {
                                evaluateJsIfReady(webView, "focus('default')")
                            }
                        }
                    }

                    ServiceManagerEventType.MENU_ITEM_NAVIGATION -> {
                        val item = args[0] as String
                        evaluateJsIfReady(webView, "focus('$item')")
                    }

                    ServiceManagerEventType.UPDATE_SCREEN -> {
                        val screen = args[0] as Screen
                        val screenName = screen.jsName
                        evaluateJsIfReady(webView, "showScreen('$screenName')")
                    }

                    ServiceManagerEventType.GRAPH_SCREEN_NAVIGATION -> {
                        val screen = args[0] as String
                        evaluateJsIfReady(webView, "control('currentGraph','$screen')")
                    }

                    ServiceManagerEventType.MAX_AUTO_AC_STATUS_CHANGED -> {
                        val maxauto = args[0] as Int
                        evaluateJsIfReady(webView, "control('maxauto', $maxauto)")
                    }

                    ServiceManagerEventType.DRYING_MODE_STATUS_CHANGED -> {
                        val remaining = args[0] as Int
                        evaluateJsIfReady(webView, "control('dry', $remaining)")
                    }

                    ServiceManagerEventType.FONT_CHANGED -> {
                        val font = args[0] as String
                        evaluateJsIfReady(webView, "control('font', '$font')")
                    }

                    // "confirm" | "sending" | "error" | "" — rótulo do item Reiniciar
                    ServiceManagerEventType.RESTART_STATUS_CHANGED -> {
                        val status = args[0] as String
                        evaluateJsIfReady(webView, "control('restart', '$status')")
                    }

                    // Snapshot da mídia do CarPlay (título/capa/playlist/estado).
                    ServiceManagerEventType.MEDIA_STATUS_CHANGED -> {
                        val snapshot = args[0] as CarMediaManager.Snapshot
                        val json = JSONObject().apply {
                            put("status", jsText(snapshot.status))
                            put("title", jsText(snapshot.title))
                            put("artist", jsText(snapshot.artist))
                            put("album", jsText(snapshot.album))
                            put("playlist", jsText(snapshot.playlist))
                            put("art", snapshot.art ?: "")
                            put("playing", snapshot.playing)
                        }
                        evaluateJsIfReady(webView, "media($json)")
                    }

                    ServiceManagerEventType.MEDIA_FOCUS_CHANGED -> {
                        val focus = args[0] as String
                        evaluateJsIfReady(webView, "focus('$focus')")
                    }

                }
            }


        }

        val projectorActive = shouldShowProjector() && ServiceManager.getInstance().isMainScreenOn
        root.isVisible = projectorActive && !overlayActive
        overlayView?.isVisible = projectorActive && overlayActive
        Log.w("InstrumentProjector2", "onCreate — root.isVisible=${root.isVisible} overlay=$overlayActive (shouldShow=${shouldShowProjector()}, mainScreenOn=${ServiceManager.getInstance().isMainScreenOn})")
        diagnosticsHandler.postDelayed(healthLogRunnable, 30_000L)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupAcControlView(circularView: FrameLayout) {
        if (webView == null) {
            Log.w("InstrumentProjector2", "setupAcControlView — criando WebView (1ª vez ou após recreate)")
            webView = WebView(context).apply {
                layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowContentAccess = true
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        view?.let {
                            webViewsLoaded[it] = true
                            Log.w("InstrumentProjector2", "WebView onPageFinished — marcado como carregado, atualizando valores")
                            updateValuesWebView()
                            val queue = pendingJsQueues[it] ?: return
                            queue.forEach { js -> it.evaluateJavascript(js, null) }
                            pendingJsQueues.remove(it)
                        }
                    }

                    override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                        // v2.1: o renderer do WebView morreu (ex.: pressão de memória na
                        // central). Sem isso a view morta fica preta para sempre — o widget
                        // do cluster "some" sem recuperação até o processo reiniciar.
                        // Recria o WebView inteiro; se o card 1 (widget) estiver ativo, re-mostra.
                        Log.w("InstrumentProjector2", "WebView renderer gone (crash=${detail?.didCrash()}) — recriando webview")
                        recreateWebView()
                        return true
                    }
                }
                webChromeClient = object : WebChromeClient() {
                    // v2.4: o logcat do head unit filtra INFO — console/erros do JS só
                    // aparecem se roteados para WARN. Sem isto, um JS morto (ex.: o
                    // SyntaxError das v2.0-v2.3) parecia "tudo saudável" no HEALTH.
                    override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
                        Log.w("InstrumentProjector2", "[JS ${consoleMessage.messageLevel()}] ${consoleMessage.message()} (${consoleMessage.sourceId()}:${consoleMessage.lineNumber()})")
                        return true
                    }
                }
                loadDataWithBaseURL(null, readRawHtml(context), "text/html", "UTF-8", null)
            }
            circularView.addView(webView)
            webView?.isVisible = false;
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupAlertsView() {
        if (alertsWebView != null) return
        Log.w("InstrumentProjector2", "Alertas: criando WebView")
        val web = WebView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.TRANSPARENT)
            isFocusable = false
            isFocusableInTouchMode = false
            isClickable = false
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = false
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.setSupportZoom(false)
            settings.builtInZoomControls = false
            settings.displayZoomControls = false
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    view?.let {
                        alertsLoaded[it] = true
                        Log.w("InstrumentProjector2", "Alertas: WebView carregado")
                        sendAlertsToWebView()
                        alertsPendingJsQueues.remove(it)?.forEach { js ->
                            it.evaluateJavascript(js, null)
                        }
                    }
                }

                override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                    Log.w("InstrumentProjector2", "Alertas: renderer gone — recriando WebView")
                    recreateAlertsWebView()
                    return true
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
                    Log.w(
                        "InstrumentProjector2",
                        "[Alertas JS] ${consoleMessage.message()} " +
                            "(${consoleMessage.sourceId()}:${consoleMessage.lineNumber()})"
                    )
                    return true
                }
            }
            loadDataWithBaseURL(
                null,
                readRawHtml(context, R.raw.cluster_alerts),
                "text/html",
                "UTF-8",
                null
            )
        }
        web.isVisible = preferences.getBoolean(
            SharedPreferencesKeys.ENABLE_CLUSTER_ALERTS.key,
            false
        )
        (overlayView ?: root).addView(
            web,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        alertsWebView = web
        Log.w("InstrumentProjector2", "Alertas: WebView criado no display ${display.displayId}")
    }

    private fun recreateAlertsWebView() {
        val old = alertsWebView ?: return
        (old.parent as? ViewGroup)?.removeView(old)
        old.destroy()
        alertsWebView = null
        alertsLoaded.clear()
        alertsPendingJsQueues.clear()
        setupAlertsView()
        sendAlertsToWebView()
    }

    private fun sendAlertsToWebView() {
        val web = alertsWebView ?: return
        val enabled = preferences.getBoolean(
            SharedPreferencesKeys.ENABLE_CLUSTER_ALERTS.key,
            false
        )
        web.isVisible = enabled
        if (!enabled) {
            alertsPulseRunnable?.let { handler.removeCallbacks(it) }
            alertsPulseRunnable = null
            evaluateAlertsJsIfReady(web, "setAll(false)")
            evaluateAlertsJsIfReady(web, "setAlerts({})")
            return
        }
        evaluateAlertsJsIfReady(web, "setAlerts(${ClusterAlertsManager.stateJson()})")
    }

    private fun evaluateAlertsJsIfReady(web: WebView, js: String) {
        if (alertsLoaded[web] == true) {
            web.evaluateJavascript(js, null)
        } else {
            alertsPendingJsQueues.getOrPut(web) { mutableListOf() }.add(js)
        }
    }

    /** Acende os 32 testemunhos por 3 s (validação das posições). */
    private fun pulseAlerts() {
        val web = alertsWebView ?: return
        if (!preferences.getBoolean(SharedPreferencesKeys.ENABLE_CLUSTER_ALERTS.key, false)) return
        web.isVisible = true
        evaluateAlertsJsIfReady(web, "setAll(true)")
        alertsPulseRunnable?.let { handler.removeCallbacks(it) }
        val end = Runnable {
            evaluateAlertsJsIfReady(web, "setAll(false)")
            sendAlertsToWebView()
        }
        alertsPulseRunnable = end
        handler.postDelayed(end, 3000L)
    }

    // v2.1: recria o WebView depois que o renderer morre (onRenderProcessGone). O novo
    // carregamento re-enfileira os eventos recebidos no meio (evaluateJsIfReady) e o
    // onPageFinished os drena, então o widget volta vivo com o estado atual.
    private fun recreateWebView() {
        Log.w("InstrumentProjector2", "recreateWebView() — recriando WebView após renderer gone")
        val container = webContainer ?: return
        webView?.let {
            container.removeView(it)
            it.destroy()
        }
        webView = null
        webViewsLoaded.clear()
        pendingJsQueues.clear()
        setupAcControlView(container)
        if (ServiceManager.getInstance().getClusterCardView() == 1) {
            showWebView()
        }
    }

    private fun showWebView() {
        Log.w("InstrumentProjector2", "showWebView() — webView=${if (webView == null) "null" else "existe"}, loaded=${webViewsLoaded[webView] == true}, root.isVisible=${root.isVisible}")
        webView?.isVisible = true
        webView?.let {
            if (webViewsLoaded[it] == true) {
                updateValuesWebView()
            }
        }
    }

    private fun updateValuesWebView() {
        val currentTemp = ServiceManager.getInstance().getData(CarConstants.CAR_HVAC_DRIVER_TEMPERATURE.value)
        val currentFanSpeed = ServiceManager.getInstance().getData(CarConstants.CAR_HVAC_FAN_SPEED.value)
        val currentAcState = ServiceManager.getInstance().getData(CarConstants.CAR_HVAC_POWER_MODE.value)
        val currentRecycleMode = ServiceManager.getInstance().getData(CarConstants.CAR_HVAC_CYCLE_MODE.value)
        val currentAutoMode = ServiceManager.getInstance().getData(CarConstants.CAR_HVAC_AUTO_ENABLE.value)

        val currentEVMode = ServiceManager.getInstance().getData(CarConstants.CAR_EV_SETTING_POWER_MODEL_CONFIG.value)
        val currentDrivingMode = ServiceManager.getInstance().getData(CarConstants.CAR_DRIVE_SETTING_DRIVE_MODE.value)
        val currentSteerMode = ServiceManager.getInstance().getData(CarConstants.CAR_DRIVE_SETTING_STEERING_WHEEL_ASSIST_MODE.value)

        val regenMode = ServiceManager.getInstance().getData(CarConstants.CAR_EV_SETTING_ENERGY_RECOVERY_LEVEL.value)
        val espMode = ServiceManager.getInstance().getData(CarConstants.CAR_DRIVE_SETTING_ESP_ENABLE.value)
        val insideTemp = ServiceManager.getInstance().getData(CarConstants.CAR_BASIC_INSIDE_TEMP.value).toFloat().roundToInt()
        val outsideTemp = ServiceManager.getInstance().getData(CarConstants.CAR_BASIC_OUTSIDE_TEMP.value).toFloat().roundToInt()
        val onePedal = ServiceManager.getInstance().getData(CarConstants.CAR_CONFIGURE_PEDAL_CONTROL_ENABLE.value) == "1"

        evaluateJsIfReady(webView, "control('temp', $currentTemp)")
        evaluateJsIfReady(webView, "control('fan', $currentFanSpeed)")
        evaluateJsIfReady(webView, "control('power', $currentAcState)")
        evaluateJsIfReady(webView, "control('recycle', $currentRecycleMode)")
        evaluateJsIfReady(webView, "control('auto', $currentAutoMode)")
        evaluateJsIfReady(webView, "focus('fan')")
        evaluateJsIfReady(webView, "control('outside_temp', $outsideTemp)")
        evaluateJsIfReady(webView, "control('inside_temp', $insideTemp)")
        evaluateJsIfReady(webView, "control('onepedal', $onePedal)")

        evaluateJsIfReady(webView, "control('evMode', ${MainMenu.EvModeOptions.getLabel(currentEVMode)})")
        evaluateJsIfReady(webView, "control('drivingMode', ${MainMenu.DrivingModeOptions.getLabel(currentDrivingMode)})")
        evaluateJsIfReady(webView, "control('steerMode', ${MainMenu.SteerModeOptions.getLabel(currentSteerMode)})")
        evaluateJsIfReady(webView, "control('espStatus', ${MainMenu.EspOptions.getLabel(espMode)})")
        evaluateJsIfReady(webView, "control('regenMode', ${RegenScreen.RegenOptions.getLabel(regenMode)})")

        // Restore the user's chosen cluster font (default: Khand)
        val savedFont = ServiceManager.getInstance().sharedPreferences
            .getString(SharedPreferencesKeys.LAST_CLUSTER_FONT.key, "Khand")
        evaluateJsIfReady(webView, "control('font', '$savedFont')")

        // Mídia: o WebView acabou de carregar e o estado do JS está zerado —
        // reenvia título/capa/playlist do snapshot atual.
        CarMediaManager.publish(includeArt = true, force = true)
    }

    /**
     * JSONObject não escapa U+2028/U+2029, que o parser do WebView do Android 9
     * ainda trata como quebra de linha dentro de string — um título com esses
     * caracteres derrubaria o script inteiro.
     */
    private fun jsText(value: String?): String =
        (value ?: "").replace(" ", " ").replace(" ", " ")

    private fun evaluateJsIfReady(webView: WebView?, js: String) {
        if (webView == null) return
        val loaded = webViewsLoaded.getOrDefault(webView, false)
        if (loaded) {
            webView.evaluateJavascript(js, null)
        } else {
            pendingJsQueues.getOrPut(webView) { mutableListOf() }.add(js)
        }
    }

    fun readRawHtml(context: Context): String = readRawHtml(context, R.raw.app)

    private fun readRawHtml(context: Context, resId: Int): String {
        return context.resources.openRawResource(resId).bufferedReader().use { it.readText() }
    }

    override fun carMainScreenOff() {
        ensureUi {
            Log.w("InstrumentProjector2", "carMainScreenOff — escondendo root/overlay (motor desligado?)")
            root.isVisible = false
            overlayView?.isVisible = false
            ClusterMirrorManager.setScreenOn(false)
        }
    }

    override fun carMainScreenOn() {
        ensureUi {
            val active = shouldShowProjector()
            Log.w("InstrumentProjector2", "carMainScreenOn — mostrando root/overlay (motor ligado)")
            root.isVisible = active && !overlayActive
            overlayView?.isVisible = active && overlayActive
            ClusterMirrorManager.setScreenOn(active)
        }
    }


}

