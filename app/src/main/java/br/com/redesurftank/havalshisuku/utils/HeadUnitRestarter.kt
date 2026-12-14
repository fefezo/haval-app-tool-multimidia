package br.com.redesurftank.havalshisuku.utils

import android.util.Log
import rikka.shizuku.Shizuku

/**
 * Reinicia a central (mesmo efeito do reset pelo botão físico). Usado tanto pelo
 * app (diálogo "Reiniciar a central") quanto pelo menu do cluster, para os dois
 * caminhos darem exatamente o mesmo resultado.
 */
object HeadUnitRestarter {

    private const val TAG = "HeadUnitRestarter"

    /**
     * Enfileira o reboot ~2 s depois, para o shell responder antes de a conexão
     * cair — se o reboot fosse síncrono, o telnet reportaria erro quando a
     * central caísse.
     *
     * Caminho 1: telnet local (porta 23) — o shell da central é root (prompt
     * ":/ #") e o app tem acesso por ter UID ≤ 10999 (mesmo mecanismo que inicia
     * o Shizuku).
     * Caminho 2 (fallback): Shizuku — o servidor também foi iniciado via telnet
     * root.
     *
     * Bloqueia no caminho 1 (até ~6 s); **não** chamar na thread principal.
     *
     * @return null em caso de sucesso; senão, mensagem de erro amigável.
     */
    fun restart(): String? {
        // Caminho 1: telnet local (root).
        try {
            val telnet = TelnetClientWrapper()
            telnet.connect("127.0.0.1", 23)
            try {
                telnet.executeCommand("(sleep 2; reboot) >/dev/null 2>&1 &")
                Log.w(TAG, "Reboot da central enfileirado via telnet (127.0.0.1:23)")
                return null
            } finally {
                telnet.disconnect()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Telnet indisponível para o reboot, tentando Shizuku", e)
        }
        // Caminho 2: Shizuku (servidor iniciado via telnet — também roda como root).
        if (Shizuku.pingBinder()) {
            ShizukuUtils.runCommandOnBackground(
                arrayOf("sh", "-c", "sleep 2; reboot"),
                null
            )
            Log.w(TAG, "Reboot da central enfileirado via Shizuku")
            return null
        }
        return "Não consegui reiniciar: o telnet local não respondeu e o serviço Shizuku " +
            "não está ativo. Use o botão físico de reset."
    }
}
