package app.yunxia.quick

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import app.yunxia.MainActivity
import app.yunxia.core.data.AppException
import app.yunxia.core.data.DataGraph
import app.yunxia.core.data.UploadItem
import app.yunxia.feature.upload.UploadItemResolver
import app.yunxia.feature.upload.quickUploadStartedMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Intent actions understood by MainActivity (also used by the static shortcuts). */
internal const val ACTION_OPEN_QUICK_UPLOAD = "app.yunxia.action.OPEN_QUICK_UPLOAD"
internal const val ACTION_OPEN_TRANSFERS = "app.yunxia.action.OPEN_TRANSFERS"
/** Tap action of the 相册备份 notification (set by the data layer). */
internal const val ACTION_OPEN_BACKUP = "app.yunxia.action.OPEN_BACKUP"

/** Result of handing files to the quick-upload pipeline. */
internal sealed interface QuickOutcome {
    data class Started(val count: Int, val copiesLinks: Boolean) : QuickOutcome
    /** No target yet, or its account was removed. [noAccount] means the app has no account at all. */
    data class NotConfigured(val noAccount: Boolean) : QuickOutcome
    data class Failed(val message: String) : QuickOutcome
}

/** Delay before 「正在准备」 is shown for slow copies (large videos from cloud-backed providers). */
private const val SLOW_HINT_MILLIS = 1_000L

/**
 * Queues [items] for the quick-upload target. Must run while the Uri grants are still valid: the data layer
 * copies non-persistable sources to durable storage during the call.
 */
internal suspend fun runQuickUpload(context: Context, graph: DataGraph, items: List<UploadItem>): QuickOutcome {
    val app = context.applicationContext
    if (items.isEmpty()) return QuickOutcome.Failed("没有可上传的文件")
    if (!graph.settings.settings.value.quickUpload.configured) return notConfigured(graph)
    return coroutineScope {
        val hint = launch {
            delay(SLOW_HINT_MILLIS)
            Toast.makeText(app, "正在准备 ${items.size} 个文件…", Toast.LENGTH_SHORT).show()
        }
        try {
            graph.transfers.enqueueQuickUpload(items)
            QuickOutcome.Started(items.size, graph.settings.settings.value.quickUpload.linkFormat != null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: AppException) {
            // The target or its account can disappear between the check above and the enqueue.
            val quick = graph.settings.settings.value.quickUpload
            if (!quick.configured || graph.accounts.accounts.value.none { it.id == quick.accountId }) notConfigured(graph)
            else QuickOutcome.Failed(e.error.title)
        } catch (e: Exception) {
            QuickOutcome.Failed("无法加入上传队列，请重试")
        } finally {
            hint.cancel()
        }
    }
}

private fun notConfigured(graph: DataGraph) = QuickOutcome.NotConfigured(noAccount = graph.accounts.accounts.value.isEmpty())

/** Resolves content Uris into upload items. Blocking provider calls run on the IO dispatcher. */
internal suspend fun resolveUploadItems(context: Context, uris: List<Uri>, fallbackMime: String? = null): List<UploadItem> {
    val app = context.applicationContext
    return withContext(Dispatchers.IO) {
        uris.filter { it.scheme == ContentResolver.SCHEME_CONTENT }.distinct().map { uri ->
            val item = UploadItemResolver.resolve(app, uri)
            if (item.mimeType == null && fallbackMime != null && fallbackMime != "*/*") item.copy(mimeType = fallbackMime) else item
        }
    }
}

/** Copy of the Toast that tells the user what happened. */
internal fun QuickOutcome.message(): String = when (this) {
    is QuickOutcome.Started -> quickUploadStartedMessage(count, copiesLinks)
    is QuickOutcome.NotConfigured ->
        if (noAccount) "请先打开云匣添加账号，再使用快速上传"
        else "还没有设置快速上传的位置。设置好后，请再试一次"
    is QuickOutcome.Failed -> message
}

/**
 * Toasts [outcome]. When quick upload is not set up, opens the quick-upload settings in the main app
 * (nothing is queued, so the user has to share again after configuring).
 */
internal fun reportOutcome(context: Context, outcome: QuickOutcome) {
    val app = context.applicationContext
    Toast.makeText(app, outcome.message(), Toast.LENGTH_LONG).show()
    if (outcome is QuickOutcome.NotConfigured) openMainApp(app, ACTION_OPEN_QUICK_UPLOAD)
}

internal fun openMainApp(context: Context, action: String? = null) {
    context.startActivity(
        Intent(context, MainActivity::class.java).setAction(action ?: Intent.ACTION_MAIN)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
}

/** Uris of a SEND / SEND_MULTIPLE intent. */
internal fun Intent.sharedStreams(): List<Uri> = when (action) {
    Intent.ACTION_SEND -> listOfNotNull(streamExtra())
    Intent.ACTION_SEND_MULTIPLE -> streamListExtra()
    else -> emptyList()
}

@Suppress("DEPRECATION")
private fun Intent.streamExtra(): Uri? =
    if (Build.VERSION.SDK_INT >= 33) getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
    else getParcelableExtra(Intent.EXTRA_STREAM)

@Suppress("DEPRECATION")
private fun Intent.streamListExtra(): List<Uri> =
    (if (Build.VERSION.SDK_INT >= 33) getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
    else getParcelableArrayListExtra(Intent.EXTRA_STREAM)) ?: emptyList()
