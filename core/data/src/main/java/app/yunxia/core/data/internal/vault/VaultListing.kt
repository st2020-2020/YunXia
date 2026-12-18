package app.yunxia.core.data.internal.vault

import app.yunxia.core.crypto.ContentCipher
import app.yunxia.core.data.FileItem
import app.yunxia.core.data.FileKinds
import app.yunxia.core.data.FilePage
import app.yunxia.core.data.Location
import app.yunxia.core.oss.ListPage
import app.yunxia.core.oss.ObjectEntry

/**
 * Turns raw listings of a vault into the [FilePage]s the app shows. A vault may also hold plain objects written by
 * other tools: names that don't decrypt (or files whose size is impossible for rclone crypt) are listed as ordinary
 * plain items under their raw names, recorded in the vault's [RawIndex], and counted in
 * [FilePage.undecryptableCount]. When a plain and an encrypted item would get the same name, the encrypted one wins
 * and the plain one is left out. Pure apart from the index; unit-tested with fake names.
 */
internal object VaultListing {

    /** One level of [location] from a delimiter listing of its [objectPrefix] (= paths.objectKey(location.prefix)). */
    fun page(
        location: Location,
        objectPrefix: String,
        paths: VaultPaths,
        page: ListPage,
        plainSize: (Long) -> Long? = ContentCipher::decryptedSize,
    ): FilePage {
        val bucket = location.bucket
        val encryptedFolders = LinkedHashMap<String, String>()
        val rawFolders = ArrayList<Pair<String, String>>()
        for (prefix in page.folders) {
            if (prefix == objectPrefix || !prefix.startsWith(objectPrefix)) continue
            val segment = prefix.substring(objectPrefix.length).removeSuffix("/")
            val name = paths.plainName(segment, folder = true)
            if (name != null) encryptedFolders[name] = prefix else rawFolders += segment to prefix
        }
        val encryptedFiles = LinkedHashMap<String, Pair<ObjectEntry, Long>>()
        val rawFiles = ArrayList<Pair<String, ObjectEntry>>()
        for (e in page.objects) {
            if (e.key == objectPrefix || e.key.endsWith("/") || e.key == paths.markerKey) continue
            if (!e.key.startsWith(objectPrefix)) continue
            val segment = e.key.substring(objectPrefix.length)
            val name = paths.plainName(segment, folder = false)
            val size = plainSize(e.size)
            if (name != null && size != null) encryptedFiles[name] = e to size else rawFiles += segment to e
        }

        val items = ArrayList<FileItem>()
        var plain = 0
        for ((name, _) in encryptedFolders) {
            items += FileItem.Folder(name, Location(bucket, location.prefix + name + "/"), encrypted = true)
        }
        for ((name, prefix) in rawFolders) {
            if (name in encryptedFolders) {
                paths.raw.remove(prefix)
                continue
            }
            paths.raw.add(prefix)
            plain++
            items += FileItem.Folder(name, Location(bucket, location.prefix + name + "/"), encrypted = false)
        }
        for ((name, file) in encryptedFiles) {
            val (e, size) = file
            items += e.toItem(location, name, location.prefix + name, size, encrypted = true)
        }
        for ((name, e) in rawFiles) {
            if (name in encryptedFiles) {
                paths.raw.remove(e.key)
                continue
            }
            paths.raw.add(e.key)
            plain++
            items += e.toItem(location, name, location.prefix + name, e.size, encrypted = false)
        }
        return FilePage(
            items = items,
            nextToken = page.nextContinuationToken,
            hasFolderMarker = page.objects.any { it.key == objectPrefix },
            undecryptableCount = plain,
        )
    }

    /**
     * Search inside a vault: [entries] is a recursive listing under the object prefix of [location]. Matches the
     * beginning of the visible path relative to [location], like the normal search matches object keys.
     */
    fun search(
        location: Location,
        query: String,
        paths: VaultPaths,
        entries: List<ObjectEntry>,
        plainSize: (Long) -> Long? = ContentCipher::decryptedSize,
    ): List<FileItem> {
        val out = ArrayList<FileItem>()
        for (e in entries) {
            if (e.key == paths.markerKey) continue
            val (key, encrypted) = paths.plainKeyLearning(e.key) ?: continue
            if (key == location.prefix || !key.startsWith(location.prefix)) continue
            if (!key.substring(location.prefix.length).startsWith(query)) continue
            val name = key.trimEnd('/').substringAfterLast('/')
            if (key.endsWith("/")) {
                out += FileItem.Folder(name, Location(location.bucket, key), encrypted = encrypted)
            } else if (encrypted) {
                val size = plainSize(e.size) ?: continue
                out += e.toItem(location, name, key, size, encrypted = true)
            } else {
                out += e.toItem(location, name, key, e.size, encrypted = false)
            }
        }
        return out.sortedBy { it !is FileItem.Folder }
    }

    private fun ObjectEntry.toItem(location: Location, name: String, key: String, size: Long, encrypted: Boolean) =
        FileItem.File(
            name = name, bucket = location.bucket, key = key, size = size, lastModifiedMillis = lastModifiedMillis,
            eTag = eTag, storageClass = storageClass, kind = FileKinds.of(name), encrypted = encrypted,
        )
}
