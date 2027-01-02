package es.doc.docfilesplus

import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/** Día en que cambió, o null si no se sabe. */
fun RemoteItem.day(zone: ZoneId = ZoneId.systemDefault()): LocalDate? =
    time?.let { day(it, zone) }

private fun day(time: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(time).atZone(zone).toLocalDate()

/**
 * Lo escrito en el filtro, con las mismas reglas que DOCFiles de escritorio: palabras del nombre y, entre
 * ellas, datos como «:hoy», «:foto» o «>10mb». Una barra al final deja solo las carpetas.
 */
class Query(text: String, today: LocalDate = LocalDate.now(), private val zone: ZoneId = ZoneId.systemDefault()) {
    private var more: Long? = null
    private var less: Long? = null
    /** Basta con uno de los tramos. El último día está incluido. */
    private val days = ArrayList<ClosedRange<LocalDate>>()
    private val kinds = HashSet<String>()
    private val onlyFolders: Boolean
    private val words: List<(String) -> Boolean>

    init {
        val slash = text.trimEnd().endsWith("/")
        onlyFolders = slash
        val all = Paths.normal(text).split(blank).map { it.trimEnd('/') }.filter { it.isNotEmpty() }
        // Un dato a medias no quita nada todavía.
        all.filter(::marked).forEach { read(it, today) }
        words = all.filterNot(::marked).map(Paths::matcher)
    }

    /** No pide nada: buscar así lo enseñaría todo. */
    val isEmpty get() = words.isEmpty() && more == null && less == null && days.isEmpty() && kinds.isEmpty()

    /** [folder] es la ruta desde donde se busca: alguna de las palabras puede estar en ella. */
    fun matches(item: RemoteItem, folder: String = ""): Boolean {
        if (item.isDir && (more != null || less != null) || onlyFolders && !item.isDir) return false
        if (kinds.isNotEmpty() && (if (item.isDir) "carpeta" else kind(item.name)) !in kinds) return false
        if (more != null || less != null) {
            // De un documento de Google no se sabe el tamaño.
            if (item.size < 0 || more?.let { item.size <= it } == true || less?.let { item.size >= it } == true) return false
        }
        if (days.isNotEmpty() && item.day(zone)?.let { d -> days.any { d in it } } != true) return false
        if (words.isEmpty()) return true
        val named = words.map { it(item.name) }
        return named.all { it } || folder.isNotEmpty() && named.any { it } &&
            words.indices.all { i -> named[i] || folder.split('/').any(words[i]) }
    }

    private fun read(word: String, today: LocalDate): Boolean {
        val rest = word.drop(1)
        if (word[0] != ':') {
            val bytes = bytes(rest) ?: return false
            if (word[0] == '>') more = bytes else less = bytes
            return true
        }
        days(rest, today)?.let { return days.add(it) }
        val fact = FACTS.firstOrNull { Paths.normal(it.text.drop(1)) == rest || rest in it.also } ?: return false
        return kinds.add(Paths.normal(fact.text.drop(1)))
    }

    /** Lo que se puede poner, otras formas de decirlo y qué es. */
    class Fact(val text: String, val about: String, vararg val also: String)

    companion object {
        private val blank = Regex("\\s+")
        private val amount = Regex("([0-9]*[.,]?[0-9]+|[0-9]+[.,])([a-z]*)")

        val FACTS = listOf(
            Fact(":hoy", "Cambiado hoy"),
            Fact(":ayer", "Cambiado ayer"),
            Fact(":7d", "En los últimos 7 días, o los que pongas"),
            Fact(":semana", "Desde el lunes"),
            Fact(":mes", "Este mes"),
            Fact(":año", "Este año"),
            Fact(":foto", "Imágenes", "fotos", "imagen", "imagenes"),
            Fact(":vídeo", "Vídeos", "videos"),
            Fact(":audio", "Audio", "audios", "musica"),
            Fact(":doc", "Documentos", "docs", "documento", "documentos"),
            Fact(":código", "Código"),
            Fact(":zip", "Comprimidos", "comprimido", "comprimidos"),
            Fact(":programa", "Programas", "programas"),
            Fact(":carpeta", "Carpetas", "carpetas"),
            Fact(">1mb", "Más de 1 MB"),
            Fact(">10mb", "Más de 10 MB"),
            Fact(">100mb", "Más de 100 MB"),
            Fact(">1gb", "Más de 1 GB"),
            Fact("<1mb", "Menos de 1 MB"),
            Fact("<500kb", "Menos de 500 KB"),
        )

        private fun marked(word: String) = word[0] in ":<>"

        private fun bytes(text: String): Long? {
            val (number, unit) = amount.matchEntire(text)?.destructured ?: return null
            val by = when (unit) {
                "b" -> 1L
                "k", "kb" -> 1L shl 10
                // Sin unidad, megas: es en lo que se piensa.
                "", "m", "mb" -> 1L shl 20
                "g", "gb" -> 1L shl 30
                "t", "tb" -> 1L shl 40
                else -> return null
            }
            return number.replace(',', '.').toDoubleOrNull()?.let { (it * by).toLong() }
        }

        private fun days(word: String, today: LocalDate): ClosedRange<LocalDate>? {
            when (word) {
                "hoy" -> return today..today
                "ayer" -> return today.minusDays(1).let { it..it }
                "semana" -> return today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))..today
                "mes" -> return today.withDayOfMonth(1)..today
                "ano" -> return today.withDayOfYear(1)..today
            }
            if (word.endsWith("d")) return word.dropLast(1).toIntOrNull()?.takeIf { it in 1..100_000 }?.let { today.minusDays(it - 1L)..today }
            val parts = word.split('-')
            if (parts.size > 3 || parts[0].length != 4 || parts.drop(1).any { it.length !in 1..2 } || parts.any { p -> p.any { it !in '0'..'9' } }) return null
            val n = parts.map { it.toInt() }
            return try {
                val first = LocalDate.of(n[0], n.getOrElse(1) { 1 }, n.getOrElse(2) { 1 })
                first..when (n.size) {
                    1 -> first.plusYears(1).minusDays(1)
                    2 -> first.plusMonths(1).minusDays(1)
                    else -> first
                }
            } catch (e: DateTimeException) {
                null
            }
        }

        /** De qué clase es por su extensión, o null. */
        fun kind(name: String): String? = when (Paths.extension(name)) {
            "jpg", "jpeg", "png", "gif", "webp", "bmp", "svg", "tif", "tiff", "heic", "heif", "avif", "ico", "raw", "cr2", "nef", "arw", "dng", "psd", "xcf", "kra", "ai" -> "foto"
            "mp4", "mkv", "avi", "mov", "webm", "m4v", "mpg", "mpeg", "wmv", "ogv", "3gp", "flv" -> "video"
            "mp3", "m4a", "aac", "flac", "wav", "ogg", "oga", "opus", "wma", "aif", "aiff", "mid" -> "audio"
            "pdf", "doc", "docx", "odt", "rtf", "xls", "xlsx", "ods", "csv", "ppt", "pptx", "odp", "txt", "md", "log", "epub", "tex" -> "doc"
            "rs", "c", "h", "cpp", "cs", "java", "kt", "js", "ts", "jsx", "tsx", "py", "sh", "ps1", "html", "htm", "css", "scss", "json", "xml", "toml", "yaml", "yml", "sql", "php", "go", "rb", "lua" -> "codigo"
            "zip", "7z", "rar", "tar", "gz", "tgz", "bz2", "xz", "zst", "iso", "jar", "deb", "rpm" -> "zip"
            "exe", "msi", "dll", "so", "appimage", "apk", "dmg", "bat", "cmd" -> "programa"
            else -> null
        }

        private fun last(text: String) = if (text.isEmpty() || text.last().isWhitespace()) "" else text.split(blank).last()

        /** Lo que se puede añadir. Con un dato a medio escribir, solo lo que empieza así. */
        fun hints(text: String, today: LocalDate = LocalDate.now()): List<Fact> {
            val word = Paths.normal(last(text))
            if (word.isEmpty() || !marked(word) || Query("").read(word, today)) return FACTS
            return FACTS.filter { f ->
                Paths.normal(f.text).startsWith(word) || word.length > 1 && word[0] == ':' && f.also.any { it.startsWith(word.drop(1)) }
            }
        }

        fun has(text: String, fact: Fact) = text.split(blank).any { Paths.normal(it) == Paths.normal(fact.text) }

        /** Añade [fact], o lo quita si ya estaba. Si se estaba escribiendo un dato, ocupa su lugar. */
        fun toggle(text: String, fact: Fact, today: LocalDate = LocalDate.now()): String {
            val words = text.split(blank).filter { it.isNotEmpty() }
            val word = Paths.normal(last(text))
            val rest = when {
                has(text, fact) -> return words.filterNot { Paths.normal(it) == Paths.normal(fact.text) }.joinToString("") { "$it " }
                word.isNotEmpty() && marked(word) && !Query("").read(word, today) -> words.dropLast(1)
                else -> words
            }
            // Dos fechas o dos tipos suman, pero de tamaño solo cuenta el último de cada signo.
            return (rest.filterNot { fact.text[0] != ':' && it[0] == fact.text[0] } + fact.text).joinToString("") { "$it " }
        }
    }
}

