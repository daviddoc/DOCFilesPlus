package es.doc.docfilesplus

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.regex.Matcher

/** Renombrado masivo como en DOCFiles de escritorio: pasos en orden. Calcula los nombres y dice qué no puede hacerse. */
object Rename {
    enum class Do(val label: String) {
        REPLACE("Buscar y reemplazar"), INSERT("Insertar texto"), REMOVE("Quitar texto"), NUMBER("Numerar"),
        DATE("Poner la fecha"), CASE("Mayúsculas"), TEMPLATE("Plantilla")
    }
    enum class Part(val label: String) { NAME("Nombre"), EXTENSION("Extensión"), BOTH("Ambos") }
    enum class Case(val label: String) { LOWER("minúsculas"), UPPER("MAYÚSCULAS"), WORDS("Cada Palabra"), FIRST("Solo la primera") }
    enum class Place(val label: String) { BEFORE("Delante"), AFTER("Detrás"), INSTEAD("En su lugar") }
    enum class Source(val label: String) { TODAY("De hoy"), MODIFIED("Del archivo"), PHOTO("De la foto") }
    enum class Order(val label: String) { LIST("Como en la lista"), NAME("Por nombre"), MODIFIED("Por fecha"), PHOTO("Por fecha de la foto"), SIZE("Por tamaño") }

    data class Step(
        val does: Do,
        val on: Boolean = true,
        val part: Part = Part.NAME,
        val find: String = "",
        val replace: String = "",
        val regex: Boolean = false,
        val exact: Boolean = false,
        /** Lo que se inserta, o la plantilla. Admite las marcas. */
        val text: String = "",
        /** Posición, que empieza en 1. */
        val at: Int = 1,
        /** Cuántas letras se quitan. Sin cantidad, hasta el final. */
        val count: Int? = null,
        val fromEnd: Boolean = false,
        val case: Case = Case.LOWER,
        val place: Place = Place.AFTER,
        val start: Int = 1,
        val by: Int = 1,
        val digits: Int = 1,
        val perFolder: Boolean = false,
        /** Lo que separa el número o la fecha del nombre. */
        val gap: String = " ",
        val source: Source = Source.MODIFIED,
        val format: String = "AAAA-MM-DD",
    ) {
        /** ¿Cambia algo? Un paso a medio escribir no hace nada. */
        val active get() = on && when (does) {
            Do.REPLACE -> find.isNotEmpty()
            Do.INSERT, Do.TEMPLATE -> text.isNotEmpty()
            else -> true
        }

        fun toMap(): Map<String, String> = linkedMapOf(
            "does" to does.name, "on" to "$on", "part" to part.name, "find" to find, "replace" to replace, "regex" to "$regex",
            "exact" to "$exact", "text" to text, "at" to "$at", "count" to (count?.toString() ?: ""), "fromEnd" to "$fromEnd",
            "case" to case.name, "place" to place.name, "start" to "$start", "by" to "$by", "digits" to "$digits",
            "perFolder" to "$perFolder", "gap" to gap, "source" to source.name, "format" to format,
        )

        companion object {
            fun from(m: Map<String, String>): Step? {
                val does = Do.entries.firstOrNull { it.name == m["does"] } ?: return null
                val d = Step(does)
                fun <E : Enum<E>> pick(all: List<E>, key: String, other: E) = all.firstOrNull { it.name == m[key] } ?: other
                return Step(
                    does, m["on"] != "false", pick(Part.entries, "part", d.part), m["find"].orEmpty(), m["replace"].orEmpty(),
                    m["regex"] == "true", m["exact"] == "true", m["text"].orEmpty(), m["at"]?.toIntOrNull() ?: 1,
                    m["count"]?.toIntOrNull(), m["fromEnd"] == "true", pick(Case.entries, "case", d.case),
                    pick(Place.entries, "place", d.place), m["start"]?.toIntOrNull() ?: 1, m["by"]?.toIntOrNull() ?: 1,
                    m["digits"]?.toIntOrNull() ?: 1, m["perFolder"] == "true", m["gap"] ?: " ",
                    pick(Source.entries, "source", d.source), m["format"] ?: d.format,
                )
            }
        }
    }

    class Options(
        val order: Order = Order.LIST,
        val reverse: Boolean = false,
        /** Rutas que se han desmarcado: se quedan como están. */
        val skip: Set<String> = emptySet(),
        /** Nombres escritos a mano, por ruta. */
        val typed: Map<String, String> = emptyMap(),
        /** Cuándo se hizo cada foto, por ruta. */
        val photos: Map<String, LocalDateTime> = emptyMap(),
    )

    class Line(val item: RemoteItem, val name: String, val problem: String?)

