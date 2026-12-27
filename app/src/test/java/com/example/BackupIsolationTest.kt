package com.example

import android.app.Application
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.core.content.FileProvider
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import com.example.data.*
import com.example.domain.DelayedReviewItem
import com.example.ui.screens.BackupSyncPanel
import com.example.ui.theme.QiFeiTheme
import com.google.firebase.FirebaseApp
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalTestApi::class)
class BackupIsolationTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val repo = LocalGuestQiFeiRepository(app)
    private val journal = JournalAndGoalStore(app)
    private val sandbox = LocalPrivacySandbox(app)
    private val guest = DataBackupSyncManager(app, repo, journal, sandbox,
        OkHttpClient.Builder().addInterceptor { error("更换地址后不应再携带原服务器令牌发送请求") }.build())

    @Before
    fun setup() = runBlocking {
        app.backupPreferences.edit { it.clear() }
        app.diagnosticPreferences.edit { it.clear() }
        repo.ensureUserProfileInitialized("游客").getOrThrow()
    }

    @Test
    fun defaultSlotsSeparateAccountsWithoutExposingUserIdsAndKeepManualOverrides() = runBlocking {
        FirebaseApp.initializeApp(app)
        fun account(id: String) = DataBackupSyncManager(app, QiFeiRepository(app, id),
            JournalAndGoalStore(app, id), LocalPrivacySandbox(app, id))
        val reader = account("first_reader")
        val config = reader.settings.first()
        assertTrue(config.syncSlot.matches(backupSlotPattern))
        assertFalse(config.syncSlot.contains("first_reader"))
        assertNotEquals(guest.settings.first().syncSlot, config.syncSlot)
        assertNotEquals(account("second_reader").settings.first().syncSlot, config.syncSlot)
        assertEquals(config.syncSlot, account("first_reader").settings.first().syncSlot)
        reader.saveSettings(config.copy(syncSlot = "selected_slot"))
        assertEquals("selected_slot", account("first_reader").settings.first().syncSlot)
    }

    @Test
    fun mergeKeepsHistoryAndReviewWithTheRightGoalAfterEditingOneOfTwoMatchingHabits() = runBlocking {
        val current = guest.snapshot()
        val original = current.data.habits.first()
        val other = original.copy(id = "other")
        val review = DelayedReviewItem(id = "quiz", habitId = other.id)
        val incoming = current.copy(
            data = current.data.copy(habits = listOf(original, other), reviews = listOf(review)),
            habitCheckIns = mapOf(original.id to listOf(10L), other.id to listOf(20L))
        )
        repo.updateHabit(original.id, mapOf("targetValue" to 3)).getOrThrow()
        val merged = guest.snapshot().restoredWith(incoming, BackupRestoreMode.MERGE)
        assertEquals(other.id, merged.data.reviews.single().habitId)
        assertEquals(listOf(10L), merged.habitCheckIns[original.id])
        assertEquals(listOf(20L), merged.habitCheckIns[other.id])
        assertEquals(merged, merged.restoredWith(incoming, BackupRestoreMode.MERGE))
    }

    @Test
    fun changingServerInSettingsDropsOldCredentialsBeforeSync() = runComposeUiTest {
        val old = "https://old.invalid/backup"
        runBlocking {
            guest.saveSettings(BackupSettings(false, endpointOverride = old, tokenOverride = "fixture"))
        }
        setContent { QiFeiTheme { BackupSyncPanel(guest) {} } }
        waitUntil(timeoutMillis = 5000) { onAllNodesWithTag("backup_panel").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("自定义服务器地址与 Token").performScrollTo().performClick()
        onNodeWithText(old).performScrollTo().performTextReplacement("https://new.invalid/backup")
        onNodeWithText("保存设置").performScrollTo().performClick()
        waitUntil(timeoutMillis = 5000) { onAllNodesWithText("服务器和槽位已保存").fetchSemanticsNodes().isNotEmpty() }
        runBlocking {
            assertEquals("", guest.settings.first().tokenOverride)
            assertFalse(guest.syncNowToServer())
        }
    }

    @Test
    fun sharingAgainDoesNotChangeWhatAnEarlierRecipientCanRead() = runComposeUiTest {
        val authority = "${app.packageName}.markdown"
        FileProvider().attachInfo(app, requireNotNull(app.packageManager.resolveContentProvider(authority, 0)))
        setContent { QiFeiTheme { BackupSyncPanel(guest) {} } }
        waitUntil(timeoutMillis = 5000) { onAllNodesWithTag("backup_panel").fetchSemanticsNodes().isNotEmpty() }
        val dir = File(app.cacheDir, "backup")
        for (number in 1..2) {
            runBlocking {
                journal.saveMemo(QuickMemo("memo", "内容$number", MemoMood.CALM, createdAtMs = 1, updatedAtMs = number.toLong()))
            }
            onNodeWithText("分享 JSON 备份").performScrollTo().performClick()
            waitUntil(timeoutMillis = 5000) { shadowOf(app).peekNextStartedActivity() != null }
            shadowOf(app).nextStartedActivity
        }
        val contents = dir.listFiles().orEmpty().map { parseBackup(it.readText(), "guest_local").journal.quickMemos.single().content }
        assertEquals(listOf("内容1", "内容2"), contents.sorted())
    }
}
