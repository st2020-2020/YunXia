package app.yunxia

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.WindowCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import app.yunxia.core.data.LocalDataGraph
import app.yunxia.core.data.ThemeMode
import app.yunxia.core.data.dataGraph
import app.yunxia.core.designsystem.AppChrome
import app.yunxia.core.designsystem.LocalAppChrome
import app.yunxia.core.designsystem.theme.YunxiaTheme
import app.yunxia.navigation.ExternalRequests
import app.yunxia.navigation.UploadCoordinator
import app.yunxia.navigation.YunxiaRoot
import app.yunxia.quick.ClipboardImageOffer
import app.yunxia.quick.sharedStreams
import app.yunxia.ui.LockScreen
import app.yunxia.update.SHOW_UPDATE

/** FragmentActivity because BiometricPrompt needs one. */
class MainActivity : FragmentActivity() {

    private val upload: UploadCoordinator by viewModels()
    private var openUpdate by mutableStateOf(false)
    private val requests = ExternalRequests()
    private val clipboard by lazy { ClipboardImageOffer(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) {
            receiveShare(intent)
            requests.accept(intent)
        } else {
            // A request still waiting behind the lock screen survives rotation and theme changes.
            requests.restore(savedInstanceState)
        }
        openUpdate = savedInstanceState?.getBoolean(SHOW_UPDATE) ?: (intent?.action == SHOW_UPDATE)
        val updates = (application as YunxiaApp).updates

        val graph = dataGraph
        setContent {
            val settings by graph.settings.settings.collectAsStateWithLifecycle()
            val locked by graph.appLock.locked.collectAsStateWithLifecycle()
            val dark = when (settings.themeMode) {
                ThemeMode.System -> isSystemInDarkTheme()
                ThemeMode.Light -> false
                ThemeMode.Dark -> true
            }
            LaunchedEffect(dark) {
                val bars = WindowCompat.getInsetsController(window, window.decorView)
                bars.isAppearanceLightStatusBars = !dark
                bars.isAppearanceLightNavigationBars = !dark
            }
            val chrome = remember { AppChrome() }
            val content = rememberSaveableStateHolder()
            // A system picker can trigger auto-lock. Keep the review model while hiding all app content.
            val uploadOwner = key(upload.session, upload.target != null) { rememberViewModelStoreOwner() }
            YunxiaTheme(darkTheme = dark, dynamicColor = settings.dynamicColor) {
                CompositionLocalProvider(
                    LocalDataGraph provides graph,
                    LocalAppChrome provides chrome,
                ) {
                    Surface {
                        Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
                            if (locked) {
                                LockScreen(onUnlock = ::showBiometricPrompt)
                            } else {
                                content.SaveableStateProvider("unlocked") {
                                    YunxiaRoot(upload, uploadOwner, updates, openUpdate, requests, clipboard) { openUpdate = false }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(SHOW_UPDATE, openUpdate)
        requests.save(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openUpdate = intent.action == SHOW_UPDATE
        receiveShare(intent)
        requests.accept(intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Only the type description is read here. The content is read after the user taps 「上传」.
        if (hasFocus && dataGraph.accounts.current.value != null) clipboard.check()
    }

    private fun showBiometricPrompt() {
        val prompt = BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    dataGraph.appLock.unlock()
                }
            },
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("解锁云匣")
            .setSubtitle("验证身份后继续")
            // API 28–29 reject BIOMETRIC_STRONG combined with DEVICE_CREDENTIAL.
            .setAllowedAuthenticators(
                if (Build.VERSION.SDK_INT >= 30) BIOMETRIC_STRONG or DEVICE_CREDENTIAL else BIOMETRIC_WEAK or DEVICE_CREDENTIAL,
            )
            .build()
        prompt.authenticate(info)
    }

    /** Files shared from other apps ("分享 → 云匣"). */
    private fun receiveShare(intent: Intent?) {
        if (intent == null) return
        val uris = intent.sharedStreams()
        if (uris.isEmpty()) return
        upload.receive(this, uris, intent.type)
    }
}
