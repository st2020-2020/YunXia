package app.yunxia.core.data

import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.yunxia.core.data.internal.backup.BackupScheduler
import app.yunxia.core.data.internal.transfer.TransferWorker
import kotlinx.coroutines.flow.first

/** Hand-written dependency container (no DI framework). One instance per process. */
interface DataGraph {
    val accounts: AccountRepository
    val buckets: BucketRepository
    val objects: ObjectRepository
    val transfers: TransferRepository
    val history: HistoryRepository
    val settings: SettingsRepository
    val appLock: AppLock
    val security: SecurityRepository
    val backup: BackupRepository
    val vaults: VaultRepository
}

/** Implemented by the Application class so activities and workers can reach the graph. */
interface DataGraphProvider {
    val dataGraph: DataGraph
}

val Context.dataGraph: DataGraph
    get() = (applicationContext as DataGraphProvider).dataGraph

val LocalDataGraph = staticCompositionLocalOf<DataGraph> {
    error("LocalDataGraph not provided")
}

/**
 * Check all accounts without opening credentials or starting an OSS connection in an update worker.
 * Includes a running photo backup, so an automatic update install doesn't interrupt it.
 */
suspend fun Context.hasPendingTransfers(): Boolean {
    val work = WorkManager.getInstance(this)
    if (work.getWorkInfosByTagFlow(TransferWorker.TAG).first().any { !it.state.isFinished }) return true
    return work.getWorkInfosByTagFlow(BackupScheduler.TAG).first().any { it.state == WorkInfo.State.RUNNING }
}


object DataGraphs {
    fun create(context: Context): DataGraph = app.yunxia.core.data.internal.DefaultDataGraph.create(context)
}
