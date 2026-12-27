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
