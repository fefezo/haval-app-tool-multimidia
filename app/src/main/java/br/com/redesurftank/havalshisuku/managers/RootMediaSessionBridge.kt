package br.com.redesurftank.havalshisuku.managers

import android.content.Context
import android.media.session.MediaController
import android.media.session.MediaSession
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.util.Log
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import java.lang.reflect.Method

/**
 * Alternativa ao MediaSessionManager quando a central não vincula
 * NotificationListenerService (caso do head unit GWM/Android 9).
 *
 * O Android 9 expõe `ISessionManager.getSessions(ComponentName, int)` como o
 * **método 2** do AIDL; chamado através do [ShizukuBinderWrapper] ele roda com o
 * UID do servidor Shizuku (root), que passa pelo check de MEDIA_CONTENT_CONTROL.
 * O binder devolvido é um ISessionController do próprio MediaSessionService;
 * `getMetadata()`/`getQueueTitle()`/transporte não rechecam permissão, então o
 * app pode montar um MediaController (via Token, @hide) e ler tudo — inclusive
 * a Bitmap da capa — e mandar play/pause/next/previous.
 */
object RootMediaSessionBridge {

    private const val TAG = "RootMediaSessionBridge"
    private const val SERVICE = "media_session"
    private const val DESCRIPTOR = "android.media.session.ISessionManager"
    /** createSession = 1, getSessions = 2 (ordem do AIDL do Android 9). */
    private const val TRANSACTION_GET_SESSIONS = 2

    /**
     * @return controllers das sessões ativas, ou null se o caminho root falhou
     *         (Shizuku inativo, transact negado etc.). Lista vazia = acesso ok,
     *         nenhuma sessão ativa.
     */
    fun getControllers(context: Context): List<MediaController>? {
        if (!Shizuku.pingBinder()) {
            Log.w(TAG, "Shizuku não está ativo")
            return null
        }
        val raw = serviceBinder() ?: return null
        val wrapped = try {
            ShizukuBinderWrapper(raw)
        } catch (t: Throwable) {
            Log.e(TAG, "ShizukuBinderWrapper falhou", t)
            return null
        }
        val binders = try {
            transactGetSessions(wrapped)
        } catch (t: Throwable) {
            Log.e(TAG, "getSessions via root falhou", t)
            return null
        } ?: return null

        val controllers = ArrayList<MediaController>(binders.size)
        for (binder in binders) {
            controllerFor(context, binder)?.let { controllers.add(it) }
        }
        Log.w(TAG, "Sessões via root: ${binders.size} binder(s), ${controllers.size} controller(s)")
        return controllers
    }

    private fun serviceBinder(): IBinder? {
        return try {
            val serviceManager = Class.forName("android.os.ServiceManager")
            val getService: Method = serviceManager.getMethod("getService", String::class.java)
            getService.invoke(null, SERVICE) as? IBinder
        } catch (t: Throwable) {
            Log.e(TAG, "ServiceManager.getService($SERVICE) falhou", t)
            null
        }
    }

    private fun transactGetSessions(service: IBinder): List<IBinder>? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(DESCRIPTOR)
            data.writeInt(0) // ComponentName nulo
            // UserHandle.getUserId()/myUserId() são @hide; a divisão padrão
            // (userId = uid / 100000) dá o mesmo resultado para apps normais.
            data.writeInt(Process.myUid() / 100000)
            if (!service.transact(TRANSACTION_GET_SESSIONS, data, reply, 0)) {
                Log.e(TAG, "transact(getSessions) retornou false")
                return null
            }
            reply.readException()
            // AIDL List<IBinder>: int com a quantidade, depois os strong binders.
            val count = reply.readInt()
            val list = ArrayList<IBinder>(count)
            repeat(count) {
                reply.readStrongBinder()?.let { list.add(it) }
            }
            return list
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    private fun controllerFor(context: Context, binder: IBinder): MediaController? {
        return try {
            // O Android 9 bloqueia a reflexão em ISessionController.Stub.asInterface
            // (NoSuchMethodException). O Token.CREATOR é público e faz a conversão
            // dentro do framework, então usamos o próprio parcelable do Token.
            val parcel = Parcel.obtain()
            try {
                parcel.writeStrongBinder(binder)
                parcel.setDataPosition(0)
                val token = MediaSession.Token.CREATOR.createFromParcel(parcel)
                MediaController(context, token)
            } finally {
                parcel.recycle()
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Não consegui montar o MediaController da sessão", t)
            null
        }
    }
}
