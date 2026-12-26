package com.jsolaresc.celular

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/**
 * Presta un archivo puntual a otra app (compartir un reporte, sacar la foto con la cámara, instalar
 * la actualización). No es pública: la otra app solo entra al archivo que se le pasó.
 */
class FilesProvider : ContentProvider() {
    companion object {
        /** Carpetas que se pueden prestar. */
        const val REPORTS = "reportes"
        const val PHOTOS = "fotos"
        const val UPDATE = "actualizar"
        private val FOLDERS = setOf(REPORTS, PHOTOS, UPDATE)

        fun folder(ctx: Context, name: String) = File(ctx.filesDir, name).apply { mkdirs() }
        fun uri(ctx: Context, folder: String, name: String): Uri =
            Uri.Builder().scheme("content").authority(ctx.packageName + ".archivos").appendPath(folder).appendPath(name).build()
    }

    private fun file(uri: Uri): File {
        val p = uri.pathSegments
        if (p.size != 2 || p[0] !in FOLDERS || p[1].contains("/") || p[1].startsWith(".")) throw FileNotFoundException()
        return File(folder(context!!, p[0]), p[1])
    }

    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        // Escribir solo la foto (la cámara deja ahí la imagen).
        if (mode != "r" && uri.pathSegments.firstOrNull() != PHOTOS) throw SecurityException("solo lectura")
        return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.parseMode(mode))
    }

    override fun getType(uri: Uri) = when {
        uri.path.orEmpty().endsWith(".jpg") -> "image/jpeg"
        uri.path.orEmpty().endsWith(".apk") -> "application/vnd.android.package-archive"
        else -> "text/plain"
    }

    override fun query(uri: Uri, projection: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor {
        val f = file(uri)
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(cols).apply {
            addRow(cols.map { if (it == OpenableColumns.DISPLAY_NAME) f.name else if (it == OpenableColumns.SIZE) f.length() else null })
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<out String>?) = 0
}
