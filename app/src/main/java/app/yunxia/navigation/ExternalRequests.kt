package app.yunxia.navigation

import android.content.Intent
import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.yunxia.quick.ACTION_OPEN_BACKUP
import app.yunxia.quick.ACTION_OPEN_QUICK_UPLOAD
import app.yunxia.quick.ACTION_OPEN_TRANSFERS

/**
 * Screens other entry points (quick-share, tile dialog, launcher shortcuts) ask MainActivity to open.
 * A request waits while the app lock is showing (kept across activity recreation) and is dropped without an
 * account.
 */
internal class ExternalRequests {
    var quickUpload by mutableStateOf(false)
    var transfers by mutableStateOf(false)
    var backup by mutableStateOf(false)

    fun accept(intent: Intent?) {
        when (intent?.action) {
            ACTION_OPEN_QUICK_UPLOAD -> quickUpload = true
            ACTION_OPEN_TRANSFERS -> transfers = true
            ACTION_OPEN_BACKUP -> backup = true
        }
    }

    fun save(out: Bundle) {
        out.putBoolean(KEY_QUICK_UPLOAD, quickUpload)
        out.putBoolean(KEY_TRANSFERS, transfers)
        out.putBoolean(KEY_BACKUP, backup)
    }

    fun restore(saved: Bundle) {
        quickUpload = saved.getBoolean(KEY_QUICK_UPLOAD)
        transfers = saved.getBoolean(KEY_TRANSFERS)
        backup = saved.getBoolean(KEY_BACKUP)
    }

    private companion object {
        const val KEY_QUICK_UPLOAD = "request.quickUpload"
        const val KEY_TRANSFERS = "request.transfers"
        const val KEY_BACKUP = "request.backup"
    }
}
