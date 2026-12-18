package app.yunxia.core.data.internal.objects

import app.yunxia.core.data.FilePage
import app.yunxia.core.data.Location
import app.yunxia.core.data.internal.store.AppJson
import app.yunxia.core.data.internal.store.FilePageDto
import app.yunxia.core.data.internal.store.toDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/** First pages of folders: memory LRU in front of a small JSON-per-folder disk cache. */
internal class PageCache(private val dir: File, private val capacity: Int = 64) {

    private val memory = object : LinkedHashMap<String, FilePage>(capacity, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FilePage>?) = size > capacity
    }

    private fun key(accountId: String, bucket: String, prefix: String) = "$accountId|$bucket|$prefix"

    private fun file(accountId: String, bucket: String, prefix: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest("$bucket|$prefix".encodeToByteArray())
        val hex = digest.joinToString("") { "%02x".format(it) }.take(32)
        return File(File(dir, accountId), "$hex.json")
    }

    suspend fun get(accountId: String, location: Location): FilePage? {
        val k = key(accountId, location.bucket.name, location.prefix)
        synchronized(memory) { memory[k] }?.let { return it }
        val page = withContext(Dispatchers.IO) {
            val f = file(accountId, location.bucket.name, location.prefix)
            if (!f.exists()) null
            else runCatching { AppJson.decodeFromString(FilePageDto.serializer(), f.readText()).toModel() }.getOrNull()
        } ?: return null
        synchronized(memory) { memory[k] = page }
        return page
    }

    suspend fun put(accountId: String, location: Location, page: FilePage) {
        synchronized(memory) { memory[key(accountId, location.bucket.name, location.prefix)] = page }
        withContext(Dispatchers.IO) {
            runCatching {
                val f = file(accountId, location.bucket.name, location.prefix)
                f.parentFile?.mkdirs()
                val tmp = File(f.parentFile, f.name + ".tmp")
                tmp.writeText(AppJson.encodeToString(FilePageDto.serializer(), page.toDto(location.bucket)))
                tmp.renameTo(f)
            }
        }
    }

    /** Vault pages hold decrypted names: memory only, never written to disk, purged when the vault locks. */
    fun putMemory(accountId: String, location: Location, page: FilePage) {
        synchronized(memory) { memory[key(accountId, location.bucket.name, location.prefix)] = page }
    }

    fun getMemory(accountId: String, location: Location): FilePage? =
        synchronized(memory) { memory[key(accountId, location.bucket.name, location.prefix)] }

    /** Drops every page (memory and disk) of folders at or below [prefix]: a locked vault's decrypted listings. */
    fun purge(accountId: String, bucket: String, prefix: String) {
        val start = key(accountId, bucket, prefix)
        val gone = synchronized(memory) {
            val keys = memory.keys.filter { it.startsWith(start) }
            keys.forEach { memory.remove(it) }
            keys
        }
        for (k in gone) runCatching { file(accountId, bucket, k.substring("$accountId|$bucket|".length)).delete() }
    }

    /** Drops the cached page of the folder that contains [keyOrPrefix] (and of the folder itself). */
    fun invalidate(accountId: String, bucket: String, keyOrPrefix: String) {
        val trimmed = keyOrPrefix.trimEnd('/')
        val parent = if (trimmed.contains('/')) trimmed.substringBeforeLast('/') + "/" else ""
        val targets = buildSet {
            add(parent)
            if (keyOrPrefix.endsWith("/")) add(keyOrPrefix)
        }
        for (p in targets) {
            synchronized(memory) { memory.remove(key(accountId, bucket, p)) }
            runCatching { file(accountId, bucket, p).delete() }
        }
    }

    fun forget(accountId: String) {
        synchronized(memory) { memory.keys.removeAll { it.startsWith("$accountId|") } }
        runCatching { File(dir, accountId).deleteRecursively() }
    }
}
