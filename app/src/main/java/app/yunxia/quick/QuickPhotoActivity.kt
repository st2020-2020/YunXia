package app.yunxia.quick

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import app.yunxia.core.data.dataGraph
import kotlinx.coroutines.launch

/** Shortcut 「快速上传照片」: system photo picker, then straight to the quick-upload target. */
class QuickPhotoActivity : ComponentActivity() {

    private val picker = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        if (uris.isEmpty()) {
            finish()
            return@registerForActivityResult
        }
        lifecycleScope.launch {
            val items = resolveUploadItems(this@QuickPhotoActivity, uris)
            reportOutcome(this@QuickPhotoActivity, runQuickUpload(this@QuickPhotoActivity, dataGraph, items))
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // After recreation the picker result is redelivered through the registry; do not open it twice.
        if (savedInstanceState != null) return
        if (!dataGraph.settings.settings.value.quickUpload.configured) {
            reportOutcome(this, QuickOutcome.NotConfigured(dataGraph.accounts.accounts.value.isEmpty()))
            finish()
            return
        }
        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
    }
}
