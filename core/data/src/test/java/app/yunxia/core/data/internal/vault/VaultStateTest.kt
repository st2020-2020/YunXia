package app.yunxia.core.data.internal.vault

import app.yunxia.core.crypto.NameEncryption
import app.yunxia.core.crypto.VaultKeys
import app.yunxia.core.data.AppException
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.Location
import app.yunxia.core.oss.BucketRef
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class VaultStateTest {
    @get:Rule val dir = TemporaryFolder()

    // ---------- registry ----------

    @Test fun idsAreStableAndScoped() {
        val a = vaultIdOf("acc", BUCKET, "私密/")
        assertEquals(a, vaultIdOf("acc", BUCKET, "私密/"))
        assertNotEquals(a, vaultIdOf("other", BUCKET, "私密/"))
        assertNotEquals(a, vaultIdOf("acc", BucketRef("photos", "cn-beijing"), "私密/"))
        assertNotEquals(a, vaultIdOf("acc", BUCKET, "私密2/"))
    }

    @Test fun registryPersistsAndFinds() {
        val file = File(dir.root, "vaults.json")
        val outer = record(rootPrefix = "a/")
        val other = record(accountId = "b", rootPrefix = "a/")
        VaultRegistry(file).apply { put(outer); put(other) }
        val reloaded = VaultRegistry(file)
        assertEquals(listOf(outer, other), reloaded.records.value)
        assertEquals(outer, reloaded.find("acc", BUCKET, "a/", includeRoot = true))
        assertNull(reloaded.find("acc", BUCKET, "a/", includeRoot = false))
        assertEquals(outer, reloaded.find("acc", BUCKET, "a/x/y.jpg", includeRoot = false))
        assertNull(reloaded.find("acc", BUCKET, "ab/x", includeRoot = true))
        assertNull(reloaded.find("acc", BucketRef("other", "cn-hangzhou"), "a/x", includeRoot = true))
        assertEquals(other, reloaded.find("b", BUCKET, "a/x", includeRoot = true))

        reloaded.update(outer.id) { it.copy(remembered = true) }
        assertTrue(VaultRegistry(file).get(outer.id)!!.remembered)
        assertEquals(listOf(other), reloaded.removeAccount("b"))
        assertEquals(listOf(outer.id), VaultRegistry(file).records.value.map { it.id })
        reloaded.remove(outer.id)
        assertTrue(VaultRegistry(file).records.value.isEmpty())
    }

    @Test fun corruptRegistryStartsEmpty() {
        val file = File(dir.root, "vaults.json").apply { writeText("{not json") }
        assertTrue(VaultRegistry(file).records.value.isEmpty())
    }

    @Test fun recordModel() {
        val r = record(remembered = true)
        val vault = r.toModel(unlocked = true)
        assertEquals(Location(BUCKET, "私密/"), vault.root)
        assertTrue(vault.remembered && vault.unlocked)
        // Off never encrypts folder names, whatever was asked.
        val off = newVaultRecord("acc", Location(BUCKET, "x/"), NameEncryption.Off, true, "s", false)
        assertFalse(off.encryptDirectoryNames)
    }

    // ---------- manager ----------

    @Test fun forLocationAndForItem() {
        val vault = record(rootPrefix = "a/v/")
        val m = manager(dir.root, vault)
        assertEquals(vault, m.forLocation("acc", BUCKET, "a/v/"))
        assertEquals(vault, m.forLocation("acc", BUCKET, "a/v/x/"))
        assertNull(m.forItem("acc", BUCKET, "a/v/"))
        assertEquals(vault, m.forItem("acc", BUCKET, "a/v/x.jpg"))
        assertEquals(vault, m.rootAt("acc", BUCKET, "a/v/"))
        assertEquals(listOf(vault), m.rootsWithin("acc", BUCKET, "a/"))
        assertTrue(m.rootsWithin("acc", BUCKET, "a/v/x/").isEmpty())
        val e = assertThrows(AppException::class.java) { m.requirePaths(vault) }
        assertEquals(ErrorKind.VaultLocked, e.error.kind)
        m.session.unlock(vault, testKeys())
        assertEquals("a/v/f.gpj.x", m.requirePaths(vault).objectKey("a/v/x.jpg"))
    }

    @Test fun discoveredKeepsKnownVaultAndResetsChangedOne() {
        val m = manager(dir.root)
        val root = Location(BUCKET, "v/")
        val marker = VaultMarker(NameEncryption.Standard, true, "salt-a", null)
        val first = m.discovered("acc", root, marker)
        assertFalse(first.remembered)
        m.registry.update(first.id) { it.copy(remembered = true) }
        m.keyStore.store(first.id, testKeys())
        assertTrue(m.discovered("acc", root, marker).remembered)
        // An unverified marker (e.g. edited by someone with write access) never replaces or wipes anything.
        m.session.unlock(m.registry.get(first.id)!!, testKeys())
        val unverified = m.discovered("acc", root, marker.copy(salt = "salt-b"))
        assertEquals("salt-a", unverified.salt)
        assertTrue(unverified.remembered)
        assertTrue(m.keyStore.has(first.id))
        assertTrue(m.isUnlocked(unverified))
        // Same folder, new salt, proven by the password: set up again elsewhere. Old keys are useless now.
        val again = m.discovered("acc", root, marker.copy(salt = "salt-b"), verified = true)
        assertEquals(first.id, again.id)
        assertEquals("salt-b", again.salt)
        assertFalse(again.remembered)
        assertFalse(m.keyStore.has(first.id))
        assertFalse(m.isUnlocked(again))
    }

    @Test fun transferKeysComeFromSessionOrRememberedStore() {
        val vault = record(remembered = true)
        val notRemembered = record(rootPrefix = "other/")
        val m = manager(dir.root, vault, notRemembered)
        assertNull(m.transferKeys(vault))
        m.keyStore.store(vault.id, testKeys(3))
        assertArrayEquals(testKeys(3).toBytes(), m.transferKeys(vault)!!.toBytes())
        m.keyStore.store(notRemembered.id, testKeys(4))
        assertNull(m.transferKeys(notRemembered)) // stored bytes alone don't count when not remembered
        m.session.unlock(notRemembered, testKeys(5))
        assertArrayEquals(testKeys(5).toBytes(), m.transferKeys(notRemembered)!!.toBytes())
    }

    // ---------- session ----------

    @Test fun lockDestroysKeysButNotCopies() {
        val vault = record()
        val session = VaultSession { _, _ -> FakeNames }
        val keys = testKeys()
        session.unlock(vault, keys)
        assertTrue(session.isUnlocked(vault.id))
        assertEquals(setOf(vault.id), session.unlocked.value)
        val copy = session.copyKeys(vault.id)!!
        assertTrue(session.lock(vault.id))
        assertTrue(keys.isDestroyed)
        assertFalse(copy.isDestroyed) // an upload that is encrypting keeps working
        assertNull(session.names(vault.id))
        assertNull(session.copyKeys(vault.id))
        assertFalse(session.lock(vault.id))
        assertTrue(session.unlocked.value.isEmpty())
    }

    @Test fun unlockAgainReplacesAndDestroysOldKeys() {
        val vault = record()
        val session = VaultSession { _, _ -> FakeNames }
        val first = testKeys(1)
        session.unlock(vault, first)
        session.unlock(vault, testKeys(2))
        assertTrue(first.isDestroyed)
        assertEquals(listOf(vault.id), session.unlockedIds())
    }

    // ---------- key store ----------

    @Test fun keyStoreRoundTripAndInvalidation() {
        val wrapper = FakeWrapper()
        val store = VaultKeyStore(File(dir.root, "keys"), wrapper)
        assertNull(store.load("v1"))
        assertTrue(store.store("v1", testKeys(9)))
        val raw = File(dir.root, "keys/v1.key").readText()
        assertFalse(raw.contains(java.util.Base64.getEncoder().encodeToString(testKeys(9).toBytes())))
        assertArrayEquals(testKeys(9).toBytes(), store.load("v1")!!.toBytes())
        wrapper.failUnwrap = true
        assertNull(store.load("v1"))
        assertFalse(store.has("v1")) // an invalidated key is forgotten, the UI asks for the password
        wrapper.failUnwrap = false
        store.store("v2", testKeys())
        store.delete("v2")
        assertNull(store.load("v2"))
    }

    // ---------- auto-lock ----------

    @Test fun autoLockDelays() {
        assertNull(autoLockDelayMillis(-1))
        assertEquals(0L, autoLockDelayMillis(0))
        assertEquals(300_000L, autoLockDelayMillis(5))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun autoLockerLocksAfterDelayAndForegroundCancels() {
        val scope = TestScope()
        var minutes = 5
        var locks = 0
        val locker = AutoLocker(scope, { minutes }) { locks++ }
        locker.onBackground()
        scope.advanceTimeBy(299_000); scope.runCurrent()
        assertEquals(0, locks)
        locker.onForeground()
        scope.advanceTimeBy(10_000); scope.runCurrent()
        assertEquals(0, locks)
        locker.onBackground()
        scope.advanceTimeBy(300_001); scope.runCurrent()
        assertEquals(1, locks)
        minutes = 0
        locker.onBackground()
        assertEquals(2, locks) // at once, without waiting for a dispatcher
        minutes = -1
        locker.onBackground()
        scope.advanceTimeBy(100L * 60_000); scope.runCurrent()
        assertEquals(2, locks)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun autoLockerCountsTimeTheTimerMissed() {
        // A frozen process or a sleeping device doesn't run the delay: the clock decides on return.
        val scope = TestScope()
        var clock = 1_000L
        var locks = 0
        val locker = AutoLocker(scope, { 5 }, { clock }) { locks++ }
        locker.onBackground()
        clock += 6 * 60_000L
        locker.onForeground()
        assertEquals(1, locks)
        scope.advanceTimeBy(10 * 60_000L); scope.runCurrent()
        assertEquals(1, locks) // the cancelled timer doesn't lock again
        locker.onBackground()
        clock += 4 * 60_000L
        locker.onForeground()
        assertEquals(1, locks)
        val never = AutoLocker(scope, { -1 }, { clock }) { locks++ }
        never.onBackground()
        clock += 24 * 3_600_000L
        never.onForeground()
        assertEquals(1, locks)
    }

    @Test fun derivedKeysHaveMaterialSize() {
        assertEquals(VaultKeys.MATERIAL_SIZE, testKeys().toBytes().size)
        assertNotNull(VaultKeys.fromBytes(testKeys().toBytes()))
    }
}
