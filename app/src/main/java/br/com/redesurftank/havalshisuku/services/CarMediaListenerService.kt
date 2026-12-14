package br.com.redesurftank.havalshisuku.services

import android.service.notification.NotificationListenerService
import android.util.Log
import br.com.redesurftank.havalshisuku.managers.CarMediaManager

/**
 * A existência deste serviço — habilitada em “acesso a notificações” — é o que dá
 * ao app permissão para ler as MediaSessions do sistema. Nenhuma notificação é
 * lida, armazenada ou publicada aqui; o serviço só avisa o [CarMediaManager]
 * quando o vínculo do sistema cai ou volta.
 */
class CarMediaListenerService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        Log.w(TAG, "Listener de mídia conectado")
        CarMediaManager.refresh()
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        Log.w(TAG, "Listener de mídia desconectado")
        CarMediaManager.refresh()
    }

    companion object {
        private const val TAG = "CarMediaListenerService"
    }
}