enum class Sort { NAME, SIZE, DATE, TYPE }

/** Las fechas de las listas, con las mismas reglas que DOCFiles de escritorio. */
object Days {
    private val spanish = Locale("es", "ES")

    /** El grupo de una fecha: su orden, de lo más nuevo a lo más viejo, y cómo se llama. */
    fun group(day: LocalDate?, today: LocalDate): Pair<Int, String> {
        if (day == null) return Int.MAX_VALUE to "Sin fecha"
        // La semana empieza el lunes.
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val months = (today.year - day.year) * 12 + today.monthValue - day.monthValue
        return when {
            // Un reloj adelantado: sigue siendo lo último.
            day >= today -> 0 to "Hoy"
            day == today.minusDays(1) -> 1 to "Ayer"
            day >= monday -> 2 to "Esta semana"
            day >= monday.minusWeeks(1) -> 3 to "La semana pasada"
            months == 0 -> 4 to "Este mes"
            months == 1 -> 5 to "El mes pasado"
            else -> months + 5 to day.month.getDisplayName(TextStyle.FULL_STANDALONE, spanish).replaceFirstChar { it.uppercase() } + " de ${day.year}"
        }
    }

    /** «Ahora mismo» y «Hace 7 minutos» durante la primera hora; después, nada. */
    fun fresh(time: Long?, now: Long = System.currentTimeMillis()): String? {
        // Un reloj que va unos segundos por delante también es ahora.
        if (time == null || time - now >= MINUTE) return null
        return when (val ago = maxOf(0, now - time) / MINUTE) {
            0L -> "Ahora mismo"
            1L -> "Hace 1 minuto"
            in 2..59 -> "Hace $ago minutos"
            else -> null
        }
    }

