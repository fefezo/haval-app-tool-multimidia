package br.com.redesurftank.havalshisuku

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import br.com.redesurftank.App
import br.com.redesurftank.havalshisuku.managers.ClusterMirrorManager
import br.com.redesurftank.havalshisuku.models.ClusterOverlayMode
import br.com.redesurftank.havalshisuku.models.SharedPreferencesKeys

/**
 * Camada de teste: uma Activity full-screen no Display 1, iniciada via
 * Shizuku (`am start --display 1`). Mostra preto + o espelhamento; nesta
 * versão não inclui o A/C nem os alertas — serve para descobrir se uma
 * Activity cobre o cluster nativo melhor que as janelas de overlay.
 */
class ClusterOverlayActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private var textureView: TextureView? = null

    private val checkRunnable = object : Runnable {
        override fun run() {
            if (!shouldStay()) {
                finish()
                return
            }
            handler.postDelayed(this, 1000L)
        }
    }

    private fun prefs() = App.getDeviceProtectedContext()
        .getSharedPreferences("haval_prefs", Context.MODE_PRIVATE)

    private fun shouldStay(): Boolean {
        val preferences = prefs()
        val mode = ClusterOverlayMode.fromKey(
            preferences.getString(
                SharedPreferencesKeys.CLUSTER_OVERLAY_MODE.key,
                ClusterOverlayMode.APP.key
            )
        )
        return mode == ClusterOverlayMode.ACTIVITY &&
            preferences.getBoolean(SharedPreferencesKeys.ENABLE_CLUSTER_MIRROR.key, false)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!shouldStay()) {
            finish()
            return
        }
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_FULLSCREEN
        )
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val mirror = TextureView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            isOpaque = false
            alpha = 0f
            visibility = View.VISIBLE
        }
        root.addView(mirror)
        setContentView(root)
        textureView = mirror
        ClusterMirrorManager.attachView(mirror)
        handler.postDelayed(checkRunnable, 1000L)
    }

    override fun onDestroy() {
        handler.removeCallbacks(checkRunnable)
        textureView?.let { ClusterMirrorManager.detachView(it) }
        textureView = null
        super.onDestroy()
    }
}
