package es.doc.docfilesplus

import java.io.IOException
import java.time.Instant
import kotlin.math.abs

/** Algo que se va a dejar en una carpeta donde ya hay otra cosa con ese nombre. [inside]: lo repetido dentro, si los dos son carpetas. */
class Conflict(val from: RemoteItem, val there: RemoteItem, val inside: List<Conflict> = emptyList()) {
    enum class Choice { REPLACE, MERGE, BOTH, SKIP }

    val folders = from.isDir && there.isDir

    /** Lo que hay tiene cambios sin subir: sustituirlo los perdería. */
    var locked = false

    /** Se conocen las dos fechas. */
    val dated = listOf(from, there).all { runCatching { Instant.parse(it.modified) }.isSuccess }

    /** Positivo si lo nuevo es más reciente, negativo si lo es lo que hay y 0 si no se sabe o es igual. */
    val age: Long = runCatching { Instant.parse(from.modified).toEpochMilli() - Instant.parse(there.modified).toEpochMilli() }.getOrNull()?.takeIf { abs(it) > SAME_MS } ?: 0

    /** Mismo tamaño y misma fecha. Con [differ] se desmiente después de leerlos. */
    var same = !from.isDir && !there.isDir && from.size >= 0 && from.size == there.size && age == 0L && from.modified.isNotEmpty() && there.modified.isNotEmpty()
        private set

    /** Tienen el mismo tamaño y fecha, pero no el mismo contenido. */
    fun differ() {
        same = false
        choice = Choice.BOTH
    }

    val options: List<Choice>
        get() = when {
            folders -> listOf(Choice.MERGE, Choice.BOTH, Choice.SKIP)
            // Un archivo no ocupa el sitio de una carpeta, ni al revés.
            from.isDir != there.isDir || locked -> listOf(Choice.BOTH, Choice.SKIP)
            else -> listOf(Choice.REPLACE, Choice.BOTH, Choice.SKIP)
        }

    /** De entrada no se sustituye nada. */
    var choice = if (folders) Choice.MERGE else if (same) Choice.SKIP else Choice.BOTH

    /** Este y, si se combina, los de dentro. */
    fun shown(): List<Conflict> = listOf(this) + if (choice == Choice.MERGE) inside.flatMap { it.shown() } else emptyList()
    fun all(): List<Conflict> = listOf(this) + inside.flatMap { it.all() }

    companion object {
        /** Compara dos archivos del mismo tamaño. */
        fun equal(a: java.io.File, b: java.io.File, watch: Watch): Boolean = a.inputStream().use { x ->
            b.inputStream().use { y ->
                val one = ByteArray(256 * 1024)
                val two = ByteArray(one.size)
                while (true) {
                    watch.check()
                    val n = fill(x, one)
                    if (n != fill(y, two)) return false
                    if (n == 0) return true
                    for (i in 0 until n) if (one[i] != two[i]) return false
                }
                @Suppress("UNREACHABLE_CODE") false
            }
        }

        /** InputStream.readNBytes no existe antes de Android 13. */
        private fun fill(from: java.io.InputStream, into: ByteArray): Int {
            var n = 0
            while (n < into.size) {
                val read = from.read(into, n, into.size - n)
                if (read < 0) break
                n += read
            }
            return n
        }

        /** FAT guarda las fechas de dos en dos segundos. */
        private const val SAME_MS = 2_000L

        /** Busca lo repetido. Solo entra en las carpetas que están en los dos sitios. */
        fun find(items: List<RemoteItem>, folder: String, watch: Watch, list: (String) -> List<RemoteItem>): List<Conflict> {
            watch.check()
            if (items.isEmpty()) return emptyList()
            val there = list(folder).associateBy { it.name.lowercase() }
            val seen = HashSet<String>()
            return items.mapNotNull { item ->
                val name = item.name.lowercase()
                val other = there[name] ?: return@mapNotNull null
                // Si vienen dos con el mismo nombre, el segundo se guarda siempre con otro.
                if (!seen.add(name)) return@mapNotNull null
                Conflict(item, other, if (item.isDir && other.isDir) find(list(item.path), other.path, watch, list) else emptyList())
            }
        }
    }
}

/** Las preguntas sobre lo repetido, de una en una. */
class Questions(private val conflicts: List<Conflict>) {
    enum class Answer { BOTH, SKIP, REPLACE, NEWER, MERGE }

    private val answered = HashSet<Conflict>()
    private fun asked() = conflicts.flatMap { it.shown() }

    /** La siguiente sin contestar, o null si ya están todas. Lo de dentro de una carpeta solo se pregunta si se combina. */
    val current get() = asked().firstOrNull { it !in answered }
    val total get() = asked().size
    val position get() = asked().count { it in answered } + 1

    /** Las que quedan como la actual, con ella: archivos si es un archivo, carpetas si es una carpeta. */
    fun alike(): List<Conflict> = current?.let { now -> asked().filter { it !in answered && it.folders == now.folders } }.orEmpty()

