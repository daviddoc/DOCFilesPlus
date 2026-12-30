package es.doc.docfilesplus

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import java.io.File
import java.time.LocalDate
import kotlin.concurrent.thread

class SettingsActivity : Screen() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        actionBar?.setDisplayHomeAsUpEnabled(true)
        draw()
    }

    override fun onNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun draw() {
        val dp16 = Ui.dp(this, 16)
        val before = screen?.scrollY ?: 0
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun row(title: String, note: String = "", action: () -> Unit) = column.addView(Ui.row(this, 0, title, note, action = action))
        fun switch(title: String, on: Boolean, set: (Boolean) -> Unit) = row(title, if (on) "Sí" else "No") {
            set(!on)
            Prefs.save()
            draw()
        }
        fun number(title: String, now: Int, options: List<Int>, set: (Int) -> Unit) = row(title, "$now") {
            choose(title, options.map { "$it" }, options.indexOf(now)) { set(options[it]) }
        }

        fun heading(text: String) = column.addView(Ui.text(this, text, 14f, Ui.ACCENT).apply { setPadding(dp16, dp16 * 3 / 4, dp16, dp16 / 8) })
        heading("Navegación")
        row("Carpeta al abrir la app", Disks.label(Prefs.startFolder)) {
            message("Carpeta al abrir la app", "Ve a la carpeta que quieras, pulsa ⋮ y elige «Abrir la app siempre aquí».")
        }
        row("Pestañas", place(Prefs.tabsPlace)) {
            val options = Prefs.TabsPlace.entries
            choose("Pestañas", options.map(::place), Prefs.tabsPlace.ordinal) { Prefs.tabsPlace = options[it] }
        }
        number("Carpetas del historial al copiar o cortar", Prefs.stripHistory, (0..10).toList()) { Prefs.stripHistory = it }
        switch("Conexiones en la barra lateral", Prefs.showConnections) { Prefs.showConnections = it }
        column.addView(Ui.line(this))
        heading("Lista")
        row("Vista de las carpetas", Prefs.view.label) {
            val options = Prefs.View.entries
            choose("Vista de las carpetas", options.map { it.label }, Prefs.view.ordinal) { Prefs.view = options[it] }
        }
        switch("Carpetas primero", Prefs.foldersFirst) { Prefs.foldersFirst = it }
        switch("Carpetas siempre de la A a la Z", Prefs.foldersFirst && Prefs.foldersByName) {
            Prefs.foldersByName = it
            if (it) Prefs.foldersFirst = true
        }
        switch("Mostrar los ocultos", Prefs.showHidden) { Prefs.showHidden = it }
        number("Tamaño de letra de la lista", Prefs.textSize, (11..24).toList()) { Prefs.textSize = it }
        column.addView(Ui.line(this))
        heading("Archivos")
        row("Aparecer en «Abrir con» para todos los archivos", if (OpenWith.isEverything(this)) "Sí" else "No, solo comprimidos") {
            OpenWith.setEverything(this, !OpenWith.isEverything(this))
            draw()
        }
        row("Olvidar con qué app se abre cada tipo", "${Prefs.editors.size}") {
            Prefs.forgetEditors()
            draw()
        }
        column.addView(Ui.line(this))

        look(column)
        heading("Copia de los ajustes")

        row("Guardar los ajustes en un archivo") {
            @Suppress("DEPRECATION")
            startActivityForResult(
                Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json")
                    .putExtra(Intent.EXTRA_TITLE, "DOCFiles+ ajustes ${LocalDate.now()}.json"),
                SAVE,
            )
        }
        row("Traer los ajustes de un archivo") {
            @Suppress("DEPRECATION")
            startActivityForResult(
                Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),
                LOAD,
            )
        }
        column.addView(Ui.line(this))
        heading("Cuenta y ayuda")

        if (Session.connected) {
            row("Desconectar OneDrive") {
                AlertDialog.Builder(this)
                    .setTitle("¿Desconectar OneDrive?")
                    .setMessage("Se borra la sesión de este dispositivo. Tus archivos no cambian.")
                    .setPositiveButton("Desconectar") { _, _ ->
                        Session.disconnect(applicationContext)
                        finish()
                    }
                    .setNegativeButton("Cancelar", null)
                    .show()
            }
        }
        row("Ayuda") { startActivity(Intent(this, HelpActivity::class.java)) }
        row("Actualizaciones", Update.version(this)) { startActivity(Intent(this, UpdatesActivity::class.java)) }
        row("Diagnóstico") { diagnostics() }
        screen = ScrollView(this).apply {
            setBackgroundColor(Ui.BACKGROUND)
            addView(column)
            // Al cambiar un ajuste, la pantalla se queda donde estaba.
            if (before > 0) addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                    removeOnLayoutChangeListener(this)
                    scrollTo(0, before)
                }
            })
        }
        setContentView(screen)
    }

    private var screen: ScrollView? = null

    /** Tema, color de las carpetas e iconos: cada uno por su lado. */
    private fun look(column: LinearLayout) {
        fun dp(n: Int) = Ui.dp(this, n)
        column.addView(Ui.text(this, "Aspecto", 14f, Ui.ACCENT).apply { setPadding(dp(16), dp(10), dp(16), dp(2)) })
        column.addView(Ui.row(this, 0, "Tema", Prefs.theme.label) {
            val options = Look.Theme.entries
            choose("Tema", options.map { it.label }, Prefs.theme.ordinal) { Prefs.theme = options[it] }
        })
        column.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(60)
            setPadding(dp(16), dp(4), dp(8), dp(4))
            addView(Ui.text(context, "Color de las carpetas", 16f), LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
            for (option in Look.Folder.entries) {
                val on = option == Prefs.folder
                addView(KindView(context).apply {
                    sample(option.color(Ui.palette.light))
                    contentDescription = option.label + if (on) ", elegido" else ""
                    tooltipText = option.label
                    background = Ui.ripple(if (on) Ui.SELECTED else 0, dp(10).toFloat())
                    setOnClickListener {
                        Prefs.folder = option
                        Prefs.save()
                        draw()
                    }
                }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(3) })
            }
        })
        column.addView(Ui.row(this, 0, "Iconos de los archivos", Prefs.icons.label) {
            val options = Look.Icons.entries
            choose("Iconos de los archivos", listOf("Con la extensión, como hasta ahora", "Breeze, los del escritorio KDE"), Prefs.icons.ordinal) { Prefs.icons = options[it] }
        })
        if (Prefs.icons == Look.Icons.BREEZE) {
            column.addView(LinearLayout(this).apply {
                setPadding(dp(8), 0, dp(8), 0)
                for (name in listOf("Descargas", "a.docx", "a.xlsx", "a.pdf", "a.md", "a.jpg", "a.zip")) {
                    addView(KindView(context, 0.9f).apply {
                        show(RemoteItem(name, "movil:$name", '.' !in name, 0, ""), false)
                        contentDescription = null
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, LinearLayout.LayoutParams(0, dp(44), 1f))
                }
            })
            column.addView(Ui.text(this, "Breeze Icons, de KDE. Licencia LGPL-3.0 o posterior.", 13f, Ui.DIM).apply { setPadding(dp(16), dp(4), dp(16), dp(4)) })
        }
        column.addView(Ui.line(this))
    }

    private fun place(place: Prefs.TabsPlace) = when (place) {
        Prefs.TabsPlace.BOTTOM -> "Abajo"
        Prefs.TabsPlace.TOP -> "Arriba"
        Prefs.TabsPlace.SIDEBAR -> "Solo en la barra lateral"
    }

    private fun choose(title: String, options: List<String>, now: Int, set: (Int) -> Unit) {
        AlertDialog.Builder(this).setTitle(title)
            .setSingleChoiceItems(options.toTypedArray(), now) { dialog, which ->
                set(which)
                Prefs.save()
                dialog.dismiss()
                if (!followTheme()) draw()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun message(title: String, text: String) {
        AlertDialog.Builder(this).setTitle(title).setMessage(text).setPositiveButton("Aceptar", null).show()
    }

    @Deprecated("Sustituir junto con el resto de la navegación")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        val app = applicationContext
        thread {
            val result = runCatching {
                if (requestCode == SAVE) {
                    val out = app.contentResolver.openOutputStream(uri, "wt") ?: error("No se puede escribir ahí")
                    out.use { it.write(Prefs.write().toString(2).toByteArray()) }
                    null
                } else {
                    val input = app.contentResolver.openInputStream(uri) ?: error("No se puede leer")
                    // Unos ajustes ocupan pocos KB; así un archivo equivocado no agota la memoria.
                    val bytes = input.use { it.readNBytesCompat(1_000_000) }
                    String(bytes)
                }
            }
            runOnUiThread {
                val text = result.mapCatching { json ->
                    if (json == null) {
                        "Ajustes guardados"
                    } else {
                        Prefs.import(json)
                        Browser.start(again = true)
                        if (!isDestroyed && !followTheme()) draw()
                        "Ajustes cambiados"
                    }
                }.getOrElse { "No se ha podido: ${it.message}" }
                Toast.makeText(app, text, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val read = read(buffer)
            if (read < 0) return out.toByteArray()
            out.write(buffer, 0, read)
            require(out.size() <= limit) { "El archivo es demasiado grande" }
        }
    }

    private fun diagnostics() {
        val app = applicationContext
        thread {
            val rclone = runCatching { Engine.call("core/version").optString("version") }.getOrDefault("no iniciado")
            val memory = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
            val text = """
                DOCFiles+ ${Update.version(app)}
                Rclone $rclone
                APK: ${File(app.applicationInfo.sourceDir).length() / 1_048_576} MB
                Memoria en uso: ${memory.totalPss / 1024} MB
                OneDrive: ${if (Session.connected) "conectado" else "no conectado"}
                Nombre en los conflictos: ${Work.deviceName(app)}
                ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}
            """.trimIndent() + OpenLog.text().let { if (it.isEmpty()) "" else "\n\nLo último que ha pedido Office:\n$it" }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                AlertDialog.Builder(this).setTitle("Diagnóstico").setMessage(text)
                    .setPositiveButton("Copiar") { _, _ ->
                        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Diagnóstico", text))
                    }
                    .setNegativeButton("Cerrar", null)
                    .show()
            }
        }
    }

    private companion object {
        const val SAVE = 1
        const val LOAD = 2
    }
}
