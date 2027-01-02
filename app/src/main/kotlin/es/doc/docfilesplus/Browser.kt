package es.doc.docfilesplus

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Pestañas, listas, selección y operaciones. Todo su estado se toca solo en el hilo principal. */
object Browser {
    init {
        Archives.unzstd = Engine::unzstd
    }

    class Tab(var path: String) {
        val back = ArrayDeque<String>()

        /** Posición de la lista en cada carpeta visitada. */
        val scroll = HashMap<String, Pair<Int, Int>>()
    }

    class Selection(val origin: String) {
        val items = LinkedHashMap<String, RemoteItem>()
    }

    /** Algo copiado o cortado, a la espera de que se pegue. */
    /** Con [unzip] espera en el icono de extraer, no en el de pegar. */
    class Clip(val item: RemoteItem, val move: Boolean, val unzip: Boolean = false)

    /** Algo que se está copiando o moviendo. Los bytes cuentan también la relectura que comprueba lo subido. */
    enum class Kind { COPY, MOVE, ZIP, UNZIP;
        /** Se ve en el icono de extraer; los demás, en el de pegar. */
        val zips get() = this == ZIP || this == UNZIP
    }

    /** Un trabajo de los que enseñan su avance. [clip] es lo que se copia o se mueve. */
    class Moving(val kind: Kind, val name: String, val to: String, val clip: Clip? = null) {
        @Volatile var total = -1L
        @Volatile var done = 0L
        /** Lo que llevaba el grupo al empezar este elemento; -1 si aún no le toca. */
        @Volatile var from = -1L
        val percent get() = if (total <= 0) 0 else (done * 100 / total).toInt().coerceIn(0, 100)
    }

    class Snack(val text: String, val undo: (() -> Unit)?)
    /** Un comprimido que pide contraseña. */
    class Locked(val item: RemoteItem, val again: Boolean, val enter: Boolean = false, val to: String = "", val keep: Boolean = false, val check: Boolean = false, val discard: Boolean = false)
    /** APK guardados desde Aplicaciones, y lo que no se haya podido guardar. */
    class Saved(val folder: String, val items: List<RemoteItem>, val problems: List<String>)
    /** Un comprimido con varios elementos sin una carpeta que los reúna. [apart]: en una carpeta con su nombre. */
    class Bundle(val archive: String, val folder: String, val to: String, val files: Int, val folders: Int) { var apart = false }
    class Loose(val bundles: List<Bundle>, val go: () -> Unit, val cancel: () -> Unit)

    /** Lo extraído de [item] que espera en una carpeta de paso, o que ya está en su sitio si [staged] es falso. */
    private class Out(
        val path: String, val isDir: Boolean, val staged: Boolean, val loose: Boolean = false,
        /** Lo que no ha podido salir. */
        val left: List<String> = emptyList(),
        /** El comprimido, con todas sus partes, si hay que borrarlo cuando todo esté en su sitio. */
        val discard: List<RemoteItem> = emptyList(),
    )

    /** Lo que ya existe en el destino. La pantalla cambia lo elegido en cada uno y llama a [go] o a [cancel]. */
    class Clash(val folder: String, val conflicts: List<Conflict>, val go: () -> Unit, val cancel: () -> Unit)

    private val main = Handler(Looper.getMainLooper())
    private val listers = Executors.newFixedThreadPool(3)
    private val worker = Executors.newSingleThreadExecutor()

    /** Las copias van aparte: mientras una avanza se puede seguir abriendo y ordenando archivos. */
    private val mover = Executors.newSingleThreadExecutor { task ->
        Thread({ Rclone.useGroup(Rclone.COPIES); task.run() }, "copias")
    }

    /** Lo propio de cada panel: sus pestañas, su selección y su filtro. En el móvil solo se usa uno. */
    private class Side {
        val tabs = mutableListOf(Tab("onedrive:"))
        var current = 0
        var selection: Selection? = null
        var filter: String? = null
        var found: List<RemoteItem>? = null
        var searching = false
        @Volatile var searchId = 0
        var reveal: String? = null
    }

    private val sides = arrayOf(Side(), Side())
    private val here get() = sides[active]
    private var started = false

    /** El panel en el que se está trabajando. */
    var active = 0
        private set

    /** Hay dos paneles a la vista. Lo dice la pantalla. */
    var dual = false

    val tabs get() = here.tabs
    var current
        get() = here.current
        private set(value) { here.current = value }
    val tab get() = tabs[current]
    val path get() = tab.path

    private val lists = HashMap<String, Pair<Long, List<RemoteItem>>>()
    private val loading = HashSet<String>()
    private val errors = HashMap<String, String>()

    /** Borrados que aún se pueden deshacer: no se ven, pero siguen en su sitio. */
    private val leaving = HashSet<String>()
    private var deletion: Runnable? = null

    var selection
        get() = here.selection
        private set(value) { here.selection = value }
    val filter get() = here.filter
    var found
        get() = here.found
        private set(value) { here.found = value }
    var searching
        get() = here.searching
        private set(value) { here.searching = value }

    private class Job(var text: String, val watch: Watch?, val copies: Boolean, val zips: Boolean)

    private val jobs = ArrayList<Job>()
    val busy get() = jobs.lastOrNull()?.text

    /** Sin las copias, que tienen su propio icono. */
    val busyHere get() = jobs.lastOrNull { !it.copies }?.text

    /** Hay algo en marcha que se puede cancelar. */
    val canCancel get() = jobs.any { it.watch != null && !it.watch.cancelled }
    fun cancel() {
        jobs.mapNotNull { it.watch }.forEach { watch -> thread { watch.cancel() } }
        jobs.forEach { if (it.watch != null) it.text = "Cancelando…" }
        changed()
    }

    /** Las copias, paradas o a punto de parar. */
    var paused = false
        private set
    val waiting get() = counting?.waiting == true

    fun pauseMoving(on: Boolean) {
        paused = on
        jobs.filter { it.copies }.forEach { it.watch?.paused = on }
        changed()
    }

    // ---------- deshacer ----------

    private class Undo(val text: String, val run: () -> Unit)
    private val undos = ArrayDeque<Undo>()

    /** Lo último que se puede deshacer, aunque el aviso ya no se vea. Siempre en orden: lo más nuevo primero. */
    val lastUndo get() = undos.lastOrNull()?.text
    fun undoLast() { undos.removeLastOrNull()?.run?.invoke() }

    /** Enseña el aviso con «Deshacer» y lo guarda para después. */
    private fun undoable(text: String, run: () -> Unit): Snack {
        val undo = Undo(text, run)
        undos.addLast(undo)
        if (undos.size > MAX_UNDO) undos.removeFirst()
        return Snack(text) { if (undos.remove(undo)) run() }
    }

    /** Corta lo de un icono, sin tocar lo del otro. */
    fun cancelMoving(zips: Boolean) {
        jobs.filter { it.copies && it.zips == zips }.forEach { job ->
            job.text = "Cancelando…"
            job.watch?.let { watch -> thread { watch.cancel() } }
        }
        changed()
    }

    /** La pantalla los muestra una vez y los borra. */
    val clips = ArrayList<Clip>()
    val moving = ArrayList<Moving>()

    /** Bytes por segundo de las copias en marcha. */
    var speed = 0L
        private set
    /** Segundos que lleva la copia sin avanzar, a partir de treinta; 0 si avanza. */
    var stalled = 0L
        private set
    /** Bytes ya terminados de lo que hay en marcha, de copiar y de comprimidos. */
    private val finished = longArrayOf(0, 0)
    private fun side(kind: Kind) = if (kind.zips) 1 else 0

    /** Lo que queda por copiar, o null si no hay nada en marcha. */
    fun left(zips: Boolean): Long = moving.filter { it.kind.zips == zips }.sumOf { maxOf(it.total, 0) - it.done }

    /** El avance de un icono o, con null, el de todo. */
    fun percent(zips: Boolean? = null): Int? {
        val rows = moving.filter { zips == null || it.kind.zips == zips }
        if (rows.isEmpty()) return null
        val before = rows.map { side(it.kind) }.toSet().sumOf { finished[it] }
        val total = before + rows.sumOf { maxOf(it.total, 0) }
        return if (total <= 0) 0 else ((before + rows.sumOf { it.done }) * 100 / total).toInt().coerceIn(0, 100)
    }

    /** Lo que espera en el icono de extraer o en el de pegar. */
    fun waiting(unzip: Boolean) = clips.filter { it.unzip == unzip }

    var snack: Snack? = null
    var clash: Clash? = null
    var loose: Loose? = null
    var locked: Locked? = null
    var alert: Pair<String, String>? = null
    var saved: Saved? = null

    /** Lo que hay que enseñar en la lista en cuanto se lea. */
    var reveal
        get() = here.reveal
        set(value) { here.reveal = value }

    var onChange: (() -> Unit)? = null
    private var quiet = 0
    private fun changed() { if (quiet == 0) onChange?.invoke() }

    // ---------- paneles ----------

    /** Hace algo en un panel sin pasar a él ni repintar: quien llama repinta después si ha cambiado algo. */
    fun <T> on(side: Int, block: () -> T): T {
        val before = active
        active = side
        quiet++
        try {
            return block()
        } finally {
            quiet--
            active = before
        }
    }

    fun activate(side: Int) {
        if (side == active) return
        active = side
        changed()
    }

    fun pathOf(side: Int) = sides[side].let { it.tabs[it.current].path }

    /** Las carpetas que se están viendo. */
    private fun shown() = if (dual) listOf(pathOf(0), pathOf(1)) else listOf(path)

    fun reloadShown(force: Boolean = true) = shown().distinct().forEach { reload(it, force) }

    /** Lo seleccionado en un panel, copiado o movido a la carpeta del otro. */
    fun send(context: Context, from: Int, items: List<RemoteItem>, move: Boolean, to: String) {
        sides[from].selection = null
        paste(context, to, items.map { Clip(it, move, unzip = Disks.isArchive(it.path)) })
        changed()
    }

    /** Solo ha avanzado la copia: no hace falta volver a pintar la pantalla. */
    var onProgress: (() -> Unit)? = null

