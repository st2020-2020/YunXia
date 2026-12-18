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
import app.yunxia.core.data.internal.vault.DecryptServer
import app.yunxia.core.data.internal.vault.KeystoreWrapper
import app.yunxia.core.data.internal.vault.PlainRangeReader
import app.yunxia.core.data.internal.vault.PresignedCipherFetcher
import app.yunxia.core.data.internal.vault.VaultDiscovery
import app.yunxia.core.data.internal.vault.VaultKeyStore
import app.yunxia.core.data.internal.vault.VaultManager
import app.yunxia.core.data.internal.vault.VaultPlainSource
import app.yunxia.core.data.internal.vault.VaultRegistry
import app.yunxia.core.data.internal.vault.VaultRepositoryImpl
import app.yunxia.core.data.internal.vault.VaultThumbnails
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.yunxia.core.data.internal.error.ErrorContext
import app.yunxia.core.data.internal.error.mapErrors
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

    // ---------- encrypted vaults (0.7) ----------
    private val vaultManager = VaultManager(
        VaultRegistry(File(app.filesDir, "yunxia/vaults.json")),
        VaultKeyStore(File(app.noBackupFilesDir, "vault-keys"), KeystoreWrapper()),
    )
    private val vaultDiscovery = VaultDiscovery(vaultManager)
    private val vaultFetcher = PresignedCipherFetcher(accounts.pool)
    private val vaultReader = PlainRangeReader(vaultFetcher)
    private val vaultPlain = VaultPlainSource(vaultManager, vaultReader, vaultFetcher)
    private val vaultThumbnails = VaultThumbnails(File(app.cacheDir, "vault-thumbs"), vaultPlain)
    private val decryptServer = DecryptServer(vaultPlain, vaultThumbnails)
    val vaultRepository = VaultRepositoryImpl(
        accounts, settings, vaultManager, vaultDiscovery, pageCache, decryptServer, vaultThumbnails, vaultReader,
        File(app.cacheDir, "yunxia/vault-tmp"), scope,
    )
    override val vaults get() = vaultRepository

    val transferRepository = TransferRepositoryImpl(app, database.transfers(), accounts, settings, history, vaultManager, vaultDiscovery, scope)
    override val transfers get() = transferRepository
    override val objects = ObjectRepositoryImpl(
        accounts, settings, pageCache, vaultManager, vaultDiscovery, decryptServer, vaultPlain,
        onVaultRootsDeleted = { ids -> ids.forEach { vaultRepository.forget(it) } },
    ) { transferRepository }
    override val appLock = AppLockImpl(settings, scope)
    /** Created on first use (UI, worker or receiver); it reads its own small preferences file. */
    val backupRepository by lazy {
        BackupRepositoryImpl(app, accounts, scope) { accountId, location ->
            // Also a vault this device never listed: its marker is looked up in the target and its parents.
            vaultManager.forLocation(accountId, location) != null || withContext(Dispatchers.IO) {
                mapErrors(ErrorContext(location.bucket.name, location.prefix, "oss:GetObject")) {
                    accounts.pool.acquire(accountId).use { vaultDiscovery.find(accountId, it.gateway, location) } != null
                }
            }
        }
    }
    override val backup get() = backupRepository
    override val security = SecurityRepositoryImpl(
        accounts, buckets, SecurityReportStore(File(app.filesDir, "yunxia/security")), scope,
    )
    val transferEngine = TransferEngine(app, transferRepository, accounts, settings, pageCache, vaultManager, vaultDiscovery)

    init {
        // Plaintext names inside vaults never go into the visit history.
        history.isPrivate = { accountId, bucket, key -> vaultManager.forLocation(accountId, bucket, key) != null }
        vaultRepository.start()
        // Re-registers backup triggers after updates and reboots without blocking app start.
        scope.launch { backupRepository }
        accounts.onRemoved = { id ->
            history.forget(id)
            pageCache.forget(id)
            vaultRepository.forgetAccount(id)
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
