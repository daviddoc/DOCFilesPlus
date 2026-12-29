package es.doc.docfilesplus

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.File
import java.io.StringReader
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.zip.ZipFile
import javax.xml.parsers.SAXParserFactory

/** Lo que se puede saber de un archivo o de una carpeta. Sin Android, para poder probarlo. */
object FileFacts {
    class Totals {
        var files = 0
        var folders = 0
        var bytes = 0L
        /** Carpetas que no se han podido leer: el total se queda corto y hay que decirlo. */
        var unread = 0
        val kinds = HashMap<String, Pair<Int, Long>>()
        var newest: RemoteItem? = null
    }

    /** Suma lo elegido y lo que tiene dentro. */
    fun total(items: List<RemoteItem>, list: (String) -> List<RemoteItem>, watch: Watch, progress: (Totals) -> Unit = {}): Totals {
        val out = Totals()
        val pending = ArrayDeque<String>()
        fun add(item: RemoteItem) {
            if (item.isDir) {
                out.folders++
                pending.add(item.path)
            } else {
                val size = maxOf(item.size, 0)
                out.files++
                out.bytes += size
                val kind = Query.kind(item.name) ?: "otros"
                val old = out.kinds[kind] ?: (0 to 0L)
                out.kinds[kind] = old.first + 1 to old.second + size
                if ((item.time ?: 0) > (out.newest?.time ?: 0)) out.newest = item
            }
        }
        items.forEach(::add)
        while (pending.isNotEmpty()) {
            watch.check()
            val folder = pending.removeFirst()
            runCatching { list(folder) }.onSuccess { it.forEach(::add) }.onFailure { out.unread++ }
            progress(out)
        }
        return out
    }

    val SUMS = listOf("MD5", "SHA-1", "SHA-256")

    /** Todas las sumas leyendo el archivo una sola vez. */
    fun sums(file: File, watch: Watch): Map<String, String> {
        val digests = SUMS.map { it to MessageDigest.getInstance(it) }
        file.inputStream().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                watch.check()
                val read = input.read(buffer)
                if (read < 0) break
                digests.forEach { it.second.update(buffer, 0, read) }
            }
        }
        return digests.associate { (name, digest) -> name to digest.digest().joinToString("") { "%02x".format(it) } }
    }

    /** Con cuál coincide la suma que se ha pegado, o `null` si con ninguna. */
    fun matching(sums: Map<String, String>, pasted: String): String? {
        val wanted = pasted.trim().split(Regex("\\s+")).firstOrNull().orEmpty().lowercase()
        return sums.entries.firstOrNull { it.value == wanted }?.key
    }

    private val exif = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")

    /** La fecha como la escriben las cámaras. */
    fun date(text: String?): LocalDateTime? = text?.let { runCatching { LocalDateTime.parse(it.trim(), exif) }.getOrNull() }

    private val office = linkedMapOf(
        "dc:title" to "Título", "dc:creator" to "Autor", "dc:subject" to "Asunto", "cp:keywords" to "Palabras clave",
        "cp:lastModifiedBy" to "Lo guardó", "dcterms:created" to "Creado", "Pages" to "Páginas", "Slides" to "Diapositivas", "Words" to "Palabras",
        "meta:initial-creator" to "Autor", "meta:keyword" to "Palabras clave", "meta:creation-date" to "Creado",
    )

    /** Los datos que lleva dentro un documento de Office, de LibreOffice o un EPUB. */
    fun document(file: File): List<Pair<String, String>> = runCatching {
        val found = LinkedHashMap<String, String>()
        ZipFile(file).use { zip ->
            val names = listOf("docProps/core.xml", "docProps/app.xml", "meta.xml") +
                zip.entries().asSequence().map { it.name }.filter { it.endsWith(".opf") }.take(1)
            for (name in names) {
                val entry = zip.getEntry(name) ?: continue
                zip.getInputStream(entry).use { input ->
                    SAXParserFactory.newInstance().newSAXParser().parse(input, object : DefaultHandler() {
                        private val text = StringBuilder()
                        override fun startElement(uri: String?, local: String?, name: String, a: Attributes) { text.setLength(0) }
                        override fun characters(ch: CharArray, start: Int, length: Int) { if (text.length < 500) text.append(ch, start, length) }
                        override fun endElement(uri: String?, local: String?, name: String) {
                            val label = office[name] ?: return
                            val value = text.toString().trim()
                            if (value.isNotEmpty()) found.putIfAbsent(label, if (label == "Creado") value.take(10) else value.take(300))
                            text.setLength(0)
                        }
                        override fun resolveEntity(publicId: String?, systemId: String?) = InputSource(StringReader(""))
                    })
                }
            }
        }
        found.toList()
    }.getOrDefault(emptyList())
}