    /** Al arrancar se va siempre a la carpeta de inicio: si no está abierta, vuelve a ella la primera pestaña. */
    fun start(again: Boolean = false) {
        if (started && !again) return
        if (!started && Prefs.underway.isNotEmpty()) {
            alert = "Una copia se quedó a medias" to "La app se cerró mientras copiaba o movía:\n\n${Prefs.underway}\n\n" +
                "Los originales solo se quitan cuando la copia está entera y comprobada. Si era una carpeta, mira en el destino: puede estar incompleta."
            Prefs.underway = ""
        }
        started = true
        sides.zip(listOf(Prefs.tabs, Prefs.tabs2)).forEach { (side, paths) ->
            side.tabs.clear()
            paths.distinct().forEach { side.tabs += Tab(it) }
            side.current = side.tabs.indexOfFirst { it.path == Prefs.startFolder }
            if (side.current < 0) {
                side.tabs[0] = Tab(Prefs.startFolder)
                side.current = 0
            }
        }
        active = 0
        keepTabs()
        reloadShown()
    }

    fun forgetLists() {
        lists.keys.filter(Disks::isCloud).forEach(lists::remove)
        errors.clear()
        for (side in sides.indices) on(side) {
            selection = null
            closeFilter()
        }
        changed()
    }

    // ---------- carpetas ----------

    val isLoading get() = path in loading
    val error get() = errors[path]
    val isKnown get() = path in lists

    fun reload(folder: String = path, force: Boolean = true) {
        val age = lists[folder]?.let { System.currentTimeMillis() - it.first }
        // Leer el dispositivo es inmediato, así que se hace siempre.
        val fresh = !force && age != null && age < FRESH_MS && Disks.isRemote(folder)
        if (fresh || Disks.isCloud(folder) && !Session.connected || Disks.isNet(folder) && !Session.started || !loading.add(folder)) return
        errors.remove(folder)
        changed()
        listers.execute {
            val result = runCatching { Disks.nearest(folder, force) }
            main.post {
                loading.remove(folder)
                result.onSuccess {
                    lists[it.path] = System.currentTimeMillis() to it.items
                    it.gone?.let { gone -> climb(gone, it.path) }
                    prune(it.path, it.items)
                }
                    .onFailure {
                        errors[folder] = Session.explain(it)
                        // Con la lista anterior en pantalla, el fallo no se vería.
                        if (folder in shown() && !lists[folder]?.second.isNullOrEmpty()) {
                            snack = Snack("No se ha podido actualizar «${Disks.label(folder)}»; esta lista puede ser antigua", null)
                        }
                    }
                changed()
            }
        }
    }

    /** Han borrado [gone] desde otro sitio: las pestañas que estaban dentro pasan a [to]. Los favoritos no se tocan. */
    private fun climb(gone: String, to: String) {
        unmark(gone)
        lists.keys.filter { Paths.inside(it, gone) }.forEach { lists.remove(it); errors.remove(it) }
        var moved = false
        for (side in sides.indices) on(side) {
            val seen = Paths.inside(path, gone)
            for (t in tabs) {
                t.back.removeAll { Paths.inside(it, gone) }
                if (Paths.inside(t.path, gone)) {
                    t.path = to
                    moved = true
                }
            }
            if (seen) {
                selection = null
                closeFilter()
            }
        }
        if (!moved) return
        keepTabs()
        snack = Snack("«${Paths.name(gone)}» ya no existe. Estás en «${Disks.label(to)}»", null)
    }

    /** Lo que ya no está en la carpeta deja de estar seleccionado, lo haya quitado quien lo haya quitado. */
    private fun prune(folder: String, items: List<RemoteItem>) {
        val now = items.associateBy { it.path }
        for (side in sides) {
            val chosen = side.selection?.takeIf { it.origin == folder && side.found == null } ?: continue
            chosen.items.keys.toList().forEach { key -> now[key]?.let { chosen.items[key] = it } ?: chosen.items.remove(key) }
            if (chosen.items.isEmpty()) side.selection = null
        }
    }

    /** Lo que se borra o cambia de sitio se quita de la selección de los dos paneles. */
    private fun unmark(path: String) {
        for (side in sides) {
            val chosen = side.selection ?: continue
            chosen.items.keys.removeAll { Paths.inside(it, path) }
            if (chosen.items.isEmpty()) side.selection = null
        }
    }

    /** Lo que se ve: fijados primero y el resto, filtrado y en su orden. */
    fun visible(): List<RemoteItem> {
        found?.let { list -> return list.filter { it.path !in leaving } }
        val source = lists[path]?.second.orEmpty()
        // Se repinta muchas veces con la misma carpeta: solo se ordena cuando cambia algo de lo que manda.
        val photos = Prefs.isByPhoto(path)
        val rest = listOf(Prefs.version, if (photos) Photos.version else 0, Prefs.showHidden, filter, leaving.toSet(), LocalDate.now())
        sorted[path]?.takeIf { it.source === source && it.rest == rest }?.let { return it.result }
        if (photos) Photos.read(source) { changed() }
        val pins = Prefs.pins[path].orEmpty()
        val query = filter?.let(::Query)
        val list = source.filter { it.path !in leaving && (Prefs.showHidden || !it.name.startsWith(".")) && (query == null || query.matches(it)) }
        val result = Days.order(list, Prefs.sortOf(path), Prefs.isAscending(path), Prefs.isGrouped(path), Prefs.foldersFirst, pins, foldersByName = Prefs.foldersByName, time = ::timeOf)
        if (sorted.size > 3) sorted.clear()
        sorted[path] = Sorted(source, rest, result)
        return result
    }

    /** La fecha con la que va [item] en su carpeta. */
    fun timeOf(item: RemoteItem) = if (Prefs.isByPhoto(Paths.parent(item.path))) Photos.time(item) else item.time

    private class Sorted(val source: List<RemoteItem>, val rest: List<Any?>, val result: List<RemoteItem>)
    private val sorted = HashMap<String, Sorted>()

    fun isPinned(item: RemoteItem) = found == null && item.name in Prefs.pins[Paths.parent(item.path)].orEmpty()

    fun go(to: String, remember: Boolean = true) {
        if (to != path && remember) tab.back.addLast(path)
        tab.path = to
        if (selection?.origin != to) selection = null
        closeFilter()
        if (!Disks.isArchive(to)) Prefs.visited(to)
        keepTabs()
        reload(force = false)
        changed()
    }

    fun up() {
        val archive = Disks.archives[Paths.place(path)]
        if (!Paths.isRoot(path)) go(Paths.parent(path)) else if (archive != null) go(Disks.folderOf(archive.origin.path))
    }

    /** Tecla Atrás. Devuelve false si no queda nada que deshacer y la app puede cerrarse. */
    fun back(): Boolean {
        when {
            filter != null -> closeFilter()
            selection != null -> selection = null
            tab.back.isNotEmpty() -> go(tab.back.removeLast(), remember = false)
            else -> return false
        }
        changed()
        return true
    }

    // ---------- pestañas ----------

    fun show(index: Int) {
        if (index !in tabs.indices) return
        current = index
        if (selection?.origin != path) selection = null
        closeFilter()
        reload(force = false)
        changed()
    }

    fun addTab(at: String = path) {
        tabs.add(current + 1, Tab(at))
        keepTabs()
        show(current + 1)
    }

    fun closeTab(index: Int) {
        if (tabs.size == 1 || index !in tabs.indices) return
        Prefs.setClosed(listOf(Disks.outside(tabs[index].path)) + Prefs.closed)
        tabs.removeAt(index)
        if (index < current || current == tabs.size) current--
        keepTabs()
        show(current)
    }

    /** Una pestaña en la carpeta de inicio. */
    fun newTab() = addTab(Prefs.startFolder)

    fun reopenTab() {
        val path = Prefs.closed.firstOrNull() ?: return
        Prefs.setClosed(Prefs.closed.drop(1))
        addTab(path)
    }

    private fun keepTabs() {
        val (first, second) = sides.map { side -> side.tabs.map { Disks.outside(it.path) } }
        Prefs.setTabs(first, second)
    }

    // ---------- filtro y búsqueda ----------

    fun openFilter() {
        here.filter = ""
        changed()
    }

    fun setFilter(text: String) {
        if (filter == null || filter == text) return
        here.filter = text
        stopSearch()
        changed()
    }

    fun closeFilter() {
        here.filter = null
        stopSearch()
        changed()
    }

    private fun stopSearch() {
        here.searchId++
        searching = false
        found = null
    }

    /** Busca también en las subcarpetas. Los resultados van saliendo según se encuentran. */
    fun search() {
        val query = Query(filter ?: return)
        if (query.isEmpty) {
            snack = Snack("Escribe un nombre o elige un dato para buscar", null)
            return changed()
        }
        stopSearch()
        // Los resultados son del panel desde el que se busca, aunque entretanto se pase al otro.
        val panel = here
        val id = panel.searchId
        val origin = path
        val hidden = Prefs.showHidden
        val results = ArrayList<RemoteItem>()
        val pending = AtomicInteger(1)
        var failed = 0
        var painted = 0L
        found = emptyList()
        searching = true
        changed()

        fun visit(folder: String) {
            listers.execute {
                if (id != panel.searchId) return@execute
                val result = runCatching { Disks.list(folder) }
                val items = result.getOrDefault(emptyList()).filter { hidden || !it.name.startsWith(".") }
                val folders = items.filter { it.isDir }
                pending.addAndGet(folders.size)
                folders.forEach { visit(it.path) }
                val last = pending.decrementAndGet() == 0
                main.post {
                    if (id != panel.searchId) return@post
                    if (result.isFailure) failed++
                    val hits = items.filter { query.matches(it, Paths.parent(it.path).removePrefix(origin)) }
                    results += hits
                    // Con muchas carpetas contestando a la vez, se reordena como mucho cuatro veces por segundo.
                    val now = System.currentTimeMillis()
                    val due = last || results.size >= MAX_RESULTS || results.size > panel.found.orEmpty().size && now - painted > 250
                    if (due) {
                        painted = now
                        panel.found = Days.order(results, Prefs.sortOf(origin), Prefs.isAscending(origin), false, Prefs.foldersFirst, foldersByName = Prefs.foldersByName)
                    }
                    if (last || results.size >= MAX_RESULTS) {
                        panel.searchId++
                        panel.searching = false
                        if (results.size >= MAX_RESULTS) snack = Snack("Se muestran los primeros $MAX_RESULTS resultados", null)
                        if (failed > 0) snack = Snack("No se han podido leer $failed carpetas: puede faltar algo", null)
                    }
                    if (due || !panel.searching) changed()
                }
            }
        }
        visit(path)
    }

