package es.doc.oficina

import android.app.Activity
import android.content.ClipData
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.widget.TextView
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Como un navegador que guarda la descarga en su carpeta privada y la da a abrir. */
class Navegador : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        ZipOutputStream(File(filesDir, "regalo").outputStream()).use { zip ->
            for ((name, text) in listOf("leeme.txt" to "desde el navegador", "dentro/otro.md" to "otro")) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
            }
        }
        File(filesDir, "libro").writeText("un libro")
        for (n in 1..3) File(filesDir, "foto$n").writeText("foto $n")
        fun at(name: String) = Uri.parse("content://es.doc.oficina.regalo/$name")
        val text = "Una nota desde otra app\nsegunda línea"
        val send = when (intent.getStringExtra("modo")) {
            "texto" -> Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
            "libro" -> Intent(Intent.ACTION_SEND).setType("application/epub+zip").putExtra(Intent.EXTRA_STREAM, at("libro")).putExtra(Intent.EXTRA_TEXT, "mira esto")
            "fotos" -> Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(at("foto1"), at("foto2"), at("foto3")))
            "abrir-libro" -> Intent(Intent.ACTION_VIEW).setDataAndType(at("libro"), "application/epub+zip")
            else -> Intent(Intent.ACTION_VIEW).setDataAndType(at("regalo"), "application/zip")
        }
        // Los permisos de lectura viajan en clipData, como hace Android al compartir.
        @Suppress("DEPRECATION")
        val files = send.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM) ?: listOfNotNull(send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
        if (files.isNotEmpty()) send.clipData = ClipData.newRawUri("", files[0]).apply { files.drop(1).forEach { addItem(ClipData.Item(it)) } }
        startActivity(send.setPackage("es.doc.docfilesplus").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        finish()
    }
}

class Regalo : ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri) = uri.lastPathSegment!!.let { if (it.startsWith("foto")) "image/jpeg" else if (it == "libro") "application/epub+zip" else "application/zip" }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = ParcelFileDescriptor.open(File(context!!.filesDir, uri.lastPathSegment!!), ParcelFileDescriptor.MODE_READ_ONLY)
    override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) =
        MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf(uri.lastPathSegment!!.let { if (it.startsWith("foto")) "Foto" else if (it == "libro") "Un libro" else "Material del curso.zip" })) }
    override fun insert(uri: Uri, v: ContentValues?) = null
    override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
}

/** Una segunda app para los textos, para que haya que elegir. */
class Editor : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val text = contentResolver.openInputStream(intent.data!!)!!.use { String(it.readBytes()) }
        setContentView(TextView(this).apply { this.text = "Editor: $text"; setPadding(40, 300, 40, 40) })
    }
}
