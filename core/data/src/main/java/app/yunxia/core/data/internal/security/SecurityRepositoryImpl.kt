package app.yunxia.core.data.internal.security

import app.yunxia.core.data.BucketRepository
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.SecurityFinding
import app.yunxia.core.data.SecurityFix
import app.yunxia.core.data.SecurityReport
import app.yunxia.core.data.SecurityRepository
import app.yunxia.core.data.internal.account.AccountRepositoryImpl
import app.yunxia.core.data.internal.error.appError
import app.yunxia.core.oss.RefererConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Storage security checkup of the current account. Probing is read-only; only [applyFix] writes, after the
 * user confirmed. The last report of each account is kept in [store], and [report] follows the current account.
 * The gateway is leased for the whole operation, so switching accounts midway cannot close it underneath.
 */
internal class SecurityRepositoryImpl(
    private val accounts: AccountRepositoryImpl,
    private val buckets: BucketRepository,
    private val store: SecurityReportStore,
    private val scope: CoroutineScope,
    private val scanner: SecurityScanner = SecurityScanner(),
) : SecurityRepository {

    private val _report = MutableStateFlow<SecurityReport?>(null)
    private val _running = MutableStateFlow(false)
    private val _progress = MutableStateFlow(0f)
    /** One check or fix at a time, so a fix never races a full check over the same report. */
    private val operation = Mutex()

    override val report: StateFlow<SecurityReport?> = _report.asStateFlow()
    override val running: StateFlow<Boolean> = _running.asStateFlow()
    override val progress: StateFlow<Float> = _progress.asStateFlow()

    init {
        scope.launch {
            accounts.session.map { it?.accountId }.distinctUntilChanged().collectLatest { id ->
                _report.value = null
                if (id != null) {
                    val saved = withContext(Dispatchers.IO) { store.read(id) }
                    if (accounts.session.value?.accountId == id) _report.value = saved
                }
            }
        }
    }

    override suspend fun runCheck() = operation.withLock {
        val session = accounts.session.value
            ?: throw appError(ErrorKind.InvalidCredentials, "还没有添加账号", "请先添加一个阿里云账号。")
        _progress.value = 0f
        _running.value = true
        try {
            val report = withContext(Dispatchers.Default) {
                accounts.pool.acquire(session.accountId).use { lease ->
                    scanner.scan(session.accountId, session.account.manualBuckets, lease.gateway) { _progress.value = it }
                }
            }
            withContext(Dispatchers.IO) { store.write(report) }
            publish(report)
        } finally {
            _running.value = false
            _progress.value = 0f
        }
    }

    override suspend fun applyFix(finding: SecurityFinding, referer: RefererConfig?): SecurityFinding = operation.withLock {
        val fix = finding.fix
        val bucket = finding.bucket
        if (fix == null || bucket == null) {
            throw appError(ErrorKind.Unknown, "这一项不能一键修复", "请按页面上的说明到阿里云控制台修改。")
        }
        val session = accounts.session.value
        val current = _report.value
        if (session == null || current == null || current.accountId != session.accountId ||
            current.buckets.none { it.bucket == bucket }
        ) {
            throw appError(ErrorKind.NotFound, "体检结果已过期", "账号已切换或结果已更新，请重新体检后再修复。", retryable = true)
        }
        val fresh = withContext(Dispatchers.Default) {
            accounts.pool.acquire(session.accountId).use { lease ->
                scanner.fix(lease.gateway, bucket, finding.check, fix, referer)
            }
        }
        // Persisted for its own account even if the user switched meanwhile; published only while current.
        val updated = current.replace(bucket, fresh)
        withContext(Dispatchers.IO) { store.write(updated) }
        publish(updated)
        if (fix == SecurityFix.MakePrivate) scope.launch { buckets.refresh() } // ACL badges in the bucket list
        fresh.first { it.check == finding.check }
    }

    /** Publishes only while the report's account is still the current one. */
    private fun publish(report: SecurityReport) {
        if (accounts.session.value?.accountId == report.accountId) _report.value = report
    }

    /** Called when an account is removed. */
    suspend fun forget(accountId: String) {
        withContext(Dispatchers.IO) { store.forget(accountId) }
        if (_report.value?.accountId == accountId) _report.value = null
    }
}
