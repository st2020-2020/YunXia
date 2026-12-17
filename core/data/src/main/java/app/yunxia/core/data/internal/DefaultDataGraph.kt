package app.yunxia.core.data.internal

import android.content.Context
import androidx.room.Room
import app.yunxia.core.data.DataGraph
import app.yunxia.core.data.DataGraphProvider
import app.yunxia.core.data.HistoryRepository
import app.yunxia.core.data.QuickUploadSettings
import app.yunxia.core.data.internal.account.AccountRepositoryImpl
import app.yunxia.core.data.internal.account.SecretVault
import app.yunxia.core.data.internal.backup.BackupRepositoryImpl
import app.yunxia.core.data.internal.bucket.BucketRepositoryImpl
import app.yunxia.core.data.internal.objects.ObjectRepositoryImpl
import app.yunxia.core.data.internal.objects.PageCache
import app.yunxia.core.data.internal.security.SecurityReportStore
import app.yunxia.core.data.internal.security.SecurityRepositoryImpl
import app.yunxia.core.data.internal.settings.SettingsRepositoryImpl
import app.yunxia.core.data.internal.store.PrefsStore
import app.yunxia.core.data.internal.transfer.TransferEngine
import app.yunxia.core.data.internal.transfer.TransferRepositoryImpl
import app.yunxia.core.data.internal.transfer.db.YunxiaDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

internal class DefaultDataGraph private constructor(context: Context) : DataGraph {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val store = PrefsStore(app)
    private val pageCache = PageCache(File(app.cacheDir, "yunxia/pages"))
    private val database by lazy {
        Room.databaseBuilder(app, YunxiaDatabase::class.java, "yunxia.db").build()
    }

    override val history = HistoryRepository(store, scope)
    override val settings = SettingsRepositoryImpl(store)
    override val accounts = AccountRepositoryImpl(app, store, SecretVault())
    override val buckets = BucketRepositoryImpl(accounts, store, File(app.filesDir, "yunxia/buckets"), scope)
    val transferRepository = TransferRepositoryImpl(app, database.transfers(), accounts, settings, history, scope)
    override val transfers get() = transferRepository
    override val objects = ObjectRepositoryImpl(accounts, settings, pageCache) { transferRepository }
    override val appLock = AppLockImpl(settings, scope)
    /** Created on first use (UI, worker or receiver); it reads its own small preferences file. */
    val backupRepository by lazy { BackupRepositoryImpl(app, accounts, scope) }
    override val backup get() = backupRepository
    override val security = SecurityRepositoryImpl(
        accounts, buckets, SecurityReportStore(File(app.filesDir, "yunxia/security")), scope,
    )
    val transferEngine = TransferEngine(app, transferRepository, accounts, settings, pageCache)

    init {
        // Re-registers backup triggers after updates and reboots without blocking app start.
        scope.launch { backupRepository }
        accounts.onRemoved = { id ->
            history.forget(id)
            pageCache.forget(id)
            scope.launch {
                buckets.forget(id)
                security.forget(id)
                transferRepository.forgetAccount(id)
                // Backup never falls back to another account either: it stops and asks for a new target.
                backupRepository.onAccountRemoved(id)
                // Quick upload must never fall back to another account: the user picks a new target.
                settings.update { s ->
                    if (s.quickUpload.accountId == id) s.copy(quickUpload = QuickUploadSettings()) else s
                }
            }
        }
    }

    companion object {
        @Volatile private var instance: DefaultDataGraph? = null

        fun create(context: Context): DefaultDataGraph = instance ?: synchronized(this) {
            instance ?: DefaultDataGraph(context).also { instance = it }
        }

        /** For workers and receivers: the Application's graph, or a new one if it was never created. */
        fun get(context: Context): DefaultDataGraph = instance
            ?: ((context.applicationContext as? DataGraphProvider)?.dataGraph as? DefaultDataGraph)
            ?: create(context)
    }
}
