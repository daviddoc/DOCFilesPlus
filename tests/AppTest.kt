// Pruebas de los estados, las versiones y la ayuda. Ver README.
import es.doc.docfilesplus.*
import java.io.File

fun appTests() {
    test("versiones: orden de SemVer") {
        val order = listOf("0.9.9", "1.0.0-alpha", "1.0.0-alpha.1", "1.0.0-alpha.beta", "1.0.0-beta.2", "1.0.0-beta.11", "1.0.0-rc.1", "1.0.0", "1.2.12", "1.3.0", "1.10.0", "2.0.0")
        for (i in order.indices) for (j in order.indices) check(Integer.signum(Releases.compare(order[i], order[j])) == Integer.signum(i - j)) { "${order[i]} y ${order[j]}" }
        check(Releases.compare("1.0.0+a", "1.0.0+b") == 0)
        for (bad in listOf("1.2", "v1.2.3", "1.2.3.4", "01.2.3", "1.2.x", "")) check(!Releases.isVersion(bad)) { bad }
    }
    test("versiones: solo se acepta lo que cuadra") {
        val base = "https://github.com/daviddoc/DOCFilesPlus/releases/download/"
        val file = "DOCFilesPlus-1.3.0-android-arm64.apk"
        fun release(tag: String = "v1.3.0", draft: Boolean = false, pre: Boolean = false, url: String = "$base$tag/$file", size: Long = 9) =
            Releases.Release(tag, draft, pre, mapOf(file to Releases.Asset(url, size)))
        fun card(version: String = "1.3.0", tag: String = "v1.3.0", platform: String = "android", arch: String = "arm64", name: String = file, size: Long = 9, sha: String = "a".repeat(64), code: Long = 1030000) =
            Releases.Manifest(version, tag, platform, arch, name, size, sha, code)
        fun problem(r: Releases.Release, m: Releases.Manifest) = Releases.problem(r, m, base, 1021200)
        check(Releases.isNewer(release(), "1.2.12") && problem(release(), card()) == null)
        check(!Releases.isNewer(release(), "1.3.0") && !Releases.isNewer(release(), "1.4.0"))
        check(!Releases.isNewer(release(draft = true), "1.2.12") && !Releases.isNewer(release(pre = true), "1.2.12"))
        check(!Releases.isNewer(release(tag = "ultima"), "1.2.12") && !Releases.isNewer(release(tag = "1.3.0"), "1.2.12"))
        for (bad in listOf(card(version = "1.3.1"), card(tag = "v1.3.1"), card(platform = "windows"), card(arch = "x64"), card(name = "otro.apk"), card(name = "../$file"), card(size = 8),
            card(sha = "a".repeat(63)), card(sha = "g".repeat(64)), card(code = 1021200))) check(problem(release(), bad) != null) { "$bad" }
        for (url in listOf("http://github.com/daviddoc/DOCFilesPlus/releases/download/v1.3.0/$file", "https://github.com/otro/DOCFilesPlus/releases/download/v1.3.0/$file", "${base}v1.2.0/$file", "${base}v1.3.0/../v1.2.0/$file"))
            check(problem(release(url = url), card()) != null) { url }
    }
    test("estados: lo que espera, lo que falla y lo que hay que decidir") {
        fun item(state: SyncState, error: String = "", id: String = "a") = WorkItem(id, "x", "Docs/$id.md", "", 0, "", state, error)
        val w = Status.Look.WAITING; val f = Status.Look.FAILED
        check(Status.of(item(SyncState.PENDING), false).text == "Esperando la red" && Status.of(item(SyncState.PENDING), true).look == w)
        for (e in listOf("No se llega a «NAS» (10.0.0.2). Comprueba que está encendido y que estás en su red.", "dial tcp 10.0.0.2:445: i/o timeout", "lookup nas: no such host", "connect: connection refused", "write: broken pipe", "unexpected EOF")) check(Status.of(item(SyncState.ERROR, e), true).look == w) { e }
        for (e in listOf("LOGON_FAILURE", "invalid_grant", "OneDrive no está conectado", "El editor ha dejado el archivo vacío. Ábrelo", "algo raro")) check(Status.of(item(SyncState.ERROR, e), true).look == f) { e }
        check(Status.of(item(SyncState.ERROR, "algo raro"), false).look == w)
        val c = item(SyncState.CONFLICT, id = "c")
        fun sum(vararg i: WorkItem, seen: Set<String> = emptySet()) = Status.summary(i.toList(), seen, true)
        check(sum(item(SyncState.SYNCED)) == null && sum() == null)
        check(sum(c)!!.let { it.look == f && it.text == "Hay dos versiones" } && sum(c, seen = setOf(Status.key(c))) == null)
        check(sum(c.copy(remotePath = "Docs/otro.md"), seen = setOf(Status.key(c))) != null)
        check(sum(item(SyncState.UPLOADING), item(SyncState.PENDING, id = "b"))!!.let { it.look == Status.Look.UPLOADING && it.count == 2 })
        check(sum(item(SyncState.UPLOADING), item(SyncState.ERROR, "algo raro", "b"), c)!!.let { it.look == f && it.count == 2 })
    }
    // Las operaciones de verdad sobre un disco, con la posibilidad de que falle el paso que se pida.
    class Hands(val disk: LocalDisk, val move: Boolean, val fail: String = "") : Placing.Work {
        override fun list(path: String) = disk.list(Paths.raw(path))
        override fun put(item: RemoteItem, to: String) {
            if (fail == "put:" + item.name) throw java.io.IOException("no hay sitio")
            if (move) disk.move(Paths.raw(item.path), item.isDir, Paths.raw(to)) else disk.duplicate(Paths.raw(item.path), item.isDir, Paths.raw(to), Watch())
        }
        override fun check(path: String) { if (fail == "check") throw java.io.IOException("cambios sin subir") }
        override fun swap(step: String, path: String) {
            if (fail == "swap") throw java.io.IOException("bloqueado")
            disk.remove(Paths.raw(path), false)
            disk.move(Paths.raw(step), false, Paths.raw(path))
        }
        override fun dropEmpty(path: String) { disk.file(Paths.raw(path)).delete() }
    }
    fun world(d: File): LocalDisk {
        fun put(path: String, text: String, at: Long = 1_700_000_000_000) = File(d, path).run { parentFile.mkdirs(); writeText(text); setLastModified(at) }
        put("de/acta.txt", "nueva", 1_700_000_100_000); put("a/acta.txt", "vieja")
        put("de/igual.txt", "igual"); put("a/IGUAL.txt", "igual")
        put("de/solo.txt", "solo")
        put("de/fotos/uno.jpg", "uno nuevo", 1_700_000_100_000); put("a/fotos/uno.jpg", "uno viejo"); put("de/fotos/dos.jpg", "dos"); put("a/fotos/tres.jpg", "tres")
        put("de/fotos/mayo/x.jpg", "x")
        put("de/cosa", "archivo"); put("a/cosa/dentro.txt", "carpeta")
        return LocalDisk("movil", "", d)
    }
    fun tree(d: File) = d.walkTopDown().filter { it.isFile && LocalTrash.FOLDER !in it.path }.associate { it.relativeTo(d).path to it.readText() }
    fun run(disk: LocalDisk, move: Boolean, fail: String = "", choose: (List<Conflict>) -> Unit): Pair<Placing, List<String>> {
        val items = disk.list("de").sortedBy { it.name }
        val found = Conflict.find(items, "movil:a", Watch()) { disk.list(Paths.raw(it)) }
        choose(found)
        val placing = Placing(Hands(disk, move, fail), move, Watch())
        val taken = disk.names("a").toMutableSet()
        val errors = items.mapNotNull { item -> runCatching { placing.place(item, "movil:a", found.firstOrNull { it.from.path == item.path }, taken) }.exceptionOrNull()?.message }
        return placing to errors
    }
    /** Combinar todas las carpetas y sobrescribir todos los archivos que se puedan; el resto, conservar los dos. */
    fun overwrite(list: List<Conflict>) {
        val q = Questions(list)
        while (true) {
            val now = q.current ?: break
            q.answer(if (now.folders) Questions.Answer.MERGE else if (Questions.Answer.REPLACE in q.answers(now)) Questions.Answer.REPLACE else Questions.Answer.BOTH, true)
        }
    }
    test("repetidos: preguntas de una en una") {
        val old = "2026-01-01T10:00:00Z"; val new = "2026-01-05T10:00:00Z"
        fun file(name: String, from: String, there: String) = Conflict(RemoteItem(name, "movil:de/$name", false, 1, from), RemoteItem(name, "movil:a/$name", false, 2, there))
        fun set(): List<Conflict> {
            val inside = listOf(file("d", new, old), file("e", old, new))
            return listOf(file("a", new, old), Conflict(RemoteItem("f", "movil:de/f", true, -1, ""), RemoteItem("f", "movil:a/f", true, -1, ""), inside),
                file("b", old, new), file("c", "", old), file("g", old, old), file("x", new, old).apply { locked = true })
        }
        val R = Conflict.Choice.REPLACE; val S = Conflict.Choice.SKIP; val B = Conflict.Choice.BOTH; val M = Conflict.Choice.MERGE
        // Solo si es más nuevo, a todos: más antiguo o igual se omite, sin fecha se quedan los dos, y lo que tiene cambios sin subir se pregunta.
        var all = set(); var q = Questions(all)
        check(q.total == 8 && q.position == 1 && q.current!!.from.name == "a" && q.alike().size == 7)
        q.answer(Questions.Answer.NEWER, true)
        check(q.current!!.from.name == "f" && q.current!!.folders && q.answers(q.current!!) == listOf(Questions.Answer.MERGE, Questions.Answer.BOTH, Questions.Answer.SKIP))
        q.answer(Questions.Answer.MERGE, false)
        check(q.current!!.from.name == "x" && q.position == 8 && q.answers(q.current!!) == listOf(Questions.Answer.BOTH, Questions.Answer.SKIP))
        q.answer(Questions.Answer.SKIP, false)
        check(q.current == null && all.flatMap { it.all() }.map { it.choice } == listOf(R, M, R, S, S, B, S, S)) { "${all.flatMap { it.all() }.map { it.choice }}" }
        // De una en una, y una carpeta omitida se lleva las preguntas de dentro.
        all = set(); q = Questions(all)
        q.answer(Questions.Answer.REPLACE, false); check(q.position == 2 && q.total == 8)
        q.answer(Questions.Answer.SKIP, true); check(q.total == 6 && q.current!!.from.name == "b" && q.position == 3) { "${q.total} ${q.position}" }
        q.answer(Questions.Answer.BOTH, true); check(q.current == null && all[2].choice == B && all[5].choice == B && all[0].choice == R && all[1].choice == S)
        // Una sola.
        q = Questions(listOf(file("a", new, old))); check(q.total == 1 && q.alike().size == 1); q.answer(Questions.Answer.REPLACE, true); check(q.current == null)
    }
    test("repetidos: qué se encuentra y qué se propone") { d ->
        val disk = world(d)
        val found = Conflict.find(disk.list("de"), "movil:a", Watch()) { disk.list(Paths.raw(it)) }.associateBy { it.from.name }
        check(found.keys == setOf("acta.txt", "igual.txt", "fotos", "cosa")) { "${found.keys}" }
        check(found["acta.txt"]!!.let { it.choice == Conflict.Choice.BOTH && it.age > 0 && !it.same && Conflict.Choice.REPLACE in it.options })
        check(found["igual.txt"]!!.let { it.same && it.choice == Conflict.Choice.SKIP })
        check(found["fotos"]!!.let { it.folders && it.choice == Conflict.Choice.MERGE && it.inside.map { i -> i.from.name } == listOf("uno.jpg") && Conflict.Choice.REPLACE !in it.options })
        check(found["cosa"]!!.let { Conflict.Choice.REPLACE !in it.options && it.choice == Conflict.Choice.BOTH })
        check(found["fotos"]!!.shown().size == 2)
        overwrite(found.values.toList())
        check(found["acta.txt"]!!.choice == Conflict.Choice.REPLACE && found["fotos"]!!.choice == Conflict.Choice.MERGE && found["fotos"]!!.inside[0].choice == Conflict.Choice.REPLACE && found["cosa"]!!.choice == Conflict.Choice.BOTH)
        found["fotos"]!!.choice = Conflict.Choice.SKIP; check(found["fotos"]!!.shown().size == 1)
        found["acta.txt"]!!.locked = true; check(Conflict.Choice.REPLACE !in found["acta.txt"]!!.options)
        val (x, y) = listOf("x", "y").map { File(d, it).apply { writeBytes(ByteArray(600_000) { 7 }) } }
        check(Conflict.equal(x, y, Watch())); y.writeBytes(ByteArray(600_000) { if (it == 599_999) 8 else 7 }); check(!Conflict.equal(x, y, Watch()))
        found["igual.txt"]!!.differ(); check(!found["igual.txt"]!!.same && found["igual.txt"]!!.choice == Conflict.Choice.BOTH)
        // Dos con el mismo nombre que vienen de carpetas distintas: solo se pregunta por el primero.
        val twice = listOf(RemoteItem("acta.txt", "movil:de/acta.txt", false, 5, ""), RemoteItem("acta.txt", "movil:otra/acta.txt", false, 5, ""))
        check(Conflict.find(twice, "movil:a", Watch()) { disk.list(Paths.raw(it)) }.size == 1)
    }
    test("repetidos: tal como se propone no se pierde ni cambia nada") { d ->
        for (move in listOf(false, true)) {
            val root = File(d, "$move"); val disk = world(root); val before = tree(root)
            val (placing, errors) = run(disk, move) {}
            val now = tree(root)
            check(errors.isEmpty() && placing.problems.isEmpty() && placing.skipped == 1)
            check(before.filterKeys { it.startsWith("a/") }.all { now[it.key] == it.value }) { "$now" }
            check(now["a/acta (2).txt"] == "nueva" && now["a/fotos/uno (2).jpg"] == "uno nuevo" && now["a/fotos/dos.jpg"] == "dos" && now["a/fotos/mayo/x.jpg"] == "x" && now["a/cosa (2)"] == "archivo" && now["a/solo.txt"] == "solo") { "$now" }
            // Al mover, lo omitido se queda donde estaba y la carpeta vaciada desaparece.
            if (move) check(now.keys.filter { it.startsWith("de/") } == listOf("de/igual.txt") && !File(root, "de/fotos").exists() && placing.emptied == listOf("movil:de/fotos")) { "$now" }
            else check(before.filterKeys { it.startsWith("de/") }.all { now[it.key] == it.value })
        }
    }
    test("repetidos: sustituir manda el anterior a la papelera") { d ->
        for (move in listOf(false, true)) {
            val root = File(d, "$move"); val disk = world(root)
            val (placing, errors) = run(disk, move) { overwrite(it) }
            val now = tree(root)
            check(errors.isEmpty() && placing.placed.count { it.replaced } == 3) { "$errors ${placing.placed.count { it.replaced }}" }
            check(now["a/acta.txt"] == "nueva" && now["a/fotos/uno.jpg"] == "uno nuevo" && now["a/fotos/tres.jpg"] == "tres" && now["a/cosa/dentro.txt"] == "carpeta" && now.keys.none { "(nuevo)" in it }) { "$now" }
            check(File(root, "a").list()!!.contains("IGUAL.txt"))
            val old = disk.trash.list().associate { it.origin to it }
            check(old.keys == setOf("a/acta.txt", "a/IGUAL.txt", "a/fotos/uno.jpg")) { "${old.keys}" }
            disk.remove("a/acta.txt", false); disk.trash.restore(old["a/acta.txt"]!!)
            check(File(root, "a/acta.txt").readText() == "vieja")
        }
    }
    test("repetidos: un fallo en cualquier paso no pierde ninguno de los dos") { d ->
        for (move in listOf(false, true)) for (fail in listOf("put:acta.txt", "put:uno.jpg", "check", "swap")) {
            val root = File(d, "$move$fail".replace(':', '-')); val disk = world(root); val before = tree(root)
            val (placing, errors) = run(disk, move, fail) { overwrite(it) }
            val now = tree(root).values.toList() + disk.trash.list().map { File(root, "${LocalTrash.FOLDER}/${it.id}/contenido").readText() }
            check(errors.isNotEmpty() || placing.problems.isNotEmpty()) { "$move $fail no avisa" }
            for ((path, text) in before) check(text in now) { "$move $fail: se ha perdido $path" }
            if (fail == "swap") check(tree(root).let { it["a/acta.txt"] == "vieja" && it["a/acta (nuevo).txt"] == "nueva" }) { "${tree(root)}" }
            if (fail == "check") check(tree(root)["a/acta.txt"] == "vieja" && tree(root)["de/acta.txt"] == "nueva")
        }
    }
    test("extraer varios: solo comprimidos, y de un RAR partido la primera parte") {
        fun of(vararg names: String) = Archives.toExtract(names.map { RemoteItem(it.substringAfterLast('/'), "movil:$it", false, 1, "") }).map { it.path.removePrefix("movil:") }
        check(of("a.zip", "b.7z", "c.tar.gz", "d.RAR") == listOf("a.zip", "b.7z", "c.tar.gz", "d.RAR"))
        check(of("a.zip", "nota.md").isEmpty() && of("nota.md").isEmpty() && of().isEmpty())
        check(of("x.part2.rar", "x.part1.rar", "x.part10.rar", "y.zip") == listOf("x.part1.rar", "y.zip"))
        check(of("uno/x.part1.rar", "dos/x.part2.rar") == listOf("uno/x.part1.rar", "dos/x.part2.rar"))
        check(of("v.rar", "v.r00", "v.r01") == listOf("v.rar") && of("v.r00") == listOf("v.r00") && of("w.rar", "v.r00") == listOf("w.rar", "v.r00"))
        check(of("c.zip.002", "c.zip.001", "d.7z.001") == listOf("c.zip.001", "d.7z.001"))
        check(Archives.toExtract(listOf(RemoteItem("carpeta.zip", "movil:carpeta.zip", true, 0, ""))).isEmpty())
    }
    test("recibir: nombres que da otra app") {
        fun n(said: String, type: String? = null) = Archives.nameFor(said, type)
        check(n("fotos.zip") == "fotos.zip" && n("copia.tar.gz", "application/gzip") == "copia.tar.gz")
        check(n("descarga", "application/zip") == "descarga.zip" && n("x", "application/x-7z-compressed; a=b") == "x.7z" && n("informe.pdf", "application/octet-stream") == "informe.pdf")
        check(n("../../datos/x.zip") == "x.zip" && n("a\\b:c?.zip") == "a_b_c_.zip" && n("..") == "archivo" && n("") == "archivo" && n(".oculto.zip") == "oculto.zip")
        check(n("a".repeat(400) + ".zip").let { it.length == 150 && it.endsWith(".zip") })
    }
    test("compartir: nombre para un texto") {
        fun n(text: String, subject: String? = null) = Create.titleOf(subject, text)
        check(n("hola\nmundo") == "hola" && n("\n\n  ## Título: uno/dos  \nx") == "Título uno dos" && n("cuerpo", "Asunto") == "Asunto" && n("cuerpo", " ") == "cuerpo")
        check(n("https://www.ejemplo.es/a/b?c=1") == "enlace ejemplo.es" && n("mira https://ejemplo.es") == "mira https ejemplo.es")
        check(n("") == "texto" && n("...") == "texto" && n("***") == "texto")
        val long = n("Esta es una primera línea bastante larga que no cabe entera en el nombre de un archivo")
        check(long.length <= 60 && long.endsWith("cabe entera")) { long }
        check(n("😀".repeat(40)).let { Paths.problem(it) == null && it.length <= 60 && !it.last().isHighSurrogate() })
        for (t in listOf("a\u0000b", "C:\\x", "..", " . ", "¿qué?")) check(Paths.problem(n(t)) == null) { t }
    }
    test("aspecto: se lee bien en los dos temas") {
        fun light(c: Int): Double = listOf(16 to 0.2126, 8 to 0.7152, 0 to 0.0722).sumOf { (s, w) ->
            val v = (c shr s and 0xFF) / 255.0
            w * if (v <= 0.04045) v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4)
        }
        fun ratio(a: Int, b: Int) = (maxOf(light(a), light(b)) + 0.05) / (minOf(light(a), light(b)) + 0.05)
        for (p in listOf(Look.DARK, Look.LIGHT)) {
            for ((name, back) in listOf("fondo" to p.background, "fila" to p.odd, "barra" to p.surface, "botón" to p.chip, "elegido" to p.selected, "aviso" to p.snack)) {
                check(ratio(p.text, back) >= 4.5) { "texto sobre $name, claro=${p.light}: ${ratio(p.text, back)}" }
                if (name != "aviso") check(ratio(p.dim, back) >= 4.5) { "gris sobre $name, claro=${p.light}: ${ratio(p.dim, back)}" }
                if (name != "aviso") for (c in listOf(p.warn, p.bad, p.good, p.info)) check(ratio(c, back) >= if (p.light) 4.5 else 4.4) { "estado ${Integer.toHexString(c)} sobre $name, claro=${p.light}: ${ratio(c, back)}" }
            }
            check(ratio(p.background, p.warn) >= 4.5 && ratio(p.background, p.info) >= 4.5) { "número del estado" }
            check(ratio(p.border, p.background) >= 3) { "borde de la hoja, claro=${p.light}: ${ratio(p.border, p.background)}" }
            check(ratio(-1, p.accent) >= if (p.light) 4.5 else 3.5) { "blanco sobre azul" }
            check(ratio(-1, p.gauge) >= 4.5) { "porcentaje" }
        }
        check(ratio(Look.LIGHT.faint, Look.LIGHT.background) >= 4.5)
        val css = Regex("internal const val STYLE = \"\"\"(.*?)\"\"\"", RegexOption.DOT_MATCHES_ALL).find(File("app/src/main/kotlin/es/doc/docfilesplus/PreviewActivity.kt").readText())!!.groupValues[1]
        check(Look.style(css, false) == css)
        val clear = Look.style(css, true)
        for (old in listOf("#121214", "#e4e4e7", "#1c1c1f", "#3f3f46", "#a1a1aa", "#3b82f6", "#60a5fa", "#a78bfa", "#854d0e")) check(old !in clear) { "queda $old" }
    }
    test("iconos: cada tipo tiene su dibujo y las carpetas especiales solo en la raíz") {
        for ((name, icon) in listOf("Acta.DOCX" to "word", "a.xlsx" to "excel", "a.pptx" to "powerpoint", "a.pdf" to "pdf", "a.md" to "markdown", "a.jpg" to "image", "a.kt" to "java", "copia.tar.gz" to "tar", "x" to "unknown", "a.raro" to "unknown", "app.apk" to "apk"))
            check(Look.breeze(name) == icon) { "$name: ${Look.breeze(name)}" }
        val ui = File("app/src/main/kotlin/es/doc/docfilesplus/Ui.kt").readText()
        for (icon in Look.breezeNames) check(File("app/src/main/res/drawable/bz_$icon.xml").isFile && "\"$icon\" to R.drawable.bz_$icon" in ui) { icon }
        check(Look.special("movil:Download") == "download" && Look.special("onedrive:Documentos") == "documents" && Look.special("movil:DCIM") == "pictures")
        check(Look.special("movil:Trabajo/Documentos") == null && Look.special("movil:Trabajo") == null && Look.special("movil:") == null)
        // Lo que el filtro reconoce como un tipo tiene también su dibujo.
        for (ext in listOf("jpg", "raw", "mkv", "opus", "zst", "deb", "exe", "go", "toml", "rtf")) check(Look.breeze("a.$ext") != "unknown") { ext }
    }
    test("ayuda: temas, buscador y capturas") {
        val folder = File("app/src/main/assets/ayuda")
        val help = Help(File(folder, "ayuda.md").readText())
        check(help.topics.size >= 10 && help.topics.all { t -> t.articles.isNotEmpty() && t.articles.all { it.body.isNotBlank() } })
        check(help.search("dos versiones").first().title == "Cuando hay dos versiones") { help.search("dos versiones").map { it.title } }
        check(help.search("PÁPELERA").isNotEmpty() && help.search("zzz").isEmpty() && help.search(" ").isEmpty())
        help.topics.indices.forEach { i -> help.html(i) { true }.let { check("@captura" !in it && "**" !in it) { help.topics[i].title } } }
        check("<img" !in help.html(0) { false } && "<img" in help.html(0) { true })
        check(help.shots.size == help.shots.toSet().size)
        check(help.shots.map { "$it.webp" }.toSet() == folder.list()!!.filter { it.endsWith(".webp") }.toSet()) { "capturas que faltan o sobran" }
    }
    test("carpeta borrada desde otro sitio: se sube a la primera que exista") {
        // Un sitio inventado que recuerda las carpetas, como las nubes.
        class Cloud(var folders: Set<String>, var broken: Map<String, String> = emptyMap(), val google: Boolean = false) : Disk {
            override val id = "nube"
            override val label = "Nube"
            var known = folders
            override fun forget(): Boolean { known = folders; return true }
            override fun list(path: String): List<RemoteItem> {
                broken[path]?.let { throw java.io.IOException(it) }
                if (path.isNotEmpty() && path !in folders) {
                    if (path in known) { if (google) return emptyList() else throw java.io.IOException("couldn't list files: itemNotFound: Item does not exist") }
                    throw java.io.IOException("directory not found")
                }
                return folders.filter { Paths.parent("nube:$it") == "nube:$path" }.map { RemoteItem(Paths.name("nube:$it"), "nube:$it", true, -1, "") }
            }
            override fun makeFolder(path: String) = error("")
            override fun duplicate(path: String, isDir: Boolean, to: String, watch: Watch) = error("")
            override fun move(path: String, isDir: Boolean, to: String) = error("")
            override fun remove(path: String, isDir: Boolean) = error("")
            override fun fetch(path: String, to: File, watch: Watch) = error("")
            override fun store(from: File, to: String, watch: Watch) = error("")
        }
        val all = setOf("a", "a/b", "a/b/c", "z")
        for (google in listOf(false, true)) for (fresh in listOf(true, false)) {
            fun after(left: Set<String>, broken: Map<String, String> = emptyMap()) =
                Cloud(all, google = google).also { it.folders = left; it.broken = broken }.let { Nearest.read(it, "nube:a/b/c", fresh) }
            after(all).let { check(it.path == "nube:a/b/c" && it.gone == null) }
            after(all - "a/b/c").let { check(it.path == "nube:a/b" && it.gone == "nube:a/b/c") { it.path } }
            after(setOf("a", "z")).let { check(it.path == "nube:a" && it.gone == "nube:a/b") { it.path } }
            after(setOf("z")).let { check(it.path == "nube:" && it.gone == "nube:a" && it.items.size == 1) { it.path } }
            // Un fallo de red, en la carpeta o al subir, no es un borrado.
            for (bad in listOf(mapOf("a/b/c" to "i/o timeout"), mapOf("a/b" to "i/o timeout"))) {
                val left = if ("a/b/c" in bad) all else all - "a/b/c"
                check(runCatching { after(left, bad) }.isFailure) { "$bad" }
            }
            // La de arriba dice que sigue ahí: se enseña el error y no se mueve.
            check(runCatching { after(all, mapOf("a/b/c" to "directory not found")) }.isFailure)
            check(runCatching { after(emptySet(), mapOf("" to "directory not found")) }.isFailure)
        }
        val d = java.nio.file.Files.createTempDirectory("falta").toFile()
        File(d, "uno").mkdirs()
        Nearest.read(LocalDisk("movil", "Móvil", d), "movil:uno/dos/tres", true).let { check(it.path == "movil:uno" && it.gone == "movil:uno/dos") }
        d.deleteRecursively()
    }
    test("borrar para siempre: carpetas enteras, sin seguir los enlaces") {
        val d = java.nio.file.Files.createTempDirectory("borrar").toFile()
        File(d, "fuera").mkdirs(); File(d, "fuera/a.txt").writeText("queda")
        File(d, "raiz/x/y").mkdirs(); File(d, "raiz/x/y/b.txt").writeText("b")
        java.nio.file.Files.createSymbolicLink(File(d, "raiz/x/enlace").toPath(), File(d, "fuera").toPath())
        LocalDisk("movil", "Móvil", File(d, "raiz")).erase("x")
        check(!File(d, "raiz/x").exists() && File(d, "fuera/a.txt").readText() == "queda" && File(d, "raiz").exists())
        d.deleteRecursively()
    }
}