    private val token = Regex("\\{(nombre|ext|carpeta|n|fecha|modificado|foto)(?::([^{}]*))?\\}")
    private const val BAD_SEARCH = "La búsqueda no es una expresión válida"
    private const val NO_PHOTO = "Sin fecha de foto"

    private class Problem(text: String) : Exception(text)

    /** [others] son los nombres de la carpeta que no se van a cambiar, en minúsculas. */
    fun plan(
        items: List<RemoteItem>, steps: List<Step>, others: (folder: String) -> Set<String>,
        options: Options = Options(), now: LocalDateTime = LocalDateTime.now(),
    ): List<Line> {
        // El número que le toca a cada uno, según el orden elegido y sin contar los desmarcados.
        val counted = ordered(items.filter { it.path !in options.skip }, options)
        val whole = counted.withIndex().associate { it.value.path to it.index }
        val inFolder = counted.groupBy { Paths.parent(it.path) }.values.flatMap { list -> list.withIndex().map { it.value.path to it.index } }.toMap()
        val names = items.map { item ->
            runCatching {
                when {
                    item.path in options.skip -> item.name
                    item.path in options.typed -> options.typed.getValue(item.path)
                    else -> name(item, steps.filter { it.active }, whole.getValue(item.path), inFolder.getValue(item.path), options, now)
                }
            }
        }
        val used = HashMap<String, Int>()
        items.indices.forEach { i ->
            names[i].getOrNull()?.let { used.merge(Paths.join(Paths.parent(items[i].path), it).lowercase(), 1, Int::plus) }
        }
        return items.mapIndexed { i, item ->
            val name = names[i].getOrElse { return@mapIndexed Line(item, item.name, (it as? Problem)?.message ?: BAD_SEARCH) }
            val folder = Paths.parent(item.path)
            val problem = (if (name == item.name) null else Paths.problem(name)) ?: when {
                used[Paths.join(folder, name).lowercase()]!! > 1 -> "Se repite"
                name != item.name && name.lowercase() in others(folder) -> "Ya existe"
                else -> null
            }
            Line(item, name, problem)
        }
    }

    private fun ordered(items: List<RemoteItem>, options: Options): List<RemoteItem> {
        val sorted = when (options.order) {
            Order.LIST -> items
            Order.NAME -> items.sortedWith { a, b -> Paths.natural.compare(a.name, b.name) }
            Order.MODIFIED -> items.sortedBy { it.time ?: Long.MAX_VALUE }
            Order.PHOTO -> items.sortedBy { options.photos[it.path] ?: LocalDateTime.MAX }
            Order.SIZE -> items.sortedBy { it.size }
        }
        return if (options.reverse) sorted.asReversed() else sorted
    }

    private fun name(item: RemoteItem, steps: List<Step>, index: Int, indexInFolder: Int, options: Options, now: LocalDateTime): String {
        val dot = if (item.isDir) -1 else item.name.lastIndexOf('.')
        var base = if (dot > 0) item.name.substring(0, dot) else item.name
        var ext = if (dot > 0) item.name.substring(dot + 1) else ""
        for (step in steps) {
            val n = if (step.perFolder) indexInFolder else index
            fun change(text: String) = apply(step, text, item, base, ext, n, options, now)
            when (step.part) {
                Part.NAME -> base = change(base)
                Part.EXTENSION -> if (ext.isNotEmpty()) ext = change(ext)
                Part.BOTH -> {
                    val all = change(if (ext.isEmpty()) base else "$base.$ext")
                    val at = if (item.isDir) -1 else all.lastIndexOf('.')
                    base = if (at > 0) all.substring(0, at) else all
                    ext = if (at > 0) all.substring(at + 1) else ""
                }
            }
        }
        return if (ext.isEmpty()) base else "$base.$ext"
    }