    /** Tirar de la lista: vuelve a leer la carpeta o a buscar. */
    fun refresh() { if (found != null) search() else reload() }

    // ---------- selección ----------

    fun toggle(item: RemoteItem) {
        val now = selection?.takeIf { it.origin == path } ?: Selection(path)
        if (now.items.remove(item.path) == null) now.items[item.path] = item
        selection = now.takeIf { it.items.isNotEmpty() }
        changed()
    }

    fun select(items: List<RemoteItem>) {
        selection = Selection(path).takeIf { items.isNotEmpty() }?.also { s ->
            items.forEach { s.items[it.path] = it }
        }
        changed()
    }

    /** Elige un grupo entero, o lo quita si ya lo estaba. */
    fun toggleAll(items: List<RemoteItem>) {
        val now = selection?.takeIf { it.origin == path } ?: Selection(path)
        if (items.all { it.path in now.items }) items.forEach { now.items.remove(it.path) } else items.forEach { now.items[it.path] = it }
        selection = now.takeIf { it.items.isNotEmpty() }
        changed()
    }

    fun clearSelection() {
        selection = null
        changed()
    }

    // ---------- copiar y pegar ----------

    /** Lo seleccionado pasa al icono de la cabecera. Devuelve lo que se acaba de añadir. */
    fun clip(move: Boolean): List<Clip> {
        val added = selection?.items?.values.orEmpty().map { Clip(it, move) }
        val paths = added.map { it.item.path }.toSet()
        clips.removeAll { !it.unzip && it.item.path in paths }
        clips += added
        selection = null
        changed()
        return added
    }

    /** Lleva algo a su icono, para elegir dónde copiarlo o extraerlo. */
    fun hold(items: List<RemoteItem>, unzip: Boolean) {
        clips.removeAll { clip -> clip.unzip == unzip && items.any { it.path == clip.item.path } }
        clips += items.map { Clip(it, false, unzip) }
        changed()
    }

    /** Lo que da otra app. Si está en el dispositivo se usa tal cual; si no, se hace una copia. */
    fun receive(context: Context, uris: List<android.net.Uri>, type: String?, ready: (List<RemoteItem>) -> Unit) {
        val app = context.applicationContext
        // Lo que se está extrayendo no dice de dónde sale: entonces no se quita nada.
        val busy = moving.any { it.kind == Kind.UNZIP }
        val used = (clips.map { it.item.path } + listOfNotNull(asking).map { it.item.path } + questions.map { it.item.path } + moving.mapNotNull { it.clip?.item?.path } + Disks.archives.values.map { it.origin.path })
            .filter { Paths.place(it) == Disks.RECEIVED }.map { Paths.raw(it).substringBefore('/') }.toSet()
        watched(if (uris.size == 1) "Recibiendo el archivo" else "Recibiendo ${uris.size} archivos", context, { watch ->
            if (!busy) Received.forget(app, used)
            val problems = ArrayList<String>()
            val items = uris.mapNotNull { uri ->
                watch.check()
                runCatching { Received.take(app, uri, type, watch) }.onFailure { if (it is Cancelled || uris.size == 1) throw it else problems += Session.explain(it) }.getOrNull()
            }
            if (items.isEmpty()) throw EngineException(problems.firstOrNull() ?: "La otra app no ha entregado nada")
            items to problems
        }) { (items, problems) ->
            if (problems.isNotEmpty()) alert = "No han llegado todos" to "Faltan ${problems.size} de ${uris.size}.\n\n${problems.distinct().joinToString("\n")}"
            ready(items)
        }
    }

    fun dropClips(which: List<Clip>) {
        clips.removeAll(which.toSet())
        changed()
    }

    /** Carpetas del historial que no están ya en una pestaña. */
    fun recent(): List<String> {
        val open = tabs.map { it.path }.toSet() + path
        return Prefs.history.filter { it !in open }.take(Prefs.stripHistory)
    }

    // ---------- operaciones ----------

    private fun <T> work(label: String, block: () -> T, done: (T) -> Unit) = watched(label, null, { block() }, done)

    /** Con [context], la operación puede ser larga: se puede cancelar y sigue aunque se salga de la app. */
    private fun <T> watched(
        label: String, context: Context?, block: (Watch) -> T, done: (T) -> Unit,
    ) = watched(label, context, worker, block, done)

    private fun <T> watched(
        label: String, context: Context?, on: java.util.concurrent.Executor, block: (Watch) -> T, done: (T) -> Unit, zips: Boolean = false,
    ) {
        val watch = Watch()
        if (on === mover) watch.paused = paused
        val job = Job(label, watch.takeIf { context != null }, on === mover, zips)
        jobs += job
        if (context != null) {
            BusyService.start(context)
            if (on === worker) follow(job)
        }
        changed()
        on.execute {
            val result = runCatching { block(watch) }
            main.post {
                jobs.remove(job)
                if (jobs.none { it.watch != null }) BusyService.stop()
                result.onSuccess(done).onFailure {
                    if (it is Cancelled) snack = Snack("Cancelado", null) else alert = "No se ha podido hacer" to Session.explain(it)
                }
                changed()
            }
        }
    }

    private class Done(val from: RemoteItem, val to: String, val replaced: Boolean = false)

    // Estas funciones se llaman desde el hilo de trabajo.

    /** Fuera del dispositivo, no deja tocar lo que tiene cambios sin subir, y hace que las copias de trabajo sigan al archivo. */
    private fun guard(context: Context, path: String, to: String?, change: () -> Unit) {
        if (Disks.isRemote(path)) {
            Work.alter(context, path, to?.takeIf { Paths.place(it) == Paths.place(path) }, change)
        } else {
            change()
        }
    }

    private fun clean(context: Context, path: String) {
        if (Disks.isRemote(path)) Work.requireClean(context, path)
    }

    private fun copyOne(context: Context, path: String, isDir: Boolean, to: String, watch: Watch, copied: (String) -> Unit = {}) {
        clean(context, path)
        val from = Disks.of(path)
        val target = if (Paths.place(path) == Paths.place(to)) from else Disks.of(to)
        Transfer.copy(from, Paths.raw(path), isDir, target, Paths.raw(to), watch, copied)
    }

    private fun moveOne(context: Context, path: String, isDir: Boolean, to: String, watch: Watch) {
        val from = Disks.of(path)
        // Lo ya extraído está en el mismo disco: basta con cambiarlo de sitio.
        if (Disks.isStaged(path)) Disks.of(to).file(Paths.raw(to))?.let { place ->
            if (place.exists()) throw EngineException("Ya existe «${place.name}»")
            if (from.file(Paths.raw(path))!!.renameTo(place)) return
        }
        if (Paths.place(path) == Paths.place(to)) {
            guard(context, path, to) { from.move(Paths.raw(path), isDir, Paths.raw(to)) }
        } else {
            // Entre sitios distintos se copia, se comprueba y solo entonces va el original a su papelera.
            val copied = ArrayList<String>()
            val before = watch.unverified.size
            watch.moving = true
            copyOne(context, path, isDir, to, watch) { copied += it }
            // Sin haber podido comprobar la copia, el original no se toca.
            if (watch.unverified.size > before) {
                watch.kept += "«${Paths.name(path)}» se ha copiado, pero no se ha podido comprobar: el original sigue en su sitio."
                return
            }
            // En SMB y FTP no hay papelera: se borra solo lo copiado y que no haya cambiado desde entonces.
            if (from is NetDisk) guard(context, path, null) {
                from.drive.removeCopied(Paths.raw(path), isDir, copied).forEach {
                    watch.kept += "«${Paths.name(it)}» ha cambiado en ${from.label} mientras se movía: el original sigue allí."
                }
            }
            else removeOne(context, path, isDir)
        }
    }

    private fun removeOne(context: Context, path: String, isDir: Boolean, forever: Boolean = false) =
        guard(context, path, null) {
            val disk = Disks.of(path)
            if (forever && disk is LocalDisk) disk.erase(Paths.raw(path)) else disk.remove(Paths.raw(path), isDir)
        }

    /** Pega [which] en [to]. Nunca sobrescribe. Lo que no se llegue a copiar vuelve al icono. */
    fun paste(context: Context, to: String, all: List<Clip> = waiting(false)) {
        if (Disks.isArchive(to)) {
            snack = Snack("Dentro de un comprimido no se puede pegar", null)
            return changed()
        }
        // Lo sacado de dentro de un comprimido ya está extraído: solo falta copiarlo.
        val (zips, which) = all.partition { it.unzip && !Disks.isArchive(it.item.path) }
        clips.removeAll(zips.toSet())
        extract(context, zips.map { it.item }, to = to, keep = true)
        if (which.isEmpty()) return changed()
        val inside = which.filter { it.item.isDir && Paths.inside(to, it.item.path) }
        if (inside.isNotEmpty()) {
            alert = "Destino no válido" to "«${inside[0].item.name}» no se puede pegar dentro de sí misma."
            return changed()
        }
        val list = which.filter { !(it.move && Paths.parent(it.item.path) == to) }
        if (list.isEmpty()) {
            if (which.isNotEmpty()) snack = Snack("Ya está en esta carpeta", null)
            return changed()
        }
        finishDeletion(context)
        clips.removeAll(list.toSet())
        val pending = list.filter { Paths.parent(it.item.path) != to }.map { it.item }
        findConflicts(context, listOf(to to pending), { clips.addAll(0, list) }) { transfer(context, list, to, it) }
    }

