package app.yunxia.core.data.internal.vault

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import app.yunxia.core.data.AppException
import app.yunxia.core.data.internal.error.VaultErrors
import app.yunxia.core.oss.OssErrorKind
import app.yunxia.core.oss.OssException
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** [PlainSource] over OSS: ranged ciphertext reads decrypted with the keys of the unlocked session. */
internal class VaultPlainSource(
    private val manager: VaultManager,
    private val reader: PlainRangeReader,
    private val fetcher: CipherFetcher,
) : PlainSource {

    /**
     * Reads the header, which also checks the "RCLONE\0\0" magic: an object that should be encrypted but isn't
     * fails with [app.yunxia.core.crypto.CryptoException] (shown as tampered) rather than being served as garbage.
     */
    override fun stat(obj: ServedObject): PlainStat = try {
        reader.stat(obj.cipher)
    } catch (e: OssException) {
        val raw = obj.rawKey?.takeIf { e.kind == OssErrorKind.NoSuchKey && it != obj.objectKey } ?: throw e
        val probe = fetcher.open(obj.cipher.copy(key = raw), 0, 0)
        probe.stream.close()
        val size = probe.totalSize ?: throw e
        manager.forLocationOf(obj)?.let { manager.paths(it)?.raw?.add(raw) }
        PassthroughStat(size, raw)
    }

    override fun open(obj: ServedObject, stat: PlainStat, start: Long, endInclusive: Long): InputStream {
        if (stat is PassthroughStat) return fetcher.open(obj.cipher.copy(key = stat.key), start, endInclusive).stream
        val cipherStat = stat as CipherStat
        // A copy: locking the vault while this response streams must not zero the key under it.
        val keys = manager.session.copyKeys(obj.vaultId) ?: throw AppException(VaultErrors.locked())
        return try {
            reader.open(keys, obj.cipher, cipherStat, start, endInclusive).onClose { keys.destroy() }
        } catch (t: Throwable) {
            keys.destroy()
            throw t
        }
    }
}

/**
 * Thumbnails of vault images, generated on the device because OSS image processing only sees ciphertext.
 * Stored as JPEG in `cacheDir/vault-thumbs/<vaultId>/`, deleted when the vault locks (setting) and at start-up.
 */
internal class VaultThumbnails(private val root: File, private val source: PlainSource) : ThumbnailSource {

    fun dirOf(vaultId: String) = File(root, vaultId)

    fun clear(vaultId: String) {
        runCatching { dirOf(vaultId).deleteRecursively() }
    }

    fun clearAll() {
        runCatching { root.deleteRecursively() }
    }

    override fun thumbnail(obj: ServedObject, stat: PlainStat, px: Int, stillValid: () -> Boolean): File? {
        if (stat.size <= 0 || stat.size > MAX_SOURCE_BYTES) return null
        val dir = dirOf(obj.vaultId)
        val out = File(dir, sha256("${obj.objectKey}@${obj.eTag.orEmpty()}#$px") + ".jpg")
        if (out.length() > 0) return out
        dir.mkdirs()
        // The decrypted original goes to a private temp file (BitmapFactory needs two passes) and is deleted below.
        val original = File(dir, out.name + ".src")
        val tmp = File(dir, out.name + ".tmp")
        try {
            source.open(obj, stat, 0, stat.size - 1).use { input ->
                original.outputStream().use { input.copyTo(it, 64 * 1024) }
            }
            val bitmap = decodeSampled(original, px) ?: return null
            val scaled = scaleAndRotate(bitmap, px, orientationOf(original))
            tmp.outputStream().use { scaled.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            if (scaled !== bitmap) scaled.recycle()
            bitmap.recycle()
            if (!stillValid()) return null // locked meanwhile: don't leave a thumbnail behind
            if (!tmp.renameTo(out)) return null
            return out
        } finally {
            original.delete()
            tmp.delete()
            if (!stillValid()) out.delete()
        }
    }

    private fun decodeSampled(file: File, px: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= px) sample *= 2
        return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun orientationOf(file: File): Int = runCatching {
        ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    private fun scaleAndRotate(bitmap: Bitmap, px: Int, orientation: Int): Bitmap {
        val matrix = Matrix()
        val shortSide = minOf(bitmap.width, bitmap.height)
        if (shortSide > px) {
            val scale = px.toFloat() / shortSide
            matrix.postScale(scale, scale)
        }
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.postRotate(90f); matrix.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.postRotate(270f); matrix.postScale(-1f, 1f) }
        }
        if (matrix.isIdentity) return bitmap
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    private companion object {
        /** Bigger "images" are not worth decrypting completely for a thumbnail. */
        const val MAX_SOURCE_BYTES = 64L * 1024 * 1024

        fun sha256(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).joinToString("") { "%02x".format(it) }
    }
}
