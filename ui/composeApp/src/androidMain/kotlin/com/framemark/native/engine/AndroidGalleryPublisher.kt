package com.framemark.native.engine

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** Called on the IO dispatcher on Android 10+. Only remove an entry created by this attempt. */
@android.annotation.TargetApi(29)
internal class AndroidGalleryPublisher(private val resolver: ContentResolver) {
    private val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    private val directory = "${Environment.DIRECTORY_PICTURES}/FrameMark/"

    fun publish(file: File, retry: Boolean): String {
        // A process may have stopped between clearing IS_PENDING and persisting the receipt.
        // On retry reuse a matching published item instead of inserting a second copy.
        if (retry) findPublished(file)?.let { return it }
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, file.name)
            put(MediaStore.Images.Media.MIME_TYPE, when (file.extension.lowercase()) {
                "png" -> "image/png"
                "webp" -> "image/webp"
                else -> "image/jpeg"
            })
            put(MediaStore.Images.Media.RELATIVE_PATH, directory)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: error("无法新建相册条目")
        try {
            val out = resolver.openOutputStream(uri) ?: error("相册文件不可写")
            out.use { stream -> file.inputStream().use { it.copyTo(stream) } }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            check(resolver.update(uri, values, null, null) > 0) { "相册发布未完成" }
            return uri.toString()
        } catch (failure: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw failure
        }
    }

    private fun findPublished(file: File): String? {
        val selection = "${MediaStore.Images.Media.RELATIVE_PATH} = ? AND " +
            "${MediaStore.Images.Media.DISPLAY_NAME} = ? AND ${MediaStore.Images.Media.SIZE} = ? AND " +
            "${MediaStore.Images.Media.IS_PENDING} = 0"
        val args = arrayOf(directory, file.name, file.length().toString())
        val cursor = resolver.query(collection, arrayOf(MediaStore.Images.Media._ID), selection, args, null)
            ?: error("无法核对相册记录")
        val source by lazy { digest(file.inputStream()) }
        cursor.use {
            while (it.moveToNext()) {
                val uri = ContentUris.withAppendedId(collection, it.getLong(0))
                val input = resolver.openInputStream(uri) ?: error("无法读取已有相册记录")
                if (digest(input).contentEquals(source)) return uri.toString()
            }
        }
        return null
    }

    private fun digest(stream: InputStream): ByteArray = stream.use {
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = it.read(buffer)
            if (n < 0) break
            if (n > 0) hash.update(buffer, 0, n)
        }
        hash.digest()
    }
}
