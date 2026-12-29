package es.doc.docfilesplus

import android.app.AlertDialog
import android.media.ExifInterface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import java.time.LocalDateTime
import java.util.concurrent.Executors

/** Renombrado masivo: arriba los pasos, en el orden en que se hacen, y debajo cómo quedará cada nombre. */
class RenameActivity : Screen() {
    private val steps = ArrayList<Rename.Step>()
    private var open = 0
    private var order = Rename.Order.LIST
    private var reverse = false
    private val skip = HashSet<String>()
    private val typed = HashMap<String, String>()
    private var photos: Map<String, LocalDateTime> = emptyMap()
    private var readingPhotos = false
    private var inside = false
    /** Lo de la lista y, si se pide, lo que hay dentro de sus carpetas. */
    private var shown = emptyList<RemoteItem>()
    private var used = emptyMap<String, Set<String>>()
    private var lines = emptyList<Rename.Line>()
    private val adapter = Lines()
    private lateinit var cards: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var apply: TextView
    private lateinit var sorting: TextView
    private lateinit var contents: CheckBox
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private fun dp(value: Int) = Ui.dp(this, value)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        actionBar?.setDisplayHomeAsUpEnabled(true)
        // Si Android ha cerrado la app entre medias, la lista ya no existe.
        if (items.isEmpty()) return finish()
        shown = items
        used = taken
        steps += Rename.Step(Rename.Do.REPLACE)