    /** Mira qué hay ya en cada destino. Si no hay nada repetido sigue; si lo hay, lo pregunta antes de escribir nada. */
    private fun findConflicts(context: Context, all: List<Pair<String, List<RemoteItem>>>, giveBack: () -> Unit, go: (List<Conflict>) -> Unit) {
        val app = context.applicationContext
        // Solo con carpetas puede tardar, y entonces se puede cancelar.
        watched("Mirando lo que ya hay", app.takeIf { all.any { (_, items) -> items.any { it.isDir } } }, listers, { watch ->
            runCatching {
                all.flatMap { (to, items) -> Conflict.find(items, to, watch, Disks::list) }.also { found ->
                    for (it in found.flatMap { it.all() }) {
                        // Si los dos están en el dispositivo no hace falta fiarse del tamaño y la fecha.
                        val mine = if (it.same && it.from.size <= COMPARE) Disks.of(it.from.path).file(Paths.raw(it.from.path)) else null
                        val other = mine?.let { _ -> Disks.of(it.there.path).file(Paths.raw(it.there.path)) }
                        if (mine != null && other != null && !runCatching { Conflict.equal(mine, other, watch) }.getOrElse { e -> if (e is Cancelled) throw e else true }) it.differ()
                    }
                    found.flatMap { it.all() }.forEach { it.locked = Disks.isRemote(it.there.path) && !it.there.isDir && Work.unsent(app, it.there.path) != null }
                }
            }
        }, { result ->
            val found = result.getOrElse {
                giveBack()
                if (it is Cancelled) snack = Snack("Cancelado", null) else alert = "No se ha podido leer el destino" to Session.explain(it)
                return@watched
            }
            if (found.isEmpty()) go(found) else clash = Clash(all.map { it.first }.toSet().singleOrNull().orEmpty(), found, { go(found) }, {
                giveBack()
                changed()
            })
        })
    }

    /** Veces que pasa cada byte: SMB y FTP se releen para comprobarlos, y de un sitio remoto a otro se baja y se sube. */
    private fun passes(from: String, to: String): Int {
        if (Paths.place(from) == Paths.place(to)) return 1
        val save = if (Disks.isNet(to) && !Disks.hasTrash(to)) 2 else 1
        return if (Disks.isRemote(from) && Disks.isRemote(to)) 1 + save else save
    }

    private fun weigh(item: RemoteItem, watch: Watch): Long {
        watch.check()
        if (!item.isDir) return maxOf(item.size, 0)
        val inside = Disks.list(item.path)
        if (Disks.isRemote(item.path)) watch.listed[item.path] = inside
        return inside.sumOf { weigh(it, watch) }
    }

    /** Lo que ocupa lo que de verdad se va a copiar: ni lo que se omite ni, al combinar, lo que ya está. */
    private fun weigh(item: RemoteItem, conflict: Conflict?, watch: Watch): Long = when (conflict?.choice) {
        Conflict.Choice.SKIP -> 0
        Conflict.Choice.MERGE -> Disks.list(item.path).sumOf { child -> weigh(child, conflict.inside.firstOrNull { it.from.path == child.path }, watch) }
        else -> weigh(item, watch)
    }

    /** Las operaciones de [Placing] sobre los sitios de verdad. */
    private class Hands(val app: Context, val move: Boolean, val watch: Watch) : Placing.Work {
        override fun list(path: String) = Disks.list(path)
        override fun put(item: RemoteItem, to: String) =
            if (move) moveOne(app, item.path, item.isDir, to, watch) else copyOne(app, item.path, item.isDir, to, watch)
        override fun check(path: String) = clean(app, path)
        override fun swap(step: String, path: String) {
            val disk = Disks.of(path)
            if (Disks.hasTrash(path)) {
                removeOne(app, path, false)
                try {
                    disk.move(Paths.raw(step), false, Paths.raw(path))
                } catch (e: Exception) {
                    (disk as? LocalDisk)?.trash?.let { trash -> runCatching { trash.latest(Paths.raw(path))?.let(trash::restore) } }
                    throw e
                }
                return
            }
            // Sin papelera, el de antes se aparta y no se borra hasta que el nuevo ocupa su sitio.
            val folder = Paths.parent(path)
            val names = Disks.names(folder)
            val old = Paths.join(folder, Paths.free("${Paths.name(path)} (anterior)", true) { it.lowercase() in names })
            guard(app, path, null) { disk.move(Paths.raw(path), false, Paths.raw(old)) }
            try {
                disk.move(Paths.raw(step), false, Paths.raw(path))
            } catch (e: Exception) {
                runCatching { disk.move(Paths.raw(old), false, Paths.raw(path)) }
                throw e
            }
            disk.remove(Paths.raw(old), false)
        }
        override fun dropEmpty(path: String) {
            when (val disk = Disks.of(path)) {
                // Solo si sigue vacía: si ha llegado algo entretanto, se queda.
                is LocalDisk -> disk.file(Paths.raw(path)).delete()
                is NetDisk -> disk.drive.removeCopied(Paths.raw(path), true, emptyList())
                else -> removeOne(app, path, true)
            }
        }
    }

    private fun transfer(context: Context, list: List<Clip>, to: String, conflicts: List<Conflict> = emptyList(), discard: List<RemoteItem> = emptyList(), after: () -> Unit = {}) {
        if (list.isEmpty()) return after()
        val byPath = conflicts.associateBy { it.from.path }
        val app = context.applicationContext
        val clipOf = list.associateBy { Moving(if (it.unzip) Kind.UNZIP else if (it.move) Kind.MOVE else Kind.COPY, it.item.name, to, it) }
        val rows = clipOf.keys.toList()
        enqueue(rows)
        val zips = list.all { it.unzip }
        val verb = if (zips) "Extrayendo" else if (list.all { it.move }) "Moviendo" else "Copiando"
        watched("$verb ${count(list.size)}", context, mover, { watch ->
            // Primero el tamaño de todo, para que el porcentaje sea de verdad.
            for ((row, clip) in clipOf) {
                val item = clip.item
                val instant = clip.move && Paths.place(item.path) == Paths.place(to)
                row.total = if (instant) 0 else runCatching { weigh(item, byPath[item.path], watch) * passes(item.path, to) }.getOrDefault(0)
            }
            val taken = runCatching { Disks.names(to).toMutableSet() }
            val done = ArrayList<Pair<Clip, Done>>()
            val problems = ArrayList<String>()
            val back = ArrayList<Clip>()
            val emptied = ArrayList<String>()
            var skipped = 0
            for ((row, clip) in clipOf) {
                val item = clip.item
                row.from = counted(watch)
                counting = watch
                val placing = Placing(Hands(app, clip.move, watch), clip.move, watch)
                if (watch.cancelled) back += clip else runCatching {
                    placing.place(item, to, byPath[item.path], taken.getOrThrow())
                }.onFailure {
                    back += clip
                    if (it !is Cancelled) problems += "${item.name}: ${Session.explain(it)}"
                }.onSuccess {
                    if (placing.problems.isNotEmpty()) back += clip
                }
                problems += placing.problems
                emptied += placing.emptied
                skipped += placing.skipped
                done += placing.placed.map { clip to Done(it.from, it.to, it.replaced) }
                main.post {
                    finished[side(row.kind)] += maxOf(row.total, 0)
                    moving.remove(row)
                    noteMoving()
                    shown().filter { it == to || it == Paths.parent(item.path) }.forEach { reload(it) }
                    changed()
                }
            }
            counting = null
            problems += watch.kept
            Moved(done, problems, back, emptied, skipped)
        }, { (done, problems, back, emptied, skipped) ->
            // Si la operación entera ha fallado antes de empezar, no debe quedar nada en la lista.
            moving.removeAll(rows.toSet())
            noteMoving()
            clips.addAll(0, back.map { original(it) }.distinctBy { it.item.path })
            done.forEach { (clip, d) -> if (clip.move && !Disks.isStaged(d.from.path)) followed(d.from.path, d.to) }
            emptied.forEach(Prefs::removed)
            after()
            refresh(list.map { Paths.parent(it.item.path) }.filter { !Disks.isStaged(it) } + to + done.map { Paths.parent(it.second.to) } + emptied.map(Paths::parent))
            if (done.isNotEmpty()) {
                val replaced = done.count { it.second.replaced }
                val word = if (zips) "Extraído" else if (done.all { it.first.move }) "Movido" else if (done.none { it.first.move }) "Copiado" else "Pegado"
                // El comprimido solo se borra si todo lo suyo está ya en su sitio, y nada de eso ha ocupado el suyo.
                val lasting = replaced > 0 && Disks.isRemote(to)
                val whole = discard.isNotEmpty() && problems.isEmpty() && back.isEmpty() && skipped == 0 && !lasting && done.none { d -> discard.any { it.path.equals(d.second.to, true) } }
                val text = "$word en ${Disks.label(to)}: ${count(done.size)}" + (if (discard.isNotEmpty() && !whole) ", sin borrar el comprimido" else "") + (if (replaced > 0) ", ${plural(replaced, "sobrescrito")}" else "") + (if (skipped > 0) ", ${plural(skipped, "omitido")}" else "")
                val undo = {
                    val (moved, copied) = done.partition { it.first.move && !Disks.isStaged(it.second.from.path) }
                    if (moved.isNotEmpty()) undo(app, moved.map { it.second }, true, emptied)
                    if (copied.isNotEmpty()) undo(app, copied.map { it.second }, false)
                }
                // Sin papelera, deshacer una copia la borra para siempre: solo se ofrece en el momento.
                snack = when {
                    whole -> discarded(app, discard, text, undo)
                    // Lo sustituido fuera del dispositivo no se puede traer de vuelta desde aquí.
                    lasting -> Snack(if (Disks.hasTrash(to)) "$text. El anterior está en la papelera de ${Disks.find(to)?.label}" else text, null)
                    Disks.hasTrash(to) || done.all { it.first.move } -> undoable(text, undo)
                    else -> Snack(text, undo)
                }
            } else if (skipped > 0 && problems.isEmpty() && back.isEmpty()) {
                snack = Snack("No se ha cambiado nada: ${plural(skipped, "omitido")}", null)
            }
            if (back.isNotEmpty() && problems.isEmpty() && done.isEmpty()) snack = Snack("Cancelado. Lo que falta sigue en el icono de ${if (zips) "extraer" else "pegar"}", null)
            report(problems)
        }, zips)
    }

