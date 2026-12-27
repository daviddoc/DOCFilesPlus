package es.doc.docfilesplus

import android.app.Activity
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.UUID
import kotlin.concurrent.thread

/**
 * Actualizaciones. Cada versión tiene su release en GitHub, con el APK y un manifiesto. Aquí se mira cuál es la
 * última, se avisa y, solo si se pide, se descarga el APK, se comprueba y se abre el instalador de Android.
 * Todo su estado se toca solo en el hilo principal.
 */
object Update {
    class Found(val version: String, val file: String, val url: String, val size: Long, val sha256: String, val date: String, val notes: String)

    enum class State { NONE, FOUND, LOADING, READY }

    var state = State.NONE
        private set
    var found: Found? = null
        private set

    /** Lo que se enseña al lado del aviso: el avance o por qué no se ha podido. */
    var note = ""
        private set

    /** Al terminar la descarga se abre el instalador una vez, cuando la pantalla esté delante. */
    var opens = false
        private set

    val listeners = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()

    private const val EVERY_MS = 5 * 60 * 1000L
    private val main = Handler(Looper.getMainLooper())
    private var checked = 0L
    private var checking = false
    private var apk: File? = null
    private var download = 0L

    /** Cambia al empezar y al cancelar: lo que llegue de una descarga anterior ya no cuenta. */
    private var turn = 0

    private fun store(context: Context) = context.applicationContext.getSharedPreferences("actualizar", Context.MODE_PRIVATE)
    /** Donde espera el APK comprobado. */
    private fun ready(context: Context) = File(context.cacheDir, "${WorkProvider.SHARE}/actualizacion")
    private fun changed() = listeners.forEach { it() }

    /** «1.3.0 · compilación 3 · d37286a» o «1.3.0 · compilación local». */
    fun version(context: Context): String = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

    fun number(context: Context) = version(context).substringBefore(' ')

    /** Una compilación local no se actualiza nunca. */
    private fun isLocal(context: Context) = "local" in version(context)

    /** Al abrir la app. Si no hay red o GitHub no contesta, no se dice nada. */
    fun check(context: Context) {
        val now = SystemClock.elapsedRealtime()
        if (checked == 0L) context.applicationContext.let { app ->
            // El APK de la última actualización, que ya no hace falta.
            val old = ready(app)
            if (state == State.NONE) thread { old.deleteRecursively() }
        }
        if (checking || state == State.LOADING || state == State.READY || checked != 0L && now - checked < EVERY_MS) return
        look(context) { next, _ -> if (next != null && next.version != store(context).getString("oculta", null)) offer(next) }
    }

    /** A mano. [answer] recibe lo que hay que decir, o null si hay una nueva. */
    fun search(context: Context, answer: (String?) -> Unit) {
        if (state == State.LOADING || state == State.READY) return answer(null)
        look(context) { next, problem ->
            if (next != null) offer(next)
            answer(if (next != null) null else problem ?: "Tienes la última versión (${number(context)}).")
        }
    }

    private fun look(context: Context, done: (Found?, String?) -> Unit) {
        val app = context.applicationContext
        if (isLocal(app)) return done(null, "Es una compilación local y no se actualiza.")
        checking = true
        checked = SystemClock.elapsedRealtime()
        thread(name = "actualizar") {
            val result = runCatching { read(app) }
            main.post {
                checking = false
                done(result.getOrNull(), result.exceptionOrNull()?.let { "No se ha podido comprobar. ${it.message.takeIf { _ -> it is Wrong } ?: "Mira si hay conexión."}" })
            }
        }
    }

    private fun offer(next: Found) {
        if (state == State.LOADING || state == State.READY) return
        found = next
        state = State.FOUND
        note = ""
        changed()
    }

