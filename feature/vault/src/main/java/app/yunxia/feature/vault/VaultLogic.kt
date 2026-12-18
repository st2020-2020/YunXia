package app.yunxia.feature.vault

import app.yunxia.core.crypto.PasswordStrength
import app.yunxia.core.data.AppException
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.Location
import app.yunxia.core.data.Vault

/** Pure rules of the vault screens, kept free of Compose so they can be unit tested. */

// ---------- Create flow ----------

internal enum class CreateStep { Name, Password, Recovery }

internal fun stepsFor(hasNameStep: Boolean): List<CreateStep> =
    if (hasNameStep) listOf(CreateStep.Name, CreateStep.Password, CreateStep.Recovery)
    else listOf(CreateStep.Password, CreateStep.Recovery)

/** 「第 2 步 / 共 3 步」 */
internal fun stepLabel(step: CreateStep, hasNameStep: Boolean): String {
    val steps = stepsFor(hasNameStep)
    return "第 ${steps.indexOf(step) + 1} 步 / 共 ${steps.size} 步"
}

/** Same rules as the browser's new-folder dialog. Returns an error message or null. */
internal fun validateVaultName(name: String): String? {
    val n = name.trim()
    return when {
        n.isEmpty() -> "名称不能为空"
        n.contains('/') -> "名称不能包含 /"
        n == "." || n == ".." -> "名称不能是 . 或 .."
        else -> null
    }
}

/** Plaintext root of the vault: a new folder below [parent], or the chosen [existing] empty folder. */
internal fun vaultRoot(parent: Location, existing: Location?, name: String): Location {
    if (existing != null) return existing.copy(prefix = existing.prefix.withTrailingSlash())
    return Location(parent.bucket, parent.prefix.withTrailingSlash() + name.trim() + "/")
}

private fun String.withTrailingSlash() = if (isEmpty() || endsWith('/')) this else "$this/"

internal enum class StrengthTone { High, Medium, Ok }

internal data class StrengthUi(val label: String, val tone: StrengthTone, val fraction: Float, val allowed: Boolean)

internal fun strengthUi(strength: PasswordStrength): StrengthUi = when (strength) {
    PasswordStrength.Weak -> StrengthUi("太弱", StrengthTone.High, 0.33f, allowed = false)
    PasswordStrength.Fair -> StrengthUi("一般", StrengthTone.Medium, 0.66f, allowed = true)
    PasswordStrength.Strong -> StrengthUi("很强", StrengthTone.Ok, 1f, allowed = true)
}

internal const val WeakPasswordReason = "密码太弱，离线也能被暴力破解。请加长，或混用多个不相关的词和数字，也可以改用推荐密码。"

/** Why a custom password cannot be used yet (shown inline), or null when it is fine. */
internal fun customPasswordIssue(password: String, confirm: String, strength: PasswordStrength?): String? = when {
    password.isEmpty() -> null
    strength == PasswordStrength.Weak -> WeakPasswordReason
    confirm.isNotEmpty() && confirm != password -> "两次输入的密码不一致"
    else -> null
}

internal fun isCustomPasswordUsable(password: String, confirm: String, strength: PasswordStrength?): Boolean =
    password.isNotEmpty() && confirm == password && strength != null && strengthUi(strength).allowed

/** User-facing text of a failed create / open / unlock call. */
internal fun vaultErrorMessage(t: Throwable, openingExisting: Boolean = false): String {
    val e = (t as? AppException)?.error ?: return t.message?.takeIf { it.isNotBlank() } ?: "操作失败，请重试"
    return when (e.kind) {
        ErrorKind.AlreadyExists -> "这个文件夹不是空的。只有空文件夹才能设为保险箱，请换一个名称，或先清空它。"
        ErrorKind.WrongPassword -> if (openingExisting) "密码或盐不正确" else "密码错误"
        ErrorKind.NotSupported -> e.message.ifBlank { e.title }
        else -> if (e.message.isBlank()) e.title else "${e.title}：${e.message}"
    }
}

/** Suggested name of the saved recovery card. */
internal fun recoveryFileName(vaultName: String): String {
    val clean = vaultName.trim().trimEnd('/').map { if (it in "\\/:*?\"<>|") '_' else it }.joinToString("")
    return "云匣保险箱恢复信息-${clean.ifEmpty { "保险箱" }}.txt"
}

// ---------- Settings ----------

internal data class AutoLockOption(val minutes: Int, val label: String)

internal val AutoLockOptions = listOf(
    AutoLockOption(0, "立即"),
    AutoLockOption(1, "1 分钟"),
    AutoLockOption(5, "5 分钟"),
    AutoLockOption(30, "30 分钟"),
    AutoLockOption(-1, "从不"),
)

internal fun autoLockLabel(minutes: Int): String =
    AutoLockOptions.firstOrNull { it.minutes == minutes }?.label ?: if (minutes < 0) "从不" else "$minutes 分钟"

/** 「已锁定」/「已解锁」 plus 「已在此设备记住」. */
internal fun vaultStatusLine(vault: Vault): String =
    (if (vault.unlocked) "已解锁" else "已锁定") + if (vault.remembered) " · 已在此设备记住" else ""

internal fun displayName(vault: Vault): String = vault.root.displayName

internal fun vaultPath(vault: Vault): String = vault.root.ossPath
