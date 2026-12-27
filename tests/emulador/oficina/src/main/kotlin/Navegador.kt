package es.doc.oficina

import android.app.Activity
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
        startActivity(Intent(Intent.ACTION_VIEW).setPackage("es.doc.docfilesplus")
            .setDataAndType(Uri.parse("content://es.doc.oficina.regalo/1"), "application/zip").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        finish()
    }
}

class Regalo : ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri) = "application/zip"
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = ParcelFileDescriptor.open(File(context!!.filesDir, "regalo"), ParcelFileDescriptor.MODE_READ_ONLY)
    override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) =
        MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf("Material del curso.zip")) }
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
