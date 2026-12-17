package app.yunxia.feature.security

import app.yunxia.core.data.AppException
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.RiskLevel
import app.yunxia.core.data.SecurityCheck
import app.yunxia.core.data.SecurityFinding
import app.yunxia.core.data.SecurityFix
import app.yunxia.core.data.SecurityReport
import app.yunxia.core.data.SecurityRepository
import app.yunxia.core.data.UiError
import app.yunxia.core.oss.RefererConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private class FakeSecurityRepository(initial: SecurityReport? = null) : SecurityRepository {
    override val report = MutableStateFlow(initial)
    override val running = MutableStateFlow(false)
    override val progress = MutableStateFlow(0f)
    var checks = 0
    var gate: CompletableDeferred<Unit>? = null
    var checkFailure: AppException? = null
    var fixFailure: AppException? = null
    var fixResult: ((SecurityFinding) -> SecurityFinding)? = null
    var lastReferer: RefererConfig? = null
    var fixCalls = 0

    override suspend fun runCheck() {
        checks++
        gate?.await()
        checkFailure?.let { throw it }
        report.value = report(RiskLevel.Passed)
    }

    override suspend fun applyFix(finding: SecurityFinding, referer: RefererConfig?): SecurityFinding {
        fixCalls++
        lastReferer = referer
        gate?.await()
        fixFailure?.let { throw it }
        return fixResult?.invoke(finding) ?: finding.copy(level = RiskLevel.Passed)
    }
}

private val NetworkError = UiError(ErrorKind.Network, "网络不可用", "请检查网络", "NetworkError", retryable = true)

