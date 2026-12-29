package es.doc.docfilesplus

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.text.format.Formatter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.DateFormat
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.concurrent.Executors

/** Propiedades de un archivo, una carpeta o varios. Solo mira: nunca cambia nada. */
class PropertiesActivity : Screen() {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val watch = Watch()
    private lateinit var column: LinearLayout
    private fun dp(value: Int) = Ui.dp(this, value)
    private fun size(bytes: Long) = Formatter.formatShortFileSize(this, bytes)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        actionBar?.setDisplayHomeAsUpEnabled(true)
        if (items.isEmpty()) return finish()
        val list = items
        val one = list.singleOrNull()
        title = one?.name ?: Browser.count(list.size)
        column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(24))
        }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(Ui.BACKGROUND)
            addView(column)
        })
        general(list, one)
        if (one != null && !one.isDir && one.link.isEmpty()) inside(one)
    }

    override fun onDestroy() {
        watch.cancel()
        worker.shutdownNow()
        super.onDestroy()
    }

    override fun onNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun heading(text: String) = column.addView(Ui.text(this, text, 17f, Ui.ACCENT).apply { setPadding(0, dp(18), 0, dp(4)) })

    /** Una línea con su nombre; al mantenerla pulsada se copia. */
    private fun fact(name: String, value: String, to: LinearLayout = column): TextView {
        val line = Ui.text(this, value, 15f)
        to.addView(Ui.text(this, name, 13f, Ui.DIM).apply { setPadding(0, dp(8), 0, 0) })
        to.addView(line)
        line.setOnLongClickListener {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(name, line.text))
            Toast.makeText(this, "Copiado: $name", Toast.LENGTH_SHORT).show()
            true
        }
        return line
    }

    private fun general(list: List<RemoteItem>, one: RemoteItem?) {
        heading("General")
        if (one != null) {
            fact("Nombre", one.name)
            fact("Dónde está", Disks.show(Paths.parent(one.path)))
            fact("Tipo", if (one.isDir) "Carpeta" else Paths.extension(one.name).let { if (it.isEmpty()) "Archivo sin extensión" else "Archivo ${it.uppercase()}" })
            one.time?.let { fact("Modificado", DateFormat.getDateTimeInstance(DateFormat.LONG, DateFormat.MEDIUM, java.util.Locale("es", "ES")).format(Date(it))) }
        }
        if (one != null && !one.isDir) {
            fact("Tamaño", if (one.size < 0) "No se sabe" else "${size(one.size)} (${"%,d".format(one.size)} bytes)")
        } else {
            val count = fact(if (one == null) "Elegido" else "Contiene", "Contando…")
            val total = fact("Tamaño", "Sumando…")
            val kinds = fact("Por tipo", "…")
            val newest = fact("Lo más reciente", "…")
            worker.execute {
                var last = 0L
                val show = { t: FileFacts.Totals, done: Boolean ->
                    // Una carpeta propia no se cuenta a sí misma.
                    val folders = t.folders - if (one != null) 1 else 0
                    val files = t.files
                    val text = "${if (files == 1) "1 archivo" else "$files archivos"} y ${if (folders == 1) "1 carpeta" else "$folders carpetas"}" +
                        (if (done) "" else "…") + if (t.unread > 0) "\nNo se han podido leer ${t.unread} carpetas: los totales se quedan cortos." else ""
                    val bytes = "${size(t.bytes)} (${"%,d".format(t.bytes)} bytes)" + if (done) "" else "…"
                    val by = t.kinds.entries.sortedByDescending { it.value.second }.joinToString("\n") { "${KINDS[it.key] ?: "Otros"}: ${it.value.first} · ${size(it.value.second)}" }
                    val recent = t.newest?.let { "${it.name}\nen ${Disks.show(Paths.parent(it.path))}" } ?: "Nada"
                    main.post {
                        count.text = text
                        total.text = bytes
                        kinds.text = by.ifEmpty { "Ningún archivo" }
                        newest.text = recent
                    }
                }
                runCatching {
                    val totals = FileFacts.total(list, Disks::list, watch) { t ->
                        val now = System.currentTimeMillis()
                        if (now - last > 300) { last = now; show(t, false) }
                    }
                    show(totals, true)
                }
            }
        }
        val disk = Disks.find((one ?: list.first()).path)
        if (disk is LocalDisk) fact("Espacio libre en ${disk.label}", "${size(disk.root.usableSpace)} de ${size(disk.root.totalSpace)}")
    }

    /** Lo que hay que abrir el archivo para saber. Lo de una nube o un servidor, solo si se pide. */
    private fun inside(item: RemoteItem) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(box)
        val away = Disks.isAway(item.path)
        fun start() {
            box.removeAllViews()
            val wait = Ui.text(this, if (away) "Descargando…" else "Leyendo…", 15f, Ui.DIM).apply { setPadding(0, dp(18), 0, 0) }
            box.addView(wait)
            worker.execute {
                var passing: File? = null
                val result = runCatching {
                    val disk = Disks.of(item.path)
                    val unsent = if (Disks.isRemote(item.path)) Work.unsent(this, item.path) else null
                    val file = unsent?.let { Work.store(this).content(it.id) } ?: disk.file(Paths.raw(item.path)) ?: run {
                        val folder = File(cacheDir, "temporal-propiedades")
                        folder.deleteRecursively()
                        folder.mkdirs()
                        File(folder, item.name).also { passing = it; disk.fetch(Paths.raw(item.path), it, watch) }
                    }
                    read(file, item.name) to FileFacts.sums(file, watch)
                }
                passing?.delete()
                main.post {
                    if (isDestroyed) return@post
                    box.removeAllViews()
                    result.onSuccess { (data, sums) -> show(box, data, sums) }
                        .onFailure { box.addView(Ui.text(this, Session.explain(it), 15f, Ui.WARN).apply { setPadding(0, dp(18), 0, 0) }) }
                }
            }
        }
        if (!away) return start()
        box.addView(Ui.chip(this, "Descargar y leer los datos (${size(maxOf(item.size, 0))})", 0, Ui.ACCENT) { start() }, LinearLayout.LayoutParams(Ui.WRAP, dp(48)).apply { topMargin = dp(18) })
    }

    private fun show(box: LinearLayout, data: List<Pair<String, String>>, sums: Map<String, String>) {
        fun title(text: String) = box.addView(Ui.text(this, text, 17f, Ui.ACCENT).apply { setPadding(0, dp(18), 0, dp(4)) })
        if (data.isNotEmpty()) {
            title("Datos")
            data.forEach { fact(it.first, it.second, box) }
        }
        title("Comprobación")
        sums.forEach { fact(it.key, it.value, box).typeface = resources.getFont(R.font.dejavu_sans_mono) }
        val field = EditText(this).apply {
            hint = "Pega aquí la suma que te hayan dado"
            isSingleLine = true
            textSize = 15f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val answer = Ui.text(this, "", 15f)
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable) {
                val match = FileFacts.matching(sums, s.toString())
                answer.text = if (s.isBlank()) "" else if (match != null) "Coincide ($match)" else "No coincide con ninguna"
                answer.setTextColor(if (match != null) Ui.GOOD else Ui.BAD)
            }
        })
        box.addView(field, LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP).apply { topMargin = dp(10) })
        box.addView(answer)
    }

    private fun read(file: File, name: String): List<Pair<String, String>> {
        val ext = Paths.extension(name)
        val found = ArrayList<Pair<String, String>>()
        runCatching {
            when {
                Query.kind(name) == "foto" && ext != "svg" || ext in setOf("heic", "heif", "avif") -> photo(file, found)
                Query.kind(name) in setOf("video", "audio") -> media(file, found)
                ext == "pdf" -> ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                    PdfRenderer(fd).use { found += "Páginas" to "${it.pageCount}" }
                }
                else -> found += FileFacts.document(file)
            }
        }
        return found
    }

    private fun photo(file: File, found: MutableList<Pair<String, String>>) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth > 0) found += "Dimensiones" to "${bounds.outWidth} × ${bounds.outHeight}"
        val exif = ExifInterface(file.path)
        fun get(tag: String) = exif.getAttribute(tag)?.trim().orEmpty()
        FileFacts.date(get(ExifInterface.TAG_DATETIME_ORIGINAL).ifEmpty { get(ExifInterface.TAG_DATETIME) })?.let {
            found += "Hecha el" to DateTimeFormatter.ofPattern("d 'de' MMMM 'de' yyyy, HH:mm:ss", java.util.Locale("es", "ES")).format(it.atZone(ZoneId.systemDefault()))
        }
        listOf(get(ExifInterface.TAG_MAKE), get(ExifInterface.TAG_MODEL)).filter { it.isNotEmpty() }.joinToString(" ").takeIf { it.isNotEmpty() }?.let { found += "Cámara" to it }
        val shot = listOf(
            exif.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0).takeIf { it > 0 }?.let { "f/$it" },
            exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0).takeIf { it > 0 }?.let { if (it < 1) "1/${Math.round(1 / it)} s" else "$it s" },
            get(ExifInterface.TAG_ISO_SPEED_RATINGS).takeIf { it.isNotEmpty() }?.let { "ISO $it" },
            exif.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0).takeIf { it > 0 }?.let { "$it mm" },
        ).filterNotNull().joinToString(" · ")
        if (shot.isNotEmpty()) found += "Exposición" to shot
        val place = FloatArray(2)
        @Suppress("DEPRECATION")
        if (exif.getLatLong(place)) found += "Lugar (latitud, longitud)" to "%.6f, %.6f".format(java.util.Locale.ROOT, place[0], place[1])
    }

    private fun media(file: File, found: MutableList<Pair<String, String>>) {
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(file.path)
            fun get(key: Int) = reader.extractMetadata(key)?.trim().orEmpty()
            get(MediaMetadataRetriever.METADATA_KEY_DURATION).toLongOrNull()?.let { found += "Duración" to "%d:%02d".format(it / 60000, it / 1000 % 60) }
            val width = get(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            if (width.isNotEmpty()) found += "Dimensiones" to "$width × ${get(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)}"
            for ((label, key) in listOf(
                "Título" to MediaMetadataRetriever.METADATA_KEY_TITLE, "Artista" to MediaMetadataRetriever.METADATA_KEY_ARTIST,
                "Álbum" to MediaMetadataRetriever.METADATA_KEY_ALBUM,
            )) get(key).takeIf { it.isNotEmpty() }?.let { found += label to it }
        } finally {
            reader.release()
        }
    }

    companion object {
        var items = emptyList<RemoteItem>()

        private val KINDS = mapOf("foto" to "Fotos", "video" to "Vídeos", "audio" to "Audio", "doc" to "Documentos", "codigo" to "Código", "zip" to "Comprimidos", "programa" to "Programas")
    }
}
