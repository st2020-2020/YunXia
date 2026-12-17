package app.yunxia.feature.security

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.yunxia.core.data.AppException
import app.yunxia.core.data.RiskLevel
import app.yunxia.core.data.SecurityFinding
import app.yunxia.core.data.SecurityReport
import app.yunxia.core.data.SecurityRepository
import app.yunxia.core.data.UiError
import app.yunxia.core.oss.RefererConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SecurityUiState(
    val report: SecurityReport? = null,
    val running: Boolean = false,
    /** 0..1 while [running]. */
    val progress: Float = 0f,
    /** The last checkup failed; with a [report] present the old result is still shown. */
    val error: UiError? = null,
    /** Keys (see [key]) of findings whose fix is being applied. */
    val fixing: Set<String> = emptySet(),
    val fixErrors: Map<String, UiError> = emptyMap(),
    /** One-shot snackbar text, cleared by [SecurityViewModel.consumeMessage]. */
    val message: String? = null,
)

private data class Local(
    val checking: Boolean = false,
    val error: UiError? = null,
    val fixing: Set<String> = emptySet(),
    val fixErrors: Map<String, UiError> = emptyMap(),
    val message: String? = null,
)

class SecurityViewModel(private val repository: SecurityRepository) : ViewModel() {

    private val local = MutableStateFlow(Local())

    val state: StateFlow<SecurityUiState> = combine(
        repository.report, repository.running, repository.progress, local,
    ) { report, running, progress, l -> assemble(report, running, progress, l) }
        .stateIn(
            viewModelScope, SharingStarted.WhileSubscribed(5_000),
            assemble(repository.report.value, repository.running.value, repository.progress.value, local.value),
        )

    init {
        // First visit: nothing to show yet, so start right away. Otherwise show the last result.
        if (repository.report.value == null && !repository.running.value) runCheck()
    }

    fun runCheck() {
        if (local.value.checking || repository.running.value) return
        local.update { it.copy(checking = true, error = null) }
        viewModelScope.launch {
            try {
                repository.runCheck()
            } catch (e: AppException) {
                local.update { it.copy(error = e.error) }
            } finally {
                local.update { it.copy(checking = false) }
            }
        }
    }

    /** [referer] is the edited config for [app.yunxia.core.data.SecurityFix.EditReferer]. */
    fun applyFix(finding: SecurityFinding, referer: RefererConfig? = null) {
        val key = finding.key()
        if (key in local.value.fixing) return
        local.update { it.copy(fixing = it.fixing + key, fixErrors = it.fixErrors - key) }
        viewModelScope.launch {
            try {
                val fresh = repository.applyFix(finding, referer)
                val text = if (fresh.level == RiskLevel.Passed) "已修复" else "已应用，复查仍有提示，请查看详情"
                local.update { it.copy(message = text) }
            } catch (e: AppException) {
                local.update { it.copy(fixErrors = it.fixErrors + (key to e.error)) }
            } finally {
                local.update { it.copy(fixing = it.fixing - key) }
            }
        }
    }

    fun consumeMessage() {
        local.update { it.copy(message = null) }
    }

    private fun assemble(report: SecurityReport?, running: Boolean, progress: Float, l: Local) = SecurityUiState(
        report = report,
        running = running || l.checking,
        progress = progress,
        error = l.error,
        fixing = l.fixing,
        fixErrors = l.fixErrors,
        message = l.message,
    )
}
