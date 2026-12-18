package app.yunxia.core.data.internal.settings

import app.yunxia.core.data.AppSettings
import app.yunxia.core.data.SettingsRepository
import app.yunxia.core.data.internal.store.AppJson
import app.yunxia.core.data.internal.store.PrefsStore
import app.yunxia.core.data.internal.store.SettingsDto
import app.yunxia.core.data.internal.store.toDto
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class SettingsRepositoryImpl(private val store: PrefsStore) : SettingsRepository {
    private val state = MutableStateFlow(decode(store.initial[PrefsStore.SETTINGS]))
    private val mutex = Mutex()

    override val settings: StateFlow<AppSettings> = state.asStateFlow()

    override suspend fun update(transform: (AppSettings) -> AppSettings) {
        mutex.withLock {
            val next = sanitize(transform(state.value))
            if (next == state.value) return
            state.value = next
            val json = AppJson.encodeToString(SettingsDto.serializer(), next.toDto())
            store.edit { it[PrefsStore.SETTINGS] = json }
        }
    }

    private fun sanitize(s: AppSettings) = s.copy(
        autoLockMinutes = s.autoLockMinutes.coerceAtLeast(0),
        wifiOnlyThresholdMb = s.wifiOnlyThresholdMb.coerceAtLeast(1),
        concurrentTransfers = s.concurrentTransfers.coerceIn(1, 10),
        downloadConfirmMb = s.downloadConfirmMb.coerceAtLeast(1),
        customDomain = s.customDomain?.trim()?.takeIf { it.isNotEmpty() },
        gridColumns = s.gridColumns.coerceIn(2, 6),
        vaultAutoLockMinutes = s.vaultAutoLockMinutes.coerceAtLeast(-1),
    )

    private companion object {
        fun decode(json: String?): AppSettings = json?.let {
            runCatching { AppJson.decodeFromString(SettingsDto.serializer(), it).toModel() }.getOrNull()
        } ?: AppSettings()
    }
}
