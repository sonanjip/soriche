package io.github.taehunkim.soriche.archive

import android.content.Context
import android.graphics.Bitmap
import io.github.taehunkim.soriche.capture.renderAsset
import java.io.File
import java.io.IOException
import java.util.UUID

internal class Assets(private val context: Context) {
    private val dir = File(context.noBackupFilesDir, "notification-assets")
    fun file(id: String) = File(dir, id)
    fun remove(id: String?) { id?.let { file(it).delete() } }

    // Called under the repository gate, which also serializes database and pruning work.
    fun save(source: Any?, edge: Int): String? {
        if (source == null) return null
        val image = renderAsset(context, source, edge) ?: throw IOException("Asset unavailable")
        val id = UUID.randomUUID().toString()
        val path = file(id)
        try {
            if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Archive directory unavailable")
            path.outputStream().use { output ->
                if (!image.compress(Bitmap.CompressFormat.PNG, 100, output)) throw IOException("Asset encode failed")
                output.fd.sync()
            }
            if (dir.listFiles().orEmpty().sumOf { it.length() } > 256L * 1024 * 1024) throw IOException("Archive full")
            return id
        } catch (e: Exception) {
            path.delete()
            throw e
        }
    }

    fun pruneOrphans(records: List<Snapshot>) {
        val used = records.flatMap { listOfNotNull(it.icon, it.image) }.toSet()
        dir.listFiles()?.filter { it.name !in used }?.forEach { it.delete() }
    }
}
