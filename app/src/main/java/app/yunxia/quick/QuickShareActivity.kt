package app.yunxia.quick

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import app.yunxia.core.data.dataGraph
import kotlinx.coroutines.launch

/**
 * 「快传到云匣」 share target. Shows no UI: queues the shared files for the quick-upload target while the
 * share's Uri grants are still valid, toasts, and finishes. It never touches the app lock because quick
 * upload only writes to the cloud.
 */
class QuickShareActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uris = intent.sharedStreams()
        // A recreated instance has lost its grants and must not queue the same files twice.
        if (savedInstanceState != null || uris.isEmpty()) {
            finish()
            return
        }
        lifecycleScope.launch {
            val items = resolveUploadItems(this@QuickShareActivity, uris, intent.type)
            reportOutcome(this@QuickShareActivity, runQuickUpload(this@QuickShareActivity, dataGraph, items))
            finish()
        }
    }
}