    private fun apply(step: Step, text: String, item: RemoteItem, base: String, ext: String, index: Int, options: Options, now: LocalDateTime): String {
        fun modified() = item.time?.let { LocalDateTime.ofInstant(Instant.ofEpochMilli(it), ZoneId.systemDefault()) }
        fun photo() = options.photos[item.path] ?: throw Problem(NO_PHOTO)
        fun day(at: LocalDateTime?, format: String?) = at?.let { stamp(it, format?.ifEmpty { null } ?: "AAAA-MM-DD") }.orEmpty()
        fun fill(pattern: String) = token.replace(pattern) { m ->
            val extra = m.groups[2]?.value
            when (m.groupValues[1]) {
                "nombre" -> if (step.part == Part.NAME) text else base
                "ext" -> ext
                "carpeta" -> Paths.name(Paths.parent(item.path))
                "n" -> (step.start + index * step.by).toString().padStart((extra?.toIntOrNull() ?: 1).coerceIn(1, 12), '0')
                "fecha" -> day(now, extra)
                "modificado" -> day(modified(), extra)
                else -> day(photo(), extra)
            }
        }
        fun beside(piece: String) = when (step.place) {
            Place.BEFORE -> piece + step.gap + text
            Place.AFTER -> text + step.gap + piece
            Place.INSTEAD -> piece
        }
        return when (step.does) {
            Do.REPLACE -> {
                val find = Regex(
                    if (step.regex) step.find else Regex.escape(step.find),
                    if (step.exact) emptySet() else setOf(RegexOption.IGNORE_CASE),
                )
                find.replace(text, if (step.regex) step.replace else Matcher.quoteReplacement(step.replace))
            }
            Do.INSERT -> insert(text, fill(step.text), step.at, step.fromEnd)
            Do.REMOVE -> remove(text, step.at, step.count, step.fromEnd)
            Do.NUMBER -> beside((step.start + index * step.by).toString().padStart(step.digits.coerceIn(1, 12), '0'))
            Do.DATE -> beside(
                when (step.source) {
                    Source.TODAY -> stamp(now, step.format)
                    Source.MODIFIED -> modified()?.let { stamp(it, step.format) } ?: throw Problem("Sin fecha")
                    Source.PHOTO -> stamp(photo(), step.format)
                },
            )
            Do.CASE -> when (step.case) {
                Case.LOWER -> text.lowercase()
                Case.UPPER -> text.uppercase()
                Case.FIRST -> text.lowercase().replaceFirstChar { it.uppercase() }
                Case.WORDS -> Regex("\\p{L}[\\p{L}\\p{M}'’]*").replace(text.lowercase()) { it.value.replaceFirstChar { c -> c.uppercase() } }
            }
            Do.TEMPLATE -> fill(step.text)
        }
    }

    /** Una fecha escrita con AAAA, AA, MM, DD, hh, mm y ss. Lo demás se copia tal cual. */
    fun stamp(at: LocalDateTime, format: String): String =
        Regex("AAAA|AA|MM|DD|hh|mm|ss").replace(format) { m ->
            DateTimeFormatter.ofPattern(
                when (m.value) { "AAAA" -> "yyyy"; "AA" -> "yy"; "DD" -> "dd"; "hh" -> "HH"; else -> m.value },
            ).format(at)
        }

    // Se cuenta por letras completas, para no partir un emoji.

    private fun remove(text: String, at: Int, count: Int?, fromEnd: Boolean): String {
        val letters = text.codePoints().toArray()
        val skip = (at - 1).coerceIn(0, letters.size)
        val size = (count ?: letters.size).coerceIn(0, letters.size - skip)
        val from = if (fromEnd) letters.size - skip - size else skip
        return String(letters, 0, from) + String(letters, from + size, letters.size - from - size)
    }

    private fun insert(text: String, piece: String, at: Int, fromEnd: Boolean): String {
        val letters = text.codePoints().toArray()
        val skip = (at - 1).coerceIn(0, letters.size)
        val place = if (fromEnd) letters.size - skip else skip
        return String(letters, 0, place) + piece + String(letters, place, letters.size - place)
    }

    /**
     * Pasos para hacerlo sin pisar nada. Primero lo más hondo, para que al cambiar una carpeta ya esté
     * hecho lo de dentro. Si un nombre nuevo lo tiene ahora otro de la lista (a pasa a b y b pasa a c,
     * o se intercambian), ese otro pasa antes por un nombre temporal.
     */
    fun steps(lines: List<Line>, temporary: (RemoteItem) -> String): List<Triple<RemoteItem, String, String>> =
        deepest(lines).groupBy { depth(it.item.path) }.values.flatMap { level(it, temporary) }

    /** Los que cambian, en el orden en que se hacen. */
    fun deepest(lines: List<Line>) = lines.filter { it.name != it.item.name }.sortedByDescending { depth(it.item.path) }

    private fun depth(path: String) = path.count { it == '/' }

    private fun level(changes: List<Line>, temporary: (RemoteItem) -> String): List<Triple<RemoteItem, String, String>> {
        val current = changes.associateBy { it.item.path.lowercase() }
        val first = ArrayList<Triple<RemoteItem, String, String>>()
        val then = ArrayList<Triple<RemoteItem, String, String>>()
        for (line in changes) {
            val folder = Paths.parent(line.item.path)
            val target = Paths.join(folder, line.name)
            // ¿Quiere alguien el nombre que este tiene ahora?
            val wanted = changes.any { it !== line && Paths.join(Paths.parent(it.item.path), it.name).equals(line.item.path, true) }
            if (wanted && current.containsKey(line.item.path.lowercase())) {
                val step = Paths.join(folder, temporary(line.item))
                first += Triple(line.item, line.item.path, step)
                then += Triple(line.item, step, target)
            } else {
                then += Triple(line.item, line.item.path, target)
            }
        }
        return first + then
    }
}
