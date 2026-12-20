package com.mudlej.mjgallery.media.privacy

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.core.content.FileProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileNotFoundException
import java.security.SecureRandom
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

internal const val PRIVATE_SHARE_LIFETIME_MS = 60 * 60 * 1000L
private const val ROOT = "private-share"
private const val PART = ".part"

internal fun privateShareAgeLive(ageMillis: Long): Boolean = ageMillis in -PRIVATE_SHARE_LIFETIME_MS until PRIVATE_SHARE_LIFETIME_MS

@Singleton
internal class PrivateShareStore @Inject constructor(@ApplicationContext private val context: Context) {
    private val root get() = File(context.cacheDir, ROOT)
    private val active = Collections.synchronizedSet(HashSet<String>())
    private val published = ConcurrentHashMap<String, Long>()
    private val random = SecureRandom()

    val authority get() = "${context.packageName}.privateshare"

    fun open(nowMillis: Long): File {
        val directory = File(root, "$nowMillis-${token(8)}")
        if (!directory.mkdirs()) throw java.io.IOException("Cannot create ${directory.name}")
        active += directory.name
        return directory
    }

    fun close(directory: File) {
        active -= directory.name
    }

    fun discard(directory: File) {
        directory.deleteRecursively()
        active -= directory.name
    }

    fun discard(files: Collection<File>) {
        files.forEach { file ->
            published.remove(file.path)
            file.delete()
        }
        val directories = files.mapNotNull { it.parentFile }.toSet()
        directories.forEach { directory ->
            if (directory != root && directory.list().isNullOrEmpty()) directory.delete()
        }
    }

    fun partFile(directory: File): File = File(directory, token(12) + PART)

    fun publish(part: File, extension: String): File {
        val directory = part.parentFile ?: throw java.io.IOException("Detached part")
        var target: File
        do target = File(directory, "MJ_${token(8)}.$extension") while (target.exists())
        if (!part.renameTo(target) || !target.setLastModified(System.currentTimeMillis())) {
            throw java.io.IOException("Cannot publish ${part.name}")
        }
        published[target.path] = SystemClock.elapsedRealtime()
        return target
    }

    fun uri(file: File): Uri = FileProvider.getUriForFile(context, authority, file)

    fun live(uri: Uri, nowMillis: Long): Boolean = file(uri)?.let { live(it, nowMillis) } == true

    fun cleanup(nowMillis: Long) {
        root.listFiles()?.forEach { directory ->
            if (directory.name in active) return@forEach
            if (createdAt(directory) == null || !directory.isDirectory) {
                directory.deleteRecursively()
                return@forEach
            }
            directory.listFiles()?.filter { it.name.endsWith(PART) || !live(it, nowMillis) }?.forEach(File::deleteRecursively)
            if (directory.list().isNullOrEmpty()) directory.delete()
        }
        published.keys.removeAll { !File(it).isFile }
    }

    internal fun file(uri: Uri): File? {
        val segments = uri.pathSegments
        if (uri.authority != authority || segments.size != 3 || segments[0] != "share") return null
        val candidate = File(File(root, segments[1]), segments[2])
        return candidate.takeIf { it.canonicalFile.parentFile?.parentFile == root.canonicalFile }
    }

    private fun live(file: File, nowMillis: Long): Boolean = file.isFile && !file.name.endsWith(PART) &&
        privateShareAgeLive(published[file.path]?.let { SystemClock.elapsedRealtime() - it } ?: (nowMillis - file.lastModified()))

    private fun createdAt(directory: File): Long? = directory.name.substringBefore('-').toLongOrNull()

    private fun token(length: Int): String {
        val alphabet = "abcdefghijkmnpqrstuvwxyz23456789"
        return String(CharArray(length) { alphabet[random.nextInt(alphabet.length)] })
    }
}

class PrivateShareFileProvider : FileProvider() {
    private val store by lazy {
        dagger.hilt.android.EntryPointAccessors.fromApplication(context!!.applicationContext, PrivateShareEntryPoint::class.java).store()
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r" || !store.live(uri, System.currentTimeMillis())) throw FileNotFoundException("Unavailable")
        return super.openFile(uri, mode) ?: throw FileNotFoundException("Unavailable")
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?,
        sortOrder: String?): android.database.Cursor =
        if (store.live(uri, System.currentTimeMillis())) super.query(uri, projection, selection, selectionArgs, sortOrder)
        else android.database.MatrixCursor(projection ?: arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), 0)

    override fun insert(uri: Uri, values: android.content.ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
}

@dagger.hilt.EntryPoint
@dagger.hilt.InstallIn(dagger.hilt.components.SingletonComponent::class)
internal interface PrivateShareEntryPoint {
    fun store(): PrivateShareStore
}