    private data class Moved(val done: List<Pair<Clip, Done>>, val problems: List<String>, val back: List<Clip>, val emptied: List<String>, val skipped: Int)
    private fun plural(n: Int, word: String) = if (n == 1) "1 $word" else "$n ${word}s"

    /** De qué comprimido ha salido lo que espera en cada carpeta de paso. */
    private val origins = java.util.concurrent.ConcurrentHashMap<String, RemoteItem>()
    private fun original(clip: Clip) = origins[Paths.place(clip.item.path)]?.let { Clip(it, false, unzip = true) } ?: clip

    private fun dropStaged(ids: List<String>) {
        val disks = ids.mapNotNull { origins.remove(it); Disks.staged.remove(it) }
        thread { disks.forEach { Parts.drop(it.root) } }
    }

    /** Pone los trabajos en la cola que se ve en el icono de la cabecera. */
    private fun enqueue(rows: List<Moving>) {
        val first = moving.isEmpty()
        for (side in rows.map { side(it.kind) }.toSet()) if (moving.none { side(it.kind) == side }) finished[side] = 0
        moving += rows
        if (first) {
            paused = false
            speed = 0
            stalled = 0
            measure()
        }
        noteMoving()
    }

    /** Un trabajo que no es copiar ni mover, en la misma cola y con el mismo avance. */
    private fun <T> tracked(context: Context, label: String, row: Moving, block: (Watch) -> T, done: (T) -> Unit) {
        enqueue(listOf(row))
        watched(label, context, mover, { watch ->
            try {
                watch.check()
                row.from = counted(watch)
                counting = watch
                block(watch)
            } finally {
                counting = null
                main.post {
                    finished[side(row.kind)] += maxOf(row.total, 0)
                    moving.remove(row)
                }
            }
        }, done, row.kind.zips)
    }

    /** Queda escrito lo que falta, por si Android cierra la app antes de acabar. */
    private fun noteMoving() {
        Prefs.underway = moving.filter { it.clip != null }.joinToString("\n") { "«${it.name}» en ${Disks.show(it.to)}" }
    }

    @Volatile private var counting: Watch? = null

    /** Lo que se escribe en el dispositivo lo cuenta la propia copia; lo que va por la red, el motor. */
    private fun counted(watch: Watch) = watch.bytes + watch.outside() + runCatching { Rclone.transferred(Rclone.COPIES) }.getOrDefault(0)

    /** Actualiza el avance y la velocidad mientras haya copias. */
    private fun measure() = thread(name = "avance") {
        var last = -1L
        var at = 0L
        var smooth = 0.0
        var moved = System.nanoTime()
        val running = java.util.concurrent.atomic.AtomicBoolean(true)
        while (running.get()) {
            Thread.sleep(500)
            val watch = counting
            val now = watch?.let(::counted) ?: -1
            val time = System.nanoTime()
            // Cada tanda empieza su propia cuenta: un salto atrás no es velocidad.
            if (now >= 0 && last in 0..now && at > 0) {
                val rate = (now - last) * 1e9 / (time - at)
                smooth = if (smooth == 0.0) rate else smooth * 0.7 + rate * 0.3
            }
            // En pausa o calculando no hay nada que esperar.
            if (now < 0 || now != last || paused) moved = time
            val still = (time - moved) / 1_000_000_000
            last = now
            at = time
            main.post {
                moving.lastOrNull { it.from >= 0 }?.let { row ->
                    if (now >= 0 && row.total > 0) row.done = minOf(maxOf(now - row.from, row.done), row.total)
                }
                speed = smooth.toLong()
                stalled = if (still >= 30 && moving.isNotEmpty()) still else 0
                if (moving.isEmpty()) running.set(false) else onProgress?.invoke()
            }
        }
    }

    private fun undo(context: Context, done: List<Done>, move: Boolean, emptied: List<String> = emptyList()) = watched("Deshaciendo", context, { watch ->
        // Las carpetas que se quitaron al vaciarse, de fuera adentro.
        emptied.sortedBy { it.length }.forEach { path -> runCatching { Disks.of(path).makeFolder(Paths.raw(path)) } }
        val undone = ArrayList<Done>()
        val problems = ArrayList<String>()
        for (d in done.asReversed()) {
            runCatching {
                // Se busca antes de quitar el nuevo, que irá a la misma papelera.
                val trash = (Disks.find(d.to) as? LocalDisk)?.trash
                val old = if (d.replaced) trash?.latest(Paths.raw(d.to)) else null
                if (move) {
                    if (d.from.name.lowercase() in Disks.names(Paths.parent(d.from.path)) && !d.from.path.equals(d.to, true)) {
                        throw EngineException("Ya hay otro con ese nombre en su sitio")
                    }
                    moveOne(context, d.to, d.from.isDir, d.from.path, watch)
                } else {
                    removeOne(context, d.to, d.from.isDir)
                }
                old?.let(trash!!::restore)
                undone += d
            }.onFailure { problems += "${Paths.name(d.to)}: ${Session.explain(it)}" }
        }
        undone to problems
    }) { (undone, problems) ->
        undone.forEach { if (move) followed(it.to, it.from.path) else Prefs.removed(it.to) }
        refresh(done.flatMap { listOf(Paths.parent(it.from.path), Paths.parent(it.to)) })
        if (undone.isNotEmpty()) snack = Snack("Deshecho", null)
        report(problems)
    }

    fun rename(context: Context, item: RemoteItem, name: String) {
        if (name == item.name) return
        val app = context.applicationContext
        val folder = Paths.parent(item.path)
        val target = Paths.join(folder, name)
        finishDeletion(context)
        selection = null
        work("Cambiando el nombre…", {
            if (!name.equals(item.name, true) && name.lowercase() in Disks.names(folder)) {
                throw EngineException("Ya hay algo que se llama «$name»")
            }
            moveOne(app, item.path, item.isDir, target, Watch())
        }) {
            followed(item.path, target)
            refresh(listOf(folder))
            snack = undoable("Ahora se llama «$name»") { undo(app, listOf(Done(item, target)), true) }
        }
    }

    /** Lee las carpetas de lo que se va a renombrar, para saber qué nombres están ocupados. */
    fun prepareRename(items: List<RemoteItem>, ready: (Map<String, Set<String>>) -> Unit) = work("Leyendo la carpeta…", {
        val mine = items.map { it.path.lowercase() }.toSet()
        items.map { Paths.parent(it.path) }.toSet().associateWith { folder ->
            Disks.names(folder).filter { Paths.join(folder, it).lowercase() !in mine }.toSet()
        }
    }, ready)

    /** Cambia muchos nombres de una vez. Si uno falla, devuelve los demás a como estaban. */
    fun renameMany(context: Context, lines: List<Rename.Line>) {
        val app = context.applicationContext
        // Primero lo más hondo: así las rutas siguen valiendo al cambiar también sus carpetas.
        val changes = Rename.deepest(lines)
        if (changes.isEmpty()) return
        val steps = Rename.steps(changes) { Parts.step(it.name) }
        finishDeletion(context)
        selection = null
        watched("Cambiando ${changes.size} nombres", context, { runSteps(app, steps, it) }) {
            changes.forEach { followed(it.item.path, Paths.join(Paths.parent(it.item.path), it.name)) }
            refresh(changes.map { Paths.parent(it.item.path) })
            snack = undoable("Nombres cambiados: ${changes.size}") {
                watched("Deshaciendo", app, { runSteps(app, steps.asReversed().map { (i, from, to) -> Triple(i, to, from) }, it) }) {
                    changes.asReversed().forEach { followed(Paths.join(Paths.parent(it.item.path), it.name), it.item.path) }
                    refresh(changes.map { Paths.parent(it.item.path) })
                    snack = Snack("Deshecho", null)
                }
            }
        }
    }

    private fun runSteps(context: Context, steps: List<Triple<RemoteItem, String, String>>, watch: Watch) {
        val done = ArrayList<Triple<RemoteItem, String, String>>()
        try {
            for (step in steps) {
                watch.check()
                moveOne(context, step.second, step.first.isDir, step.third, watch)
                done += step
            }
        } catch (e: Exception) {
            val stuck = done.asReversed().filter { (item, from, to) ->
                runCatching { moveOne(context, to, item.isDir, from, Watch()) }.isFailure
            }
            if (stuck.isEmpty()) {
                if (e is Cancelled) throw e
                throw EngineException("${Session.explain(e)}\n\nNo se ha cambiado ningún nombre.")
            }
            throw EngineException("${Session.explain(e)}\n\nNo se han podido devolver a su nombre:\n" +
                stuck.joinToString("\n") { "${Paths.name(it.third)} (era ${it.first.name})" })
        }
    }

    /** Crea «archivo.ext», «carpeta/» o una ruta entera. [ready] recibe la ruta del archivo creado. */
    fun create(context: Context, text: String, ready: (String) -> Unit) {
        val app = context.applicationContext
        val folder = path
        val temp = File(app.cacheDir, "temporal-${UUID.randomUUID()}")
        finishDeletion(app)
        work("Creando…", { Create.run(Disks.of(folder), Paths.raw(folder), text, temp) }) { made ->
            val place = "${Paths.place(folder)}:"
            val first = place + made.first
            refresh(listOf(folder, Paths.parent(place + made.target), Paths.parent(first)))
            // Sin papelera no se ofrece deshacer: borraría para siempre lo que ya se hubiera escrito dentro.
            val undo = if (!Disks.hasTrash(first)) null else {
                val whole = first != place + made.target || made.isDir
                { undo(app, listOf(Done(RemoteItem(Paths.name(first), first, whole, 0, ""), first)), false) }
            }
            val text = "Creado «${Paths.name(made.target)}»"
            snack = if (undo == null) Snack(text, null) else undoable(text, undo)
            if (!made.isDir) ready(place + made.target)
        }
    }

