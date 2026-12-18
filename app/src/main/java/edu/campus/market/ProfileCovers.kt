package edu.campus.market

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import android.widget.ImageView
import java.io.File
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.Executors

/** 主线程合并同一背景的预取、主页和编辑页请求。只有自己的背景写入应用私有缓存。 */
internal object ProfileCovers {
    private const val maxAge = 120_000L
    private data class Key(val viewer: String, val owner: String)
    private data class Entry(val image: Bitmap, val loaded: Long)
    private class Request(val token: String) {
        val views = mutableListOf<WeakReference<ImageView>>()

        fun display(image: Bitmap?) {
            for (ref in views) ref.get()?.takeIf { it.tag === this }?.setImageBitmap(image)
        }
    }

    private val memory = object : LruCache<Key, Entry>(10 * 1024 * 1024) {
        override fun sizeOf(key: Key, value: Entry) = value.image.byteCount
    }
    private val pending = mutableMapOf<Key, Request>()
    private val main = Handler(Looper.getMainLooper())
    private val disk = Executors.newSingleThreadExecutor()
    private val network = Executors.newFixedThreadPool(3)

    private fun file(screen: Screen, owner: String): File {
        val id = UUID.nameUUIDFromBytes((Api.base + "/" + owner).toByteArray())
        return File(screen.cacheDir, "profile-cover-$id.jpg")
    }

    fun show(screen: Screen, owner: String, view: ImageView? = null) {
        val session = screen.session
        val token = session.token
        if (token.isBlank() || owner.isBlank()) return
        val key = Key(session.user, owner)
        val cached = memory.get(key)
        if (cached != null) {
            view?.setImageBitmap(cached.image)
            if (SystemClock.elapsedRealtime() - cached.loaded < maxAge) return
        }
        val existing = pending[key]?.takeIf { it.token == token }
        val request = existing ?: Request(token)
        if (view != null && view.tag !== request) {
            view.tag = request
            request.views.add(WeakReference(view))
        }
        if (existing != null) return
        pending[key] = request
        val local = if (key.viewer == owner) file(screen, owner) else null
        val width = screen.resources.displayMetrics.widthPixels
        if (local != null && cached == null) disk.execute {
            val preview = runCatching { if (local.isFile) decode(local.readBytes(), width) else null }.getOrNull()
            if (preview != null) main.post {
                if (pending[key] === request && token == session.token) {
                    memory.put(key, Entry(preview, -maxAge))
                    request.display(preview)
                }
            }
        }
        network.execute {
            val result = runCatching {
                Api.client.newCall(Api.request("/users/" + Uri.encode(owner) + "/cover", token, null)).execute().use {
                    when {
                        it.code() == 404 -> null
                        !it.isSuccessful -> error("背景暂不可用")
                        else -> decode(checkNotNull(it.body()).bytes(), width) ?: error("图片无效")
                    }
                }
            }
            main.post {
                if (pending[key] !== request) return@post
                pending.remove(key)
                if (session.token != token || result.isFailure) return@post
                val image = result.getOrNull()
                if (image == null) memory.remove(key)
                else memory.put(key, Entry(image, SystemClock.elapsedRealtime()))
                request.display(image)
                if (local != null) save(local, image)
            }
        }
    }

    // 上传成功后立即替换，并使上传前已经发出的下载失效。
    fun uploaded(screen: Screen, image: Bitmap) {
        val owner = screen.session.user
        val key = Key(owner, owner)
        pending.remove(key)?.display(image)
        memory.put(key, Entry(image, SystemClock.elapsedRealtime()))
        save(file(screen, owner), image)
    }

    private fun save(file: File, image: Bitmap?) {
        disk.execute {
            runCatching {
                if (image == null) file.delete()
                else file.outputStream().use { image.compress(Bitmap.CompressFormat.JPEG, 88, it) }
            }
        }
    }

    private fun decode(bytes: ByteArray, width: Int): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        val limit = width.coerceIn(720, 1600)
        options.inJustDecodeBounds = false
        options.inSampleSize = 1
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > limit * 2) {
            options.inSampleSize *= 2
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }
}
