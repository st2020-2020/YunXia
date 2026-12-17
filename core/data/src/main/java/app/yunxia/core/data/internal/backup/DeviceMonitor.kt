package app.yunxia.core.data.internal.backup

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Network and charging state, only to explain why pending items wait (「等待 Wi-Fi」).
 * WorkManager enforces the real constraints; this never decides whether work runs.
 */
internal class DeviceMonitor(private val context: Context) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val _state = MutableStateFlow(read())
    val state: StateFlow<DeviceConditions> = _state.asStateFlow()

    init {
        runCatching {
            connectivity?.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onLost(network: Network) = _state.update { it.copy(online = false, unmetered = false) }
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = _state.update {
                    it.copy(online = caps.isOnline(), unmetered = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
                }
            })
        }
        runCatching {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_POWER_CONNECTED)
                addAction(Intent.ACTION_POWER_DISCONNECTED)
            }
            ContextCompat.registerReceiver(
                context,
                object : BroadcastReceiver() {
                    override fun onReceive(context: Context, intent: Intent) =
                        _state.update { it.copy(charging = intent.action == Intent.ACTION_POWER_CONNECTED) }
                },
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }
    }

    private fun read(): DeviceConditions {
        val caps = runCatching { connectivity?.let { it.getNetworkCapabilities(it.activeNetwork) } }.getOrNull()
        return DeviceConditions(
            online = caps?.isOnline() ?: (connectivity == null),
            unmetered = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ?: false,
            charging = isCharging(),
        )
    }

    private fun isCharging(): Boolean =
        runCatching { context.getSystemService(BatteryManager::class.java)?.isCharging }.getOrNull() ?: false

    private fun NetworkCapabilities.isOnline() =
        hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}
