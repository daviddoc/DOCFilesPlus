package es.doc.docfilesplus

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** Ajustes y listas de la persona. Se guardan al momento y se pueden exportar. */
object Prefs {
    /** Las de DOCFiles de escritorio. [cell] es el ancho mínimo de cada elemento; 0, uno por fila. */
    enum class View(val label: String, val cell: Int) {
        DETAILS("Detallada", 0), LIST("Lista", 170), ICONS("Iconos", 104), BIG("Iconos grandes", 168)
    }
    enum class TabsPlace { BOTTOM, TOP, SIDEBAR }

    private var store: SharedPreferences? = null

    var startFolder = "onedrive:"
        private set
    var tabs = listOf("onedrive:")
        private set
    /** Las del segundo panel de la tableta. */
    var tabs2 = listOf("onedrive:")
        private set
    var twoPanes = true
        private set
    /** Las pestañas cerradas, la última primero. */
    var closed = emptyList<String>()
        private set
    var favorites = listOf<String>()
        private set
    /** El nombre que se enseña de un favorito, si se ha cambiado. La carpeta se sigue llamando igual. */
    var favoriteNames = mapOf<String, String>()
        private set
    var history = listOf<String>()
        private set

    /** Carpeta y nombres fijados en ella, en orden. */
    var pins = mapOf<String, List<String>>()
        private set
    var editors = mapOf<String, String>()
        private set
    var sort = Sort.NAME
        private set
    var ascending = true
        private set
    var foldersFirst = true
    /** Con las carpetas delante, van siempre de la A a la Z, se ordene como se ordene lo demás. */
    var foldersByName = false
    var showHidden = false

    /** Carpetas que se ven agrupadas por fecha, y cómo van dentro de cada grupo. */
    private var grouped = mapOf<String, Pair<Sort, Boolean>>()
    fun isGrouped(folder: String) = folder in grouped

    /** De las agrupadas, las que van por el día en que se hizo cada foto. */
    private var byPhoto = setOf<String>()
    fun isByPhoto(folder: String) = folder in byPhoto && folder in grouped

    fun setByPhoto(folder: String, on: Boolean) {
        byPhoto = if (on) byPhoto + folder else byPhoto - folder
        setGrouped(folder, true)
    }

    /** El orden general, salvo en las carpetas agrupadas, que tienen el suyo. */
    fun sortOf(folder: String) = grouped[folder]?.first ?: sort
    fun isAscending(folder: String) = grouped[folder]?.second ?: ascending

    /** Al agrupar, lo último arriba también dentro de cada grupo. */
    fun setGrouped(folder: String, on: Boolean, by: Sort = Sort.DATE, up: Boolean = false) {
        grouped = if (on) ((grouped - folder).toList() + (folder to (by to up))).takeLast(VIEWS).toMap() else grouped - folder
        byPhoto = byPhoto intersect grouped.keys
        save()
    }

    /** En una carpeta agrupada, el orden es solo suyo y ordena dentro de cada grupo. */
    fun setSortIn(folder: String, by: Sort, up: Boolean) {
        if (isGrouped(folder)) return setGrouped(folder, true, by, up)
        setSort(by, up)
    }

    /** Vista de las carpetas en las que no se ha elegido otra. */
    var view = View.DETAILS
    private var views = mapOf<String, View>()
    fun viewOf(folder: String) = views[folder] ?: view
    val ownViews get() = views.isNotEmpty()

    fun setView(folder: String, chosen: View) {
        // Las últimas elegidas van al final: si hay demasiadas, se olvidan las más antiguas.
        views = ((views - folder).toList() + (folder to chosen)).takeLast(VIEWS).toMap()
        save()
    }

    fun setViewEverywhere(chosen: View) { view = chosen; views = emptyMap(); save() }

    var showConnections = true
    var stripHistory = 5
    var textSize = 15
    var tabsPlace = TabsPlace.BOTTOM

