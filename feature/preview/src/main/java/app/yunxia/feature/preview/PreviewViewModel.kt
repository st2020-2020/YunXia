package app.yunxia.feature.preview

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.yunxia.core.data.AppException
import app.yunxia.core.data.DataGraph
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.FileItem
import app.yunxia.core.data.Location
import app.yunxia.core.data.ReadingProgress
import app.yunxia.core.data.UiError
import app.yunxia.core.designsystem.format.formatBytes
import app.yunxia.core.oss.BucketRef
import app.yunxia.feature.preview.xlsx.Workbook
import app.yunxia.feature.preview.xlsx.WorkbookProblem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

internal class PreviewViewModel(
    private val graph: DataGraph,
    private val accountId: String,
    private val bucket: BucketRef,
    private val key: String,
    private val cacheDir: File,
) : ViewModel() {
    private val objects = graph.objects
    private val transfers = graph.transfers
    private fun isCurrentAccount() = graph.accounts.current.value?.id == accountId

    private val _state = MutableStateFlow(PreviewUiState())
    val state: StateFlow<PreviewUiState> = _state.asStateFlow()

    private var contentJob: Job? = null
    private val detailsCache = HashMap<String, app.yunxia.core.data.FileDetails>()
    private var lastOpened: String? = null
    private var lastSaved: ReadingProgress? = null

    /** Id of the vault holding this file, captured while it is known; null for ordinary files. */
    private val vaultId: String? = graph.vaults.vaultOf(bucket, key)?.id

    /** Decrypted copies this screen created (files or folders). Removed on close and on lock. */
    private val vaultTemp = java.util.Collections.synchronizedList(ArrayList<File>())

    init {
        if (vaultId != null) {
            sweepStaleVaultCache()
            viewModelScope.launch {
                graph.vaults.lockEvents.collect { id -> if (id == vaultId && showsVaultContent(_state.value)) closeBecauseLocked() }
            }
        }
        load()
    }

    /** The vault locked while this preview is open: drop every decrypted byte and leave. */
    private fun closeBecauseLocked() {
        contentJob?.cancel()
        deleteVaultTemp()
        _state.update {
            PreviewUiState(
                phase = PreviewPhase.Failed,
                error = UiError(ErrorKind.VaultLocked, "保险箱已锁定", "解锁保险箱后才能查看里面的文件。"),
                returnToBrowser = true,
            )
        }
    }

    private fun deleteVaultTemp() {
        synchronized(vaultTemp) { vaultTemp.forEach { it.deleteRecursively() }; vaultTemp.clear() }
    }

    /** A process kill can skip onCleared; remove copies older than an hour left by earlier runs. */
    private fun sweepStaleVaultCache() {
        val cutoff = System.currentTimeMillis() - 3_600_000L
        File(cacheDir, VAULT_CACHE_DIR).listFiles()?.forEach { if (it.lastModified() < cutoff) it.deleteRecursively() }
    }

    override fun onCleared() {
        deleteVaultTemp()
    }

    fun retry() {
        if (!isCurrentAccount() || _state.value.phase == PreviewPhase.Loading) return
        contentJob?.cancel()
        lastOpened = null
        lastSaved = null
        _state.update { PreviewUiState(ignoreArchive = it.ignoreArchive) }
        load()
    }

    private fun load() {
        if (!isCurrentAccount()) return
        viewModelScope.launch {
            try {
                val details = objects.details(bucket, key)
                if (!isCurrentAccount()) return@launch
                detailsCache[key] = details
                val file = details.file
                var gallery = Gallery(listOf(file), 0)
                if (file.kind == app.yunxia.core.data.FileKind.Image) gallery = loadGallery(file)
                if (!isCurrentAccount()) return@launch
                val kind = routeFor(file.kind, file.storageClass, _state.value.ignoreArchive)
                val progress = graph.history.observe(accountId).value.progress(bucket, key)
                _state.update {
                    it.copy(
                        phase = PreviewPhase.Ready, kind = kind, file = file,
                        images = gallery.images, currentIndex = gallery.index,
                        initialProgress = progress, versionPending = progress.hasChanged(file.eTag),
                    )
                }
                startContent(kind, file)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(phase = PreviewPhase.Failed, error = e.toUiError()) }
            }
        }
    }

    private suspend fun loadGallery(current: FileItem.File): Gallery {
        val location = Location(bucket, parentPrefix(key))
        return try {
            val cached = objects.cachedPage(location)?.let { buildGallery(it.items, current) }
            if (cached != null && cached.images.any { it.key == key } && cached.images.size > 1) return cached
            val all = ArrayList<FileItem>()
            var token: String? = null
            var pages = 0
            do {
                val page = objects.listPage(location, token)
                all += page.items
                token = page.nextToken
                pages++
            } while (token != null && pages < MAX_LIST_PAGES)
            buildGallery(all, current)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            Gallery(listOf(current), 0)
        }
    }

    private fun startContent(kind: PreviewKind, file: FileItem.File) {
        contentJob?.cancel()
        contentJob = when (kind) {
            PreviewKind.Text -> viewModelScope.launch { loadText(file) }
            PreviewKind.Pdf, PreviewKind.Spreadsheet -> viewModelScope.launch {
                downloadDocument(file, spreadsheet = kind == PreviewKind.Spreadsheet)
            }
            else -> null
        }
    }

    fun retryContent() {
        val s = _state.value
        if (s.busy || !isCurrentAccount()) return
        // A corrupt or evicted document must be downloaded anew. Always re-read metadata on retry.
        (s.content as? ContentState.WorkbookReady)?.book?.file?.delete()
        (s.content as? ContentState.PdfReady)?.let { File(it.path).delete() }
        retry()
    }

    /** The user says an archive object has been restored: try to preview it anyway. */
    fun tryArchivedPreview() {
        if (!isCurrentAccount()) return
        val file = _state.value.file ?: return
        val kind = routeFor(file.kind, file.storageClass, ignoreArchive = true)
        _state.update { it.copy(ignoreArchive = true, kind = kind) }
        startContent(kind, file)
    }

    private suspend fun loadText(file: FileItem.File) {
        _state.update { it.copy(content = ContentState.Loading) }
        try {
            val text = objects.readText(bucket, key, TEXT_PREVIEW_LIMIT_BYTES)
            val parsed = withContext(Dispatchers.Default) {
                val ext = file.name.substringAfterLast('.', "").lowercase()
                val kind = textKindOf(file.name)
                val lines = chunkLines(text.replace("\r\n", "\n").replace('\r', '\n'))
                val blockLines = ArrayList<Int>()
                val mdBlocks = if (kind == TextKind.Markdown) MarkdownParser.parse(text, blockLines) else emptyList()
                val prettyJson = if (kind == TextKind.Json) prettyPrintJson(text)?.let { chunkLines(it) } else null
                val csv = if (kind == TextKind.Csv) parseCsv(text, csvDelimiterOf(file.name)) else null
                ContentState.Text(
                    lines = lines,
                    truncated = file.size > TEXT_PREVIEW_LIMIT_BYTES,
                    rawText = text,
                    textKind = kind,
                    fileExt = ext,
                    markdownBlocks = mdBlocks,
                    blockLines = blockLines,
                    prettyJsonLines = prettyJson,
                    csv = csv,
                )
            }
            if (!isCurrentAccount()) return
            opened(key)
            _state.update { it.copy(content = parsed) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            _state.update { it.copy(content = ContentState.Failed(e.toUiError())) }
        }
    }

    private suspend fun downloadDocument(file: FileItem.File, spreadsheet: Boolean) {
        val limit = if (spreadsheet) XLSX_PREVIEW_LIMIT_BYTES else PDF_PREVIEW_LIMIT_BYTES
        val label = if (spreadsheet) "Excel 表格" else "PDF"
        if (file.size > limit) {
            val error = UiError(
                ErrorKind.Unknown, "文件太大，无法预览",
                "这个 $label 有 ${formatBytes(file.size)}，超过 ${formatBytes(limit)}。请下载后用其他应用打开。",
            )
            _state.update { it.copy(content = ContentState.Failed(error)) }
            return
        }
        val name = previewCacheName(accountId, file)
        val encrypted = file.encrypted
        val target = when {
            encrypted && spreadsheet -> File(cacheDir, "$VAULT_CACHE_DIR/$name/document.xlsx")
            encrypted -> File(cacheDir, "$VAULT_CACHE_DIR/$name.pdf")
            spreadsheet -> File(cacheDir, "preview-open/$name/document.xlsx")
            else -> File(cacheDir, "preview-pdf/$name.pdf")
        }
        // Decrypted content is never kept for a later visit: always fetch and decrypt again.
        if (encrypted) vaultTemp += if (spreadsheet) checkNotNull(target.parentFile) else target
        val cached = !encrypted && !file.eTag.isNullOrBlank() && target.isFile && target.length() > 0 && target.length() == file.size
        if (!cached) {
            _state.update { it.copy(content = ContentState.DocumentDownloading(0, file.size)) }
            try {
                withContext(Dispatchers.IO) {
                    val dir = checkNotNull(target.parentFile)
                    if (!dir.isDirectory) check(dir.mkdirs() || dir.isDirectory)
                    val part = File.createTempFile("preview-", ".part", dir)
                    try {
                        streamTo(objects.previewUrl(file.bucket, file.key), part, file.size, limit) { done, total ->
                            _state.update { it.copy(content = ContentState.DocumentDownloading(done, total)) }
                        }
                        ensureActive()
                        check(part.renameTo(target))
                    } finally {
                        part.delete()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val error = (e as? AppException)?.error ?: UiError(
                    ErrorKind.Network, "$label 加载失败", "网络中断或链接已过期，请重试。",
                    code = e.javaClass.simpleName, retryable = true,
                )
                _state.update { it.copy(content = ContentState.Failed(error)) }
                return
            }
        }
        if (!isCurrentAccount()) return
        val content = if (spreadsheet) {
            _state.update { it.copy(content = ContentState.Loading) }
            try {
                ContentState.WorkbookReady(withContext(Dispatchers.IO) { Workbook.open(target) })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = (e as? WorkbookProblem)?.message ?: "文件可能已损坏或格式不符。请用其他应用打开。"
                ContentState.Failed(UiError(ErrorKind.Unknown, "无法预览表格", message))
            }
        } else ContentState.PdfReady(target.absolutePath)
        if (isCurrentAccount()) _state.update { it.copy(content = content) }
    }

    private suspend fun streamTo(
        url: String,
        out: File,
        expected: Long,
        limit: Long = PDF_PREVIEW_LIMIT_BYTES,
        onProgress: ((done: Long, total: Long) -> Unit)? = null,
    ) {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        try {
            if (conn.responseCode == HttpURLConnection.HTTP_NOT_FOUND) {
                throw AppException(UiError(ErrorKind.NotFound, "文件不存在", "文件可能已被移动或删除。"))
            }
            vaultErrorKindForHttp(conn.responseCode)?.let { kind ->
                throw AppException(UiError(kind, vaultFailureText(kind)?.title ?: "无法读取", vaultFailureText(kind)?.message ?: ""))
            }
            if (conn.responseCode != HttpURLConnection.HTTP_OK) error("HTTP ${conn.responseCode}")
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: expected
            if (total > limit) error("too large")
            val ctx = currentCoroutineContext()
            conn.inputStream.use { input ->
                out.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var lastReport = 0L
                    while (true) {
                        ctx.ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        done += n
                        if (done > limit) error("too large")
                        if (onProgress != null && done - lastReport >= 256 * 1024) {
                            lastReport = done
                            onProgress(done, total)
                        }
                    }
                    if (total > 0) check(done == total)
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    // ---------- history and file shortcuts ----------

    /** Metadata alone is insufficient: wait for text, an actual page, image or playable stream. */
    fun opened(fileKey: String) {
        val s = _state.value
        if (!isCurrentAccount() || s.phase != PreviewPhase.Ready || s.failure != null ||
            s.current?.key != fileKey || lastOpened == fileKey
        ) return
        graph.history.openFile(accountId, bucket, fileKey)
        lastOpened = fileKey
    }

    fun saveReading(position: ReadingProgress) {
        val s = _state.value
        if (!isCurrentAccount() || !s.readable || s.versionPending || lastOpened != key) return
        val progress = position.copy(
            eTag = s.file?.eTag?.takeIf { it.isNotBlank() } ?: s.initialProgress?.eTag,
            page = position.page.coerceAtLeast(1), fraction = position.fraction.safeFraction(),
        )
        if (lastSaved == progress) return
        graph.history.saveProgress(accountId, bucket, key, progress)
        lastSaved = progress
    }

    fun acceptVersion(position: ReadingProgress) {
        if (!isCurrentAccount() || !_state.value.versionPending || lastOpened != key) return
        _state.update { it.copy(versionPending = false, initialProgress = position) }
        saveReading(position)
    }

    fun setFavorite(enabled: Boolean) {
        val s = _state.value
        if (!isCurrentAccount() || s.phase == PreviewPhase.Loading || !s.failure.mayRemoveFavorite()) return
        val target = s.current?.key ?: key
        if (s.failure != null) {
            val favorite = graph.buckets.favorites.value.any { it.location.bucket == bucket && it.fileKey == target }
            if (enabled || !favorite) return
        }
        viewModelScope.launch {
            try {
                graph.buckets.setFileFavorite(bucket, target, enabled)
                _state.update { it.copy(message = if (enabled) "已加入常用" else "已移出常用") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(message = e.toUiError().message) }
            }
        }
    }

    // ---------- images ----------

    fun onPageChanged(index: Int) {
        _state.update { if (index in it.images.indices) it.copy(currentIndex = index) else it }
    }

    fun showOriginal(fileKey: String) {
        _state.update { it.copy(originals = it.originals + fileKey) }
    }

    // ---------- info ----------

    fun showInfo() {
        if (!isCurrentAccount()) return
        val file = _state.value.current ?: return
        val cached = detailsCache[file.key]
        _state.update { it.copy(info = InfoState(file, cached)) }
        if (cached != null) return
        viewModelScope.launch {
            try {
                val d = objects.details(file.bucket, file.key)
                detailsCache[file.key] = d
                _state.update { s -> if (s.info?.file?.key == file.key) s.copy(info = InfoState(file, d)) else s }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { s -> if (s.info?.file?.key == file.key) s.copy(info = InfoState(file, null, e.toUiError())) else s }
            }
        }
    }

    fun dismissInfo() = _state.update { it.copy(info = null) }

    // ---------- actions ----------

    fun requestRename() {
        val file = _state.value.current ?: return
        _state.update { it.copy(dialog = PreviewDialog.Rename(file)) }
    }

    fun confirmRename(newName: String) {
        val file = (_state.value.dialog as? PreviewDialog.Rename)?.file ?: return
        if (!isCurrentAccount()) return
        _state.update { it.copy(dialog = null, busy = true) }
        viewModelScope.launch {
            try {
                val result = objects.rename(bucket, file.key, newName.trim())
                if (result.taskId != null) {
                    _state.update { it.copy(busy = false, message = "已加入重命名队列，可在传输页查看") }
                } else {
                    _state.update { it.copy(busy = false, returnToBrowser = true) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(busy = false, message = e.toUiError().message) }
            }
        }
    }

    fun requestDownload() {
        val file = _state.value.current ?: return
        if (transfers.shouldConfirmDownload(file.size)) {
            _state.update { it.copy(dialog = PreviewDialog.ConfirmDownload(file)) }
        } else {
            startDownload(file)
        }
    }

    fun confirmDownload() {
        val d = _state.value.dialog as? PreviewDialog.ConfirmDownload ?: return
        _state.update { it.copy(dialog = null) }
        startDownload(d.file)
    }

    private fun startDownload(file: FileItem.File) {
        if (!isCurrentAccount()) return
        viewModelScope.launch {
            try {
                transfers.enqueueDownload(file)
                _state.update { it.copy(message = "已加入下载队列：${file.name}") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(message = e.toUiError().let { u -> "${u.title}：${u.message}" }) }
            }
        }
    }

    fun requestDelete() {
        val file = _state.value.current ?: return
        _state.update { it.copy(dialog = PreviewDialog.ConfirmDelete(file)) }
    }

    fun confirmDelete() {
        if (!isCurrentAccount()) return
        val d = _state.value.dialog as? PreviewDialog.ConfirmDelete ?: return
        _state.update { it.copy(dialog = null, busy = true) }
        viewModelScope.launch {
            try {
                objects.delete(bucket, listOf(d.file.key), emptyList())
                _state.update { it.copy(busy = false, returnToBrowser = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update {
                    it.copy(busy = false, message = e.toUiError().let { u -> "${u.title}：${u.message}" })
                }
            }
        }
    }

    fun dismissDialog() = _state.update { it.copy(dialog = null) }

    fun messageShown() = _state.update { it.copy(message = null) }

    fun externalOpenHandled() = _state.update { it.copy(externalOpenPath = null) }

    /** Reuse the verified object version when handing a document to the external viewer. */
    fun openWithExternalApp() {
        if (!isCurrentAccount()) return
        val s = _state.value
        val file = s.current ?: return
        if (s.busy) return
        // Decrypted content is not handed to other apps from the preview; 下载 saves it deliberately.
        if (file.encrypted) {
            _state.update { it.copy(message = "加密文件不能直接用其他应用打开，请先下载解密后的文件") }
            return
        }
        val document = when (val content = s.content) {
            is ContentState.PdfReady -> File(content.path)
            is ContentState.WorkbookReady -> content.book.file
            else -> if (s.kind == PreviewKind.Spreadsheet && !file.eTag.isNullOrBlank()) {
                File(cacheDir, "preview-open/${previewCacheName(accountId, file)}/document.xlsx")
                    .takeIf { it.length() > 0 && it.length() == file.size }
            } else null
        }
        if (document?.isFile == true) {
            _state.update { it.copy(externalOpenPath = document.absolutePath) }
            return
        }
        if (file.size > PDF_PREVIEW_LIMIT_BYTES) {
            _state.update {
                it.copy(message = "文件超过 50 MB（${formatBytes(file.size)}），请先点击「下载」保存到本地后打开")
            }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            val hash = previewCacheName(accountId, file)
            val dir = File(File(cacheDir, "preview-open"), hash).apply { mkdirs() }
            val safeName = file.name.replace('/', '_').replace('\\', '_').ifBlank { "file" }
            val target = File(dir, safeName)
            if (!file.eTag.isNullOrBlank() && target.exists() && target.length() > 0 && target.length() == file.size) {
                _state.update { it.copy(busy = false, externalOpenPath = target.absolutePath) }
                return@launch
            }
            val part = File(dir, "$safeName.part")
            try {
                withContext(Dispatchers.IO) { streamTo(objects.previewUrl(file.bucket, file.key), part, file.size) }
                check(part.renameTo(target))
                _state.update { it.copy(busy = false, externalOpenPath = target.absolutePath) }
            } catch (e: CancellationException) {
                part.delete()
                throw e
            } catch (e: Throwable) {
                part.delete()
                _state.update {
                    it.copy(busy = false, message = "下载失败：${e.toUiError().message}")
                }
            }
        }
    }

    private companion object {
        const val MAX_LIST_PAGES = 10
    }
}

internal fun Throwable.toUiError(): UiError =
    (this as? AppException)?.error ?: UiError(
        ErrorKind.Unknown, "加载失败", message?.takeIf { it.isNotBlank() } ?: "出了点问题，请重试。",
        code = javaClass.simpleName, retryable = true,
    )
