package es.doc.docfilesplus

/** Lo que se le cuenta a la persona de cada archivo editado, con las mismas palabras en todas partes. */
object Status {
    enum class Look { FAILED, CONFLICT, UPLOADING, WAITING, DONE }

    /** [text] dice el motivo en pocas palabras. */
    data class Mark(val look: Look, val text: String)

    /** Lo más importante de todo lo que hay, para el icono de la cabecera. */
    data class Summary(val look: Look, val count: Int, val text: String)

    // Fallos de la red o del servidor que se arreglan solos: se reintentan sin que nadie haga nada.
    private val passing = listOf(
        "no se llega a",         "no such host", "timeout", "timed out", "deadline exceeded", "connection refused", "connection reset", "unreachable",
        "no route to host", "broken pipe", "eof", "dial tcp", "unable to resolve", "network", "use of closed",
        "ratelimitexceeded", "quota exceeded", "rate_limit", "too many requests", "toomanyrequests", "service unavailable", "servicenotavailable",
    )

    fun isPassing(error: String) = error.lowercase().let { text -> passing.any { it in text } }

    fun of(item: WorkItem, online: Boolean): Mark = when (item.state) {
        SyncState.SYNCED -> Mark(Look.DONE, "Subido")
        SyncState.UPLOADING -> Mark(Look.UPLOADING, "Subiendo")
        SyncState.CONFLICT -> Mark(Look.CONFLICT, "Hay dos versiones")
        SyncState.PENDING -> Mark(Look.WAITING, if (online) "En cola para subir" else "Esperando la red")
        SyncState.ERROR -> when {
            !online -> Mark(Look.WAITING, "Esperando la red")
            isPassing(item.error) -> Mark(Look.WAITING, "El servidor no responde. Se reintentará")
            else -> Mark(Look.FAILED, why(item.error))
        }
    }

    private fun why(error: String): String {
        val text = error.lowercase()
        fun any(vararg parts: String) = parts.any { it in text }
        return when {
            any("logon", "530 ", "user name or authentication") -> "No acepta el usuario o la contraseña"
            any("invalid_grant", "invalid_token", "token expired", "couldn't fetch token") -> "La sesión ha caducado"
            any("no está conectado") -> "Sin conectar"
            any("archivo vacío") -> "Está vacío. Revísalo"
            any("no coincide") -> "No ha llegado bien. Se reintentará"
            any("no space", "insufficient", "quotalimitreached", "disk full") -> "No queda espacio"
            any("access denied", "accessdenied", "permission denied", "forbidden") -> "No hay permiso para escribir"
            else -> "No se ha podido subir"
        }
    }

    /** Un aviso ya visto no vuelve a salir, pero sí si ese archivo tiene otro conflicto. */
    fun key(item: WorkItem) = "${item.id} ${item.remotePath}"

    /** Con todo subido y visto, null. */
    fun summary(items: List<WorkItem>, seen: Set<String>, online: Boolean): Summary? {
        val marks = items.filter { it.state != SyncState.CONFLICT || key(it) !in seen }.map { of(it, online) }.filter { it.look != Look.DONE }
        if (marks.isEmpty()) return null
        fun files(n: Int) = if (n == 1) "1 archivo" else "$n archivos"
        val bad = marks.filter { it.look == Look.FAILED || it.look == Look.CONFLICT }
        val moving = marks.size - bad.size
        return when {
            bad.isNotEmpty() -> Summary(Look.FAILED, bad.size, if (bad.size == 1) bad[0].text else "${bad.size} necesitan tu atención")
            marks.any { it.look == Look.UPLOADING } -> Summary(Look.UPLOADING, moving, "Subiendo ${files(moving)}")
            else -> Summary(Look.WAITING, moving, if (moving == 1) marks[0].text else "${files(moving)} esperando")
        }
    }
}