    /** No vuelve a avisar de esta versión. Si se estaba descargando, se corta. */
    fun hide(context: Context) {
        found?.let { store(context).edit().putString("oculta", it.version).apply() }
        if (state == State.LOADING) {
            val id = download
            if (id != 0L) context.getSystemService(DownloadManager::class.java).remove(id)
        }
        reset(State.NONE, "")
        found = null
        changed()
    }

    private fun reset(next: State, why: String) {
        state = next
        note = why
        opens = false
        download = 0
        turn++
        apk?.parentFile?.deleteRecursively()
        apk = null
    }

    /** GitHub ha contestado, pero con algo que no vale. Su mensaje se puede enseñar. */
    private class Wrong(message: String) : IOException(message)

    private fun load(url: String, limit: Int): String? {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 15_000
        connection.useCaches = false
        connection.setRequestProperty("User-Agent", "DOCFilesPlus-Android")
        try {
            if (connection.responseCode == 404) return null
            if (connection.responseCode != 200) throw Wrong("GitHub ha respondido ${connection.responseCode}.")
            val out = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    if (out.size() > limit) throw Wrong("La respuesta de GitHub es demasiado grande.")
                }
            }
            return out.toString("UTF-8")
        } finally {
            connection.disconnect()
        }
    }

    /** La versión nueva, o null si no la hay. */
    private fun read(context: Context): Found? {
        val base = context.getString(R.string.update_files)
        val o = JSONObject(load(context.getString(R.string.update_api), 512 * 1024) ?: return null)
        val assets = o.getJSONArray("assets").let { list ->
            (0 until list.length()).map(list::getJSONObject).associate { it.getString("name") to Releases.Asset(it.getString("browser_download_url"), it.getLong("size")) }
        }
        val release = Releases.Release(o.getString("tag_name"), o.getBoolean("draft"), o.getBoolean("prerelease"), assets)
        if (!Releases.isNewer(release, number(context))) return null
        val card = assets[Releases.MANIFEST]?.url ?: throw Wrong("La versión publicada no tiene archivos para Android.")
        if (!Releases.isOwn(card, base, release.tag)) throw Wrong("La dirección de descarga no es la de siempre.")
        val m = JSONObject(load(card, 64 * 1024) ?: throw Wrong("Falta el manifiesto de la versión publicada."))
        val manifest = Releases.Manifest(
            m.getString("version"), m.getString("tag"), m.getString("plataforma"), m.getString("arquitectura"),
            m.getString("archivo"), m.getLong("tamano"), m.getString("sha256").lowercase(), m.getLong("version_code"),
        )
        val code = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
        Releases.problem(release, manifest, base, code)?.let { throw Wrong("$it.") }
        return Found(manifest.version, manifest.file, assets.getValue(manifest.file).url, manifest.size, manifest.sha256,
            o.optString("published_at"), o.optString("body").take(8000))
    }

    /** Todas las versiones o, si hay una nueva, la suya. */
    fun openInBrowser(activity: Activity) = try {
        activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PAGE + (found?.let { "/tag/v${it.version}" } ?: ""))))
    } catch (e: ActivityNotFoundException) {
        android.widget.Toast.makeText(activity, "No hay ningún navegador", android.widget.Toast.LENGTH_LONG).show()
    }

    /** La primera vez Android pide permitir que la app instale otras: se abre esa pantalla y hay que volver a pulsar. */
    fun download(activity: Activity) {
        val next = found
        if (state != State.FOUND || next == null) return
        if (!activity.packageManager.canRequestPackageInstalls()) {
            note = "Permite que DOCFiles+ instale apps y vuelve a pulsar «Descargar»"
            changed()
            activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
            return
        }
        val app = activity.applicationContext
        val mine = ++turn
        state = State.LOADING
        note = "Conectando…"
        changed()
        thread(name = "actualizar") {
            val result = runCatching { fetch(app, next, mine) }
            main.post {
                if (turn != mine) {
                    // Se ha cancelado mientras tanto.
                    result.getOrNull()?.parentFile?.deleteRecursively()
                    return@post
                }
                result.onSuccess { file ->
                    apk = file
                    state = State.READY
                    note = ""
                    opens = true
                }.onFailure { reset(State.FOUND, it.message ?: "No se ha podido descargar") }
                changed()
            }
        }
    }

    /** Descarga el APK en la carpeta propia de la app y devuelve una copia ya comprobada, a la que no llega ninguna otra. */
    private fun fetch(app: Context, next: Found, mine: Int): File {
        val manager = app.getSystemService(DownloadManager::class.java)
        val folder = app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: throw IOException("El almacenamiento no está disponible")
        folder.listFiles { file -> file.name.startsWith("DOCFilesPlus-") }?.forEach { it.delete() }
        val name = "DOCFilesPlus-${next.version}-${System.nanoTime()}.apk"
        val id = manager.enqueue(
            DownloadManager.Request(Uri.parse(next.url))
                .setTitle("DOCFiles+ ${next.version}")
                .setMimeType(MIME)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                .setDestinationInExternalFilesDir(app, Environment.DIRECTORY_DOWNLOADS, name),
        )
        main.post { if (turn == mine) download = id else manager.remove(id) }
        try {
            follow(manager, id, next, mine)
            say(mine, "Comprobando…")
            return verified(app, File(folder, name), next)
        } finally {
            // Quita también el archivo descargado: lo que se instala es la copia.
            manager.remove(id)
        }
    }

    private fun say(mine: Int, text: String) = main.post {
        if (turn == mine && note != text) {
            note = text
            changed()
        }
    }

    private fun follow(manager: DownloadManager, id: Long, next: Found, mine: Int) {
        while (true) {
            Thread.sleep(400)
            manager.query(DownloadManager.Query().setFilterById(id)).use { c ->
                if (c == null || !c.moveToFirst()) throw IOException("La descarga se ha cancelado")
                when (c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))) {
                    DownloadManager.STATUS_SUCCESSFUL -> return
                    DownloadManager.STATUS_FAILED -> throw IOException("No se ha podido descargar. Inténtalo de nuevo.")
                    DownloadManager.STATUS_RUNNING -> {
                        val done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                        say(mine, "Descargando la versión ${next.version}… ${(done * 100 / next.size).coerceIn(0, 100)} %")
                    }
                    else -> say(mine, "Esperando la conexión…")
                }
            }
        }
    }

    private fun verified(app: Context, file: File, next: Found): File {
        val copy = File(ready(app), "${UUID.randomUUID()}/${next.file}")
        copy.parentFile!!.mkdirs()
        try {
            if (file.length() != next.size) throw IOException("La descarga no ha llegado entera. Inténtalo de nuevo.")
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                copy.outputStream().use { out ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        digest.update(buffer, 0, read)
                        out.write(buffer, 0, read)
                    }
                }
            }
            if (digest.digest().joinToString("") { "%02x".format(it) } != next.sha256) throw IOException("Lo descargado no es lo publicado, así que no se instala. Inténtalo de nuevo.")
            return copy
        } catch (e: Throwable) {
            copy.parentFile!!.deleteRecursively()
            throw e
        }
    }

    /** Volver a abrir el instalador en cuanto se pueda. */
    fun again() { opens = true }

    /** Se le está preguntando a la persona: que no se abra solo. */
    fun waitForAnswer() { opens = false }

    /** Abre el instalador de Android, que siempre pide confirmarlo y comprueba que la firma es la de siempre. */
    fun install(activity: Activity) {
        opens = false
        val file = apk?.takeIf { it.isFile }
        if (file == null) {
            reset(State.FOUND, "Hay que descargarla otra vez")
            return changed()
        }
        val uri = WorkProvider.share(file)
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, MIME).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (e: ActivityNotFoundException) {
            note = "No se ha podido abrir el instalador"
        }
        changed()
    }

    private const val PAGE = "https://github.com/daviddoc/DOCFilesPlus/releases"
    private const val MIME = "application/vnd.android.package-archive"
}
