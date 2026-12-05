package br.com.redesurftank.havalshisuku

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.util.Log
import br.com.redesurftank.havalshisuku.managers.ClusterMirrorManager

/**
 * Activity transparente usada apenas para pedir o consentimento de captura de
 * tela. Existe porque a ação do volante parte de um serviço em segundo plano e
 * não pode usar startActivityForResult. A Activity não desenha nada; o diálogo
 * do sistema aparece por cima e ela termina assim que o usuário responde.
 */
class MirrorPermissionActivity : Activity() {
    private val tag = "MirrorPermission"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (ClusterMirrorManager.isProjectionAuthorized) {
            finish()
            return
        }
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE)
            as? MediaProjectionManager
        if (manager == null) {
            Log.e(tag, "MediaProjectionManager indisponível")
            finish()
            return
        }
        try {
            startActivityForResult(manager.createScreenCaptureIntent(), REQUEST_CAPTURE)
        } catch (t: Throwable) {
            Log.e(tag, "Não foi possível pedir captura de tela", t)
            finish()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_CAPTURE) return
        if (resultCode == RESULT_OK && data != null) {
            ClusterMirrorManager.onProjectionResult(resultCode, data)
        } else {
            Log.w(tag, "Captura de tela recusada")
            ClusterMirrorManager.onProjectionResult(resultCode, data)
        }
        finish()
    }

    companion object {
        private const val REQUEST_CAPTURE = 1001
    }
}
