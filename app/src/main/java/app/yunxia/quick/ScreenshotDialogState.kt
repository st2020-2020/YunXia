package app.yunxia.quick

import app.yunxia.feature.upload.PhotoAccess
import app.yunxia.feature.upload.Screenshot

/** What the screenshot confirmation dialog shows. */
internal sealed interface ScreenshotDialogState {
    data object Loading : ScreenshotDialogState
    data class NotConfigured(val noAccount: Boolean) : ScreenshotDialogState
    data class NeedPermission(val askedBefore: Boolean) : ScreenshotDialogState
    /** [partialAccess]: Android 14 limited access, so the newest screenshot may simply be hidden. */
    data class NoScreenshot(val partialAccess: Boolean) : ScreenshotDialogState
    data class Ready(val screenshot: Screenshot) : ScreenshotDialogState
    data object Uploading : ScreenshotDialogState
}

/** Screenshots older than this still upload, but the dialog makes their age stand out. */
internal const val STALE_SCREENSHOT_MILLIS = 30 * 60_000L

internal fun isStaleScreenshot(addedAtMillis: Long, nowMillis: Long): Boolean =
    nowMillis - addedAtMillis > STALE_SCREENSHOT_MILLIS

/**
 * Pure decision of the dialog state, in the order the user has to fix things: target first (nothing works
 * without it), then the photo permission, then the lookup result.
 */
internal fun screenshotDialogState(
    configured: Boolean,
    accountExists: Boolean,
    noAccount: Boolean,
    access: PhotoAccess,
    askedBefore: Boolean,
    latest: Screenshot?,
): ScreenshotDialogState = when {
    !configured || !accountExists -> ScreenshotDialogState.NotConfigured(noAccount)
    access == PhotoAccess.None -> ScreenshotDialogState.NeedPermission(askedBefore)
    latest == null -> ScreenshotDialogState.NoScreenshot(partialAccess = access == PhotoAccess.Partial)
    else -> ScreenshotDialogState.Ready(latest)
}
