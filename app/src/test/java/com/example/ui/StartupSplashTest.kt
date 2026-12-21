package com.example.ui

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.example.data.local.AppDatabase
import com.example.data.local.entity.SettingsEntity
import com.example.ui.startup.StartupSessionCoordinator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StartupSplashTest {

    private lateinit var app: Application

    @Before
    fun setup() {
        app = ApplicationProvider.getApplicationContext()
        StartupSessionCoordinator.resetForTesting(markCompleted = false)
        val config = Configuration.Builder()
            .setExecutor(SynchronousExecutor())
            .build()
        WorkManagerTestInitHelper.initializeTestWorkManager(app, config)
        app.getSharedPreferences("startup_prefs_v1", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("vault_prefs", Context.MODE_PRIVATE).edit()
            .clear()
            .putBoolean("sample_dataset_seeded_once", true)
            .commit()
        runBlocking(Dispatchers.IO) {
            AppDatabase.getInstance(app).clearAllTables()
        }
    }

    @After
    fun tearDown() {
        StartupSessionCoordinator.resetForTesting(markCompleted = false)
    }

    @Test
    fun cachedWindowTheme_matchesDarkAmoledAndLightPalettes_andFallsBackToLegacyPrefs() {
        val defaultTheme = StartupSessionCoordinator.resolveCachedWindowTheme(app)
        assertEquals("Dark", defaultTheme.themeName)
        assertEquals(0xFF151618.toInt(), defaultTheme.backgroundColorInt)
        assertFalse(defaultTheme.isLight)

        // Legacy fallback before startup_prefs_v1 is populated
        app.getSharedPreferences("vault_prefs", Context.MODE_PRIVATE).edit()
            .putString("startup_theme_name", "Light")
            .commit()
        val legacyLight = StartupSessionCoordinator.resolveCachedWindowTheme(app)
        assertEquals("Light", legacyLight.themeName)
        assertEquals(0xFFF2F2F7.toInt(), legacyLight.backgroundColorInt)
        assertTrue(legacyLight.isLight)

        // Fast prefs override once snapshot is saved
        app.getSharedPreferences("startup_prefs_v1", Context.MODE_PRIVATE).edit()
            .putBoolean("startup_theme_snapshot_saved", true)
            .putString("startup_theme_name", "Amoled")
            .commit()
        val amoled = StartupSessionCoordinator.resolveCachedWindowTheme(app)
        assertEquals("Amoled", amoled.themeName)
        assertEquals(0xFF000000.toInt(), amoled.backgroundColorInt)
        assertFalse(amoled.isLight)
    }

    @Test
    fun timingCalculations_respectWarmStartReducedMotionAndUserSpeed() {
        assertEquals(0L, StartupSessionCoordinator.computeSplashMinFloorMs(false, 1f, 500))
        assertEquals(140L, StartupSessionCoordinator.computeSplashMinFloorMs(true, 0f, 500))
        assertEquals(340L, StartupSessionCoordinator.computeSplashMinFloorMs(true, 1f, 100))
        assertEquals(500L, StartupSessionCoordinator.computeSplashMinFloorMs(true, 1f, 500))
        assertEquals(580L, StartupSessionCoordinator.computeSplashMinFloorMs(true, 1f, 700))

        assertEquals(0, StartupSessionCoordinator.computeSplashExitDurationMs(500, 1f, showSplashVisuals = false))
        assertEquals(0, StartupSessionCoordinator.computeSplashExitDurationMs(500, 0f, showSplashVisuals = true))
        assertEquals(360, StartupSessionCoordinator.computeSplashExitDurationMs(500, 1f, showSplashVisuals = true))
        assertEquals(220, StartupSessionCoordinator.computeSplashExitDurationMs(100, 1f, showSplashVisuals = true))
        assertEquals(420, StartupSessionCoordinator.computeSplashExitDurationMs(700, 1.2f, showSplashVisuals = true))
    }

    @Test
    fun coordinator_suppressesSplashOnRecreationAndAfterCompletion() {
        assertTrue(StartupSessionCoordinator.shouldPlayColdStartSplash(isActivityRecreated = false))
        assertFalse(StartupSessionCoordinator.shouldPlayColdStartSplash(isActivityRecreated = true))

        StartupSessionCoordinator.suppressForRecreation()
        assertFalse(StartupSessionCoordinator.shouldPlayColdStartSplash(isActivityRecreated = false))
        assertTrue(StartupSessionCoordinator.isInitialSplashCompleted())

        StartupSessionCoordinator.resetForTesting(markCompleted = false)
        assertTrue(StartupSessionCoordinator.shouldPlayColdStartSplash(isActivityRecreated = false))
        StartupSessionCoordinator.markInitialSplashCompleted()
        assertFalse(StartupSessionCoordinator.shouldPlayColdStartSplash(isActivityRecreated = false))
    }

    @Test
    fun mainViewModel_playsSplashOnceOnColdStart_andSkipsOnWarmRecreation() = runBlocking {
        // 1. Cold start: splash visuals enabled initially
        val coldVm = MainViewModel(app)
        assertTrue(coldVm.startupWarmupState.value.showSplashVisuals)

        // Simulate frame-driven UI/tab warmup completion
        coldVm.markUiEngineWarmupComplete()
        coldVm.markTabDrawPassComplete()

        withTimeout(4_000L) {
            coldVm.isAppResourcesLoading.first { !it }
        }
        assertTrue(StartupSessionCoordinator.isInitialSplashCompleted())
        assertTrue(coldVm.isBackendWarmupReady.value)
        assertFalse(coldVm.startupWarmupState.value.isLoadingOverlayVisible)
        assertEquals(1f, coldVm.startupWarmupState.value.progress, 0.001f)

        // 2. Warm start / new ViewModel after Activity recreation: splash visuals suppressed immediately
        val warmVm = MainViewModel(app)
        assertFalse(warmVm.startupWarmupState.value.showSplashVisuals)
        withTimeout(2_000L) {
            warmVm.isAppResourcesLoading.first { !it }
        }
        assertTrue(warmVm.isBackendWarmupReady.value)
        assertFalse(warmVm.startupWarmupState.value.showSplashVisuals)
    }

    @Test
    fun mainViewModel_warmStartStillEnforcesPasscodeSecurityGate() = runBlocking {
        StartupSessionCoordinator.markInitialSplashCompleted()
        val expectedHash = com.example.util.PasscodeManager.hashPasscode("1234")
        with(AppDatabase.getInstance(app).settingsDao()) {
            insertSettings(
                SettingsEntity(
                    isPasscodeEnabled = true,
                    passcodeHash = expectedHash
                )
            )
        }

        val warmVm = MainViewModel(app)
        assertFalse(warmVm.startupWarmupState.value.showSplashVisuals)
        withTimeout(2_000L) {
            warmVm.isAppResourcesLoading.first { !it }
        }
        assertTrue(warmVm.isBackendWarmupReady.value)
        assertTrue(
            "Expected app to remain locked on warm start (settings.isPasscodeEnabled=${warmVm.settings.value.isPasscodeEnabled})",
            warmVm.isAppLocked.value
        )
        // Wrong PIN must be rejected even before Room's settings StateFlow finishes delivering on Main
        assertFalse(warmVm.unlockApp("0000"))
        assertTrue(warmVm.isAppLocked.value)

        // Draining the main looper must not unlock the app via a stale cached snapshot
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(warmVm.isAppLocked.value)

        // Valid PIN unlocks cleanly
        assertTrue(warmVm.unlockApp("1234"))
        assertFalse(warmVm.isAppLocked.value)
    }

    @Test
    fun startupHelpers_computeExactPredecodeSizeAndPrewarmCoreIcons() {
        val (w16, h16) = StartupSessionCoordinator.computeCompactCoverPredecodeSize(app, isJavStash = false)
        assertTrue(w16 in 520..960)
        assertEquals((w16 * 9f / 16f + 0.5f).toInt(), h16)

        val (wJav, hJav) = StartupSessionCoordinator.computeCompactCoverPredecodeSize(app, isJavStash = true)
        assertEquals(w16, wJav)
        assertTrue("Expected JAV height ($hJav) > 16:9 height ($h16)", hJav > h16)

        val warmedOutline = com.example.ui.components.prewarmCoreAppIcons(
            com.example.ui.theme.icons.AppIconStyle.OUTLINE
        )
        assertTrue("Expected core icons warmed", warmedOutline >= 40)

        val warmedAll = com.example.ui.components.prewarmAllAppIcons(
            com.example.ui.theme.icons.AppIconStyle.OUTLINE
        )
        assertEquals(com.example.ui.theme.icons.AppIconRole.entries.size * 2, warmedAll)

        com.example.ui.components.prewarmLightweightLibraries(
            context = app,
            allowShaderPrebuild = true
        )
    }
}