    var theme = Look.Theme.DARK
    var folder = Look.Folder.BLUE
    var icons = Look.Icons.OWN

    /** Combinaciones de renombrado guardadas, por su nombre. */
    var renames = mapOf<String, List<Rename.Step>>()
        private set

    /** Cambia con cada modificación, para saber si hay que volver a pintar. */
    var version = 0
        private set

    @Synchronized
    fun load(context: Context) {
        if (store != null) return
        Servers.load(context)
        store = context.applicationContext.getSharedPreferences("ajustes", Context.MODE_PRIVATE)
        Parts.open(java.io.File(context.applicationContext.filesDir, "a-medias"))
        val saved = store?.getString("json", null)
        if (saved != null) runCatching { read(JSONObject(saved)) } else favorites = listOf("movil:Download")
    }

    /** Copias en marcha, para avisar si se cortan. */
    var underway: String
        get() = store?.getString("copias", null).orEmpty()
        set(value) { store?.edit()?.putString("copias", value)?.apply() }

    /** Avisos de «hay dos versiones» que la persona ya ha revisado. */
    var seenConflicts: Set<String>
        get() = store?.getStringSet("conflictos", null).orEmpty().toSet()
        set(value) { store?.edit()?.putStringSet("conflictos", value)?.apply() }

    @Synchronized
    fun save() {
        version++
        store?.edit()?.putString("json", write().toString())?.apply()
    }

    fun setStart(path: String) { startFolder = path; save() }
    fun setTabs(paths: List<String>, second: List<String>) { if (paths != tabs || second != tabs2) { tabs = paths; tabs2 = second; save() } }
    fun setTwoPanes(on: Boolean) { twoPanes = on; save() }
    fun setClosed(paths: List<String>) { closed = paths.take(CLOSED); save() }
    fun setSort(by: Sort, up: Boolean) { sort = by; ascending = up; save() }
    fun setEditor(ext: String, app: String?) { editors = if (app == null) editors - ext else editors + (ext to app); save() }
    fun forgetEditors() { editors = emptyMap(); save() }
    fun keepRename(name: String, steps: List<Rename.Step>?) { renames = if (steps == null) renames - name else renames + (name to steps); save() }

    fun visited(path: String) {
        history = (listOf(path) + (history - path)).take(HISTORY)
        save()
    }

    fun clearHistory() { history = emptyList(); save() }
    fun toggleFavorite(path: String) { favorites = if (path in favorites) favorites - path else favorites + path; favoriteNames = favoriteNames - path; save() }

    fun nameFavorite(path: String, name: String) {
        favoriteNames = if (name.isBlank() || name == Disks.label(path)) favoriteNames - path else favoriteNames + (path to name.trim())
        save()
    }

    fun moveFavorite(path: String, to: Int) {
        val from = favorites.indexOf(path)
        if (from < 0 || to !in favorites.indices) return
        favorites = favorites.toMutableList().apply { add(to, removeAt(from)) }
        save()
    }

    fun setPinned(folder: String, names: List<String>, pinned: Boolean) {
        val rest = pins[folder].orEmpty() - names.toSet()
        val next = if (pinned) rest + names else rest
        pins = if (next.isEmpty()) pins - folder else pins + (folder to next)
        save()
    }

    /** Favoritos, fijados y pestañas siguen a lo que se mueve o cambia de nombre. */
    fun moved(from: String, to: String) {
        fun f(path: String) = Paths.moved(path, from, to)
        startFolder = f(startFolder)
        favorites = favorites.map(::f)
        favoriteNames = favoriteNames.mapKeys { f(it.key) }
        history = history.map(::f).distinct()
        closed = closed.map(::f)
        val names = pins.mapKeys { f(it.key) }.toMutableMap()
        val folder = Paths.parent(from)
        names[folder]?.let { list ->
            if (Paths.name(from) in list) {
                names[folder] = if (Paths.parent(to) == folder) {
                    list.map { if (it == Paths.name(from)) Paths.name(to) else it }
                } else {
                    list - Paths.name(from)
                }
            }
        }
        pins = names.filterValues { it.isNotEmpty() }
        views = views.mapKeys { f(it.key) }
        grouped = grouped.mapKeys { f(it.key) }
        byPhoto = byPhoto.map(::f).toSet()
        save()
    }

