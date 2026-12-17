package app.yunxia.core.data.internal.backup

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import app.yunxia.core.data.BackupConfig
import app.yunxia.core.data.BackupLayout
import app.yunxia.core.data.UiError
import app.yunxia.core.data.internal.store.AppJson
import app.yunxia.core.data.internal.store.LocationDto
import app.yunxia.core.data.internal.store.UiErrorDto
import app.yunxia.core.data.internal.store.toDto
import app.yunxia.core.oss.StorageClass
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import java.io.IOException

private val D = BackupConfig()

@Serializable
internal data class BackupConfigDto(
    val enabled: Boolean = D.enabled,
    val accountId: String? = null,
    val location: LocationDto? = null,
    val albumIds: List<String> = emptyList(),
    val includeVideos: Boolean = D.includeVideos,
    val layout: BackupLayout = D.layout,
    val storageClass: StorageClass = D.storageClass,
    val wifiOnly: Boolean = D.wifiOnly,
    val chargingOnly: Boolean = D.chargingOnly,
    val onlyAfterMillis: Long? = null,
) {
    fun toModel() = BackupConfig(
        enabled = enabled,
        accountId = accountId,
        location = location?.toModel(),
        albumIds = albumIds.toSet(),
        includeVideos = includeVideos,
        layout = layout,
        storageClass = storageClass,
        wifiOnly = wifiOnly,
        chargingOnly = chargingOnly,
        onlyAfterMillis = onlyAfterMillis,
    )
}

internal fun BackupConfig.toDto() = BackupConfigDto(
    enabled, accountId, location?.toDto(), albumIds.sorted(), includeVideos, layout, storageClass,
    wifiOnly, chargingOnly, onlyAfterMillis,
)

/** Engine state that must survive process death, separate from the user's choices. */
@Serializable
internal data class BackupRuntimeDto(
    val paused: Boolean = false,
    val lastCompletedAtMillis: Long? = null,
    /** Why the backup stopped; cleared by the user acting (retry, new target) or by fixed credentials. */
    val attention: UiErrorDto? = null,
    /** Credential generation of the target account when [attention] was recorded. */
    val attentionGeneration: Long? = null,
)

internal data class BackupRuntime(
    val paused: Boolean = false,
    val lastCompletedAtMillis: Long? = null,
    val attention: UiError? = null,
    val attentionGeneration: Long? = null,
)

private fun BackupRuntimeDto.toModel() = BackupRuntime(paused, lastCompletedAtMillis, attention?.toModel(), attentionGeneration)
private fun BackupRuntime.toDto() = BackupRuntimeDto(paused, lastCompletedAtMillis, attention?.toDto(), attentionGeneration)

/**
 * Device-wide backup preferences in their own DataStore file ("backup.preferences_pb"), so the
 * main settings document and its migrations stay untouched.
 */
internal class BackupStore(context: Context) {
    private val dataStore: DataStore<Preferences> = PreferenceDataStoreFactory.create(
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
        produceFile = { context.preferencesDataStoreFile("backup") },
    )
    private val mutex = Mutex()

    private val initial: Preferences = runBlocking(Dispatchers.IO) {
        dataStore.data.catch { if (it is IOException) emit(emptyPreferences()) else throw it }.first()
    }

    private val _config = MutableStateFlow(decodeConfig(initial[CONFIG]))
    private val _runtime = MutableStateFlow(decodeRuntime(initial[RUNTIME]))
    val config: StateFlow<BackupConfig> = _config.asStateFlow()
    val runtime: StateFlow<BackupRuntime> = _runtime.asStateFlow()

    /** Atomically replaces the config; returns (old, new). */
    suspend fun updateConfig(transform: (BackupConfig) -> BackupConfig): Pair<BackupConfig, BackupConfig> = mutex.withLock {
        val old = _config.value
        val new = transform(old)
        if (new != old) {
            dataStore.edit { it[CONFIG] = AppJson.encodeToString(BackupConfigDto.serializer(), new.toDto()) }
            _config.value = new
        }
        old to new
    }

    suspend fun updateRuntime(transform: (BackupRuntime) -> BackupRuntime): BackupRuntime = mutex.withLock {
        val new = transform(_runtime.value)
        if (new != _runtime.value) {
            dataStore.edit { it[RUNTIME] = AppJson.encodeToString(BackupRuntimeDto.serializer(), new.toDto()) }
            _runtime.value = new
        }
        new
    }

    companion object {
        private val CONFIG = stringPreferencesKey("config")
        private val RUNTIME = stringPreferencesKey("runtime")

        fun decodeConfig(json: String?): BackupConfig = json?.let {
            runCatching { AppJson.decodeFromString(BackupConfigDto.serializer(), it).toModel() }.getOrNull()
        } ?: BackupConfig()

        fun encodeConfig(config: BackupConfig): String = AppJson.encodeToString(BackupConfigDto.serializer(), config.toDto())

        private fun decodeRuntime(json: String?): BackupRuntime = json?.let {
            runCatching { AppJson.decodeFromString(BackupRuntimeDto.serializer(), it).toModel() }.getOrNull()
        } ?: BackupRuntime()
    }
}