    /** Lo que falta para que [fresh] diga otra cosa. */
    fun next(time: Long, now: Long = System.currentTimeMillis()) = MINUTE - maxOf(0, now - time) % MINUTE + 200

    /** Reparte una lista, ya ordenada, en sus grupos. Con las carpetas delante, van juntas en el suyo. */
    fun split(
        items: List<RemoteItem>, foldersFirst: Boolean, today: LocalDate = LocalDate.now(), zone: ZoneId = ZoneId.systemDefault(),
        time: (RemoteItem) -> Long? = RemoteItem::time,
    ): List<Pair<String, List<RemoteItem>>> {
        val groups = LinkedHashMap<String, ArrayList<RemoteItem>>()
        for (item in items) {
            val title = if (foldersFirst && item.isDir) "Carpetas" else group(time(item)?.let { day(it, zone) }, today).second
            groups.getOrPut(title) { ArrayList() } += item
        }
        return groups.map { it.key to it.value }
    }

    /** El orden de una lista. Agrupada, los grupos van siempre de lo más nuevo a lo más viejo, y lo elegido ordena dentro de cada uno. */
    fun order(
        items: List<RemoteItem>, sort: Sort, up: Boolean, grouped: Boolean, foldersFirst: Boolean, pins: List<String> = emptyList(),
        today: LocalDate = LocalDate.now(), zone: ZoneId = ZoneId.systemDefault(),
        foldersByName: Boolean = false,
        /** La fecha de cada uno. En las fotos puede ser la de cuando se hicieron. */
        time: (RemoteItem) -> Long? = RemoteItem::time,
    ): List<RemoteItem> {
        val names = Comparator<RemoteItem> { a, b -> Paths.natural.compare(a.name, b.name) }
        val by: Comparator<RemoteItem> = when (sort) {
            Sort.NAME -> names
            Sort.SIZE -> compareBy { if (it.isDir) 0 else it.size }
            Sort.DATE -> compareBy { time(it) ?: Long.MIN_VALUE }
            Sort.TYPE -> compareBy { if (it.isDir) "" else Paths.extension(it.name) }
        }
        val chosen = (if (up) by else by.reversed()).then(names)
        val ranks = if (grouped) items.associate { it.path to group(time(it)?.let { t -> day(t, zone) }, today).first } else emptyMap()
        val places = pins.withIndex().associate { it.value to it.index }
        return items.sortedWith { a, b ->
            val p = places[a.name] ?: Int.MAX_VALUE
            val q = places[b.name] ?: Int.MAX_VALUE
            when {
                p != q -> p.compareTo(q)
                foldersFirst && a.isDir != b.isDir -> if (a.isDir) -1 else 1
                // Entre carpetas puede mandar siempre el nombre: lo elegido ordena entonces solo los archivos.
                foldersFirst && foldersByName && a.isDir && b.isDir -> names.compare(a, b)
                // Con las carpetas delante, van en un solo grupo.
                grouped && !(foldersFirst && a.isDir) && ranks[a.path] != ranks[b.path] -> ranks.getValue(a.path).compareTo(ranks.getValue(b.path))
                else -> chosen.compare(a, b)
            }
        }
    }

    private const val MINUTE = 60_000L
}