    /** Crea un archivo con lo que escriba [write], por ejemplo lo que hay en el portapapeles. */
    fun createFrom(context: Context, name: String, write: (File) -> Unit) {
        val app = context.applicationContext
        val folder = path
        finishDeletion(app)
        work("Creando…", {
            val temp = File(app.cacheDir, "temporal-${UUID.randomUUID()}").apply { mkdirs() }
            try {
                val taken = Disks.names(folder)
                val file = File(temp, Paths.free(name, false) { it.lowercase() in taken })
                write(file)
                val target = Paths.join(folder, file.name)
                Transfer.store(file, Disks.of(folder), Paths.raw(target), Watch())
                target
            } finally {
                temp.deleteRecursively()
            }
        }) { made(app, folder, it, false, "Creado") }
    }

    // ---------- comprimidos ----------

    /** Comprime lo seleccionado en la carpeta actual. */
    fun compress(context: Context, name: String, kind: Archives.Kind, password: String?, level: Archives.Level, volume: Long, check: Boolean) {
        val items = selection?.items?.values?.toList() ?: return
        if (items.map { it.name.lowercase() }.toSet().size < items.size) {
            alert = "No se puede comprimir" to "Hay dos elementos con el mismo nombre en carpetas distintas."
            return changed()
        }
        val app = context.applicationContext
        val folder = path
        finishDeletion(context)
        selection = null
        val extension = kind.extensionFor(level)
        val row = Moving(Kind.ZIP, "$name.$extension", folder)
        tracked(context, "Comprimiendo ${count(items.size)}", row, { watch ->
            val temp = File(app.cacheDir, "temporal-${UUID.randomUUID()}")
            // En el dispositivo se crea ya en su carpeta, para no escribirlo dos veces.
            val here = Disks.of(folder).file(Paths.raw(folder))
            val work = if (here != null) Parts.make(here) else File(temp, "hecho")
            try {
                val weight = items.sumOf { weigh(it, watch) }
                row.total = weight * ((if (items.any { Disks.isRemote(it.path) }) 2 else 1) + (if (check) 1 else 0))
                val sources = items.mapIndexed { i, item ->
                    Disks.of(item.path).file(Paths.raw(item.path)) ?: File(temp, "$i/${item.name}").also { file ->
                        clean(app, item.path)
                        file.parentFile!!.mkdirs()
                        Transfer.copy(Disks.of(item.path), Paths.raw(item.path), item.isDir, LocalDisk("temporal", "", file.parentFile!!), item.name, watch)
                    }
                }
                temp.mkdirs()
                if (!work.mkdirs()) throw EngineException("No se ha podido preparar el comprimido")
                val made = Archives.create(kind, sources, File(work, "$name.$extension"), password, watch, level, volume)
                if (check) Archives.test(made.first(), password, watch)
                // Ni el nombre entero ni el de la primera parte pueden pisar nada.
                val taken = Disks.names(folder)
                // El número va antes de la extensión entera: «copia (2).tar.gz».
                val whole = generateSequence(1) { it + 1 }.map { if (it == 1) "$name.$extension" else "$name ($it).$extension" }
                    .first { it.lowercase() !in taken && "${it.lowercase()}.001" !in taken }
                val names = if (made.size == 1) listOf(whole) else made.map { "$whole.${it.name.substringAfterLast('.')}" }
                names.firstOrNull { it.lowercase() in taken }?.let { throw EngineException("Ya existe «$it» en la carpeta") }
                val targets = names.map { Paths.join(folder, it) }
                if (here == null) row.total = counted(watch) - row.from + made.sumOf { it.length() } * passes("${Disks.LOCAL}:", folder)
                var placed = 0
                try {
                    for ((file, target) in made.zip(targets)) {
                        if (here == null) {
                            Transfer.store(file, Disks.of(folder), Paths.raw(target), watch)
                        } else if (!file.renameTo(File(here, Paths.name(target)))) {
                            throw EngineException("No se ha podido crear «${Paths.name(target)}»")
                        }
                        placed++
                    }
                } finally {
                    // Con solo algunas partes no sirve: se quitan las que ya estaban.
                    if (placed < targets.size) targets.take(placed).forEach { runCatching { Disks.of(folder).remove(Paths.raw(it), false) } }
                }
                targets
            } finally {
                Parts.drop(work)
                temp.deleteRecursively()
            }
        }) { targets ->
            if (targets.size == 1) made(app, folder, targets[0], false, "Creado") else madeParts(app, folder, targets)
        }
    }

    private fun madeParts(context: Context, folder: String, targets: List<String>) {
        refresh(listOf(folder))
        val back = { undo(context, targets.map { Done(RemoteItem(Paths.name(it), it, false, 0, ""), it) }, false) }
        val text = "Creadas ${targets.size} partes de «${Paths.name(targets[0]).substringBeforeLast('.')}»"
        snack = if (Disks.hasTrash(targets[0])) undoable(text, back) else Snack(text, back)
    }

    /** Todas las partes de un comprimido, empezando por la que se abre. */
    private fun archiveParts(item: RemoteItem): List<RemoteItem> {
        // Un «.rar» o un «.zip» pueden ser el principio o el final de un juego: solo se sabe mirando la carpeta.
        if (Archives.volume(item.name) != null || Paths.extension(item.name) in setOf("rar", "zip")) {
            val folder = Disks.folderOf(item.path)
            val there = runCatching { Disks.list(folder).filter { !it.isDir }.associateBy { it.name } }.getOrNull()
            if (there != null && item.name in there) return Archives.family(item.name, there.keys).map(there::getValue)
        }
        return listOf(item)
    }

    /**
     * El archivo por el que se abre un comprimido. Si está en el dispositivo, él mismo; si no, lo trae a [dir].
     * De uno dividido trae todas las partes, que tienen que estar juntas.
     */
    private fun archiveFile(context: Context, item: RemoteItem, dir: File, watch: Watch, size: (Long) -> Unit = {}): File {
        val disk = Disks.of(item.path)
        val parts = archiveParts(item)
        disk.file(Paths.raw(parts[0].path))?.let { return it }
        dir.mkdirs()
        size(parts.sumOf { maxOf(it.size, 0) })
        for (part in parts) {
            watch.check()
            clean(context, part.path)
            disk.fetch(Paths.raw(part.path), File(dir, part.name), watch)
        }
        return File(dir, parts[0].name)
    }

    /** Entra en un comprimido como si fuera una carpeta. */
    /** Lee un comprimido entero, sin extraer nada, y dice si está bien. */
    fun verify(context: Context, item: RemoteItem, password: String? = null) {
        val app = context.applicationContext
        selection = null
        val row = Moving(Kind.UNZIP, item.name, Disks.folderOf(item.path))
        tracked(context, "Comprobando «${item.name}»", row, { watch ->
            val temp = File(app.cacheDir, "temporal-${UUID.randomUUID()}")
            try {
                val archive = archiveFile(app, item, temp, watch) { row.total = it }
                val rar = Archives.isRar(archive)
                val inflated = if (rar) Engine.rarSize(archive, password) else Archives.size(archive, password)
                row.total = if (inflated <= 0) 0 else counted(watch) - row.from + inflated
                if (rar) Engine.testRar(archive, password, watch) else Archives.test(archive, password, watch)
                Archives.leftOf(if (rar) Engine.listRar(archive, password) else Archives.list(archive, password), archive.name)
            } catch (e: BadPassword) {
                null
            } finally {
                temp.deleteRecursively()
            }
        }) { left ->
            if (left != null && left.isNotEmpty()) alert = "Comprobado" to "No está dañado, pero no se puede extraer entero.\n\n${Archives.tellLeft(item.name, left)}"
            else if (left != null) alert = "Comprobado" to "«${item.name}» está bien: se puede extraer entero."
            else ask(Locked(item, password != null, check = true))
            changed()
        }
    }

    fun enter(context: Context, item: RemoteItem, password: String? = null) {
        Disks.archives.values.firstOrNull { it.origin == item }?.let { return go("${it.id}:") }
        val app = context.applicationContext
        selection = null
        val from = active
        watched("Abriendo «${item.name}»", context, { watch ->
            val id = Disks.ARCHIVE + UUID.randomUUID().toString().take(8)
            val work = File(app.cacheDir, "temporal-$id")
            try {
                val archive = archiveFile(app, item, work, watch)
                val rar = Archives.isRar(archive)
                val entries = if (rar) Engine.listRar(archive, password) else Archives.list(archive, password, watch)
                ArchiveDisk(id, item, archive, password, work, entries) { into, w ->
                    if ((if (rar) Engine.rarSize(archive, password) else Archives.size(archive, password)) > app.cacheDir.usableSpace - SPARE) throw Archives.SpaceException()
                    if (rar) Engine.extractRar(archive, into, password, w) else Archives.extract(archive, into, password, w)
                }
            } catch (e: BadPassword) {
                work.deleteRecursively()
                null
            } catch (e: Throwable) {
                work.deleteRecursively()
                throw e
            }
        }) { made ->
            if (made == null) {
                ask(Locked(item, password != null, enter = true))
            } else {
                forgetArchives(app)
                Disks.archives[made.id] = made
                // Se abre en el panel donde se tocó, aunque ya se esté en el otro.
                on(from) { go("${made.id}:") }
                if (made.left.isNotEmpty()) alert = "No se puede sacar todo" to Archives.tellLeft(item.name, made.left)
                changed()
            }
        }
    }

    /** Suelta los comprimidos a los que ya no lleva nada, con lo que se hubiera sacado de ellos. */
    private fun forgetArchives(context: Context) {
        val used = sides.flatMap { it.tabs }.flatMap { it.back + it.path } + clips.map { it.item.path } + moving.mapNotNull { it.clip?.item?.path }
        val kept = HashSet<String>()
        fun keep(path: String) {
            val archive = Disks.archives[Paths.place(path)] ?: return
            if (kept.add(archive.id)) keep(archive.origin.path)
        }
        used.forEach(::keep)
        for (id in Disks.archives.keys.filter { it !in kept }) {
            Disks.archives.remove(id)
            lists.keys.filter { Paths.place(it) == id }.forEach(lists::remove)
            thread { File(context.cacheDir, "temporal-$id").deleteRecursively() }
        }
    }

