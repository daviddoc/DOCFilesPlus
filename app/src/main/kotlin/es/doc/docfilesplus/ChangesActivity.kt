package es.doc.docfilesplus

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.text.TextUtils
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.Toast
import kotlin.concurrent.thread

/** Los archivos editados, con lo que necesita atención delante y lo que se puede hacer con cada uno. */
class ChangesActivity : Activity() {
    private var exporting: String? = null
    private lateinit var scroll: ScrollView
    private val refresh = { draw() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.load(this)
        exporting = savedInstanceState?.getString("exporting")
        actionBar?.setDisplayHomeAsUpEnabled(true)
        scroll = ScrollView(this).apply { setBackgroundColor(Ui.BACKGROUND) }
        setContentView(scroll)
    }

    override fun onStart() {
        super.onStart()
        Work.listeners.add(refresh)
        draw()
        val app = applicationContext
        thread { runCatching { Work.syncer(app).scan() } }
    }

    override fun onStop() {
        Work.listeners.remove(refresh)
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("exporting", exporting)
        super.onSaveInstanceState(outState)
    }

    override fun onNavigateUp(): Boolean {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
        finish()
        return true
    }

    private fun draw() {
        if (isDestroyed) return
        val online = Work.online(this)
        val seen = Prefs.seenConflicts
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, Ui.dp(context, 4), 0, Ui.dp(context, 24)) }
        val marks = Work.store(this).visible().map { item ->
            val mark = Status.of(item, online)
            // Un conflicto revisado ya está subido: pasa con los demás.
            item to if (mark.look == Status.Look.CONFLICT && Status.key(item) in seen) Status.Mark(Status.Look.DONE, "Subido como otra versión") else mark
        }
        val groups = listOf(
            "Necesitan tu atención" to marks.filter { it.second.look == Status.Look.FAILED || it.second.look == Status.Look.CONFLICT },
            "En camino" to marks.filter { it.second.look == Status.Look.UPLOADING || it.second.look == Status.Look.WAITING },
            "Subidos" to marks.filter { it.second.look == Status.Look.DONE },
        )
        for ((title, items) in groups) {
            if (items.isEmpty()) continue
            column.addView(Ui.text(this, title, 14f, Ui.DIM).apply { setPadding(Ui.dp(context, 16), Ui.dp(context, 14), Ui.dp(context, 16), Ui.dp(context, 4)) })
            for ((item, mark) in items) column.addView(row(item, mark))
        }
        if (marks.isEmpty()) {
            column.addView(Ui.text(this, "Aquí saldrán los archivos que edites en OneDrive, Google Drive, kDrive o un servidor, y si ya se han subido.", 15f, Ui.DIM).apply {
                setPadding(Ui.dp(context, 24), Ui.dp(context, 48), Ui.dp(context, 24), 0)
                gravity = Gravity.CENTER
            })
        }
        val at = scroll.scrollY
        scroll.removeAllViews()
        scroll.addView(column)
        scroll.post { scroll.scrollTo(0, at) }
    }

    private fun row(item: WorkItem, mark: Status.Mark) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = Ui.dp(context, 64)
        setPadding(Ui.dp(context, 16), Ui.dp(context, 8), Ui.dp(context, 8), Ui.dp(context, 8))
        background = Ui.ripple(0)
        addView(ImageView(context).apply {
            setImageResource(Ui.icon(mark.look))
            imageTintList = ColorStateList.valueOf(Ui.color(mark.look))
        }, LinearLayout.LayoutParams(Ui.dp(context, 26), Ui.dp(context, 26)).apply { marginEnd = Ui.dp(context, 14) })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            fun one(text: String, size: Float, color: Int) = addView(Ui.text(context, text, size, color).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.MIDDLE })
            one(item.name, 16f, Ui.TEXT)
            one("${mark.text}, ${DateUtils.getRelativeTimeSpanString(item.updated).toString().replaceFirstChar { it.lowercase() }}", 13.5f, Ui.color(mark.look))
            one(Disks.show(Paths.parent(item.full())), 12.5f, Ui.DIM)
        }, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        val action: Pair<String, () -> Unit>? = when {
            mark.look == Status.Look.CONFLICT -> "Ver las dos" to { showBoth(item) }
            mark.look == Status.Look.FAILED || mark.look == Status.Look.WAITING -> "Reintentar" to { retry(item) }
            else -> null
        }
        if (action != null) addView(Ui.chip(context, action.first, 0, action = action.second), LinearLayout.LayoutParams(Ui.WRAP, Ui.dp(context, 42)).apply { marginStart = Ui.dp(context, 8) })
        setOnClickListener { options(it, item, mark) }
    }

    private fun options(anchor: View, item: WorkItem, mark: Status.Mark) {
        val done = item.state == SyncState.SYNCED || item.state == SyncState.CONFLICT
        val options = buildList<Pair<String, () -> Unit>> {
            if (mark.look == Status.Look.CONFLICT) add("Ver las dos versiones" to { showBoth(item) })
            add("Abrir con…" to { startEditor(item) })
            if (!done) add("Reintentar ahora" to { retry(item) })
            add("Ir a su carpeta" to { browse(Paths.parent(item.full()), folder = true) })
            add("Guardar copia…" to { export(item) })
            add("Detalles" to { details(item, mark) })
            add("Quitar del móvil" to { remove(item, done) })
        }
        PopupMenu(this, anchor, Gravity.END).apply {
            options.forEachIndexed { i, option -> menu.add(0, i, i, option.first) }
            setOnMenuItemClickListener { options[it.itemId].second(); true }
            show()
        }
    }

    private fun details(item: WorkItem, mark: Status.Mark) {
        AlertDialog.Builder(this)
            .setTitle(item.name)
            .setMessage(buildString {
                append(mark.text).append("\n\n").append(Disks.show(item.full()))
                if (item.error.isNotEmpty()) append("\n\n").append(item.error)
                if (mark.look != Status.Look.DONE && mark.look != Status.Look.CONFLICT) append("\n\nEl cambio está guardado en el móvil.")
            })
            .setPositiveButton("Cerrar", null)
            .show()
    }

    /** Ninguna de las dos se toca: la persona las abre, las compara y decide. */
    private fun showBoth(item: WorkItem) {
        val other = item.full(item.conflictOf)
        AlertDialog.Builder(this)
            .setTitle("Hay dos versiones")
            .setItems(arrayOf(
                "Abrir la tuya\n${item.name}",
                "Abrir la que cambió mientras editabas\n${Paths.name(other)}",
                "Ir a su carpeta",
                "Ya lo he revisado, no avisar más",
            )) { _, which ->
                when (which) {
                    0 -> startEditor(item)
                    1 -> browse(other, folder = false)
                    2 -> browse(Paths.parent(item.full()), folder = true)
                    else -> {
                        // Solo se guardan los de los conflictos que aún existen.
                        val alive = Work.store(this).visible().map(Status::key).toSet()
                        Prefs.seenConflicts = Prefs.seenConflicts.filter { it in alive }.toSet() + Status.key(item)
                        Notices.problems(applicationContext)
                        Work.notifyChange()
                    }
                }
            }
            .setNegativeButton("Cerrar", null)
            .show()
    }

    private fun browse(path: String, folder: Boolean) {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(MainActivity.EXTRA_PATH, path).putExtra(MainActivity.EXTRA_FOLDER, folder))
        finish()
    }

    private fun startEditor(item: WorkItem) {
        Work.openEditor(this, item, choose = true)
    }

    private fun retry(item: WorkItem) {
        val empty = Work.store(this).content(item.id).length() == 0L && item.baseSize > 0
        if (!empty) return retryNow()
        AlertDialog.Builder(this)
            .setTitle("El archivo está vacío")
            .setMessage("Si lo subes, el archivo de ${item.placeLabel} también quedará vacío.")
            .setPositiveButton("Subir vacío") { _, _ ->
                val app = applicationContext
                thread {
                    Work.syncer(app).confirmEmpty(item.id)
                    runOnUiThread { retryNow() }
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun retryNow() {
        WatchService.start(this)
        Toast.makeText(this, "Subiendo…", Toast.LENGTH_SHORT).show()
    }

    private fun remove(item: WorkItem, done: Boolean) {
        AlertDialog.Builder(this)
            .setTitle(if (done) "¿Quitar del móvil?" else "¿Perder los cambios?")
            .setMessage(
                if (done) {
                    "Se borra la copia de este móvil. El archivo sigue en ${item.placeLabel}. Cierra antes el editor si lo tienes abierto."
                } else {
                    "Los cambios de «${item.name}» no están en ${item.placeLabel}. Si lo quitas, no se podrán recuperar."
                },
            )
            .setPositiveButton(if (done) "Quitar" else "Perder los cambios") { _, _ ->
                val app = applicationContext
                thread {
                    val removed = Work.syncer(app).forget(item.id, force = !done)
                    Work.schedule(app)
                    if (!removed) {
                        runOnUiThread {
                            Toast.makeText(app, "Tiene cambios sin subir: no se ha quitado", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun export(item: WorkItem) {
        exporting = item.id
        @Suppress("DEPRECATION")
        startActivityForResult(
            Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType(Work.mimeType(item.name))
                .putExtra(Intent.EXTRA_TITLE, item.name),
            1,
        )
    }

    @Deprecated("Sustituir cuando se adopte la interfaz definitiva")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val target = data?.data
        val id = exporting
        exporting = null
        if (resultCode != RESULT_OK || target == null || id == null) return
        val app = applicationContext
        thread {
            val text = runCatching {
                val out = app.contentResolver.openOutputStream(target, "w") ?: error("No se puede escribir ahí")
                out.use { Work.store(app).content(id).inputStream().use { input -> input.copyTo(it) } }
                "Copia guardada"
            }.getOrElse { "No se ha guardado la copia: ${it.message}" }
            runOnUiThread { Toast.makeText(app, text, Toast.LENGTH_LONG).show() }
        }
    }
}
