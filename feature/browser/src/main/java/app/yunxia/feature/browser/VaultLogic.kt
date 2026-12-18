package app.yunxia.feature.browser

import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.FileItem
import app.yunxia.core.data.Location
import app.yunxia.core.data.UiError
import app.yunxia.core.data.Vault

/** Pure helpers for the encrypted-vault (0.7) behaviour of the browser; no Android, no Compose. */

/** The vault whose root is [location] or an ancestor of it. */
internal fun vaultContaining(vaults: List<Vault>, location: Location): Vault? =
    vaults.firstOrNull { it.root.bucket == location.bucket && location.prefix.startsWith(it.root.prefix) }

internal fun FileItem.isEncrypted(): Boolean = when (this) {
    is FileItem.Folder -> encrypted
    is FileItem.File -> encrypted
}

internal enum class LinkAvailability { Available, NoFiles, Encrypted }

/** Whether 复制链接 / 分享 / 二维码 make sense for [selected]. Any encrypted file blocks the whole batch. */
internal fun linkAvailability(selected: List<FileItem>): LinkAvailability {
    val files = selected.filterIsInstance<FileItem.File>()
    return when {
        files.isEmpty() -> LinkAvailability.NoFiles
        files.any { it.encrypted } -> LinkAvailability.Encrypted
        else -> LinkAvailability.Available
    }
}

internal fun linkBlockedReason(availability: LinkAvailability, mixed: Boolean): String? =
    if (availability != LinkAvailability.Encrypted) null
    else if (mixed) "所选内容含加密文件，不能复制链接" else "加密文件不能复制链接"

/** In 选择要分享的文件 mode encrypted files and folders are not offered at all. */
internal fun visibleWhenPickingShare(items: List<FileItem>): List<FileItem> = items.filterNot { it.isEncrypted() }

/** 「设为加密保险箱」/「作为加密文件夹打开」 apply to ordinary folders in a normal browsing context only. */
internal fun canConvertToVault(folder: FileItem.Folder, searching: Boolean, pickingShare: Boolean): Boolean =
    !folder.encrypted && !searching && !pickingShare && folder.location.prefix.isNotEmpty()

internal fun canCreateVaultHere(inVault: Boolean, searching: Boolean, pickingShare: Boolean): Boolean =
    !inVault && !searching && !pickingShare

internal fun undecryptableNotice(count: Int): String? =
    if (count > 0) "此保险箱中有 $count 个未加密的文件（可能由其他工具上传），它们照常可用，但没有加密保护" else null

/** Plain (not encrypted) entries inside an unlocked vault get a 「未加密」 tag; encrypted ones need none. */
internal fun isPlainInVault(item: FileItem, vault: Vault?): Boolean = vault != null && vault.unlocked && !item.isEncrypted()

internal const val PLAIN_TAG = "未加密"

/** What the strip under the breadcrumbs says, or null outside a vault / while locked (the unlock panel shows). */
internal data class VaultStrip(val vaultId: String, val title: String, val actionLabel: String)

internal fun vaultStrip(vault: Vault?): VaultStrip? =
    vault?.takeIf { it.unlocked }?.let { VaultStrip(it.id, "已加密 · 已解锁", "锁定") }

/** Moving or copying between two different vaults, or between a vault and the outside, is not supported. */
internal fun crossesVaultBoundary(vaults: List<Vault>, source: Location, target: Location): Boolean =
    vaultContaining(vaults, source)?.id != vaultContaining(vaults, target)?.id

internal const val CROSS_VAULT_MESSAGE = "暂不支持在保险箱内外之间直接移动或复制。移入需要先加密，移出需要先解密，后续版本支持。"

/** One line for snackbars: vault related errors carry their explanation, others keep just the title. */
internal fun userMessage(error: UiError): String = when (error.kind) {
    ErrorKind.NotSupported, ErrorKind.VaultLocked, ErrorKind.Tampered, ErrorKind.WrongPassword ->
        when (error.kind) {
            ErrorKind.VaultLocked -> "保险箱已锁定，请先解锁"
            ErrorKind.Tampered -> "文件已损坏或被篡改"
            else -> if (error.message.isBlank() || error.message == error.title) error.title else "${error.title}：${error.message}"
        }
    else -> error.title
}
