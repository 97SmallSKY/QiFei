package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.ai.AiProfileConfig
import com.example.ai.AiProviderStore
import com.example.ai.AiProviderType
import com.example.ai.WebAiOpenMode
import com.example.data.BackupRestoreMode
import com.example.data.DataBackupSyncManager
import com.example.data.JournalAndGoalStore
import com.example.data.LocalGuestQiFeiRepository
import com.example.data.LocalPrivacySandbox
import java.io.File
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AiProviderStoreTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    // Robolectric 没有设备密钥库，测试只注入进程内随机 AES 密钥，密文走正式读写逻辑。
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val store = AiProviderStore(app) { key }
    private val file = File(app.filesDir, "qifei_private_sandbox/ai_keys.enc")
    private val api = AiProviderStore.templates.first { it.type == AiProviderType.OPENAI_COMPATIBLE }
    private val gemini = AiProviderStore.templates.first { it.type == AiProviderType.GEMINI_API }
    private val web = AiProviderStore.templates.first { it.type == AiProviderType.WEB_BRIDGE }
    private val builtin = AiProviderStore.templates.first()
    private val secret = "test-only-openai-token"
    private val otherSecret = "test-only-gemini-token"

    @Test
    fun legacyEncryptedWebProfileDefaultsToBrowserThenRemembersWorkspace() = runBlocking {
        val legacy = """{"guest_local":{"active":"old","profiles":{"old":{
            "name":"旧网页","type":"WEB_BRIDGE","baseUrl":"","model":"","webUrl":"https://chatgpt.com/"
        }}}}"""
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        file.parentFile!!.mkdirs()
        file.writeBytes(cipher.iv + cipher.doFinal(legacy.encodeToByteArray()))
        store.load()
        assertEquals("old", store.active.value.id)
        assertEquals(WebAiOpenMode.CUSTOM_TABS, store.active.value.webOpenMode)
        store.save(store.active.value.copy(webOpenMode = WebAiOpenMode.IN_APP_WORKSPACE))
        val reopened = AiProviderStore(app) { key }
        reopened.load()
        assertEquals(WebAiOpenMode.IN_APP_WORKSPACE, reopened.active.value.webOpenMode)
    }

    @Test
    fun editsSwitchesAndDeletionPersistWithoutOverwritingOtherAccounts() = runBlocking {
        store.load()
        assertEquals(listOf(builtin), store.profiles.value)
        assertEquals(builtin, store.active.value)
        assertFalse(file.exists())
        assertEquals(8, AiProviderStore.templates.map { it.id }.distinct().size)
        AiProviderStore.templates.forEach { it.validated() }

        store.save(api, secret)
        store.save(gemini, otherSecret)
        store.activate(api.id)
        val edited = api.copy(name = "写代码", model = "gpt-5.3-codex")
        store.save(edited)
        assertEquals(edited, store.active.value)
        assertEquals(secret, store.resolveApiKey(edited, ""))
        store.activate(gemini.id)

        val account = AiProviderStore(app, "reader") { key }
        account.load()
        assertEquals(listOf(builtin), account.profiles.value)
        assertThrows(IllegalArgumentException::class.java) { runBlocking { account.resolveApiKey(api, "") } }
        account.save(api, "account-specific-token")
        account.activate(api.id)

        val reopened = AiProviderStore(app) { key }
        reopened.load()
        assertEquals(listOf(builtin, edited, gemini), reopened.profiles.value)
        assertEquals(gemini, reopened.active.value)
        assertEquals(otherSecret, reopened.resolveApiKey(gemini, ""))
        reopened.delete(gemini.id)
        assertThrows(IllegalArgumentException::class.java) { runBlocking { reopened.resolveApiKey(gemini, "") } }
        assertEquals(builtin, reopened.active.value)
        reopened.activate(api.id)
        reopened.restoreDefault()
        assertEquals(builtin, reopened.active.value)
        assertEquals(secret, reopened.resolveApiKey(api, ""))
        reopened.save(web.copy(id = api.id))
        assertThrows(IllegalArgumentException::class.java) { runBlocking { reopened.resolveApiKey(api, "") } }
        assertEquals("account-specific-token", account.resolveApiKey(api, ""))
    }

    @Test
    fun credentialsAreEncryptedAndExcludedFromBackupsAndPhotoCleanup() = runBlocking {
        store.save(api, secret)
        store.save(gemini, otherSecret)
        store.activate(gemini.id)
        val before = file.readBytes()
        store.activate(gemini.id)
        val encrypted = file.readBytes()
        assertFalse(before.take(12) == encrypted.take(12))
        assertEquals(listOf(file), file.parentFile!!.listFiles()!!.toList())

        val sandbox = LocalPrivacySandbox(app)
        assertTrue(sandbox.destroyLocalSnap())
        val repo = LocalGuestQiFeiRepository(app)
        repo.ensureUserProfileInitialized("本机备份测试").getOrThrow()
        val backup = DataBackupSyncManager(app, repo, JournalAndGoalStore(app), sandbox)
        val raw = backup.exportBackupJson(backup.snapshot())
        for (value in listOf(secret, otherSecret, "apiKey", "ai_keys.enc", api.baseUrl, gemini.model)) {
            assertFalse(encrypted.decodeToString().contains(value))
            assertFalse(raw.contains(value))
        }
        backup.importBackupJson(raw, BackupRestoreMode.REPLACE)
        assertArrayEquals(encrypted, file.readBytes())
        val reopened = AiProviderStore(app) { key }
        assertEquals(secret, reopened.resolveApiKey(api, ""))
        assertEquals(otherSecret, reopened.resolveApiKey(gemini, ""))
    }

    @Test
    fun invalidAddressesAndEndpointChangesCannotReuseStoredCredentials() {
        runBlocking { store.save(api, secret) }
        for (url in listOf("http://example.org", "https://user@example.org", "https://example.org/?key=x",
            "https://example.org/#secret", "https://example.org/$secret")) {
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { store.save(api.copy(baseUrl = url), secret) }
            }
        }
        for (changed in listOf(api.copy(baseUrl = "https://proxy.invalid/v1"), api.copy(type = gemini.type))) {
            assertThrows(IllegalArgumentException::class.java) { runBlocking { store.save(changed) } }
            assertThrows(IllegalArgumentException::class.java) { runBlocking { store.resolveApiKey(changed, "") } }
        }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { store.save(api, "x\ny") } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { store.delete(builtin.id) } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { store.activate("missing") } }
        assertThrows(IllegalArgumentException::class.java) { web.copy(webUrl = "javascript:void(0)").validated() }
        assertThrows(IllegalArgumentException::class.java) { api.copy(model = " ").validated() }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { store.save(AiProfileConfig(builtin.id, "替换", gemini.type, gemini.baseUrl, gemini.model), otherSecret) }
        }
        assertEquals(secret, runBlocking { store.resolveApiKey(api, "") })
        runBlocking { store.save(api.copy(baseUrl = "https://proxy.invalid/v1"), otherSecret) }
        assertEquals(otherSecret, runBlocking { store.resolveApiKey(api.copy(baseUrl = "https://proxy.invalid/v1"), "") })
    }

    @Test
    fun modifiedCiphertextFailsAuthenticationAndIsNeverReplaced() {
        runBlocking { store.save(api, secret) }
        val bad = file.readBytes()
        bad[bad.lastIndex] = (bad.last().toInt() xor 1).toByte()
        file.writeBytes(bad)
        val reopened = AiProviderStore(app) { key }
        assertThrows(IllegalStateException::class.java) { runBlocking { reopened.load() } }
        assertThrows(IllegalStateException::class.java) { runBlocking { reopened.save(gemini, otherSecret) } }
        assertArrayEquals(bad, file.readBytes())
    }
}
