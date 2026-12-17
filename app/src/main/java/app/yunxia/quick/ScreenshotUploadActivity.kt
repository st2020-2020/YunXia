package app.yunxia.quick

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.yunxia.core.data.ThemeMode
import app.yunxia.core.data.dataGraph
import app.yunxia.core.designsystem.theme.YunxiaTheme
import app.yunxia.feature.upload.ScreenshotFinder
import app.yunxia.feature.upload.photoAccess
import app.yunxia.feature.upload.photoPermissions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Small dialog behind the 「上传截图」 tile and the 「上传最新截图」 shortcut: shows the newest screenshot and
 * uploads it only after one explicit tap, so a sensitive screenshot is never sent by accident.
 */
class ScreenshotUploadActivity : ComponentActivity() {

    private var state by mutableStateOf<ScreenshotDialogState>(ScreenshotDialogState.Loading)
    private var askedBefore = false
    private var lookup: Job? = null

    private val permission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        askedBefore = true
        refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        askedBefore = savedInstanceState?.getBoolean(ASKED) ?: false
        val graph = dataGraph
        setContent {
            val settings by graph.settings.settings.collectAsStateWithLifecycle()
            val dark = when (settings.themeMode) {
                ThemeMode.System -> isSystemInDarkTheme()
                ThemeMode.Light -> false
                ThemeMode.Dark -> true
            }
            YunxiaTheme(darkTheme = dark, dynamicColor = settings.dynamicColor) {
                ScreenshotDialog(
                    state = state,
                    nowMillis = System.currentTimeMillis(),
                    onUpload = ::upload,
                    onGrant = { if (askedBefore) openSettings() else permission.launch(photoPermissions(android.os.Build.VERSION.SDK_INT)) },
                    onOpenSettings = ::openSettings,
                    onClose = ::finish,
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Coming back from the system permission page or the quick-upload settings.
        if (state !is ScreenshotDialogState.Uploading) refresh()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(ASKED, askedBefore)
        super.onSaveInstanceState(outState)
    }

    private fun refresh() {
        lookup?.cancel()
        lookup = lifecycleScope.launch {
            val graph = dataGraph
            val quick = graph.settings.settings.value.quickUpload
            val accounts = graph.accounts.accounts.value
            val access = photoAccess()
            val latest = if (quick.configured && access != app.yunxia.feature.upload.PhotoAccess.None) {
                withContext(Dispatchers.IO) { ScreenshotFinder.latest(applicationContext) }
            } else null
            state = screenshotDialogState(
                configured = quick.configured,
                accountExists = accounts.any { it.id == quick.accountId },
                noAccount = accounts.isEmpty(),
                access = access, askedBefore = askedBefore, latest = latest,
            )
        }
    }

    private fun upload() {
        val ready = state as? ScreenshotDialogState.Ready ?: return
        state = ScreenshotDialogState.Uploading
        lifecycleScope.launch {
            val outcome = runQuickUpload(this@ScreenshotUploadActivity, dataGraph, listOf(ready.screenshot.toUploadItem()))
            reportOutcome(this@ScreenshotUploadActivity, outcome)
            finish()
        }
    }

    private fun openSettings() {
        openMainApp(this, ACTION_OPEN_QUICK_UPLOAD)
        finish()
    }

    private companion object {
        const val ASKED = "askedPermission"
    }
}