    fun removed(path: String) {
        favorites = favorites.filterNot { Paths.inside(it, path) }
        favoriteNames = favoriteNames.filterKeys { !Paths.inside(it, path) }
        history = history.filterNot { Paths.inside(it, path) }
        closed = closed.filterNot { Paths.inside(it, path) }
        pins = pins.filterKeys { !Paths.inside(it, path) }
        views = views.filterKeys { !Paths.inside(it, path) }
        grouped = grouped.filterKeys { !Paths.inside(it, path) }
        byPhoto = byPhoto intersect grouped.keys
        setPinned(Paths.parent(path), listOf(Paths.name(path)), false)
    }

    private const val HISTORY = 30
    private const val CLOSED = 10
    private const val VIEWS = 500

    /** Las rutas llevan delante el sitio: onedrive:, movil:… */
    fun write(): JSONObject = JSONObject()
        .put("app", "DOCFiles+").put("formato", 1)
        .put("inicio", startFolder)
        .put("pestanas", paths(tabs)).put("pestanas2", paths(tabs2)).put("dosPaneles", twoPanes).put("cerradas", paths(closed)).put("favoritos", paths(favorites)).put("historial", paths(history))
        .put("nombresFavoritos", JSONObject(favoriteNames))
        .put("fijados", JSONObject().also { o -> pins.forEach { (k, v) -> o.put(k, JSONArray(v)) } })
        .put("editores", JSONObject(editors))
        .put("orden", sort.name).put("ascendente", ascending)
        .put("agrupadas", JSONObject().also { o -> grouped.forEach { (k, v) -> if (!Disks.isArchive(k)) o.put(k, if (v.first == Sort.DATE) v.second else "${v.first.name} ${v.second}") } })
        .put("porFoto", JSONArray(byPhoto.filterNot(Disks::isArchive)))
        .put("vista", view.name).put("vistas", JSONObject().also { o -> views.forEach { (k, v) -> if (!Disks.isArchive(k)) o.put(k, v.name) } })
        .put("carpetasPrimero", foldersFirst).put("carpetasAZ", foldersByName).put("ocultos", showHidden).put("conexiones", showConnections)
        .put("historialEnTira", stripHistory).put("letra", textSize).put("lugarPestanas", tabsPlace.name)
        .put("tema", theme.name).put("colorCarpetas", folder.name).put("iconos", icons.name)
        .put("renombrados", JSONObject().also { o -> renames.forEach { (k, v) -> o.put(k, JSONArray(v.map { JSONObject(it.toMap()) })) } })

    private fun paths(list: List<String>) = JSONArray(list)

    /** Lee primero todo y solo entonces lo aplica: un archivo dañado no deja los ajustes a medias. */
    fun import(text: String) {
        val o = JSONObject(text)
        require(o.optString("app") == "DOCFiles+") { "El archivo no es de DOCFiles+" }
        read(o)
        save()
    }

    /** Los ajustes pueden venir de otro dispositivo, que tiene otras conexiones. */
    private fun known(path: String) = Paths.place(path).let { !Servers.isServer(it) || Servers.find(it) != null }