    /** Saca lo seleccionado a la carpeta donde está el comprimido. */
    fun takeOut(context: Context) {
        val items = selection?.items?.values?.toList() ?: return
        selection = null
        paste(context, Disks.outside(path), items.map { Clip(it, false, unzip = true) })
    }

    fun takeOutAll(context: Context) {
        val archive = Disks.archives[Paths.place(path)] ?: return
        if (!Disks.isArchive(archive.origin.path)) return extract(context, listOf(archive.origin), password = archive.password)
        val all = runCatching { archive.list("") }.getOrDefault(emptyList())
        paste(context, Disks.outside(path), all.map { Clip(it, false, unzip = true) })
    }

    /** Lo que necesita contraseña, de una en una. La pantalla enseña [locked]; el resto espera su turno. */
    private val questions = ArrayDeque<Locked>()
    private var asking: Locked? = null

    private fun ask(question: Locked) {
        if (asking != null) {
            questions += question
        } else {
            asking = question
            locked = question
        }
    }

    /** Sin contraseña, si venía del icono de extraer vuelve a él. */
    fun answered(context: Context, question: Locked, password: String?) {
        asking = null
        when {
            password != null && question.check -> verify(context, question.item, password)
            password != null && question.enter -> enter(context, question.item, password)
            password != null -> extract(context, listOf(question.item), question.to, password, question.keep, question.discard)
            question.keep -> clips.add(0, Clip(question.item, false, unzip = true))
        }
        questions.removeFirstOrNull()?.let(::ask)
        changed()
    }

    /**
     * Extrae cada uno en la carpeta donde está o todos en [to]. Con [keep], el que no se pueda se queda en el icono de
     * extraer. Con [discard], el comprimido va a la papelera, pero solo si ha salido todo y está ya en su sitio.
     */
    fun extract(context: Context, items: List<RemoteItem>, to: String? = null, password: String? = null, keep: Boolean = items.size > 1, discard: Boolean = false) {
        if (items.isEmpty()) return
        val app = context.applicationContext
        finishDeletion(context)
        selection = null
        val rows = items.map { Moving(Kind.UNZIP, it.name, to ?: Disks.folderOf(it.path)) to it }
        enqueue(rows.map { it.first })
        val label = if (items.size == 1) "Extrayendo «${items[0].name}»" else "Extrayendo ${items.size} archivos"
        watched(label, context, mover, { watch ->
            val made = ArrayList<Pair<String, Out>>()
            val staged = ArrayList<Pair<String, Out>>()
            val locks = ArrayList<Locked>()
            val back = ArrayList<RemoteItem>()
            val problems = ArrayList<String>()
            for ((row, item) in rows) {
                row.from = counted(watch)
                counting = watch
                if (watch.cancelled) back += item else runCatching {
                    watch.check()
                    val out = unpack(app, item, row, password, discard, watch)
                    when {
                        out == null -> locks += Locked(item, password != null, to = row.to, keep = keep, discard = discard)
                        out.staged -> staged += row.to to out
                        else -> made += row.to to out
                    }
                    if (out != null && out.left.isNotEmpty()) {
                        problems += Archives.tellLeft(item.name, out.left) + if (discard) "\n\nEl comprimido no se ha borrado." else ""
                    }
                }.onFailure {
                    back += item
                    if (it !is Cancelled) problems += (if (items.size == 1) "" else "${item.name}: ") + Session.explain(it)
                }
                main.post {
                    finished[side(row.kind)] += maxOf(row.total, 0)
                    moving.remove(row)
                    if (row.to in shown()) reload(row.to)
                    changed()
                }
            }
            counting = null
            {
                extracted(app, made, locks, back, problems, keep)
                settle(app, staged, keep)
            }
        }, { it() }, zips = true)
    }

    /** Lo extraído que necesita una respuesta: si trae varias cosas sueltas, dónde dejarlas; si algo ya existe, qué hacer con ello. */
    private fun settle(context: Context, staged: List<Pair<String, Out>>, keep: Boolean) {
        if (staged.isEmpty()) return
        val ids = staged.map { Paths.place(it.second.path) }
        fun giveBack() {
            if (keep) clips.addAll(0, ids.mapNotNull(origins::get).map { Clip(it, false, unzip = true) })
            dropStaged(ids)
        }
        val bundles = staged.filter { it.second.loose }.associate { (to, out) ->
            val content = Disks.list(out.path)
            out to Bundle(origins[Paths.place(out.path)]?.name.orEmpty(), Paths.name(out.path), to, content.count { !it.isDir }, content.count { it.isDir })
        }
        val go = {
            val groups = LinkedHashMap<String, MutableList<RemoteItem>>()
            for ((to, out) in staged) {
                val items = groups.getOrPut(to) { ArrayList() }
                if (bundles[out]?.apart == false) {
                    items += Disks.list(out.path)
                } else {
                    val file = Disks.of(out.path).file(Paths.raw(out.path))!!
                    items += RemoteItem(file.name, out.path, out.isDir, if (out.isDir) -1 else file.length(), java.time.Instant.ofEpochMilli(file.lastModified()).toString())
                }
            }
            findConflicts(context, groups.toList(), ::giveBack) { conflicts ->
                for ((to, items) in groups) {
                    val discard = staged.filter { it.first == to }.flatMap { it.second.discard }
                    transfer(context, items.map { Clip(it, move = true, unzip = true) }, to, conflicts, discard) { dropStaged(items.map { Paths.place(it.path) }.distinct()) }
                }
            }
        }
        if (bundles.isEmpty()) go() else loose = Loose(bundles.values.toList(), go) {
            giveBack()
            changed()
        }
    }

    private fun extracted(context: Context, made: List<Pair<String, Out>>, locks: List<Locked>, back: List<RemoteItem>, problems: List<String>, keep: Boolean) {
        if (keep) clips.addAll(0, back.map { Clip(it, false, unzip = true) })
        locks.forEach(::ask)
        if (made.isNotEmpty()) {
            val folders = made.map { it.first }.toSet()
            refresh(folders.toList())
            val text = if (made.size == 1) "Extraído en «${Paths.name(made[0].second.path)}»"
            else "Extraídos" + (folders.singleOrNull()?.let { " en ${Disks.label(it)}" } ?: "") + ": ${made.size} archivos"
            val undo = { undo(context, made.map { (_, out) -> Done(RemoteItem(Paths.name(out.path), out.path, out.isDir, 0, ""), out.path) }, false) }
            val discard = made.flatMap { it.second.discard }
            snack = if (discard.isNotEmpty()) discarded(context, discard, text, undo)
            else if (made.all { Disks.hasTrash(it.second.path) }) undoable(text, undo) else Snack(text, undo)
        } else if (back.isNotEmpty() && problems.isEmpty()) {
            snack = Snack(if (keep) "Cancelado. Lo que falta sigue en el icono de extraer" else "Cancelado", null)
        }
        report(problems)
    }

    /** Lo extraído ya está en su sitio: manda los comprimidos a la papelera. «Deshacer» devuelve las dos cosas. */
    private fun discarded(context: Context, items: List<RemoteItem>, text: String, back: () -> Unit): Snack {
        val app = context.applicationContext
        // En una nube no se puede traer nada de la papelera: se espera unos segundos, como al borrar.
        finishDeletion(app)
        val paths = items.map { it.path }
        paths.forEach(::unmark)
        leaving += paths
        val task = Runnable { deleteNow(app, items) }
        deletion = task
        main.postDelayed(task, UNDO_MS)
        return undoable("$text. ${if (items.size == 1) "El comprimido va" else "Los comprimidos van"} a la papelera") {
            if (deletion === task) {
                main.removeCallbacks(task)
                deletion = null
                leaving -= paths.toSet()
                changed()
                back()
            } else {
                // Ya está en la papelera. Del dispositivo se recupera; lo de una nube se dice.
                watched("Deshaciendo", app, {
                    items.mapNotNull { item ->
                        val trash = (Disks.find(item.path) as? LocalDisk)?.trash
                        val kept = trash?.latest(Paths.raw(item.path))
                        if (kept == null) item.name else null.also { trash.restore(kept) }
                    }
                }) { lost ->
                    refresh(items.map { Paths.parent(it.path) })
                    // Sin el comprimido de vuelta, quitar lo extraído dejaría a la persona sin nada.
                    if (lost.isEmpty()) back()
                    else alert = "No se ha deshecho" to "El comprimido ya no se puede traer de vuelta desde aquí: búscalo en la papelera de ${Disks.find(items[0].path)?.label}. Lo extraído se queda como está.\n\n${lost.joinToString("\n")}"
                }
            }
        }
    }

    /** Extrae uno y dice dónde ha quedado, o null si pide contraseña. Si dentro hay más de un elemento, o su nombre ya está ocupado, espera en una carpeta de paso a que se pregunte. */
    private fun unpack(app: Context, item: RemoteItem, row: Moving, password: String?, discard: Boolean, watch: Watch): Out? {
        val folder = row.to
        val disk = Disks.of(folder)
        val temp = File(app.cacheDir, "temporal-${UUID.randomUUID()}").apply { mkdirs() }
        // En el dispositivo se extrae en la misma carpeta, para no copiarlo dos veces.
        val out = disk.file(Paths.raw(folder))?.let { Parts.make(it) } ?: File(temp, "salida")
        return try {
            val archive = archiveFile(app, item, temp, watch) { row.total = it }
            val rar = Archives.isRar(archive)
            val inflated = if (rar) Engine.rarSize(archive, password) else Archives.size(archive, password)
            row.total = if (inflated <= 0) 0 else counted(watch) - row.from + inflated * (1 + if (disk.file(Paths.raw(folder)) != null) 0 else passes("${Disks.LOCAL}:", folder))
            val left = try {
                if (rar) {
                    Engine.extractRar(archive, out, password, watch)
                    Archives.leftOf(Engine.listRar(archive, password), archive.name)
                } else {
                    Archives.extract(archive, out, password, watch)
                }
            } catch (e: BadPassword) {
                return null
            }
            val inside = out.listFiles().orEmpty()
            if (inside.isEmpty()) throw EngineException(if (left.isEmpty()) "No hay nada que extraer" else "No se ha extraído nada.\n${Archives.tellLeft(item.name, left)}")
            val whose = if (discard && left.isEmpty()) archiveParts(item) else emptyList()
            val single = inside.singleOrNull()
            val whole = single ?: out
            val name = single?.name ?: Archives.baseName(item.name)
            if (single == null || name.lowercase() in Disks.names(folder)) {
                val id = Disks.STAGED + UUID.randomUUID().toString().take(8)
                val root = Parts.make(out.parentFile.takeIf { it != temp } ?: app.cacheDir)
                if (!root.mkdirs() || !whole.renameTo(File(root, name))) {
                    Parts.drop(root)
                    throw EngineException("No se ha podido preparar «$name»")
                }
                Disks.staged[id] = LocalDisk(id, "", root)
                origins[id] = item
                return Out("$id:$name", File(root, name).isDirectory, staged = true, loose = single == null, left = left, discard = whose)
            }
            val target = Paths.join(folder, name)
            val place = disk.file(Paths.raw(target))
            if (place == null) {
                Transfer.store(whole, disk, Paths.raw(target), watch)
            } else if (!whole.renameTo(place)) {
                throw EngineException("No se ha podido crear «${place.name}»")
            }
            Out(target, place?.isDirectory ?: whole.isDirectory, staged = false, left = left, discard = whose)
        } finally {
            Parts.drop(out)
            temp.deleteRecursively()
        }
    }

