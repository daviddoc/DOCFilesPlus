package es.doc.docfilesplus

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.webkit.WebView
import android.widget.LinearLayout
import android.widget.TextView
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** La versión instalada, la nueva si la hay, con sus novedades, y el botón para buscarla. */
class UpdatesActivity : Activity() {
    private lateinit var head: TextView
    private lateinit var about: TextView
    private lateinit var main: TextView
    private lateinit var notes: LinearLayout
    private var shown: String? = null
    private var said = ""
    private val refresh = { draw() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.load(this)
        actionBar?.setDisplayHomeAsUpEnabled(true)
        fun dp(n: Int) = Ui.dp(this, n)
        head = Ui.text(this, "", 18f)
        about = Ui.text(this, "", 14f, Ui.DIM).apply { setPadding(0, dp(6), 0, dp(14)) }
        main = Ui.chip(this, "", 0, Ui.ACCENT) { act() }.apply { gravity = Gravity.CENTER }
        notes = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BACKGROUND)
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(18), dp(18), dp(18), dp(14))
                addView(head)
                addView(about)
                addView(main, LinearLayout.LayoutParams(Ui.MATCH, dp(48)))
                addView(Ui.chip(context, "Ver las versiones en GitHub", 0) { Update.openInBrowser(this@UpdatesActivity) }.apply { gravity = Gravity.CENTER },
                    LinearLayout.LayoutParams(Ui.MATCH, dp(48)).apply { topMargin = dp(10) })
            })
            addView(notes, LinearLayout.LayoutParams(Ui.MATCH, 0, 1f))
        })
    }

    override fun onNavigateUp(): Boolean {
        finish()
        return true
    }

    override fun onStart() {
        super.onStart()
        Update.listeners.add(refresh)
        draw()
    }

    override fun onStop() {
        Update.listeners.remove(refresh)
        super.onStop()
    }

    private fun act() {
        when (Update.state) {
            Update.State.NONE -> {
                said = "Comprobando…"
                draw()
                Update.search(applicationContext) { problem ->
                    said = problem.orEmpty()
                    draw()
                }
            }
            // El avance, la espera a las copias y el aviso de lo no subido están sobre la lista de archivos.
            else -> {
                if (Update.state == Update.State.READY) Update.again() else Update.download(this)
                // Falta el permiso: Android ya está enseñando su pantalla y al volver hay que pulsar otra vez.
                if (Update.state == Update.State.FOUND) return
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
                finish()
            }
        }
    }

    private fun draw() {
        if (isDestroyed) return
        val next = Update.found
        val now = Update.version(this)
        if (next == null) {
            head.text = "DOCFiles+ $now"
            about.text = said.ifEmpty { "La app avisa cuando hay una versión nueva. Nunca se actualiza sin que lo pidas." }
            main.text = "Buscar actualizaciones"
        } else {
            head.text = "Versión ${next.version} disponible"
            val date = runCatching {
                OffsetDateTime.parse(next.date).atZoneSameInstant(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d 'de' MMMM 'de' yyyy", Locale("es")))
            }.getOrNull()
            about.text = listOfNotNull(date, Formatter.formatShortFileSize(this, next.size)).joinToString(", ") +
                "\nInstalada: $now\n\n" + Update.note.ifEmpty { "Se instala encima, sin perder conexiones, ajustes ni cambios sin subir." }
            main.text = when (Update.state) {
                Update.State.LOADING -> "Ver el avance"
                Update.State.READY -> "Instalar"
                else -> "Descargar"
            }
        }
        val key = next?.version
        if (key == shown) return
        shown = key
        for (i in 0 until notes.childCount) (notes.getChildAt(i) as? WebView)?.destroy()
        notes.removeAllViews()
        if (next == null || next.notes.isBlank()) return
        notes.addView(Ui.line(this))
        notes.addView(Page.view(this, Markdown.html(next.notes)), LinearLayout.LayoutParams(Ui.MATCH, 0, 1f))
    }
}
