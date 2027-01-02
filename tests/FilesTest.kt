// Pruebas del almacenamiento, la papelera, los traspasos, los comprimidos y el renombrado. Ver README.
import es.doc.docfilesplus.*
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import kotlin.random.Random

/** Una nube en memoria que puede fallar en cualquier paso. */
class Cloud : Disk {
    override val id = "onedrive"
    override val label = "OneDrive"
    val files = sortedMapOf<String, ByteArray>()
    val folders = sortedSetOf("")
    var left = Int.MAX_VALUE
    private fun tick() { if (left-- == 0) throw IOException("sin red") }
    override fun list(path: String): List<RemoteItem> {
        tick(); check(path in folders)
        fun direct(p: String) = p.isNotEmpty() && Paths.parent(p) == path
        return folders.filter(::direct).map { RemoteItem(Paths.name(it), "onedrive:$it", true, -1, "") } +
            files.filterKeys(::direct).map { RemoteItem(Paths.name(it.key), "onedrive:${it.key}", false, it.value.size.toLong(), "") }
    }
    override fun makeFolder(path: String) { tick(); folders += path }
    override fun duplicate(path: String, isDir: Boolean, to: String, watch: Watch) = error("no se usa")
    override fun move(path: String, isDir: Boolean, to: String) = error("no se usa")
    override fun remove(path: String, isDir: Boolean) { files.keys.removeIf { Paths.inside(it, path) }; folders.removeIf { it.isNotEmpty() && Paths.inside(it, path) } }
    override fun fetch(path: String, to: File, watch: Watch) { tick(); check(!to.exists()); to.parentFile.mkdirs(); to.writeBytes(files[path]!!) }
    override fun store(from: File, to: String, watch: Watch) { tick(); check(to !in files); files[to] = from.readBytes() }
}

fun File.tree() = walk().filter { it != this }.map { it.relativeTo(this).path + if (it.isDirectory) "/" else "=" + it.readBytes().contentHashCode() }.toSortedSet()
fun fails(body: () -> Unit) = runCatching(body).exceptionOrNull()

