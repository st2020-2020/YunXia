package app.yunxia.core.data.fake

import app.yunxia.core.crypto.NameEncryption
import app.yunxia.core.crypto.PasswordStrength
import app.yunxia.core.data.AppException
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.Location
import app.yunxia.core.data.UiError
import app.yunxia.core.data.Vault
import app.yunxia.core.data.VaultOptions
import app.yunxia.core.data.VaultRepository
import app.yunxia.core.oss.BucketRef
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** In-memory vaults for previews and UI tests. Password "correct horse battery" opens every vault. */
class FakeVaultRepository(initial: List<Vault> = listOf(FakeVaults.locked)) : VaultRepository {
    private val state = MutableStateFlow(initial)
    private val events = MutableSharedFlow<String>(extraBufferCapacity = 8)

    override val vaults: StateFlow<List<Vault>> = state
    override val lockEvents: SharedFlow<String> = events

    override fun vaultOf(location: Location): Vault? = state.value.firstOrNull {
        it.root.bucket == location.bucket && location.prefix.startsWith(it.root.prefix)
    }

    override fun vaultOf(bucket: BucketRef, key: String): Vault? = state.value.firstOrNull {
        it.root.bucket == bucket && key.startsWith(it.root.prefix)
    }

    override suspend fun create(root: Location, password: String, options: VaultOptions): Vault {
        if (passwordStrength(password) == PasswordStrength.Weak) throw error(ErrorKind.NotSupported, "密码太弱")
        val vault = Vault(
            id = "fake-vault-${root.prefix}", accountId = FakeData.account.id, root = root,
            nameEncryption = options.nameEncryption, encryptDirectoryNames = options.encryptDirectoryNames,
            remembered = options.remember, unlocked = true,
        )
        state.update { it + vault }
        return vault
    }

    override suspend fun unlock(vaultId: String, password: String, remember: Boolean): Vault {
        if (password != PASSWORD) throw error(ErrorKind.WrongPassword, "密码错误")
        return set(vaultId) { it.copy(unlocked = true, remembered = remember || it.remembered) }
    }

    override suspend fun unlockRemembered(vaultId: String): Vault {
        val v = state.value.first { it.id == vaultId }
        if (!v.remembered) throw error(ErrorKind.VaultLocked, "需要输入密码")
        return set(vaultId) { it.copy(unlocked = true) }
    }

    override fun lock(vaultId: String) {
        set(vaultId) { it.copy(unlocked = false) }
        events.tryEmit(vaultId)
    }

    override fun lockAll() = state.value.forEach { lock(it.id) }

    override suspend fun forget(vaultId: String) {
        state.update { list -> list.filterNot { it.id == vaultId } }
        events.tryEmit(vaultId)
    }

    override suspend fun openExisting(root: Location, password: String, salt: String, options: VaultOptions): Vault {
        if (password != PASSWORD) throw error(ErrorKind.WrongPassword, "密码或盐不正确")
        return create(root, password, options)
    }

    override suspend fun recoveryText(vaultId: String, password: String): String {
        val v = state.value.first { it.id == vaultId }
        return "云匣保险箱恢复信息\n位置：${v.root.ossPath}\n密码：$password\n盐（password2）：fakesalt1234abcd"
    }

    override fun generatePassword() = "k7mq-x2fp-9tzr-hw4c-n8ve-3bja"

    override fun passwordStrength(password: String) = when {
        password.length < 12 -> PasswordStrength.Weak
        password.length < 20 -> PasswordStrength.Fair
        else -> PasswordStrength.Strong
    }

    private fun set(id: String, f: (Vault) -> Vault): Vault {
        state.update { list -> list.map { if (it.id == id) f(it) else it } }
        return state.value.first { it.id == id }
    }

    private fun error(kind: ErrorKind, title: String) = AppException(UiError(kind, title, ""))

    companion object {
        const val PASSWORD = "correct horse battery"
    }
}

object FakeVaults {
    val locked = Vault(
        id = "fake-vault-1", accountId = FakeData.account.id, root = Location(FakeData.bucket, "私密/"),
        nameEncryption = NameEncryption.Standard, encryptDirectoryNames = true, remembered = true, unlocked = false,
    )
    val unlocked = locked.copy(unlocked = true)
}