    fun answers(conflict: Conflict): List<Answer> = when {
        conflict.folders -> listOf(Answer.MERGE, Answer.BOTH, Answer.SKIP)
        Conflict.Choice.REPLACE in conflict.options -> listOf(Answer.BOTH, Answer.SKIP, Answer.REPLACE, Answer.NEWER)
        else -> listOf(Answer.BOTH, Answer.SKIP)
    }

    /** Con [toAll], también a las demás como esta. Las que no admiten esa respuesta se siguen preguntando. */
    fun answer(answer: Answer, toAll: Boolean) {
        val now = current ?: return
        for (conflict in if (toAll) alike().filter { answer in answers(it) } else listOf(now)) {
            conflict.choice = when (answer) {
                Answer.BOTH -> Conflict.Choice.BOTH
                Answer.SKIP -> Conflict.Choice.SKIP
                Answer.REPLACE -> Conflict.Choice.REPLACE
                Answer.MERGE -> Conflict.Choice.MERGE
                // Sin las dos fechas no se sabe cuál es más nuevo: se quedan los dos.
                Answer.NEWER -> if (!conflict.dated) Conflict.Choice.BOTH else if (conflict.age > 0) Conflict.Choice.REPLACE else Conflict.Choice.SKIP
            }
            answered += conflict
        }
    }
}

/** Deja archivos y carpetas en su sitio según lo elegido. Nunca escribe encima: lo que se sustituye se quita cuando lo nuevo ya está entero al lado. */
class Placing(private val work: Work, private val moving: Boolean, private val watch: Watch) {
    interface Work {
        fun list(path: String): List<RemoteItem>
        /** Copia o mueve a un sitio libre. */
        fun put(item: RemoteItem, to: String)
        /** Falla si [path] no se puede sustituir ahora. */
        fun check(path: String)
        /** Quita lo que hay en [path] y pone ahí [step], que está en la misma carpeta. */
        fun swap(step: String, path: String)
        /** Quita una carpeta de la que ya se ha movido todo. */
        fun dropEmpty(path: String)
    }

    class Placed(val from: RemoteItem, val to: String, val replaced: Boolean)

    val placed = ArrayList<Placed>()
    val problems = ArrayList<String>()
    /** Carpetas de origen que se han quitado al quedarse vacías. */
    val emptied = ArrayList<String>()
    var skipped = 0
        private set

    /** [taken]: los nombres de [folder], en minúsculas. */
    fun place(item: RemoteItem, folder: String, conflict: Conflict?, taken: MutableSet<String>) {
        watch.check()
        fun free(name: String) = Paths.free(name, item.isDir) { it.lowercase() in taken }
        val there = item.name.lowercase() in taken
        when (if (conflict == null) null else conflict.choice) {
            Conflict.Choice.SKIP -> skipped++
            Conflict.Choice.MERGE -> if (there) merge(item, conflict!!) else simply(item, folder, item.name, taken)
            Conflict.Choice.REPLACE -> if (there) replace(item, folder, conflict!!, taken) else simply(item, folder, item.name, taken)
            else -> simply(item, folder, free(item.name), taken)
        }
    }

    private fun simply(item: RemoteItem, folder: String, name: String, taken: MutableSet<String>) {
        val to = Paths.join(folder, name)
        work.put(item, to)
        taken += name.lowercase()
        placed += Placed(item, to, false)
    }

    private fun replace(item: RemoteItem, folder: String, conflict: Conflict, taken: MutableSet<String>) {
        val target = conflict.there.path
        work.check(target)
        val dot = item.name.lastIndexOf('.').takeIf { it > 0 } ?: item.name.length
        val step = Paths.free(item.name.substring(0, dot) + " (nuevo)" + item.name.substring(dot), false) { it.lowercase() in taken }
        work.put(item, Paths.join(folder, step))
        try {
            work.swap(Paths.join(folder, step), target)
        } catch (e: Exception) {
            taken += step.lowercase()
            placed += Placed(item, Paths.join(folder, step), false)
            throw IOException("No se ha podido quitar el que había. El nuevo ha quedado al lado, como «$step». ${e.message.orEmpty()}".trim(), e)
        }
        placed += Placed(item, target, true)
    }

    private fun merge(item: RemoteItem, conflict: Conflict) {
        val target = conflict.there.path
        val taken = work.list(target).map { it.name.lowercase() }.toMutableSet()
        for (child in work.list(item.path)) {
            try {
                place(child, target, conflict.inside.firstOrNull { it.from.path == child.path }, taken)
            } catch (e: Cancelled) {
                throw e
            } catch (e: Exception) {
                if (watch.cancelled) throw Cancelled()
                // Uno que falla no para a los demás.
                problems += "${child.name}: ${e.message ?: "no se ha podido"}"
            }
        }
        if (moving && work.list(item.path).isEmpty()) {
            work.dropEmpty(item.path)
            emptied += item.path
        }
    }
}