        cards = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        apply = Ui.chip(this, "", 0, Ui.ACCENT) { run() }.apply { gravity = Gravity.CENTER }
        sorting = Ui.chip(this, "", 0) { chooseOrder() }
        contents = CheckBox(this).apply {
            text = "Lo de dentro de las carpetas"
            visibility = if (items.any { it.isDir }) View.VISIBLE else View.GONE
            setOnCheckedChangeListener { _, on -> include(on) }
        }
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            addView(cards)
            addView(LinearLayout(context).apply {
                addView(Ui.chip(context, "Añadir paso", R.drawable.ic_plus) { addStep() })
                addView(Ui.chip(context, "Guardados", 0) { saved() })
            })
            addView(sorting, LinearLayout.LayoutParams(Ui.WRAP, dp(42)).apply { topMargin = dp(8) })
            addView(contents)
        }
        val left = ScrollView(this).apply {
            scroll = this
            setBackgroundColor(Ui.SURFACE)
            addView(form)
        }
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(ListView(context).apply {
                divider = null
                adapter = this@RenameActivity.adapter
            }, LinearLayout.LayoutParams(Ui.MATCH, 0, 1f))
            addView(apply, LinearLayout.LayoutParams(Ui.MATCH, dp(48)).apply { setMargins(dp(10), dp(6), dp(10), dp(8)) })
        }
        // En una pantalla ancha, los pasos a un lado y los nombres al otro.
        val wide = resources.configuration.screenWidthDp >= 600
        setContentView(LinearLayout(this).apply {
            orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            setBackgroundColor(Ui.BACKGROUND)
            fun share(weight: Float) = if (wide) LinearLayout.LayoutParams(0, Ui.MATCH, weight) else LinearLayout.LayoutParams(Ui.MATCH, 0, weight)
            addView(left, share(1f))
            addView(list, share(1f))
        })
        build()
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    override fun onNavigateUp(): Boolean {
        finish()
        return true
    }

    // ---------- pasos ----------

    private fun build() {
        cards.removeAllViews()
        steps.forEachIndexed { i, step -> cards.addView(card(i, step), LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP).apply { bottomMargin = dp(8) }) }
        preview()
    }

    private fun card(index: Int, step: Rename.Step) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = Ui.ripple(Ui.CHIP, dp(10).toFloat())
        setPadding(dp(6), 0, dp(6), dp(if (index == open) 8 else 0))
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(CheckBox(context).apply {
                isChecked = step.on
                contentDescription = "Activar el paso ${index + 1}"
                setOnCheckedChangeListener { _, on -> steps[index] = steps[index].copy(on = on); preview() }
            })
            addView(Ui.text(context, "${index + 1}. ${step.does.label}", 15f).apply {
                setPadding(0, dp(12), 0, dp(12))
                setOnClickListener { open = if (open == index) -1 else index; build() }
            }, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
            val bar = this
            fun small(text: String, label: String, run: () -> Unit) = bar.addView(Ui.text(context, text, 18f, Ui.DIM).apply {
                gravity = Gravity.CENTER
                contentDescription = label
                background = Ui.ripple(0, dp(8).toFloat())
                setOnClickListener { run() }
            }, LinearLayout.LayoutParams(dp(38), dp(44)))
            if (index > 0) small("↑", "Subir el paso ${index + 1}") { swap(index, index - 1) }
            if (index < steps.lastIndex) small("↓", "Bajar el paso ${index + 1}") { swap(index, index + 1) }
            small("✕", "Quitar el paso ${index + 1}") { steps.removeAt(index); open = -1; build() }
        })
        if (index == open) fill(this, index, step)
    }

    private fun swap(a: Int, b: Int) {
        java.util.Collections.swap(steps, a, b)
        open = if (open == a) b else if (open == b) a else open
        build()
    }

    private fun fill(card: LinearLayout, index: Int, step: Rename.Step) {
        fun change(f: (Rename.Step) -> Rename.Step) {
            steps[index] = f(steps[index])
            preview()
        }
        fun row(vararg views: Pair<View, Float>) = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            for ((view, weight) in views) {
                addView(view, LinearLayout.LayoutParams(if (weight > 0) 0 else Ui.WRAP, Ui.WRAP, weight).apply { marginEnd = dp(6) })
            }
            card.addView(this)
        }
        fun label(text: String) = Ui.text(this, text, 14f, Ui.DIM)
        fun field(hint: String, text: String, number: Boolean = false, set: (Rename.Step, String) -> Rename.Step) = EditText(this).apply {
            this.hint = hint
            setText(text)
            setSelection(this.text.length)
            isSingleLine = true
            textSize = 15f
            inputType = if (number) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable) = change { set(it, s.toString()) }
            })
        }
        fun check(label: String, on: Boolean, set: (Rename.Step, Boolean) -> Rename.Step) = CheckBox(this).apply {
            text = label
            isChecked = on
            setOnCheckedChangeListener { _, value -> change { set(it, value) } }
        }
        /** Un botón que enseña lo elegido y, al tocarlo, las opciones. */
        fun <E : Enum<E>> pick(all: List<E>, chosen: E, name: (E) -> String, set: (Rename.Step, E) -> Rename.Step) =
            Ui.chip(this, name(chosen), 0, Ui.SURFACE) {
                AlertDialog.Builder(this).setSingleChoiceItems(all.map(name).toTypedArray(), chosen.ordinal) { dialog, which ->
                    dialog.dismiss()
                    steps[index] = set(steps[index], all[which])
                    build()
                }.show()
            }
        fun tokens(target: EditText) = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(LinearLayout(context).apply {
                for ((label, token) in listOf(
                    "Nombre" to "{nombre}", "Número" to "{n}", "Número 001" to "{n:03}", "Extensión" to "{ext}",
                    "Fecha de hoy" to "{fecha}", "Fecha del archivo" to "{modificado}", "Fecha de la foto" to "{foto}", "Carpeta" to "{carpeta}",
                )) {
                    addView(Ui.chip(context, label, 0, Ui.SURFACE) {
                        val from = minOf(target.selectionStart, target.selectionEnd).coerceAtLeast(0)
                        val to = maxOf(target.selectionStart, target.selectionEnd).coerceAtLeast(0)
                        target.text.replace(from, to, token)
                    })
                }
            })
            card.addView(this)
        }
        fun gap() = label("Separador") to 0f
        fun gapField() = field("nada", step.gap) { s, v -> s.copy(gap = v) } to 1f
        fun where() = pick(Rename.Place.entries, step.place, { it.label }) { s, v -> s.copy(place = v) } to 0f

        when (step.does) {
            Rename.Do.REPLACE -> {
                row(field("Buscar", step.find) { s, v -> s.copy(find = v) } to 1f, field("Cambiar por", step.replace) { s, v -> s.copy(replace = v) } to 1f)
                row(check("Expresión regular", step.regex) { s, v -> s.copy(regex = v) } to 1f, check("Distinguir mayúsculas", step.exact) { s, v -> s.copy(exact = v) } to 1f)
            }
            Rename.Do.INSERT -> {
                val text = field("Texto", step.text) { s, v -> s.copy(text = v) }
                row(text to 3f, label("en la posición") to 0f, field("nº", "${step.at}", true) { s, v -> s.copy(at = v.toIntOrNull() ?: 1) } to 1f)
                tokens(text)
                row(check("Contar desde el final", step.fromEnd) { s, v -> s.copy(fromEnd = v) } to 1f)
            }
            Rename.Do.REMOVE -> {
                row(
                    label("Desde la posición") to 0f, field("nº", "${step.at}", true) { s, v -> s.copy(at = v.toIntOrNull() ?: 1) } to 1f,
                    label("cuántas") to 0f, field("todas", step.count?.toString() ?: "", true) { s, v -> s.copy(count = v.toIntOrNull()) } to 1.4f,
                )
                row(check("Contar desde el final", step.fromEnd) { s, v -> s.copy(fromEnd = v) } to 1f)
            }
            Rename.Do.NUMBER -> {
                row(where(), gap(), gapField())
                row(
                    label("Desde") to 0f, field("1", "${step.start}", true) { s, v -> s.copy(start = v.toIntOrNull() ?: 1) } to 1f,
                    label("de") to 0f, field("1", "${step.by}", true) { s, v -> s.copy(by = v.toIntOrNull() ?: 1) } to 1f,
                    label("cifras") to 0f, field("1", "${step.digits}", true) { s, v -> s.copy(digits = v.toIntOrNull() ?: 1) } to 1f,
                )
                row(check("Empezar de nuevo en cada carpeta", step.perFolder) { s, v -> s.copy(perFolder = v) } to 1f)
            }
            Rename.Do.DATE -> {
                row(pick(Rename.Source.entries, step.source, { it.label }) { s, v -> s.copy(source = v) } to 0f, where())
                row(label("Formato") to 0f, field("AAAA-MM-DD", step.format) { s, v -> s.copy(format = v) } to 2f, gap(), gapField())
                row(label("AAAA año · MM mes · DD día · hh hora · mm minutos · ss segundos") to 1f)
            }
            Rename.Do.CASE -> row(pick(Rename.Case.entries, step.case, { it.label }) { s, v -> s.copy(case = v) } to 0f)
            Rename.Do.TEMPLATE -> {
                val text = field("Nombre nuevo", step.text) { s, v -> s.copy(text = v) }
                row(text to 3f, label("Desde") to 0f, field("1", "${step.start}", true) { s, v -> s.copy(start = v.toIntOrNull() ?: 1) } to 1f)
                tokens(text)
            }
        }
        row(label("Se aplica a") to 0f, pick(Rename.Part.entries, step.part, { it.label }) { s, v -> s.copy(part = v) } to 0f)
    }

    private fun addStep() {
        val all = Rename.Do.entries
        AlertDialog.Builder(this).setTitle("Añadir paso").setItems(all.map { it.label }.toTypedArray()) { _, which ->
            val does = all[which]
            steps += Rename.Step(does, text = if (does == Rename.Do.TEMPLATE) "{nombre}" else "")
            open = steps.lastIndex
            build()
            // El paso nuevo queda a la vista.
            cards.post { scroll.smoothScrollTo(0, cards.getChildAt(open)?.top ?: 0) }
        }.show()
    }

    private fun chooseOrder() {
        val all = Rename.Order.entries
        AlertDialog.Builder(this).setTitle("Orden para numerar")
            .setSingleChoiceItems(all.map { it.label }.toTypedArray(), order.ordinal) { dialog, which ->
                order = all[which]
                dialog.dismiss()
                preview()
            }
            .setNeutralButton(if (reverse) "Del derecho" else "Al revés") { _, _ -> reverse = !reverse; preview() }
            .show()
    }

    // ---------- combinaciones guardadas ----------

    private fun saved() {
        val names = Prefs.renames.keys.sorted()
        AlertDialog.Builder(this).setTitle("Combinaciones guardadas")
            .setItems(names.toTypedArray()) { _, which -> use(names[which]) }
            .setPositiveButton("Guardar esta") { _, _ -> keep() }
            .apply { if (names.isNotEmpty()) setNeutralButton("Borrar una") { _, _ -> forget(names) } }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun use(name: String) {
        steps.clear()
        steps += Prefs.renames[name].orEmpty()
        open = -1
        build()
    }

    private fun keep() {
        val field = EditText(this).apply { hint = "Nombre de la combinación"; isSingleLine = true }
        val box = FrameLayout(this).apply { setPadding(dp(20), 0, dp(20), 0); addView(field) }
        AlertDialog.Builder(this).setTitle("Guardar la combinación").setView(box)
            .setPositiveButton("Guardar") { _, _ -> field.text.toString().trim().takeIf { it.isNotEmpty() }?.let { Prefs.keepRename(it, steps.toList()) } }
            .setNegativeButton("Cancelar", null).show()
        field.requestFocus()
    }

    private fun forget(names: List<String>) {
        AlertDialog.Builder(this).setTitle("Borrar una combinación")
            .setItems(names.toTypedArray()) { _, which -> Prefs.keepRename(names[which], null) }
            .setNegativeButton("Cancelar", null).show()
    }

    // ---------- lo que se lee del disco ----------

    private fun include(on: Boolean) {
        inside = on
        if (!on) {
            shown = items
            used = taken
            return preview()
        }
        apply.text = "Leyendo las carpetas…"
        apply.isEnabled = false
        worker.execute {
            val read = runCatching {
                val all = ArrayList<RemoteItem>()
                val names = HashMap<String, Set<String>>()
                fun visit(folder: String) {
                    val found = Disks.list(folder).sortedWith { a, b -> Paths.natural.compare(a.name, b.name) }
                    for (item in found) {
                        all += item
                        if (item.isDir) visit(item.path)
                        require(all.size <= MOST) { "Hay más de $MOST elementos dentro. Elige menos carpetas." }
                    }
                }
                for (item in items) {
                    all += item
                    if (item.isDir) visit(item.path)
                }
                val mine = all.map { it.path.lowercase() }.toSet()
                for (folder in all.map { Paths.parent(it.path) }.toSet()) {
                    names[folder] = Disks.names(folder).filter { Paths.join(folder, it).lowercase() !in mine }.toSet()
                }
                all.distinctBy { it.path } to names
            }
            main.post {
                if (isDestroyed || !inside) return@post
                read.onSuccess { (all, names) -> shown = all; used = names; photos = emptyMap() }
                    .onFailure {
                        contents.isChecked = false
                        AlertDialog.Builder(this).setMessage(Session.explain(it)).setPositiveButton("Entendido", null).show()
                    }
                preview()
            }
        }
    }

    private fun needsPhotos() = order == Rename.Order.PHOTO || steps.any {
        it.on && (it.does == Rename.Do.DATE && it.source == Rename.Source.PHOTO || "{foto" in it.text)
    }

    /** La fecha de cada foto va escrita dentro de ella. Solo se lee de lo que está en el dispositivo. */
    private fun readPhotos() {
        if (readingPhotos || photos.isNotEmpty() || !needsPhotos()) return
        readingPhotos = true
        val list = shown
        worker.execute {
            val found = list.filter { !it.isDir }.mapNotNull { item ->
                runCatching {
                    val file = Disks.of(item.path).file(Paths.raw(item.path)) ?: return@mapNotNull null
                    ExifInterface(file.path).let { FileFacts.date(it.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) ?: it.getAttribute(ExifInterface.TAG_DATETIME)) }?.let { item.path to it }
                }.getOrNull()
            }.toMap()
            main.post {
                readingPhotos = false
                // Aunque no haya ninguna, queda apuntado que ya se ha mirado.
                photos = found.ifEmpty { mapOf("" to LocalDateTime.MIN) }
                if (!isDestroyed) preview()
            }
        }
    }

    // ---------- resultado ----------

    private fun preview() {
        readPhotos()
        lines = Rename.plan(shown, steps, { used[it].orEmpty() }, Rename.Options(order, reverse, skip, typed, photos))
        val problems = lines.count { it.problem != null }
        val changes = lines.count { it.name != it.item.name }
        sorting.text = "Numerar: ${order.label.lowercase()}${if (reverse) ", al revés" else ""}"
        apply.text = when {
            readingPhotos -> "Leyendo las fotos…"
            problems > 0 -> "$problems con problemas"
            changes == 0 -> "Sin cambios"
            else -> "Cambiar $changes"
        }
        apply.isEnabled = !readingPhotos && problems == 0 && changes > 0
        apply.alpha = if (apply.isEnabled) 1f else 0.45f
        adapter.notifyDataSetChanged()
    }

    private fun run() {
        Browser.renameMany(this, lines)
        finish()
    }

    private fun write(line: Rename.Line) {
        val path = line.item.path
        val field = EditText(this).apply { setText(line.name); isSingleLine = true; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS }
        val box = FrameLayout(this).apply { setPadding(dp(20), 0, dp(20), 0); addView(field) }
        AlertDialog.Builder(this).setTitle("Nombre de «${line.item.name}»").setView(box)
            .setPositiveButton("Usar este") { _, _ -> typed[path] = field.text.toString(); skip -= path; preview() }
            .setNeutralButton("El de los pasos") { _, _ -> typed -= path; preview() }
            .setNegativeButton("Cancelar", null).show()
        field.requestFocus()
    }

    private inner class Lines : BaseAdapter() {
        override fun getCount() = lines.size
        override fun getItem(position: Int) = lines[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView as? LinearLayout ?: LinearLayout(this@RenameActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(5), dp(12), dp(5))
                addView(CheckBox(context))
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(Ui.text(context, "", 13f, Ui.DIM))
                    addView(Ui.text(context, "", 15f).apply { typeface = resources.getFont(R.font.dejavu_sans_mono) })
                }, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
            }
            val line = lines[position]
            val path = line.item.path
            val check = view.getChildAt(0) as CheckBox
            check.setOnCheckedChangeListener(null)
            check.isChecked = path !in skip
            check.contentDescription = "Cambiar ${line.item.name}"
            check.setOnCheckedChangeListener { _, on -> if (on) skip -= path else skip += path; preview() }
            val text = view.getChildAt(1) as LinearLayout
            // Lo de dentro de una carpeta dice en cuál está.
            val where = if (inside && items.none { it.path == path }) "  ·  en ${Paths.name(Paths.parent(path))}" else ""
            (text.getChildAt(0) as TextView).text = line.item.name + where + (line.problem?.let { "   ·   $it" } ?: "")
            (text.getChildAt(1) as TextView).apply {
                this.text = line.name
                setTextColor(if (line.problem != null) Ui.WARN else if (line.name == line.item.name) Ui.DIM else Ui.TEXT)
            }
            text.setOnClickListener { write(line) }
            view.setBackgroundColor(if (position % 2 == 1) Ui.ODD else Ui.BACKGROUND)
            return view
        }
    }

    companion object {
        private const val MOST = 5000
        var items = emptyList<RemoteItem>()
        var taken = emptyMap<String, Set<String>>()
    }
}
