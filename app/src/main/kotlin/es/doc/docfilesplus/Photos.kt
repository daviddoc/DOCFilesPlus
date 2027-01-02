package es.doc.docfilesplus

import android.media.ExifInterface
import android.os.Handler
import android.os.Looper
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.Executors

/**
 * Cuándo se hizo cada foto, según lo que la cámara escribió en ella. Solo de lo que está en el dispositivo: de una
 * nube o un servidor habría que traer cada foto entera. Lo demás se lleva por la fecha del archivo.
 */
object Photos {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()

    // Solo desde el hilo principal. Con null, ya se ha mirado y no la tiene.
    private val known = HashMap<String, Long?>()
    private val asked = HashSet<String>()

    /** Cambia cuando llegan fechas nuevas. */
    var version = 0
        private set

    private fun key(item: RemoteItem) = "${item.modified} ${item.size} ${item.path}"

    fun taken(file: File): LocalDateTime? = ExifInterface(file.path).let {
        FileFacts.date(it.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) ?: it.getAttribute(ExifInterface.TAG_DATETIME))
    }

    /** La fecha de la foto si se sabe y, si no, la del archivo. */
    fun time(item: RemoteItem): Long? = known[key(item)] ?: item.time

    /** Lee las que falten, todas de una vez, y avisa. */
    fun read(items: List<RemoteItem>, done: () -> Unit) {
        if (known.size > 30_000) { known.clear(); asked.clear() }
        val missing = items.filter { !it.isDir && Query.kind(it.name) == "foto" && key(it) !in known && asked.add(key(it)) }
        if (missing.isEmpty()) return
        worker.execute {
            val found = missing.associate { item ->
                key(item) to runCatching {
                    Disks.find(item.path)?.file(Paths.raw(item.path))?.let(::taken)?.atZone(ZoneId.systemDefault())?.toInstant()?.toEpochMilli()
                }.getOrNull()
            }
            main.post {
                known += found
                asked -= found.keys
                if (found.values.any { it != null }) {
                    version++
                    done()
                }
            }
        }
    }
}