    private fun read(o: JSONObject) {
        fun path(s: String) = s.also { require(Paths.place(it).isNotEmpty()) { "Ruta no válida: $it" } }
        fun list(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.getString(it) }
        val newTabs = list(o.optJSONArray("pestanas")).map(::path).filter(::known).ifEmpty { listOf("onedrive:") }
        val newTabs2 = list(o.optJSONArray("pestanas2")).map(::path).filter(::known).ifEmpty { listOf("onedrive:") }
        val newClosed = list(o.optJSONArray("cerradas")).map(::path).filter(::known)
        val newFavorites = list(o.optJSONArray("favoritos")).map(::path).filter(::known)
        val named = o.optJSONObject("nombresFavoritos") ?: JSONObject()
        val newNames = named.keys().asSequence().filter(::known).associate { path(it) to named.getString(it) }
        val newHistory = list(o.optJSONArray("historial")).map(::path).filter(::known)
        val pinned = o.optJSONObject("fijados") ?: JSONObject()
        val newPins = pinned.keys().asSequence().filter(::known).associate { path(it) to list(pinned.getJSONArray(it)) }
        val apps = o.optJSONObject("editores") ?: JSONObject()
        val newEditors = apps.keys().asSequence().associateWith { apps.getString(it) }
        val newSort = Sort.valueOf(o.optString("orden", Sort.NAME.name))
        fun view(name: String) = View.entries.firstOrNull { it.name == name } ?: View.DETAILS
        val seen = o.optJSONObject("vistas") ?: JSONObject()
        val newViews = seen.keys().asSequence().filter(::known).associate { path(it) to view(seen.getString(it)) }
        val days = o.optJSONObject("agrupadas") ?: JSONObject()
        val newGrouped = days.keys().asSequence().filter(::known).associate { key ->
            // Un sí o un no es de cuando dentro de los grupos solo se ordenaba por fecha.
            val kept = days.get(key).toString().split(" ")
            path(key) to ((Sort.entries.firstOrNull { it.name == kept[0] } ?: Sort.DATE) to kept.last().toBoolean())
        }
        val photos = o.optJSONArray("porFoto") ?: JSONArray()
        val newByPhoto = (0 until photos.length()).map(photos::getString).filter(::known).map(::path).toSet() intersect newGrouped.keys
        val newStart = path(o.optString("inicio", "onedrive:")).takeIf(::known) ?: "onedrive:"
        val newPlace = TabsPlace.valueOf(o.optString("lugarPestanas", TabsPlace.BOTTOM.name))

        val combos = o.optJSONObject("renombrados") ?: JSONObject()
        val newRenames = combos.keys().asSequence().associateWith { name ->
            val list = combos.getJSONArray(name)
            (0 until list.length()).mapNotNull { i ->
                val step = list.getJSONObject(i)
                Rename.Step.from(step.keys().asSequence().associateWith { step.getString(it) })
            }
        }

        renames = newRenames
        theme = Look.Theme.entries.firstOrNull { it.name == o.optString("tema") } ?: Look.Theme.DARK
        folder = Look.Folder.entries.firstOrNull { it.name == o.optString("colorCarpetas") } ?: Look.Folder.BLUE
        icons = Look.Icons.entries.firstOrNull { it.name == o.optString("iconos") } ?: Look.Icons.OWN
        startFolder = newStart
        tabs = newTabs
        tabs2 = newTabs2
        twoPanes = o.optBoolean("dosPaneles", true)
        closed = newClosed
        // El «Móvil» que venía puesto repetía el de Conexiones: se quita si todo está como venía.
        favorites = if (newFavorites == listOf("movil:", "movil:Download") && newNames.isEmpty()) listOf("movil:Download") else newFavorites
        favoriteNames = newNames
        history = newHistory
        pins = newPins
        editors = newEditors
        sort = newSort
        tabsPlace = newPlace
        views = newViews
        view = view(o.optString("vista"))
        grouped = newGrouped
        byPhoto = newByPhoto
        ascending = o.optBoolean("ascendente", true)
        foldersFirst = o.optBoolean("carpetasPrimero", true)
        foldersByName = o.optBoolean("carpetasAZ", false)
        showHidden = o.optBoolean("ocultos", false)
        showConnections = o.optBoolean("conexiones", true)
        stripHistory = o.optInt("historialEnTira", 5).coerceIn(0, 20)
        textSize = o.optInt("letra", 15).coerceIn(11, 24)
    }
}
