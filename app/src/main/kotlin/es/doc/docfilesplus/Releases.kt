package es.doc.docfilesplus

/** Decide si una release de GitHub sirve para actualizar. Sin Android ni red, para poder probarlo. */
object Releases {
    class Asset(val url: String, val size: Long)
    class Release(val tag: String, val draft: Boolean, val prerelease: Boolean, val assets: Map<String, Asset>)
    class Manifest(
        val version: String, val tag: String, val platform: String, val arch: String,
        val file: String, val size: Long, val sha256: String, val code: Long,
    )

    const val PLATFORM = "android"
    const val ARCH = "arm64"
    const val MANIFEST = "DOCFilesPlus-$PLATFORM-$ARCH.json"

    private val shape = Regex("(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})(?:-([0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*))?(?:\\+[0-9A-Za-z.-]+)?")

    fun isVersion(text: String) = shape.matches(text)

    /** Orden de SemVer: 1.9.0 < 1.10.0 y 2.0.0-beta < 2.0.0. */
    fun compare(a: String, b: String): Int {
        val x = requireNotNull(shape.matchEntire(a)) { "Versión no válida: $a" }.groupValues
        val y = requireNotNull(shape.matchEntire(b)) { "Versión no válida: $b" }.groupValues
        for (i in 1..3) x[i].toInt().compareTo(y[i].toInt()).let { if (it != 0) return it }
        if (x[4].isEmpty() || y[4].isEmpty()) return y[4].length.coerceAtMost(1) - x[4].length.coerceAtMost(1)
        val p = x[4].split('.')
        val q = y[4].split('.')
        for (i in 0 until minOf(p.size, q.size)) {
            val m = p[i].takeIf { s -> s.all { it in '0'..'9' } }?.toBigInteger()
            val n = q[i].takeIf { s -> s.all { it in '0'..'9' } }?.toBigInteger()
            val order = if (m != null && n != null) m.compareTo(n) else if (m != null) -1 else if (n != null) 1 else p[i].compareTo(q[i])
            if (order != 0) return order
        }
        return p.size - q.size
    }

    /** ¿Es más nueva que la [installed]? Un borrador, una prueba o una etiqueta rara no se ofrecen nunca. */
    fun isNewer(release: Release, installed: String): Boolean {
        val version = release.tag.removePrefix("v")
        return !release.draft && !release.prerelease && release.tag.startsWith("v") && isVersion(version) && isVersion(installed) && compare(version, installed) > 0
    }

    /** Las descargas solo pueden venir de esa misma release. */
    fun isOwn(url: String, base: String, tag: String) = url.startsWith("$base$tag/") && ".." !in url

    /** Lo que no cuadra, o null si se puede ofrecer. */
    fun problem(release: Release, m: Manifest, base: String, installedCode: Long): String? {
        val asset = release.assets[m.file]
        return when {
            m.tag != release.tag || "v${m.version}" != release.tag -> "El manifiesto es de otra versión"
            m.platform != PLATFORM || m.arch != ARCH -> "El manifiesto es de otra plataforma"
            !Regex("[A-Za-z0-9._-]+\\.apk").matches(m.file) || asset == null -> "Falta el archivo que nombra el manifiesto"
            m.size <= 0 || asset.size != m.size -> "El tamaño no coincide"
            !isOwn(asset.url, base, release.tag) -> "La dirección de descarga no es la de siempre"
            !Regex("[0-9a-f]{64}").matches(m.sha256) -> "La huella no es válida"
            m.code <= installedCode -> "Android no la aceptaría como más nueva"
            else -> null
        }
    }
}