fun filesTests() {
    fun sample(d: File): File = File(d, "año ñ").apply {
        File(this, "vacía").mkdirs(); File(this, "sub/más").mkdirs()
        File(this, "a.txt").writeText("hola €"); File(this, "sub/vacío.txt").writeText("")
        File(this, "sub/más/azar.bin").writeBytes(Random(1).nextBytes(700_000)); File(this, "sub/a.txt").writeText("x".repeat(300_000))
        File(this, "a.txt").setLastModified(1_600_000_000_000)
    }
    test("rutas con el sitio delante") {
        check(Paths.parent("movil:a") == "movil:" && Paths.parent("movil:a/b") == "movil:a" && Paths.name("movil:a") == "a" && Paths.name("movil:") == "")
        check(Paths.join("movil:", "a") == "movil:a" && Paths.join("movil:a", "b") == "movil:a/b" && Paths.join("", "a") == "a")
        check(Paths.inside("movil:a/b", "movil:") && !Paths.inside("onedrive:a", "movil:") && Paths.inside("a", "") && Paths.raw("movil:a/b") == "a/b")
        check(Paths.moved("movil:a/b", "movil:a", "onedrive:z") == "onedrive:z/b")
    }
    test("disco: copiar, mover, papelera y recuperar") { d ->
        val disk = LocalDisk("movil", "Móvil", d); val s = sample(d); val before = s.tree()
        disk.duplicate("año ñ", true, "copia", Watch()); check(File(d, "copia").tree() == before)
        check(File(d, "copia/a.txt").lastModified() == 1_600_000_000_000)
        disk.move("copia", true, "otra/copia"); check(File(d, "otra/copia").tree() == before)
        check(fails { disk.move("otra/copia", true, "año ñ") } is IOException && s.tree() == before)
        disk.remove("otra/copia", true); check(!File(d, "otra/copia").exists() && disk.list("").none { it.name.startsWith(".") })
        File(d, "otra/copia").mkdirs(); val e = disk.trash.latest("otra/copia")!!
        check(disk.trash.restore(e) == "otra/copia (2)" && File(d, "otra/copia (2)").tree() == before && disk.trash.list().isEmpty())
        disk.remove("año ñ/a.txt", false); disk.trash.cleanUp(0); check(disk.trash.list().size == 1)
        disk.trash.cleanUp(Long.MAX_VALUE); check(disk.trash.list().isEmpty())
        check(fails { disk.list("no existe") } is IOException && fails { disk.file("../x") } is IOException)
    }
    test("filtro por fecha, tamaño y tipo, como en DOCFiles") {
        val u = java.time.ZoneOffset.UTC; val hoy = java.time.LocalDate.of(2026, 12, 24)
        fun f(name: String, size: Long = 0, day: String = "2026-12-24", dir: Boolean = false) = RemoteItem(name, "movil:$name", dir, size, if (day.isEmpty()) "" else "${day}T12:00:00Z")
        fun q(text: String, item: RemoteItem, folder: String = "") = Query(text, hoy, u).matches(item, folder)
        fun d(word: String, vararg days: String) = days.map { q(word, f("x", 0, it)) }
        check(d(":hoy", "2026-12-24", "2026-12-23") == listOf(true, false) && d(":ayer", "2026-12-24", "2026-12-23") == listOf(false, true))
        check(d(":semana", "2026-12-21", "2026-12-20") == listOf(true, false) && d(":7d", "2026-12-18", "2026-12-17") == listOf(true, false))
        check(d(":mes", "2026-12-01", "2026-11-30") == listOf(true, false) && d(":año", "2026-01-01", "2025-12-31") == listOf(true, false))
        check(d(":2025", "2025-01-01", "2025-12-31", "2026-01-01") == listOf(true, true, false) && d(":2024-2", "2024-02-29", "2024-03-01") == listOf(true, false))
        check(d(":2026-3-5", "2026-03-05", "2026-03-06") == listOf(true, false) && d(":hoy :ayer", "2026-12-24", "2026-12-23", "2026-12-22") == listOf(true, true, false))
        check(!q(":hoy", f("x", 0, "")) && q(":hoy", f("x", dir = true)))
        for (w in listOf(":0d", ":2026-13", ":202", ":", ":ho", ":2026-", ":d", ":99999999999999999999d", ":2026-1-2-3", ">", ">mb", ">1x", "<1.2.3")) check(Query(w, hoy, u).isEmpty) { w }
        check(q(">10mb", f("a", (10L shl 20) + 1)) && !q(">10mb", f("a", 10L shl 20)) && q("<1,5g", f("a", 3L shl 28)) && q(">3", f("a", 4L shl 20)) && !q("<1mb", f("a", -1)) && !q(">1b", f("a", 9, dir = true)))
        val mix = "Acta :foto >1kb :vídeo mayo"
        check(q(mix, f("mayo ACTA.JPG", 2000)) && q(mix, f("Acta de mayo.mp4", 2000)) && !q(mix, f("acta mayo.pdf", 2000)) && !q(mix, f("acta mayo.jpg", 900)) && !q(mix, f("acta.jpg", 2000)))
        check(q(":carpeta", f("x", dir = true)) && !q(":carpeta", f("x")) && q("infor/", f("Informes", dir = true)) && !q("infor/", f("informe")) && q("a:b", f("a:b")))
        check(q("2026 presu", f("Presupuesto.xlsx"), "Cuentas/2026") && !q("2026 presu", f("otro.xlsx"), "Cuentas/2026 presu") && !q("2026 presu", f("Presupuesto.xlsx")))
        fun h(text: String) = Query.hints(text, hoy).map { it.text }
        val all = Query.FACTS.size
        check(h("acta :v") == listOf(":vídeo") && h(":cod") == listOf(":código") && h(":musi") == listOf(":audio") && h(":xyz").isEmpty() && h("").size == all && h("acta :hoy").size == all && h("x >").all { it[0] == '>' })
        fun t(text: String, fact: String) = Query.toggle(text, Query.FACTS.first { it.text == fact }, hoy)
        check(t("acta :v", ":vídeo") == "acta :vídeo " && t("", ":hoy") == ":hoy " && t("acta", ":hoy") == "acta :hoy " && t("acta :hoy x", ":hoy") == "acta x " && t(">1mb a ", ">10mb") == "a >10mb " && t(":hoy", ":foto") == ":hoy :foto ")
        check(Query.FACTS.all { !Query(it.text, hoy, u).isEmpty })
    }
    test("agrupar por fecha como en escritorio") {
        fun g(today: String, day: String) = Days.group(java.time.LocalDate.parse(day), java.time.LocalDate.parse(today)).second
        val jueves = "2026-12-24"
        check(listOf("24", "23", "22", "21", "20", "19", "18", "14", "13", "01").map { g(jueves, "2026-12-$it") } ==
            listOf("Hoy", "Ayer", "Esta semana", "Esta semana", "La semana pasada", "La semana pasada", "La semana pasada", "La semana pasada", "Este mes", "Este mes"))
        check(g(jueves, "2026-11-30") == "El mes pasado" && g(jueves, "2026-10-31") == "Octubre de 2026" && g(jueves, "2025-12-31") == "Diciembre de 2025" && g(jueves, "2026-12-25") == "Hoy")
        // De más nuevo a más viejo, el grupo nunca vuelve atrás, sea el día que sea.
        for (t in 0..40L) {
            val now = java.time.LocalDate.parse("2026-12-09").plusDays(t)
            val ranks = (0..500L).map { Days.group(now.minusDays(it), now).first }
            check(ranks == ranks.sorted()) { "$now" }
        }
        check(g("2026-12-27", "2026-12-21") == "Esta semana" && g("2026-12-27", "2026-12-20") == "La semana pasada" && g("2027-01-02", "2026-12-20") == "El mes pasado")
        val u = java.time.ZoneOffset.UTC
        fun i(n: String, day: String, dir: Boolean = false) = RemoteItem(n, "movil:$n", dir, 0, "${day}T10:00:00Z")
        val list = listOf(i("b", "2026-12-01", true), i("a", "2026-12-24"), i("c", "2026-12-24"), i("d", "2026-12-23"))
        check(Days.split(list, true, java.time.LocalDate.parse(jueves), u).map { it.first to it.second.size } == listOf("Carpetas" to 1, "Hoy" to 2, "Ayer" to 1))
        check(Days.split(list, false, java.time.LocalDate.parse(jueves), u).first().first == "Este mes" && Days.group(null, java.time.LocalDate.parse(jueves)).second == "Sin fecha")
        fun order(items: List<RemoteItem>, sort: Sort, up: Boolean, grouped: Boolean, first: Boolean) =
            Days.order(items, sort, up, grouped, first, emptyList(), java.time.LocalDate.parse(jueves), u).joinToString("") { it.name }
        // Los grupos, siempre lo nuevo arriba; lo elegido ordena por dentro.
        check(order(list, Sort.NAME, false, true, true) == "bcad" && order(list, Sort.NAME, true, true, false) == "acdb" && order(list, Sort.DATE, true, false, true) == "bdac")
        // Se comparan instantes, no el texto: cada nube lo escribe a su manera. Y las carpetas también van por fecha.
        val mixed = listOf(RemoteItem("a", "x:a", false, 1, "2026-12-24T10:00:00Z"), RemoteItem("b", "x:b", false, 1, "2026-12-24T10:30:00+01:00"),
            RemoteItem("c", "x:c", false, 1, "2026-12-24T10:00:00.5Z"), RemoteItem("d", "x:d", false, 1, ""),
            RemoteItem("e", "x:e", true, -1, "2026-01-01T00:00:00Z"), RemoteItem("f", "x:f", true, -1, "2026-06-01T00:00:00Z"))
        check(order(mixed, Sort.DATE, false, false, true) == "fecabd") { order(mixed, Sort.DATE, false, false, true) }
        // Con las carpetas de la A a la Z, la fecha ordena solo los archivos; sin «Carpetas primero» no cambia nada.
        fun byName(first: Boolean) = Days.order(mixed, Sort.DATE, false, false, first, emptyList(), java.time.LocalDate.parse(jueves), u, foldersByName = true)
            .joinToString("") { it.name }
        check(byName(true) == "efcabd" && byName(false) == order(mixed, Sort.DATE, false, false, false))
        check(order(mixed, Sort.SIZE, false, false, true) == "efabcd")
    }
    test("«Ahora mismo» y «Hace 7 minutos», solo la primera hora") {
        val now = 10_000_000_000L
        fun f(seconds: Long) = Days.fresh(now - seconds * 1000, now)
        check(listOf(-59L, 0, 59, 60, 119, 120, 3599).map(::f) == listOf("Ahora mismo", "Ahora mismo", "Ahora mismo", "Hace 1 minuto", "Hace 1 minuto", "Hace 2 minutos", "Hace 59 minutos"))
        check(f(3600) == null && f(-60) == null && Days.fresh(null, now) == null && Days.next(now - 59_000, now) == 1200L)
    }
    test("vista previa de Word, Excel y PowerPoint") { _ ->
        fun h(n: String) = OfficeView.html(File("tests/muestras/$n"))
        fun has(html: String, vararg parts: String) { for (p in parts) check(p in html) { "$p\n\n${html.replace(Regex("base64,[^\"]*"), "…").take(3000)}" } }
        has(h("acta.docx"), "Acta &lt;uno&gt;</h1>", "<b>negrita</b>", "<i> y cursiva</i>", "•&nbsp; punto a", "1.&nbsp; paso x", "2.&nbsp; paso y", "A1", "B2", "data:image/png;base64,")
        val x = h("horas.xlsx")
        has(x, "<h2>Horas</h2>", "Ana &amp; Eva", "1234,5<", "24/12/2026", "25,6 %", "12,50 €", "VERDADERO", "<h2>Vacía</h2><p class=\"note\">Hoja vacía")
        check("Oculta" !in x && "<td>Nombre</td><td></td><td>Fecha</td>" in x) { x }
        has(h("charla.pptx"), "<h2>Portada</h2>", "Primera idea", "data:image/png", "<h2>Segunda</h2>")
        check(OfficeView.number("44197.75", 22, null) == "01/01/2021 18:00" && OfficeView.number("3", 0, null) == "3" && OfficeView.number("0.1", 0, null) == "0,1" && OfficeView.number("1500000", 0, null) == "1500000")
        for (n in listOf("nuevo.docx", "nuevo.xlsx", "nuevo.pptx")) { val f = File("/tmp/$n"); f.writeBytes(Create.content(n)!!); OfficeView.html(f) }
        val bad = File("/tmp/malo.docx").apply { writeText("no es un zip") }
        check(runCatching { OfficeView.html(bad) }.exceptionOrNull() is java.io.IOException)
    }
    test("vista previa de Markdown") { _ ->
        fun m(text: String, html: String) = check(Markdown.html(text) == html) { "$text\n→ ${Markdown.html(text)}" }
        m("# Uno\ntexto **negrita** y *cursiva*", "<h1>Uno</h1><p>texto <b>negrita</b> y <i>cursiva</i></p>")
        m("- a\n    - b\n- [x] c", "<ul><li>a<ul><li>b</li></ul></li><li class=\"task\">☑ c</li></ul>")
        m("3. x\n4. y", "<ol start=\"3\"><li>x</li><li>y</li></ol>")
        m("|a|b|\n|-|:-:|\n|1|`x|y`|", "<div class=\"wide\"><table><tr><th style=\"text-align:left\">a</th><th style=\"text-align:center\">b</th></tr><tr><td style=\"text-align:left\">1</td><td style=\"text-align:center\"><code>x|y</code></td></tr></table></div>")
        m("<script>x</script>", "<p>&lt;script&gt;x&lt;/script&gt;</p>")
        m("```js\na < b\n```", "<pre>a &lt; b</pre>")
        m("---\na: 1\n---\n> cita\n> dos", "<pre class=\"yaml\">a: 1</pre><blockquote><p>cita<br>dos</p></blockquote>")
        m("---", "<hr>"); m("a_b_c 2*3*4 \\*no\\*", "<p>a_b_c 2<i>3</i>4 *no*</p>")
        m("[[Nota|alias]] #-ESGUEV·sem· ==ya== [w](http://x)", "<p><span class=\"link\">alias</span> <span class=\"tag\">#-ESGUEV·sem·</span> <mark>ya</mark> <span class=\"link\">w</span></p>")
        m("cuesta \\$5 y \\\\", "<p>cuesta \\$5 y \\</p>")
    }
    test("comprimir en volúmenes, con cada nivel, comprobar y volver a sacar") {
        val d = File.createTempFile("vol", "").apply { delete(); mkdirs() }
        val src = File(d, "src/carpeta").apply { mkdirs() }
        val data = ByteArray(300_000).also { java.util.Random(7).nextBytes(it) }
        File(src, "azar.bin").writeBytes(data)
        File(src, "texto.txt").writeText("hola ".repeat(20_000))
        File(src, "vacio").writeText("")
        for (kind in listOf(Archives.Kind.ZIP, Archives.Kind.SEVEN)) for (key in listOf(null, "clave")) for (level in Archives.Level.entries) for (size in listOf(0L, 65_536L, 50_000_000L)) {
            val out = File(d, "o-$kind-$key-$level-$size").apply { mkdirs() }
            val target = File(out, "c.${kind.extension}")
            val made = Archives.create(kind, listOf(src), target, key, Watch(), level, size)
            val what = "$kind $key $level $size"
            if (size == 65_536L) check(made.size > 1 && made[0].name == "c.${kind.extension}.001" && made.all { it.length() <= size }) { "$what ${made.map { it.name }}" }
            else check(made == listOf(target)) { "$what ${made.map { it.name }}" }
            Archives.test(made[0], key, Watch())
            check(Archives.list(made[0], key).any { it.name.endsWith("azar.bin") }) { what }
            val into = File(out, "x")
            Archives.extract(made[0], into, key, Watch())
            check(File(into, "carpeta/azar.bin").readBytes().contentEquals(data) && File(into, "carpeta/texto.txt").length() == 100_000L && File(into, "carpeta/vacio").length() == 0L) { what }
            check(Archives.size(made[0], key) == 400_000L) { what }
            if (key != null) check(runCatching { Archives.test(made[0], "mala", Watch()) }.isFailure) { what }
            if (made.size > 1) {
                made[1].delete()
                check(runCatching { Archives.test(made[0], key, Watch()) }.isFailure) { "$what sin un volumen" }
                check(runCatching { Archives.family(made[0].name, out.list()!!.toList()) }.exceptionOrNull()?.message?.contains(".002") == true || made.size == 2) { what }
            }
            out.deleteRecursively()
        }
        d.deleteRecursively()
    }
    test("7z con contraseña: tampoco se ven los nombres") {
        val d = File.createTempFile("oculto", "").apply { delete(); mkdirs() }
        val src = File(d, "secreta").apply { mkdirs() }
        File(src, "nomina.txt").writeText("x".repeat(5000))
        File(src, "vacio").writeText("")
        val made = Archives.create(Archives.Kind.SEVEN, listOf(src), File(d, "o.7z"), "clave ñ", Watch()).single()
        val names = String(made.readBytes(), Charsets.UTF_16LE) + String(made.readBytes().drop(1).toByteArray(), Charsets.UTF_16LE)
        check("nomina" !in names && "secreta" !in names)
        check(runCatching { Archives.list(made, null) }.exceptionOrNull() is BadPassword)
        check(runCatching { Archives.list(made, "otra") }.exceptionOrNull() is BadPassword)
        check(runCatching { Archives.test(made, "otra", Watch()) }.exceptionOrNull() is BadPassword)
        check(Archives.list(made, "clave ñ").map { it.name }.sorted() == listOf("secreta", "secreta/nomina.txt", "secreta/vacio"))
        Archives.test(made, "clave ñ", Watch())
        File("/tmp/oculto.7z").writeBytes(made.readBytes())
        d.deleteRecursively()
    }
    test("tar.gz, tar.bz2 y tar.xz: crear, comprobar, extraer y notar si está cortado") {
        val d = File.createTempFile("tarx", "").apply { delete(); mkdirs() }
        val src = File(d, "carpeta").apply { mkdirs() }
        val data = ByteArray(200_000).also { java.util.Random(3).nextBytes(it) }
        val long = "n".repeat(150) + "ñ.bin"
        File(src, long).writeBytes(data)
        fun good(file: File) {
            Archives.test(file, null, Watch())
            check(Archives.list(file, null).any { it.name.endsWith(long) }) { file.name }
            val into = File(d, "x-${file.name}")
            Archives.extract(file, into, null, Watch())
            check(File(into, "carpeta/$long").readBytes().contentEquals(data)) { file.name }
            val cut = File(d, "cortado-${file.name}").apply { writeBytes(file.readBytes().copyOf((file.length() / 2).toInt())) }
            check(runCatching { Archives.test(cut, null, Watch()) }.isFailure) { "cortado ${file.name}" }
        }
        for (level in Archives.Level.entries) {
            val name = "c-$level.${Archives.Kind.TARGZ.extensionFor(level)}"
            good(Archives.create(Archives.Kind.TARGZ, listOf(src), File(d, name), null, Watch(), level, 1000).single())
        }
        val plain = File(d, "c-STORE.tar")
        File(d, "c.tar.bz2").also { out -> org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream(out.outputStream()).use { it.write(plain.readBytes()) }; good(out) }
        File(d, "c.tar.xz").also { out -> org.tukaani.xz.XZOutputStream(out.outputStream(), org.tukaani.xz.LZMA2Options(3)).use { it.write(plain.readBytes()) }; good(out) }
        check(Archives.canExtract("a.tar.zst") && Archives.canExtract("a.tbz2") && Archives.baseName("a.tar.xz") == "a")
        d.deleteRecursively()
    }
    test("nombres de volúmenes") {
        check(Archives.first("a.7z.003") == "a.7z.001" && Archives.first("a.part07.rar") == "a.part01.rar" && Archives.first("a.r02") == "a.rar" && Archives.first("a.z02") == "a.zip")
        check(Archives.family("a.rar", listOf("a.r01", "a.rar", "a.r00", "b.r00", "a.txt")) == listOf("a.rar", "a.r00", "a.r01"))
        check(Archives.family("a.zip", listOf("a.z01", "a.zip", "a.z02")) == listOf("a.zip", "a.z01", "a.z02"))
        check(Archives.family("x.part2.rar", listOf("x.part2.rar", "x.part1.rar")) == listOf("x.part1.rar", "x.part2.rar"))
        check(runCatching { Archives.family("a.zip.001", listOf("a.zip.001", "a.zip.003")) }.exceptionOrNull()?.message == "Falta el volumen «a.zip.002»")
        check(runCatching { Archives.family("a.part2.rar", listOf("a.part2.rar")) }.isFailure)
        check(Archives.baseName("copia.7z.001") == "copia" && Archives.baseName("copia.part1.rar") == "copia" && Archives.baseName("copia.tar.gz") == "copia")
        check(Archives.canExtract("a.zip.001") && Archives.canExtract("a.7z.002") && !Archives.canExtract("a.001") && !Archives.canExtract("a.txt.001"))
    }
    test("entrar en un comprimido y sacar solo un archivo") { d ->
        val src = File(d, "src"); File(src, "sub/hondo").mkdirs(); File(src, "sub/hondo/a.txt").writeText("aaa"); File(src, "b.txt").writeText("bbbb")
        for (kind in listOf(Archives.Kind.ZIP, Archives.Kind.SEVEN)) for (key in listOf(null, "clave")) {
            val zip = File(d, "$kind$key.${kind.extension}"); Archives.create(kind, src.listFiles()!!.toList(), zip, key, Watch())
            if (key != null) for (bad in listOf(null, "mala")) check(runCatching { Archives.list(zip, bad) }.exceptionOrNull() is BadPassword) { "$kind $bad" }
            var times = 0
            val disk = ArchiveDisk("zip-1", RemoteItem(zip.name, "movil:${zip.name}", false, 1, ""), zip, key, File(d, "work$kind$key"), Archives.list(zip, key)) { into, w -> times++; Archives.extract(zip, into, key, w) }
            check(disk.list("").map { it.name to it.isDir }.toSet() == setOf("sub" to true, "b.txt" to false)) { "${disk.list("")}" }
            check(disk.list("sub/hondo").single().let { it.path == "zip-1:sub/hondo/a.txt" && it.size == 3L })
            val out = File(d, "out$kind$key").apply { mkdirs() }
            disk.fetch("sub/hondo/a.txt", File(out, "a.txt"), Watch()); disk.fetch("b.txt", File(out, "b.txt"), Watch())
            check(File(out, "a.txt").readText() == "aaa" && File(out, "b.txt").readText() == "bbbb" && out.list()!!.size == 2 && times <= 1)
            Transfer.copy(disk, "sub", true, LocalDisk("movil", "", out), "sub", Watch()); check(File(out, "sub/hondo/a.txt").readText() == "aaa")
            check(runCatching { disk.remove("b.txt", false) }.isFailure && zip.exists())
        }
        val bare = File(d, "x.zip"); java.util.zip.ZipOutputStream(bare.outputStream()).use { z -> for (n in listOf("p/q/r.txt", "../fuera.txt")) { z.putNextEntry(java.util.zip.ZipEntry(n)); z.write(1); z.closeEntry() } }
        val disk = ArchiveDisk("z", RemoteItem("x.zip", "movil:x.zip", false, 1, ""), bare, null, d, Archives.list(bare, null)) { _, _ -> }
        check(disk.list("").map { it.name } == listOf("p") && disk.list("p").single().isDir)
    }
    test("TAR y TAR.GZ: entrar, sacar uno y extraer") { d ->
        val src = File(d, "src"); File(src, "sub/muy ñ").mkdirs(); File(src, "sub/muy ñ/${"largo".repeat(40)}.txt").writeText("aaa"); File(src, "b.txt").writeText("bb"); File(src, "b.txt").setLastModified(1_600_000_000_000)
        Runtime.getRuntime().exec(arrayOf("ln", "-s", "/etc/passwd", "$src/enlace")).waitFor()
        for ((name, how) in listOf("x.tar" to "cf", "x.tar.gz" to "czf", "X.TGZ" to "czf")) {
            val tar = File(d, name)
            check(ProcessBuilder("tar", how, tar.path, "-C", src.path, ".").start().waitFor() == 0)
            check(Archives.canExtract(name) && Archives.baseName(name).lowercase() == "x" && Archives.size(tar, null) > 0)
            var times = 0
            val disk = ArchiveDisk("zip-t", RemoteItem(name, "movil:$name", false, 1, ""), tar, null, File(d, "w$name"), Archives.list(tar, null)) { into, w -> times++; Archives.extract(tar, into, null, w) }
            check(disk.list("").map { it.name }.toSet() == setOf("sub", "b.txt")) { "${disk.list("")}" }
            val out = File(d, "o$name").apply { mkdirs() }
            disk.fetch("b.txt", File(out, "b.txt"), Watch()); check(File(out, "b.txt").readText() == "bb" && times == 1)
            Transfer.copy(disk, "sub", true, LocalDisk("movil", "", out), "sub", Watch()); check(File(out, "sub/muy ñ/${"largo".repeat(40)}.txt").readText() == "aaa" && times == 1)
            val cut = File(d, "corto$name").apply { writeBytes(tar.readBytes().copyOf(if (how == "cf") 1200 else 90)) }
            check(runCatching { Archives.extract(cut, File(d, "c$name"), null, Watch()) }.exceptionOrNull() is java.io.IOException)
        }
        check(ProcessBuilder("tar", "cPf", "$d/malo.tar", "-C", src.path, "--transform=s,b.txt,../../fuera.txt,", "b.txt").start().waitFor() == 0)
        check(Archives.extract(File(d, "malo.tar"), File(d, "m"), null, Watch()).single().endsWith(Archives.BAD_NAME) && File(d, "m").list()!!.isEmpty())
        check(!Archives.canExtract("a.gz") && !Archives.canExtract(".tar") && Archives.baseName("a.b.zip") == "a.b")
    }
    test("pausar: se para y sigue") { _ ->
        val w = Watch(); w.paused = true; var done = false
        val t = kotlin.concurrent.thread { w.step(1); done = true }
        Thread.sleep(300); check(!done && w.waiting); w.paused = false; t.join(2000); check(done && !w.waiting)
        w.paused = true; val u = kotlin.concurrent.thread { check(runCatching { w.step(1) }.exceptionOrNull() is Cancelled) }; Thread.sleep(150); w.cancel(); u.join(2000); check(!u.isAlive)
    }
    test("restos de una copia cortada: se quitan al volver, y solo ellos") { d ->
        val notes = File(d, "notas"); Parts.open(notes)
        val part = Parts.make(d).apply { writeText("a medias") }; val mine = File(d, "mio.txt").apply { writeText("mío") }
        File(notes, "raro").writeText(mine.path)
        Parts.open(notes)
        for (i in 1..50) if (part.exists()) Thread.sleep(20)
        check(!part.exists() && mine.readText() == "mío")
        LocalDisk.copyFile(mine, File(d, "copia.txt"), Watch()); check(notes.list()!!.none { it.startsWith(LocalDisk.PART) })
    }
    test("traspasos: de ida y vuelta queda igual") { d ->
        val disk = LocalDisk("movil", "", File(d, "m").apply { mkdirs() }); val cloud = Cloud(); val before = sample(disk.root).tree()
        Transfer.copy(disk, "año ñ", true, cloud, "Trabajo", Watch()); Transfer.copy(cloud, "Trabajo", true, disk, "vuelta", Watch())
        check(File(disk.root, "vuelta").tree() == before)
    }
    test("traspasos: un corte en cualquier paso no deja restos ni toca el origen") { d ->
        for (up in listOf(true, false)) for (at in 0..40) {
            val disk = LocalDisk("movil", "", File(d, "$up$at").apply { mkdirs() }); val cloud = Cloud(); val before = sample(disk.root).tree()
            if (up) cloud.left = at else { Transfer.copy(disk, "año ñ", true, cloud, "T", Watch()); cloud.left = at }
            val failed = fails { if (up) Transfer.copy(disk, "año ñ", true, cloud, "T", Watch()) else Transfer.copy(cloud, "T", true, disk, "v", Watch()) } != null
            check(File(disk.root, "año ñ").tree() == before)
            if (failed && up) check(cloud.files.isEmpty() && cloud.folders.size == 1) { "restos en $at" }
            if (failed && !up) check(!File(disk.root, "v").exists()) { "restos en $at" }
            if (!failed) break; check(at < 40)
        }
        val disk = LocalDisk("movil", "", d); val w = Watch().apply { cancel() }; File(d, "z").writeText("z")
        check(fails { disk.duplicate("z", false, "y", w) } is Cancelled && !File(d, "y").exists() && disk.list("").none { it.name.startsWith(LocalDisk.PART) })
    }
    for (kind in listOf(Archives.Kind.ZIP, Archives.Kind.SEVEN)) for (password in listOf(null, "cl@ve ñ")) test("${kind.extension} con contraseña=${password != null}") { d ->
        val s = sample(d); val one = File(d, "suelto.md").apply { writeText("uno") }; val z = File(d, "x.${kind.extension}")
        Archives.create(kind, listOf(s, one), z, password, Watch())
        val out = File(d, "out"); Archives.extract(z, out, password, Watch())
        check(File(out, "año ñ").tree() == s.tree() && File(out, "suelto.md").readText() == "uno")
        check(File(out, "año ñ/a.txt").lastModified() / 2000 == 800_000_000L)
        if (password != null) {
            check(fails { Archives.extract(z, File(d, "o2"), null, Watch()) } is BadPassword) { "sin contraseña" }
            check(fails { Archives.extract(z, File(d, "o3"), "mala", Watch()) } is BadPassword) { "contraseña mala" }
            check(!String(z.readBytes(), Charsets.ISO_8859_1).contains("hola"))
        }
        val w = Watch().apply { cancel() }; val c = File(d, "c.${kind.extension}")
        check(fails { Archives.create(kind, listOf(s), c, null, w) } is Cancelled && !c.exists())
        z.writeBytes(z.readBytes().copyOf(z.length().toInt() / 2)); check(fails { Archives.extract(z, File(d, "o4"), password, Watch()) } is IOException)
    }
    test("un comprimido no puede escribir fuera de su carpeta") { d ->
        for (n in listOf("../mal.txt", "a/../../mal.txt", "/etc/mal", "..\\mal")) {
            val z = File(d, "m.zip"); java.util.zip.ZipOutputStream(z.outputStream()).use { it.putNextEntry(java.util.zip.ZipEntry(n)); it.write(1); it.closeEntry() }
            check(Archives.extract(z, File(d, "in/x"), null, Watch()).single().endsWith(Archives.BAD_NAME)) { n }
        }
        check(d.walk().none { it.name.contains("mal") }); check(Archives.inside(d, "a:b/c?.txt").path.endsWith("a_b/c_.txt"))
    }
    test("comprimidos con enlaces, repetidos y rutas peligrosas: sale el resto y se dice qué falta") { d ->
        fun left(z: File, out: File) = Archives.extract(z, out, null, Watch()).also { told ->
            // Lo que se dice antes de extraer es lo mismo que pasa al extraer.
            check(Archives.leftOf(Archives.list(z, null), z.name) == told) { "$told" }
            check(ArchiveDisk("z", RemoteItem(z.name, "movil:${z.name}", false, 1, ""), z, null, d, Archives.list(z, null)) { _, _ -> }.left == told)
        }
        val py = File(d, "hacer.py").apply { writeText("""
import zipfile, tarfile, io, sys, warnings
warnings.simplefilter("ignore")
d = sys.argv[1]
with zipfile.ZipFile(d + "/x.zip", "w") as z:
    z.writestr("bien.txt", "bien"); z.writestr("../fuera.txt", "no"); z.writestr("Dos.txt", "uno"); z.writestr("dos.txt", "otro")
    l = zipfile.ZipInfo("enlace"); l.create_system = 3; l.external_attr = 0o120777 << 16; z.writestr(l, "/etc/passwd")
    z.writestr("carpeta/último.txt", "fin")
with tarfile.open(d + "/x.tar.gz", "w:gz") as t:
    def add(n, c=b"", k=tarfile.REGTYPE, to=""):
        i = tarfile.TarInfo(n); i.type = k; i.linkname = to; i.size = len(c); t.addfile(i, io.BytesIO(c))
    add("a.txt", b"viejo"); add("a.txt", b"nuevo"); add("A.txt", b"otro"); add("duro.txt", k=tarfile.LNKTYPE, to="a.txt")
    add("blando", k=tarfile.SYMTYPE, to="/etc/passwd"); add("roto", k=tarfile.LNKTYPE, to="no-esta"); add("tubo", k=tarfile.FIFOTYPE); add("fin.txt", b"fin")
""") }
        check(ProcessBuilder("python3", py.path, d.path).redirectErrorStream(true).start().let { p -> p.inputStream.readBytes().let { o -> (p.waitFor() == 0).also { if (!it) println(String(o)) } } })
        val zip = left(File(d, "x.zip"), File(d, "oz"))
        check(zip == listOf("../fuera.txt: ${Archives.BAD_NAME}", "dos.txt: ${Archives.TWICE}", "enlace: ${Archives.LINK}")) { "$zip" }
        check(File(d, "oz").walk().filter { it.isFile }.map { it.name }.toSet() == setOf("bien.txt", "Dos.txt", "último.txt") && File(d, "oz/Dos.txt").readText() == "uno")
        val tar = left(File(d, "x.tar.gz"), File(d, "ot"))
        check(tar == listOf("A.txt: ${Archives.TWICE}", "blando: ${Archives.LINK}", "roto: ${Archives.LINK}", "tubo: ${Archives.SPECIAL}")) { "$tar" }
        check(File(d, "ot/a.txt").readText() == "nuevo" && File(d, "ot/duro.txt").readText() == "nuevo" && File(d, "ot/fin.txt").readText() == "fin")
        check("2 elementos" in Archives.tellLeft("x", tar.take(2)) && "un elemento" in Archives.tellLeft("x", tar.take(1)))
    }
    test("cambiar nombres: si la app se cierra a mitad, no se pierde nada de vista") { d ->
        val root = File(d, "m").apply { mkdirs() }; val notes = File(d, "notas"); Parts.open(notes)
        val disk = LocalDisk("movil", "", root)
        fun put(vararg names: String) { root.listFiles()!!.forEach { it.delete() }; names.forEach { File(root, it).writeText(it) } }
        fun plan(vararg to: Pair<String, String>) = Rename.steps(to.map { (a, b) -> Rename.Line(RemoteItem(a, "movil:$a", false, 1, ""), b, null) }) { Parts.step(it.name) }
        // Un intercambio cortado detrás de cada paso.
        for (cut in 0..3) {
            put("a.txt", "b.txt")
            plan("a.txt" to "b.txt", "b.txt" to "a.txt").take(cut).forEach { (_, from, to) -> disk.move(Paths.raw(from), false, Paths.raw(to)) }
            check(disk.list("").size == 2) { "a la vista en $cut" }
            Parts.open(notes)
            check(disk.list("").map { File(root, it.name).readText() }.toSet() == setOf("a.txt", "b.txt"))
            if (cut <= 2) check(File(root, "a.txt").readText() == "a.txt") { "$cut: ${root.list()!!.toList()}" }
        }
        put("a.txt", "b.txt"); plan("a.txt" to "b.txt", "b.txt" to "a.txt").forEach { (_, from, to) -> disk.move(Paths.raw(from), false, Paths.raw(to)) }
        check(File(root, "a.txt").readText() == "b.txt" && File(root, "b.txt").readText() == "a.txt" && notes.list()!!.isEmpty())
        put("foto.jpg"); disk.move("foto.jpg", false, "FOTO.jpg"); check(root.list()!!.toList() == listOf("FOTO.jpg") && notes.list()!!.isEmpty())
        check(Parts.step("😀".repeat(80)).let { it.startsWith(Parts.STEP) && !it[Parts.STEP.length + 9].isLowSurrogate() })
    }
    test("agrupar por la fecha de la foto") {
        val u = java.time.ZoneId.of("UTC"); val today = java.time.LocalDate.parse("2026-12-10")
        fun item(n: String, t: String) = RemoteItem(n, "movil:$n", false, 1, t)
        val list = listOf(item("vieja.jpg", "2026-12-10T10:00:00Z"), item("doc.pdf", "2026-12-09T10:00:00Z"), item("nueva.jpg", "2026-12-10T09:00:00Z"))
        val taken = mapOf("vieja.jpg" to java.time.Instant.parse("2024-07-01T10:00:00Z").toEpochMilli())
        val time = { i: RemoteItem -> taken[i.name] ?: i.time }
        val sorted = Days.order(list, Sort.DATE, false, true, true, emptyList(), today, u, time = time)
        check(sorted.map { it.name } == listOf("nueva.jpg", "doc.pdf", "vieja.jpg")) { "${sorted.map { it.name }}" }
        check(Days.split(sorted, true, today, u, time).map { it.first } == listOf("Hoy", "Ayer", "Julio de 2024"))
    }
    test("de un servidor a otro, con cortes en cada paso") { d ->
        fun full() = Cloud().apply { folders += listOf("T", "T/s"); files["T/a"] = "1".toByteArray(); files["T/s/b"] = "22".toByteArray() }
        Transfer.temp = d
        val copied = ArrayList<String>(); val to = Cloud()
        Transfer.copy(full(), "T", true, to, "Z", Watch()) { copied += it }
        check(to.files.mapValues { String(it.value) } == mapOf("Z/a" to "1", "Z/s/b" to "22") && copied.sorted() == listOf("T/a", "T/s/b"))
        for (at in 0..20) for (up in listOf(true, false)) {
            val from = full(); val target = Cloud(); (if (up) target else from).left = at
            val done = ArrayList<String>()
            val failed = fails { Transfer.copy(from, "T", true, target, "Z", Watch()) { done += it } } != null
            check(from.files.size == 2)
            if (failed) check(target.files.isEmpty() && target.folders.size == 1) else check(target.files.size == 2 && done.size == 2)
        }
        check(d.listFiles()!!.isEmpty()) { "quedan temporales" }
    }
    test("crear: rutas, carpetas y contenido según la extensión") { d ->
        val disk = LocalDisk("movil", "Móvil", d); val temp = File(d, "t")
        fun new(s: String, at: String = "") = Create.run(disk, at, s, temp)
        val m = new("uno/dos/tres.md")
        check(m.first == "uno" && m.target == "uno/dos/tres.md" && !m.isDir && File(d, m.target).length() == 0L)
        check(new("UNO/dos/x/").let { it.first == "uno/dos/x" && it.isDir } && File(d, "uno/dos/x").isDirectory)
        check(new("a.json", "uno").target == "uno/a.json" && File(d, "uno/a.json").readText().trim() == "{}")
        check(new("solo").let { !it.isDir && File(d, "solo").isFile }); new(" b\\\\ c.txt ".replace("\\\\", "\\")); check(File(d, "b/c.txt").isFile)
        for (bad in listOf("", " ", "/", "/a", "a//b", "../x", "a/../b", "uno/", "UNO/dos/tres.md", "solo/x.txt", "viejo.doc", "a:b", "x/")) if (bad != "x/") check(fails { new(bad) } != null) { bad }
        new("p.html"); check("<title>p</title>" in File(d, "p.html").readText())
        check(!temp.exists() && d.walk().none { it.name.startsWith(LocalDisk.PART) })
        check(Create.describe("uno/dos/acta.docx") == "uno / dos / Documento de Word «acta.docx»" && Create.describe("x/") == "Carpeta «x»")
        System.getenv("MUESTRAS")?.let { out -> for (e in listOf("docx", "xlsx", "pptx", "html")) File(out, "nuevo.$e").writeBytes(Create.content("nuevo.$e")) }
        val cloud = Cloud().apply { folders += "T" }; cloud.left = 2
        check(fails { Create.run(cloud, "T", "a/b/c.md", temp) } != null && cloud.folders == sortedSetOf("", "T")) { "si falla, no deja carpetas a medias" }
        cloud.left = 99; check(Create.run(cloud, "T", "a/b/c.md", temp).first == "T/a" && "T/a/b/c.md" in cloud.files)
    }
    test("renombrado masivo") {
        val now = LocalDateTime.of(2026, 12, 25, 10, 0)
        fun items(vararg n: String) = n.map { RemoteItem(it, "movil:F/$it", false, 1, "2026-01-02T12:00:00Z") }
        fun step(d: Rename.Do, with: Rename.Step.() -> Rename.Step = { this }) = Rename.Step(d).with()
        fun names(steps: List<Rename.Step>, vararg n: String, o: Rename.Options = Rename.Options()) = Rename.plan(items(*n), steps, { emptySet() }, o, now).map { it.name }
        fun names(one: Rename.Step, vararg n: String) = names(listOf(one), *n)
        val replace = Rename.Do.REPLACE
        check(names(step(replace) { copy(find = "img_", replace = "Foto $1 ") }, "IMG_1.JPG") == listOf("Foto \$1 1.JPG"))
        check(names(step(replace) { copy(find = "img_", replace = "x", exact = true) }, "IMG_1.JPG") == listOf("IMG_1.JPG"))
        check(names(step(replace) { copy(find = "(\\d+)-(\\d+)", replace = "$2-$1", regex = true) }, "12-34 a.txt") == listOf("34-12 a.txt"))
        check(names(step(Rename.Do.TEMPLATE) { copy(text = "{carpeta} {n:03} {modificado} {fecha:DD-MM-AA}", start = 9) }, "a.txt", "b") == listOf("F 009 2026-01-02 25-12-26.txt", "F 010 2026-01-02 25-12-26"))
        check(names(step(Rename.Do.TEMPLATE) { copy(text = "{nombre}.{ext}.bak", part = Rename.Part.BOTH) }, "a.txt") == listOf("a.txt.bak"))
        val cases = listOf(step(Rename.Do.CASE) { copy(case = Rename.Case.FIRST) }, step(Rename.Do.CASE) { copy(part = Rename.Part.EXTENSION) })
        check(names(cases, "ÁRBOL GRANDE.PDF") == listOf("Árbol grande.pdf"))
        check(names(step(Rename.Do.CASE) { copy(case = Rename.Case.WORDS) }, "el ÁRBOL d'oro_viejo.txt") == listOf("El Árbol D'oro_Viejo.txt"))
        // Los pasos van en orden, y uno desactivado no hace nada.
        val chain = listOf(step(replace) { copy(find = "a", replace = "b") }, step(replace) { copy(find = "b", replace = "c") })
        check(names(chain, "a.txt") == listOf("c.txt"))
        check(names(listOf(chain[0], chain[1].copy(on = false)), "a.txt") == listOf("b.txt"))
        // Numeración: delante, en su lugar, de 5 en 5, por fecha al revés y sin contar los desmarcados.
        check(names(step(Rename.Do.NUMBER) { copy(place = Rename.Place.BEFORE, digits = 2, gap = "_") }, "a.txt", "b.txt") == listOf("01_a.txt", "02_b.txt"))
        val number = listOf(step(Rename.Do.NUMBER) { copy(place = Rename.Place.INSTEAD, start = 10, by = 5) })
        check(names(number, "a.txt", "b.txt", "c.txt", o = Rename.Options(skip = setOf("movil:F/b.txt"))) == listOf("10.txt", "b.txt", "15.txt"))
        check(names(number, "a.txt", "b.txt", o = Rename.Options(order = Rename.Order.NAME, reverse = true)) == listOf("15.txt", "10.txt"))
        check(names(number, "a.txt", "b.txt", o = Rename.Options(typed = mapOf("movil:F/a.txt" to "mío.md"))) == listOf("mío.md", "15.txt"))
        val two = listOf(RemoteItem("a", "movil:F/x/a", false, 1, ""), RemoteItem("b", "movil:F/y/b", false, 1, ""))
        check(Rename.plan(two, listOf(number[0].copy(perFolder = true)), { emptySet() }).map { it.name } == listOf("10", "10"))
        // Fecha de la foto: si no la hay, se dice y no se cambia.
        val photo = step(Rename.Do.DATE) { copy(source = Rename.Source.PHOTO, place = Rename.Place.BEFORE, format = "AAAA-MM-DD hh.mm") }
        val taken = Rename.Options(photos = mapOf("movil:F/a.jpg" to LocalDateTime.of(2025, 3, 4, 17, 5)))
        check(names(listOf(photo), "a.jpg", o = taken) == listOf("2025-03-04 17.05 a.jpg"))
        check(Rename.plan(items("b.jpg"), listOf(photo), { emptySet() }).single().problem == "Sin fecha de foto")
        check(Rename.plan(items("a.txt"), listOf(step(replace) { copy(find = "(", regex = true) }), { emptySet() }).single().problem != null)
        fun all(text: String) = listOf(step(Rename.Do.TEMPLATE) { copy(text = text) })
        check(Rename.plan(items("a.txt", "b.txt"), all("x"), { emptySet() }).all { it.problem == "Se repite" })
        check(Rename.plan(items("a.txt"), all("X"), { setOf("x.txt") }).single().problem == "Ya existe")
        check(Rename.plan(items("a.txt"), all("a/b"), { emptySet() }).single().problem != null)
        // Lo guardado vuelve igual.
        val saved = listOf(photo, number[0].copy(perFolder = true, on = false), step(Rename.Do.REMOVE) { copy(at = 3, count = 2, fromEnd = true) })
        check(saved.map { Rename.Step.from(it.toMap()) } == saved)
    }
    test("renombrado masivo: insertar y quitar por posición") {
        fun one(n: String, vararg s: Rename.Step) = Rename.plan(listOf(RemoteItem(n, "movil:F/$n", false, 1, "")), s.toList(), { emptySet() }).single().name
        fun ins(text: String, at: Int, end: Boolean = false) = Rename.Step(Rename.Do.INSERT, text = text, at = at, fromEnd = end)
        fun cut(at: Int, count: Int? = null, end: Boolean = false) = Rename.Step(Rename.Do.REMOVE, at = at, count = count, fromEnd = end)
        check(one("abc.txt", ins("X-", 1)) == "X-abc.txt")
        check(one("abcd.txt", ins("-", 3)) == "ab-cd.txt")
        check(one("abc.txt", ins("!", 99)) == "abc!.txt")
        check(one("abc.txt", ins("_{n:02}", 1, true)) == "abc_01.txt")
        check(one("abc.txt", ins("-", 2, true)) == "ab-c.txt")
        check(one("abcd.txt", cut(1, 2)) == "cd.txt")
        check(one("abcd.txt", cut(3)) == "ab.txt")
        check(one("abcd.txt", cut(1, 2, true)) == "ab.txt")
        check(one("abcd.txt", cut(2, 1, true)) == "abd.txt")
        check(one("abc.txt", cut(9, 3)) == "abc.txt")
        check(one("😀bc.txt", cut(1, 1), ins("Z", 2)) == "bZc.txt")
        check(one("a.txt", cut(1)) == "txt" || one("a.txt", cut(1)) == ".txt")
    }
    test("propiedades: totales, sumas y datos de documentos") {
        val tree = mapOf("movil:a" to listOf(RemoteItem("b", "movil:a/b", true, -1, ""), RemoteItem("x.jpg", "movil:a/x.jpg", false, 10, "2026-01-01T00:00:00Z")),
            "movil:a/b" to listOf(RemoteItem("y.txt", "movil:a/b/y.txt", false, 5, "2026-02-01T00:00:00Z")))
        val t = FileFacts.total(listOf(RemoteItem("a", "movil:a", true, -1, "")), { tree.getValue(it) }, Watch())
        check(t.files == 2 && t.folders == 2 && t.bytes == 15L && t.unread == 0 && t.newest?.name == "y.txt")
        check(FileFacts.total(listOf(RemoteItem("z", "movil:z", true, -1, "")), { tree.getValue(it) }, Watch()).unread == 1)
        val file = File.createTempFile("suma", null).apply { writeText("abc"); deleteOnExit() }
        val sums = FileFacts.sums(file, Watch())
        check(sums["MD5"] == "900150983cd24fb0d6963f7d28e17f72" && sums["SHA-256"] == "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
        check(FileFacts.matching(sums, "  900150983CD24FB0D6963F7D28E17F72  abc.txt") == "MD5" && FileFacts.matching(sums, "00") == null)
        check(FileFacts.date("2025:03:04 17:05:09") == LocalDateTime.of(2025, 3, 4, 17, 5, 9) && FileFacts.date("0000:00:00 00:00:00") == null)
    }
    test("vista previa: tablas, JSON y colores") {
        check(Viewers.separator("a;b;c\n1,5;2;3") == ';' && Viewers.separator("a\tb\n") == '\t' && Viewers.separator("\"a;b\",c") == ',')
        check(Viewers.rows("a,\"b, \"\"c\"\"\nd\",e\r\n1,,3\n") == listOf(listOf("a", "b, \"c\"\nd", "e"), listOf("1", "", "3")))
        check("<td>&lt;x&gt;</td>" in Viewers.table("a;b\n<x>;2", false))
        check(Viewers.pretty("{\"a\":[1,{}],\"b\":\"x,{y\"}") == "{\n  \"a\": [\n    1,\n    {}\n  ],\n  \"b\": \"x,{y\"\n}")
        check(Viewers.pretty("{\"a\":1") == null && Viewers.pretty("[1}") == null && Viewers.pretty("hola") == null)
        val code = Viewers.highlight("val a = \"<x> // no\" // sí 12", "kt")
        check("<span class=\"hk\">val</span>" in code && "<span class=\"hs\">&quot;&lt;x&gt; // no&quot;</span>" in code && "<span class=\"hc\">// sí 12</span>" in code) { code }
        check("class=\"hc\"" !in Viewers.highlight("a = 'http://x'", "js"))
        check("don't <b>" !in Viewers.highlight("<p>don't <b id=\"1\">x</b></p>", "html"))
        for (ext in listOf("kt", "xml", "bat", "tex", "sql", "py", "css")) {
            val source = "a \"b\" /* c */ # d -- e <!-- f --> % g\n:: h 1.5"
            val plain = Viewers.highlight(source, ext).replace(Regex("<[^>]*>"), "")
            check(plain == Markdown.escape(source)) { "$ext no cambia lo escrito" }
        }
    }
    test("vista previa: LibreOffice, RTF y EPUB") {
        fun zip(vararg parts: Pair<String, String>) = File.createTempFile("doc", ".zip").apply {
            deleteOnExit()
            java.util.zip.ZipOutputStream(outputStream()).use { out -> for ((name, text) in parts) { out.putNextEntry(java.util.zip.ZipEntry(name)); out.write(text.toByteArray()); out.closeEntry() } }
        }
        val content = "<office:document-content xmlns:office=\"o\" xmlns:text=\"t\" xmlns:table=\"b\"><office:body><office:text><text:h text:outline-level=\"2\">Uno</text:h><text:p>a &lt; b</text:p>" +
            "<table:table><table:table-row><table:table-cell><text:p>x</text:p></table:table-cell><table:table-cell table:number-columns-repeated=\"2\"/><table:table-cell><text:p>y</text:p></table:table-cell><table:table-cell table:number-columns-repeated=\"16000\"/></table:table-row></table:table></office:text></office:body></office:document-content>"
        val odt = Viewers.openDocument(zip("content.xml" to content))
        check("<h2>Uno</h2>" in odt && "a &lt; b" in odt && "<td><p>x</p></td><td></td><td></td><td><p>y</p></td></tr>" in odt) { odt }
        val rtf = Viewers.rtf("{\\rtf1\\ansi{\\fonttbl{\\f0 Arial;}}\\f0 Hola \\b negrita\\b0\\par a\\'f1o \\u8364? <fin>}")
        check("Arial" !in rtf && "<b>negrita</b>" in rtf && "año €" in rtf && "&lt;fin&gt;" in rtf && "</p><p>" in rtf) { rtf }
        val epub = Viewers.epub(zip(
            "META-INF/container.xml" to "<container><rootfiles><rootfile full-path=\"OPS/libro.opf\"/></rootfiles></container>",
            "OPS/libro.opf" to "<package><manifest><item id=\"b\" href=\"dos.xhtml\"/><item id=\"a\" href=\"uno.xhtml\"/></manifest><spine><itemref idref=\"a\"/><itemref idref=\"b\"/></spine></package>",
            "OPS/uno.xhtml" to "<html><body class=\"x\"><h1 onclick=\"a()\">Primero</h1><script>mal()</script><a href=\"http://x\">enlace</a></body></html>",
            "OPS/dos.xhtml" to "<html><body><p>Segundo</p><iframe src=\"file:///x\"></iframe></body></html>",
        ))
        check(epub.indexOf("Primero") < epub.indexOf("Segundo") && "<h1>Primero</h1>" in epub && "mal()" !in epub && "iframe" !in epub && "http" !in epub && "enlace" in epub) { epub }
    }
    test("renombrado masivo: una carpeta y lo que tiene dentro") {
        val lines = listOf(Rename.Line(RemoteItem("d", "movil:d", true, -1, ""), "e", null), Rename.Line(RemoteItem("a", "movil:d/a", false, 1, ""), "b", null))
        check(Rename.steps(lines) { "t" }.map { it.second to it.third } == listOf("movil:d/a" to "movil:d/b", "movil:d" to "movil:e"))
    }
    test("renombrado masivo: cadenas e intercambios sin pisar nada") {
        val rnd = Random(7)
        repeat(300) {
            val names = (1..6).map { "$it.txt" }; val target = names.shuffled(rnd).toMutableList().also { l -> if (rnd.nextBoolean()) l[0] = "nuevo.txt" }.distinct()
            val pairs = names.zip(target); val disk = names.associateWith { it }.toMutableMap(); var t = 0
            val lines = pairs.map { (a, b) -> Rename.Line(RemoteItem(a, "movil:$a", false, 1, ""), b, null) }
            val untouched = names - pairs.map { it.first }.toSet()
            if (untouched.any { it in target }) return@repeat
            for ((_, from, to) in Rename.steps(lines) { "tmp${t++}" }) { check(Paths.name(to) !in disk) { "pisa $to" }; disk[Paths.name(to)] = disk.remove(Paths.name(from))!! }
            pairs.forEach { (a, b) -> check(disk[b] == a) }
        }
    }
}