    /** Un trabajo largo de otra pantalla: sigue aunque se salga de ella. */
    fun background(context: Context, label: String, block: (Watch) -> Unit, done: () -> Unit) = watched(label, context, block) { done() }

    /** Va a [folder] y enseña [items] ya marcados. */
    fun show(folder: String, items: List<RemoteItem>) {
        val index = tabs.indexOfFirst { it.path == folder }
        if (index >= 0) show(index) else go(folder)
        selection = Selection(folder).also { chosen -> items.forEach { chosen.items[it.path] = it } }.takeIf { items.isNotEmpty() }
        reveal = items.firstOrNull()?.path
        changed()
    }

    private fun made(context: Context, folder: String, target: String, isDir: Boolean, verb: String) {
        refresh(listOf(folder))
        val item = RemoteItem(Paths.name(target), target, isDir, 0, "")
        val back = { undo(context, listOf(Done(item, target)), false) }
        snack = if (Disks.hasTrash(target)) undoable("$verb «${item.name}»", back) else Snack("$verb «${item.name}»", back)
    }

    /** Quita de la vista y espera unos segundos antes de borrar de verdad. */
    fun delete(context: Context) {
        val items = selection?.items?.values?.toList() ?: return
        val app = context.applicationContext
        finishDeletion(app)
        selection = null
        items.forEach { unmark(it.path) }
        // En SMB y FTP no hay papelera: la pantalla ya ha preguntado.
        if (items.any { !Disks.hasTrash(it.path) }) return deleteNow(app, items)
        leaving += items.map { it.path }
        val task = Runnable { deleteNow(app, items) }
        deletion = task
        main.postDelayed(task, UNDO_MS)
        snack = Snack("A la papelera: ${count(items.size)}") {
            if (deletion === task) {
                main.removeCallbacks(task)
                deletion = null
                leaving -= items.map { it.path }.toSet()
                changed()
            }
        }
        changed()
    }

    /** Sin pasar por la papelera ni poder deshacerlo. La pantalla ya ha preguntado. */
    fun deleteForever(context: Context) {
        val items = selection?.items?.values?.toList() ?: return
        val app = context.applicationContext
        finishDeletion(app)
        selection = null
        deleteNow(app, items, forever = true)
    }

    /** Borra ya lo que estaba esperando. Se llama antes de otra operación y al salir de la app. */
    fun finishDeletion(context: Context) {
        val task = deletion ?: return
        main.removeCallbacks(task)
        task.run()
    }

    private fun deleteNow(context: Context, items: List<RemoteItem>, forever: Boolean = false) {
        deletion = null
        work("Borrando ${count(items.size)}…", {
            val gone = ArrayList<RemoteItem>()
            val problems = ArrayList<String>()
            for (item in items) {
                runCatching { removeOne(context, item.path, item.isDir, forever) }
                    .onSuccess { gone += item }
                    .onFailure { problems += "${item.name}: ${Session.explain(it)}" }
            }
            gone to problems
        }) { (gone, problems) ->
            // Se quitan de las listas antes de dejar de ocultarlos, para que no reaparezcan un momento.
            val paths = gone.map { it.path }.toSet()
            for ((folder, entry) in lists.toMap()) lists[folder] = entry.first to entry.second.filter { it.path !in paths }
            leaving -= items.map { it.path }.toSet()
            gone.forEach { item -> Prefs.removed(item.path); clips.removeAll { Paths.inside(it.item.path, item.path) } }
            refresh(items.map { Paths.parent(it.path) })
            report(problems)
        }
    }

    /** Descarga la copia de trabajo de un archivo que no está en el dispositivo y la entrega lista para abrirse. */
    fun open(context: Context, target: String, ready: (WorkItem) -> Unit) {
        val app = context.applicationContext
        watched("Abriendo «${Paths.name(target)}»", context, { Work.open(app, target) }, ready)
    }

    /** Saca un archivo de un comprimido para abrirlo con otra app. */
    fun lend(context: Context, item: RemoteItem, ready: (File) -> Unit) {
        val file = File(context.applicationContext.cacheDir, "${WorkProvider.SHARE}/${UUID.randomUUID()}/0/${item.name}")
        watched("Abriendo «${item.name}»", context, { watch ->
            file.parentFile!!.mkdirs()
            Disks.of(item.path).fetch(Paths.raw(item.path), file, watch)
            file
        }, ready)
    }

    /** Prepara los archivos seleccionados para el menú Compartir. */
    fun share(context: Context, ready: (List<Pair<String, android.net.Uri>>) -> Unit) {
        val items = selection?.items?.values?.toList() ?: return
        val app = context.applicationContext
        val folder = File(app.cacheDir, "${WorkProvider.SHARE}/${UUID.randomUUID()}")
        fun result(files: Map<String, File>) = items.map { item ->
            item.name to (files[item.path]?.let(WorkProvider::share) ?: WorkProvider.disk(item.path))
        }
        if (items.none { Disks.isAway(it.path) }) return ready(result(emptyMap()))
        watched("Preparando ${count(items.size)}", context, { watch ->
            result(items.filter { Disks.isAway(it.path) }.mapIndexed { i, item ->
                val file = File(folder, "$i/${item.name}")
                file.parentFile!!.mkdirs()
                // Si hay cambios sin subir, se comparte lo que la persona acaba de escribir.
                val local = if (Disks.isRemote(item.path)) Work.unsent(app, item.path) else null
                if (local != null) Work.store(app).content(local.id).copyTo(file) else Disks.of(item.path).fetch(Paths.raw(item.path), file, watch)
                item.path to file
            }.toMap())
        }, ready)
    }

    /** Enseña cuánto lleva una descarga larga. */
    private fun follow(job: Job) {
        val label = job.text
        thread(name = "progreso") {
            val running = java.util.concurrent.atomic.AtomicBoolean(true)
            fun sent() = runCatching { Rclone.transferred(Rclone.GROUP) }.getOrDefault(0)
            val before = sent()
            while (running.get()) {
                Thread.sleep(600)
                val bytes = (job.watch?.bytes ?: 0) + sent() - before
                main.post {
                    val text = if (job.watch?.cancelled == true) "Cancelando…" else if (bytes > 1_000_000) "$label: ${bytes / 1_000_000} MB" else label
                    if (job !in jobs) {
                        running.set(false)
                    } else if (job.text != text) {
                        job.text = text
                        changed()
                    }
                }
            }
        }
    }

    private fun followed(from: String, to: String) {
        unmark(from)
        for (i in clips.indices) {
            val c = clips[i]
            if (Paths.inside(c.item.path, from)) {
                val next = Paths.moved(c.item.path, from, to)
                clips[i] = Clip(c.item.copy(path = next, name = Paths.name(next)), c.move, c.unzip)
            }
        }
        Prefs.moved(from, to)
        for (t in sides.flatMap { it.tabs }) {
            t.path = Paths.moved(t.path, from, to)
            for (i in t.back.indices) t.back[i] = Paths.moved(t.back[i], from, to)
        }
        keepTabs()
        lists.keys.filter { Paths.inside(it, from) }.forEach(lists::remove)
    }

    /** Tras quitar una conexión, sus pestañas vuelven a la carpeta de inicio. */
    fun forgetPlace(id: String) {
        Prefs.removed("$id:")
        if (Paths.place(Prefs.startFolder) == id) Prefs.setStart("${Disks.CLOUD}:")
        lists.keys.filter { Paths.place(it) == id }.forEach(lists::remove)
        for (side in sides) if (side.selection?.origin?.let(Paths::place) == id) side.selection = null
        clips.removeAll { Paths.place(it.item.path) == id }
        for (t in sides.flatMap { it.tabs }) {
            t.back.removeAll { Paths.place(it) == id }
            if (Paths.place(t.path) == id) t.path = Prefs.startFolder
        }
        keepTabs()
        reloadShown()
        changed()
    }

    private fun refresh(folders: List<String>) {
        val visible = shown()
        for (folder in folders.toSet()) {
            if (folder in visible) reload(folder) else lists.remove(folder)
        }
        // Un resultado de búsqueda puede haberse quedado sin su archivo.
        for (side in sides.indices) if (sides[side].found != null) {
            on(side) { search() }
            changed()
        }
    }

    private fun report(problems: List<String>) {
        if (problems.isNotEmpty()) alert = "No se ha podido con todo" to problems.take(8).joinToString("\n\n")
    }

    fun files(n: Int) = if (n == 1) "1 archivo" else "$n archivos"
    fun count(n: Int) = if (n == 1) "1 elemento" else "$n elementos"

    private const val COMPARE = 200_000_000L
    private const val FRESH_MS = 15_000L
    private const val UNDO_MS = 6_000L
    private const val MAX_RESULTS = 500
    private const val MAX_UNDO = 50
    private const val SPARE = 100_000_000L
}