@OptIn(ExperimentalCoroutinesApi::class)
class SecurityViewModelTest {
    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.collectIn(vm: SecurityViewModel, scope: kotlinx.coroutines.CoroutineScope) {
        scope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect { } }
    }

    @Test fun firstVisitStartsACheckAutomatically() = runTest {
        val repo = FakeSecurityRepository()
        val vm = SecurityViewModel(repo)
        collectIn(vm, backgroundScope)
        advanceUntilIdle()
        assertEquals(1, repo.checks)
        assertNotNull(vm.state.value.report)
        assertFalse(vm.state.value.running)
        assertNull(vm.state.value.error)
    }

    @Test fun existingReportIsShownWithoutChecking() = runTest {
        val repo = FakeSecurityRepository(report(RiskLevel.High))
        val vm = SecurityViewModel(repo)
        collectIn(vm, backgroundScope)
        advanceUntilIdle()
        assertEquals(0, repo.checks)
        assertEquals(RiskLevel.High, vm.state.value.report?.identity?.level)
    }

    @Test fun doesNotStartWhileAnotherCheckIsRunning() = runTest {
        val repo = FakeSecurityRepository()
        repo.running.value = true
        advanceUntilIdle()
        val vm = SecurityViewModel(repo)
        collectIn(vm, backgroundScope)
        advanceUntilIdle()
        assertEquals(0, repo.checks)
        assertTrue(vm.state.value.running)
    }

    @Test fun runningAndProgressAreReflected() = runTest {
        val repo = FakeSecurityRepository()
        repo.gate = CompletableDeferred()
        val vm = SecurityViewModel(repo)
        collectIn(vm, backgroundScope)
        advanceUntilIdle()
        assertTrue(vm.state.value.running)
        repo.progress.value = 0.5f
        advanceUntilIdle()
        assertEquals(0.5f, vm.state.value.progress)
        repo.gate!!.complete(Unit)
        advanceUntilIdle()
        assertFalse(vm.state.value.running)
    }

    @Test fun failureWithoutReportShowsError() = runTest {
        val repo = FakeSecurityRepository()
        repo.checkFailure = AppException(NetworkError)
        val vm = SecurityViewModel(repo)
        collectIn(vm, backgroundScope)
        advanceUntilIdle()
        assertNull(vm.state.value.report)
        assertEquals(NetworkError, vm.state.value.error)
        assertFalse(vm.state.value.running)
    }

    @Test fun retryClearsErrorAndLoadsReport() = runTest {
        val repo = FakeSecurityRepository()
        repo.checkFailure = AppException(NetworkError)
        val vm = SecurityViewModel(repo)
        collectIn(vm, backgroundScope)
        advanceUntilIdle()
        repo.checkFailure = null
        vm.runCheck()
        advanceUntilIdle()
        assertNull(vm.state.value.error)
        assertNotNull(vm.state.value.report)
        assertEquals(2, repo.checks)
    }

    @Test fun failedRecheckKeepsOldReport() = runTest {
        val repo = FakeSecurityRepository(report(RiskLevel.High))
        val vm = SecurityViewModel(repo)
        collectIn(vm, backgroundScope)
        advanceUntilIdle()
        repo.checkFailure = AppException(NetworkError)
        vm.runCheck()
        advanceUntilIdle()
        assertEquals(NetworkError, vm.state.value.error)
        assertEquals(RiskLevel.High, vm.state.value.report?.identity?.level)
    }

    @Test fun concurrentRechecksAreIgnored() = runTest {
        val repo = FakeSecurityRepository(report(RiskLevel.High))
        repo.gate = CompletableDeferred()
        val vm = SecurityViewModel(repo)
        collectIn(vm, backgroundScope)
        advanceUntilIdle()
        vm.runCheck()
        advanceUntilIdle()
        vm.runCheck()
        advanceUntilIdle()
        assertEquals(1, repo.checks)
        repo.gate!!.complete(Unit)
        advanceUntilIdle()
    }

    @Test fun successfulFixPostsMessageAndClearsProgress() = runTest {
        val repo = FakeSecurityRepository(report(RiskLevel.High))
        val vm = SecurityViewModel(repo)
        collectIn(vm, backgroundScope)
        advanceUntilIdle()
        val finding = f(RiskLevel.High, fix = SecurityFix.MakePrivate)
        vm.applyFix(finding)
        advanceUntilIdle()
        assertEquals("已修复", vm.state.value.message)
        assertTrue(vm.state.value.fixing.isEmpty())
        vm.consumeMessage()
        advanceUntilIdle()
        assertNull(vm.state.value.message)
    }

    @Test fun fixIsInProgressWhileRunning() = runTest {
        val repo = FakeSecurityRepository(report(RiskLevel.High))
        repo.gate = CompletableDeferred()
        val vm = SecurityViewModel(repo)
        collectIn(vm, backgroundScope)
        advanceUntilIdle()
        val finding = f(RiskLevel.High, fix = SecurityFix.MakePrivate)
        vm.applyFix(finding)
        advanceUntilIdle()
        vm.applyFix(finding)
        advanceUntilIdle()
        assertEquals(setOf(finding.key()), vm.state.value.fixing)
        assertEquals(1, repo.fixCalls)
        repo.gate!!.complete(Unit)
        advanceUntilIdle()
        assertTrue(vm.state.value.fixing.isEmpty())
    }

    @Test fun failedFixKeepsErrorUntilNextAttempt() = runTest {
        val repo = FakeSecurityRepository(report(RiskLevel.High))
        val error = UiError(ErrorKind.AccessDenied, "没有权限", "缺少 oss:PutBucketAcl", "AccessDenied", suggestedPolicy = "{}")
        repo.fixFailure = AppException(error)
        val vm = SecurityViewModel(repo)
        collectIn(vm, backgroundScope)
        advanceUntilIdle()
        val finding = f(RiskLevel.High, fix = SecurityFix.MakePrivate)
        vm.applyFix(finding)
        advanceUntilIdle()
        assertEquals(error, vm.state.value.fixErrors[finding.key()])
        assertNull(vm.state.value.message)
        repo.fixFailure = null
        vm.applyFix(finding)
        advanceUntilIdle()
        assertTrue(vm.state.value.fixErrors.isEmpty())
        assertEquals("已修复", vm.state.value.message)
    }

    @Test fun fixThatStillFailsRecheckIsNotCalledFixed() = runTest {
        val repo = FakeSecurityRepository(report(RiskLevel.High))
        repo.fixResult = { it.copy(level = RiskLevel.Medium) }
        val vm = SecurityViewModel(repo)
        collectIn(vm, backgroundScope)
        advanceUntilIdle()
        vm.applyFix(f(RiskLevel.High, fix = SecurityFix.MakePrivate))
        advanceUntilIdle()
        assertTrue(vm.state.value.message!!.startsWith("已应用"))
    }

    @Test fun refererConfigIsPassedThrough() = runTest {
        val repo = FakeSecurityRepository(report(RiskLevel.Passed))
        val vm = SecurityViewModel(repo)
        collectIn(vm, backgroundScope)
        advanceUntilIdle()
        val edited = RefererConfig(referers = listOf("*.example.com"), allowEmptyReferer = false)
        vm.applyFix(f(RiskLevel.Medium, SecurityCheck.Referer, fix = SecurityFix.EditReferer(RefererConfig())), edited)
        advanceUntilIdle()
        assertEquals(edited, repo.lastReferer)
    }
}
