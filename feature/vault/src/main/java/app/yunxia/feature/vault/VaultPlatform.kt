package app.yunxia.feature.vault

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.os.PersistableBundle
import android.view.View
import android.view.ViewParent
import android.view.Window
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.WeakHashMap

internal fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

// ---------- FLAG_SECURE ----------

private class SecureState(var users: Int, val wasSecure: Boolean)

private val secureWindows = WeakHashMap<Window, SecureState>()

/**
 * Keeps the window out of screenshots, screen recordings and the recents thumbnail while this composable is
 * shown. Reference counted, and restores the window's previous state when the last user leaves.
 *
 * FLAG_SECURE is per window: a Dialog or ModalBottomSheet is a window of its own and is captured even when the
 * activity window is secure. Used inside one, this secures both the activity window and that dialog window.
 */
@Composable
internal fun SecureWindow() {
    val context = LocalContext.current
    val view = LocalView.current
    DisposableEffect(context, view) {
        val windows = listOfNotNull(context.findActivity()?.window, view.enclosingDialogWindow()).distinct()
        windows.forEach(::acquireSecure)
        onDispose { windows.forEach(::releaseSecure) }
    }
}

/** The window of the Dialog / ModalBottomSheet this view is composed in, or null in the activity's own window. */
private fun View.enclosingDialogWindow(): Window? {
    var p: ViewParent? = parent
    while (p != null) {
        if (p is DialogWindowProvider) return p.window
        p = p.parent
    }
    return null
}

private fun acquireSecure(window: Window) {
    val state = secureWindows.getOrPut(window) {
        SecureState(0, (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0)
    }
    state.users++
    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
}

private fun releaseSecure(window: Window) {
    val state = secureWindows[window] ?: return
    if (--state.users <= 0) {
        secureWindows.remove(window)
        if (!state.wasSecure) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
}

// ---------- Clipboard ----------

/** Copies [text] and, on Android 13+, marks the clip sensitive so the system hides it from previews. */
internal fun copySensitive(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = ClipData.newPlainText(label, text)
    if (Build.VERSION.SDK_INT >= 33) {
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    }
    clipboard.setPrimaryClip(clip)
}

// ---------- Recovery card actions ----------

internal class RecoveryActions(val copy: () -> Unit, val save: () -> Unit)

/**
 * 「复制到剪贴板」 (sensitive clip) and 「保存为文件」 (system document picker) for the recovery card.
 * [onKept] runs once the text has been copied or written.
 */
@Composable
internal fun rememberRecoveryActions(
    text: String,
    vaultName: String,
    snackbar: SnackbarHostState,
    onKept: () -> Unit,
): RecoveryActions {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentText by rememberUpdatedState(text)
    val currentKept by rememberUpdatedState(onKept)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(currentText.toByteArray()) } != null
                }.getOrDefault(false)
            }
            if (ok) {
                currentKept()
                snackbar.showSnackbar("已保存。请把文件放在只有你能访问的地方")
            } else {
                snackbar.showSnackbar("保存失败，请换个位置重试")
            }
        }
    }
    return remember(vaultName, context) {
        RecoveryActions(
            copy = {
                copySensitive(context, "云匣保险箱恢复信息", currentText)
                currentKept()
                scope.launch { snackbar.showSnackbar("已复制。请粘贴到密码管理器后清空剪贴板") }
            },
            save = { launcher.launch(recoveryFileName(vaultName)) },
        )
    }
}

// ---------- Biometric / device credential ----------

/**
 * BIOMETRIC_STRONG or DEVICE_CREDENTIAL, like the app lock, on API 30+. API 28–29 reject that combination,
 * so there it is BIOMETRIC_WEAK or DEVICE_CREDENTIAL.
 */
internal fun deviceAuthenticators(): Int =
    if (Build.VERSION.SDK_INT >= 30) BIOMETRIC_STRONG or DEVICE_CREDENTIAL else BIOMETRIC_WEAK or DEVICE_CREDENTIAL

internal fun canUseDeviceAuth(context: Context): Boolean =
    BiometricManager.from(context).canAuthenticate(deviceAuthenticators()) == BiometricManager.BIOMETRIC_SUCCESS

/**
 * Shows the system prompt. [onSuccess] runs after a successful authentication; [onFailure] gets a message,
 * or null when the user just dismissed the prompt.
 */
internal fun showDeviceAuth(
    context: Context,
    title: String,
    subtitle: String,
    onSuccess: () -> Unit,
    onFailure: (String?) -> Unit,
) {
    val activity = context.findActivity() as? FragmentActivity
    if (activity == null) {
        onFailure("无法打开系统验证")
        return
    }
    val prompt = BiometricPrompt(
        activity,
        ContextCompat.getMainExecutor(activity),
        object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onSuccess()

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                val dismissed = errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                    errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
                    errorCode == BiometricPrompt.ERROR_CANCELED
                onFailure(if (dismissed) null else errString.toString())
            }
        },
    )
    val info = BiometricPrompt.PromptInfo.Builder()
        .setTitle(title)
        .setSubtitle(subtitle)
        .setAllowedAuthenticators(deviceAuthenticators())
        .build()
    prompt.authenticate(info)
}
