package es.doc.docfilesplus

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.system.Os
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.time.Instant
import java.util.UUID

/** Lo que otra app da a abrir: una dirección que puede ser un archivo del dispositivo o algo que solo ella puede leer. */
object Received {
    fun take(context: Context, uri: Uri, type: String?, watch: Watch): RemoteItem {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT && uri.scheme != ContentResolver.SCHEME_FILE) throw IOException("No se puede abrir esa dirección")
        val resolver = context.contentResolver
        val given = (try {
            if (uri.scheme == ContentResolver.SCHEME_FILE) uri.path?.let { ParcelFileDescriptor.open(File(it), ParcelFileDescriptor.MODE_READ_ONLY) } else resolver.openFileDescriptor(uri, "r")
        } catch (e: SecurityException) {
            throw IOException("La otra app no deja leer el archivo", e)
        }) ?: throw IOException("La otra app no ha entregado el archivo")
        given.use { source ->
            onDisk(source)?.let { return it }
            // Una dirección no puede servir para sacar algo privado de esta app.
            val link = runCatching { Os.readlink("/proc/self/fd/${source.fd}") }.getOrDefault("")
            if (uri.scheme == ContentResolver.SCHEME_FILE || uri.authority == WorkProvider.AUTHORITY || "/${context.packageName}/" in link) throw IOException("No se puede abrir esa dirección")
            val name = name(context, uri, type)
            val root = File(context.cacheDir, Disks.RECEIVED)
            Disks.received = LocalDisk(Disks.RECEIVED, "Recibido", root)
            val id = UUID.randomUUID().toString().take(8)
            val folder = File(root, id).apply { mkdirs() }
            val size = source.statSize
            if (size > context.cacheDir.usableSpace - SPARE) throw IOException("No queda espacio en el móvil")
            val target = File(folder, name)
            try {
                ParcelFileDescriptor.AutoCloseInputStream(source.dup()).use { input ->
                    FileOutputStream(target).use { out ->
                        val buffer = ByteArray(256 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            watch.step(read.toLong())
                            out.write(buffer, 0, read)
                        }
                    }
                }
                if (size >= 0 && target.length() != size) throw IOException("El archivo no ha llegado entero")
            } catch (e: Throwable) {
                folder.deleteRecursively()
                throw e
            }
            return RemoteItem(name, "${Disks.RECEIVED}:$id/$name", false, target.length(), Instant.now().toString())
        }
    }

    /** Si lo entregado es un archivo a la vista en el dispositivo, ese mismo: así se sabe en qué carpeta está y no se copia. */
    private fun onDisk(source: ParcelFileDescriptor): RemoteItem? = runCatching {
        val link = Os.readlink("/proc/self/fd/${source.fd}")
        val path = Regex("^/(?:data/media|mnt/user/\\d+/emulated|mnt/pass_through/\\d+/emulated)/(\\d+)/").replace(link, "/storage/emulated/$1/")
        val file = File(path).canonicalFile
        val size = source.statSize
        val disk = Disks.local.firstOrNull { file.path.startsWith(it.root.canonicalPath + "/") } ?: return null
        if (!file.isFile || !file.canRead() || file.length() != size) return null
        val inside = file.path.removePrefix(disk.root.canonicalPath + "/")
        // Las carpetas ocultas y las de otras apps no son sitio para dejar nada.
        if (inside.startsWith("Android/") || inside.split('/').any { it.startsWith(".") }) return null
        RemoteItem(file.name, "${disk.id}:$inside", false, size, Instant.ofEpochMilli(file.lastModified()).toString())
    }.getOrNull()

    private fun name(context: Context, uri: Uri, type: String?): String {
        val said = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment
        return Archives.nameFor(said.orEmpty(), type)
    }

    private const val SPARE = 50L * 1024 * 1024
}
