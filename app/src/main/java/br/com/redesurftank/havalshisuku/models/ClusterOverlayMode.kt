package br.com.redesurftank.havalshisuku.models

/**
 * Camada usada para cobrir o cluster nativo quando o espelhamento está ligado.
 * O usuário troca na aba Telas para descobrir qual camada a central aceita.
 */
enum class ClusterOverlayMode(val key: String, val label: String, val description: String) {
    NONE(
        "none",
        "Nenhum",
        "Mantém o cluster nativo visível; o espelhamento fica na janela normal do app."
    ),
    APP(
        "app",
        "Janela do app",
        "Sobreposição TYPE_APPLICATION_OVERLAY: preta, acima das activities."
    ),
    SYSTEM(
        "system",
        "Janela de sistema",
        "Sobreposição TYPE_SYSTEM_ALERT: testa a camada de janelas de sistema."
    ),
    ACTIVITY(
        "activity",
        "Activity no cluster",
        "Abre uma Activity full-screen no Display 1 via Shizuku. Nesta versão de teste mostra só o mapa, sem A/C/alertas."
    );

    companion object {
        fun fromKey(key: String?): ClusterOverlayMode =
            entries.firstOrNull { it.key == key } ?: APP
    }
}
