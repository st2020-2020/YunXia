package app.yunxia.feature.vault

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.tooling.preview.Preview
import app.yunxia.core.crypto.NameEncryption
import app.yunxia.core.crypto.PasswordStrength
import app.yunxia.core.data.LocalDataGraph
import app.yunxia.core.data.Location
import app.yunxia.core.data.fake.FakeData
import app.yunxia.core.data.fake.FakeDataGraph
import app.yunxia.core.data.fake.FakeVaultRepository
import app.yunxia.core.data.fake.FakeVaults
import app.yunxia.core.designsystem.theme.YunxiaTheme

private val Parent = Location(FakeData.bucket, "")
private const val SampleRecovery = "云匣保险箱恢复信息\n位置：oss://photos-prod/私密/\n密码：k7mq-x2fp-9tzr-hw4c-n8ve-3bja\n盐（password2）：Ab3dE5gH7jK9mN2p\n文件名加密：标准\n\n用 rclone 解密：\n1. rclone config → 新建 crypt\n2. 填入上面的密码和盐"

private fun createState(step: CreateStep, hasName: Boolean = true) = CreateUiState(
    hasNameStep = hasName, parentPath = Parent.ossPath, step = step, generated = "k7mq-x2fp-9tzr-hw4c-n8ve-3bja",
)

@Composable
private fun Create(state: CreateUiState) =
    CreateContent(state, CreateActions(), remember { SnackbarHostState() })

@Preview(showBackground = true, heightDp = 700)
@Composable
private fun CreateNamePreview() = YunxiaTheme { Create(createState(CreateStep.Name).copy(name = "私密")) }

@Preview(showBackground = true, heightDp = 1000)
@Composable
private fun CreatePasswordGeneratedPreview() = YunxiaTheme {
    Create(createState(CreateStep.Password).copy(advancedOpen = true, acknowledged = true))
}

@Preview(showBackground = true, heightDp = 1000)
@Composable
private fun CreatePasswordCustomWeakPreview() = YunxiaTheme(darkTheme = true) {
    Create(
        createState(CreateStep.Password, hasName = false).copy(
            useGenerated = false, custom = "password1", confirm = "password", customStrength = PasswordStrength.Weak,
        ),
    )
}

@Preview(showBackground = true, heightDp = 1000)
@Composable
private fun CreatePasswordCustomStrongPreview() = YunxiaTheme {
    Create(
        createState(CreateStep.Password).copy(
            useGenerated = false, custom = "correct horse battery staple", confirm = "correct horse battery staple",
            customStrength = PasswordStrength.Strong, acknowledged = true, nameEncryption = NameEncryption.Off,
            advancedOpen = true,
        ),
    )
}

@Preview(showBackground = true, heightDp = 700)
@Composable
private fun CreateWorkingPreview() = YunxiaTheme {
    Create(createState(CreateStep.Password).copy(acknowledged = true, working = true))
}

@Preview(showBackground = true, heightDp = 900)
@Composable
private fun CreateRecoveryPreview() = YunxiaTheme {
    Create(createState(CreateStep.Recovery).copy(recoveryText = SampleRecovery, vault = FakeVaults.unlocked))
}

@Preview(showBackground = true, heightDp = 800)
@Composable
private fun OpenExistingPreview() = YunxiaTheme {
    OpenExistingContent(
        OpenExistingUiState(
            folderPath = "oss://photos-prod/旧资料/", password = "hunter2hunter2", error = "密码或盐不正确",
        ),
        OpenExistingActions(),
    )
}

private fun unlockState(remembered: Boolean, passwordForm: Boolean) = UnlockUiState(
    vaultName = "私密", vaultPath = "oss://photos-prod/私密/", remembered = remembered, passwordForm = passwordForm,
)

@Preview(showBackground = true, heightDp = 700)
@Composable
private fun UnlockRememberedPreview() = YunxiaTheme { UnlockContent(unlockState(true, false), UnlockActions()) }

@Preview(showBackground = true, heightDp = 700)
@Composable
private fun UnlockPasswordErrorPreview() = YunxiaTheme(darkTheme = true) {
    UnlockContent(unlockState(false, true).copy(password = "abc", error = "密码错误"), UnlockActions())
}

@Preview(showBackground = true, heightDp = 700)
@Composable
private fun UnlockForgotPreview() = YunxiaTheme {
    UnlockContent(unlockState(false, true).copy(showForgotInfo = true), UnlockActions())
}

@Preview(showBackground = true, heightDp = 1800)
@Composable
private fun SettingsPreview() = YunxiaTheme {
    val graph = FakeDataGraph(vaults = FakeVaultRepository(listOf(FakeVaults.locked, FakeVaults.unlocked.copy(id = "2", root = Location(FakeData.blogBucket, "合同/"), remembered = false))))
    CompositionLocalProvider(LocalDataGraph provides graph) {
        VaultSettingsContent(
            VaultSettingsUiState(
                vaults = graph.vaults.vaults.value, autoLockMinutes = 5, clearThumbnails = true,
            ),
            VaultSettingsActions(), remember { SnackbarHostState() },
        )
    }
}

@Preview(showBackground = true, heightDp = 1200)
@Composable
private fun SettingsEmptyPreview() = YunxiaTheme(darkTheme = true) {
    VaultSettingsContent(VaultSettingsUiState(autoLockMinutes = -1), VaultSettingsActions(), remember { SnackbarHostState() })
}

/** Full entry points against the fake data graph (view models included). */
@Preview(showBackground = true, heightDp = 800)
@Composable
private fun CreateScreenWithFakeGraphPreview() = YunxiaTheme {
    CompositionLocalProvider(LocalDataGraph provides FakeDataGraph(vaults = FakeVaultRepository(emptyList()))) {
        VaultCreateScreen(Parent, null, {}, {})
    }
}
