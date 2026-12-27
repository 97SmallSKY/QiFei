package com.example

import com.example.data.LocalGuestQiFeiRepository
import com.example.domain.LedgerSourceModule
import com.example.domain.ThemeState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LocalGuestRepositoryTest {

    @Test
    fun `Given Guest Mode When initialized and penalized below threshold Then state persists to disk and reloads cleanly`() = runTest {
        val tempFile = File.createTempFile("qifei_guest_test_", ".json").apply { delete() }
        try {
            val repo1 = LocalGuestQiFeiRepository(tempFile)
            val initRes = repo1.ensureUserProfileInitialized("游客测试")
            assertTrue(initRes.isSuccess)

            val profile1 = repo1.observeProfile().first()
            assertNotNull(profile1)
            assertEquals("游客测试", profile1!!.displayName)
            assertEquals(80, profile1.ruleScore)
            assertEquals(2, repo1.observeHabits().first().size)

            // Penalize -25 -> score 55 (< 60) -> DAMP_DARK + 1 physical debt + 1 ledger entry
            val scoreRes = repo1.applyRuleScoreChange(
                currentProfile = profile1,
                delta = -25,
                reason = "测试游客模式违约",
                evidenceSummary = "本地测试扣分",
                sourceModule = LedgerSourceModule.MANUAL_PLEDGE,
                spawnPhysicalDebtOnViolation = true
            )
            assertTrue(scoreRes.isSuccess)
            assertEquals(ThemeState.DAMP_DARK, repo1.observeProfile().first()!!.resolvedThemeState())
            assertEquals(1, repo1.observeLedger().first().size)
            assertEquals(1, repo1.observeDebts().first().size)

            // Reload from disk in a brand-new repository instance
            val repo2 = LocalGuestQiFeiRepository(tempFile)
            assertTrue(repo2.ensureUserProfileInitialized("不应覆盖").isSuccess)
            val reloadedProfile = repo2.observeProfile().first()
            assertNotNull(reloadedProfile)
            assertEquals("游客测试", reloadedProfile!!.displayName)
            assertEquals(55, reloadedProfile.ruleScore)
            assertEquals(ThemeState.DAMP_DARK, reloadedProfile.resolvedThemeState())
            assertEquals(2, repo2.observeHabits().first().size)
            assertEquals(1, repo2.observeLedger().first().size)
            assertEquals(1, repo2.observeDebts().first().size)

            // Verify migration snapshot detects meaningful progress and clears cleanly
            val snapshot = repo2.loadSnapshotForMigration()
            assertTrue(snapshot.hasMeaningfulProgress())
            assertEquals(55, snapshot.profile?.ruleScore)
            repo2.clearLocalGuestFile()
            val afterClear = repo2.loadSnapshotForMigration()
            assertTrue(!afterClear.hasMeaningfulProgress())
        } finally {
            tempFile.delete()
        }
    }
}
