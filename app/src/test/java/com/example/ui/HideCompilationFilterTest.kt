package com.example.ui

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.converters.RoomConverters
import com.example.data.local.entity.ActorEntity
import com.example.data.local.entity.NotificationEntity
import com.example.data.local.entity.PendingUpcomingReleaseEntity
import com.example.data.local.entity.SavedCatalogBaselineEntity
import com.example.data.local.entity.SettingsEntity
import com.example.data.local.entity.serializeStashSceneForNotification
import com.example.data.repository.GoonyRepository
import com.example.data.util.CloudSyncSafetyEngine
import com.example.data.util.CompilationFilterPolicy
import com.example.data.util.PendingSystemNotification
import com.example.network.StashScene
import com.example.network.StashSceneLink
import com.example.notifications.NotificationSyncEngine
import com.example.ui.components.SettingsDisplayHomePage
import com.example.ui.components.SettingsFilterSection
import com.example.ui.components.SettingsHeroModePage
import com.example.ui.components.SettingsMainMenu
import com.example.ui.theme.GVJVaultTheme
import com.example.util.CloudBackupCodec
import com.example.util.DecodedBackupData
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HideCompilationFilterTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun defaultSettings_hasHideStashCompilationsDisabledAndDefaultKeywords() {
        val defaults = SettingsEntity()
        assertFalse(defaults.hideStashCompilations)
        assertEquals(listOf("Best Of", "Compilation"), defaults.compilationExcludedKeywords)
    }

    @Test
    fun stashDbCompilationTitleMatcher_matchesTitleWordOnlyAndOnlyOnStashDb() {
        // Matches word Compilation / Compilations in title or rawTitle for StashDB scenes
        assertTrue(
            StashDbApiServiceIsStashDbCompilation(
                StashScene(id = "s1", title = "Summer Compilation 2026")
            )
        )
        assertTrue(
            StashDbApiServiceIsStashDbCompilation(
                StashScene(id = "s2", title = "Best Compilations Vol. 4")
            )
        )
        assertTrue(
            StashDbApiServiceIsStashDbCompilation(
                StashScene(id = "s3", title = "[compilation] Spotlight")
            )
        )
        assertTrue(
            StashDbApiServiceIsStashDbCompilation(
                StashScene(id = "s4", title = "Localized Title", rawTitle = "Original Compilation Mix")
            )
        )

        // Title-only strictness: ignores tags, details, Anthology/Omnibus, or substring words
        assertFalse(
            StashDbApiServiceIsStashDbCompilation(
                StashScene(
                    id = "s5",
                    title = "Normal Studio Release",
                    tagNames = listOf("Compilation"),
                    details = "Includes compilation clips and best of anthology"
                )
            )
        )
        assertTrue(
            StashDbApiServiceIsStashDbCompilation(
                StashScene(id = "s6", title = "The Best Of Anthology Omnibus")
            )
        )
        assertFalse(
            StashDbApiServiceIsStashDbCompilation(
                StashScene(id = "s6b", title = "The Anthology Omnibus Special")
            )
        )
        assertFalse(
            StashDbApiServiceIsStashDbCompilation(
                StashScene(id = "s7", title = "Decompilation Story")
            )
        )

        // Source-isolation: ignores JAVStash, SexMex, PornHub, and xHamster even with Compilation in title
        assertFalse(
            StashDbApiServiceIsStashDbCompilation(
                StashScene(id = "j1", title = "JAV Compilation", isJavStash = true)
            )
        )
        assertFalse(
            StashDbApiServiceIsStashDbCompilation(
                StashScene(
                    id = "https://sexmex.xxx/tour/updates/Test.html",
                    title = "SexMex Compilation",
                    studioId = "sexmex",
                    studioName = "SexMex"
                )
            )
        )
        assertFalse(
            StashDbApiServiceIsStashDbCompilation(
                StashScene(
                    id = "ph_1234",
                    title = "PornHub Compilation",
                    studioId = "pornhub",
                    studioName = "PornHub",
                    sceneUrls = listOf(StashSceneLink(url = "https://www.pornhub.com/view_video.php?viewkey=abc", type = "PornHub"))
                )
            )
        )
        assertFalse(
            StashDbApiServiceIsStashDbCompilation(
                StashScene(
                    id = "xh_1234",
                    title = "xHamster Compilation",
                    studioId = "xhamster",
                    studioName = "xHamster"
                )
            )
        )
    }

    @Test
    fun notificationAndPendingMatchers_respectStashDbSourceAndTitleOnly() {
        val stashCompNotif = NotificationEntity(
            id = "n1",
            sceneId = "sc-1",
            sceneTitle = "Winter Compilation",
            sourceType = "ACTOR",
            sourceId = "act-1",
            sourceName = "Jane",
            isJavStash = false
        )
        val stashRawTitleCompNotif = NotificationEntity(
            id = "n2",
            sceneId = "sc-2",
            sceneTitle = "Clean Display Title",
            sourceType = "STUDIO",
            sourceId = "st-1",
            sourceName = "Studio A",
            isJavStash = false,
            sceneJson = serializeStashSceneForNotification(
                StashScene(
                    id = "sc-2",
                    title = "Clean Display Title",
                    rawTitle = "Raw Title Compilation"
                )
            )
        )
        val stashNormalNotif = NotificationEntity(
            id = "n3",
            sceneId = "sc-3",
            sceneTitle = "Anthology Special",
            sourceType = "ACTOR",
            sourceId = "act-1",
            sourceName = "Jane",
            isJavStash = false
        )
        val javCompNotif = NotificationEntity(
            id = "n4",
            sceneId = "sc-4",
            sceneTitle = "JAV Compilation",
            sourceType = "ACTOR",
            sourceId = "act-2",
            sourceName = "Yui",
            isJavStash = true
        )
        val phCatalogueCompNotif = NotificationEntity(
            id = "n5",
            sceneId = "ph_5",
            sceneTitle = "My Compilation",
            sourceType = "CATALOGUE",
            sourceId = "ph_cat_1",
            sourceName = "Model"
        )

        assertTrue(com.example.network.StashDbApiService.isStashDbCompilationTitleNotification(stashCompNotif))
        assertTrue(com.example.network.StashDbApiService.isStashDbCompilationTitleNotification(stashRawTitleCompNotif))
        assertFalse(com.example.network.StashDbApiService.isStashDbCompilationTitleNotification(stashNormalNotif))
        assertFalse(com.example.network.StashDbApiService.isStashDbCompilationTitleNotification(javCompNotif))
        assertFalse(com.example.network.StashDbApiService.isStashDbCompilationTitleNotification(phCatalogueCompNotif))
    }

    @Test
    fun notificationSyncEngine_skipsStashDbCompilationsWhenHideCompilationEnabled() = runTest {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = GoonyRepository(db)
            val actor = ActorEntity(
                id = "actor_uuid_1",
                name = "Test Actress",
                stashDbId = "11111111-1111-1111-1111-111111111111",
                isJavStash = false
            )
            repo.insertActor(actor)
            val sourceKey = NotificationSyncEngine.actorBaselineKey(actor)
            repo.upsertBaseline(
                SavedCatalogBaselineEntity(
                    sourceKey = sourceKey,
                    sourceType = "ACTOR",
                    sourceName = actor.name,
                    knownSceneIds = listOf("old-scene"),
                    isBaselineInitialized = true,
                    updatedAt = 1L
                )
            )

            val pendingAlerts = mutableListOf<PendingSystemNotification>()
            val todayKey = 20261210
            val fetched = listOf(
                StashScene(
                    id = "comp-today",
                    title = "Holiday Compilation Special",
                    date = "2026-12-10"
                ),
                StashScene(
                    id = "comp-future",
                    title = "Upcoming Compilations Pack",
                    date = "2026-12-20"
                ),
                StashScene(
                    id = "normal-today",
                    title = "Solo Feature Scene",
                    date = "2026-12-10"
                )
            )

            val inserted = NotificationSyncEngine.processFetchedScenesForSavedSource(
                context = context,
                repository = repo,
                settings = SettingsEntity(hideStashCompilations = true),
                sourceKey = sourceKey,
                sourceType = "ACTOR",
                sourceId = actor.stashDbId!!,
                sourceName = actor.name,
                sourceImageUrl = "",
                isJavStash = false,
                fetchedScenes = fetched,
                pendingAlertsOut = pendingAlerts,
                todayDateKey = todayKey
            )

            assertEquals(1, inserted)
            assertEquals(1, pendingAlerts.size)
            assertEquals("normal-today", pendingAlerts.first().notification.sceneId)
            val storedNotifs = repo.getAllNotificationsOnce()
            assertEquals(listOf("normal-today"), storedNotifs.map { it.sceneId })
            val queuedUpcoming = repo.getPendingUpcomingBySourceKey(sourceKey)
            assertTrue(queuedUpcoming.isEmpty())
        } finally {
            db.close()
        }
    }

    @Test
    fun notificationSyncEngine_promoteDueUpcoming_cancelsQueuedCompilationWhenEnabled() = runTest {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = GoonyRepository(db)
            val actor = ActorEntity(
                id = "actor_uuid_2",
                name = "Test Performer",
                stashDbId = "22222222-2222-2222-2222-222222222222",
                isJavStash = false
            )
            repo.insertActor(actor)
            val sourceKey = NotificationSyncEngine.actorBaselineKey(actor)
            repo.upsertAllPendingUpcoming(
                listOf(
                    PendingUpcomingReleaseEntity(
                        id = "ACTOR_test_performer_comp_due",
                        sourceKey = sourceKey,
                        sourceType = "ACTOR",
                        sourceId = actor.stashDbId!!,
                        sourceName = actor.name,
                        sceneId = "comp_due",
                        sceneTitle = "Best Of 2026 Compilation",
                        sceneDate = "2026-12-10",
                        releaseDateKey = 20261210,
                        isJavStash = false
                    ),
                    PendingUpcomingReleaseEntity(
                        id = "ACTOR_test_performer_norm_due",
                        sourceKey = sourceKey,
                        sourceType = "ACTOR",
                        sourceId = actor.stashDbId!!,
                        sourceName = actor.name,
                        sceneId = "norm_due",
                        sceneTitle = "Regular New Scene",
                        sceneDate = "2026-12-10",
                        releaseDateKey = 20261210,
                        isJavStash = false
                    )
                )
            )

            val pendingAlerts = mutableListOf<PendingSystemNotification>()
            val promoted = NotificationSyncEngine.promoteDueUpcomingReleases(
                context = context,
                repository = repo,
                settings = SettingsEntity(hideStashCompilations = true),
                todayDateKey = 20261210,
                pendingAlertsOut = pendingAlerts
            )

            assertEquals(1, promoted)
            assertEquals(listOf("norm_due"), pendingAlerts.map { it.notification.sceneId })
            assertTrue(repo.getPendingUpcomingBySourceKey(sourceKey).isEmpty())
            assertEquals(listOf("norm_due"), repo.getAllNotificationsOnce().map { it.sceneId })
        } finally {
            db.close()
        }
    }

    @Test
    fun cloudBackupCodec_roundTripsHideStashCompilationsFlag() {
        val enabledResult = CloudBackupCodec.encode(
            links = emptyList(),
            actors = emptyList(),
            studios = emptyList(),
            bookmarkedIds = emptySet(),
            savedCatalogScenes = emptyList(),
            settings = SettingsEntity(hideStashCompilations = true),
            compress = false
        )
        val decodedEnabled = CloudBackupCodec.decode(enabledResult.payload).getOrNull()
        assertNotNull(decodedEnabled)
        assertTrue(decodedEnabled!!.settings!!.hideStashCompilations)

        val defaultResult = CloudBackupCodec.encode(
            links = emptyList(),
            actors = emptyList(),
            studios = emptyList(),
            bookmarkedIds = emptySet(),
            savedCatalogScenes = emptyList(),
            settings = SettingsEntity(hideStashCompilations = false),
            compress = false
        )
        val decodedDefault = CloudBackupCodec.decode(defaultResult.payload).getOrNull()
        assertNotNull(decodedDefault)
        assertFalse(decodedDefault!!.settings!!.hideStashCompilations)
    }

    @Test
    fun settingsFilterSection_rendersHideCompilationSwitchAndInvokesCallback() {
        var hideCompState = false
        composeTestRule.setContent {
            var checked by androidx.compose.runtime.remember {
                androidx.compose.runtime.mutableStateOf(false)
            }
            GVJVaultTheme {
                SettingsFilterSection(
                    enableStudioFilter = true,
                    onEnableStudioFilterChange = {},
                    blockMalePerformers = true,
                    onBlockMalePerformersChange = {},
                    hideStashCompilations = checked,
                    onHideStashCompilationsChange = {
                        checked = it
                        hideCompState = it
                    },
                    blockedStudioNames = emptyList(),
                    onUnblockStudio = {},
                    onClearAll = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Hide Compilation").assertIsDisplayed()
        composeTestRule.onNodeWithTag("hide_compilation_switch")
            .assertIsDisplayed()
            .assertIsOff()
            .performClick()
        composeTestRule.waitForIdle()

        assertTrue(hideCompState)
        composeTestRule.onNodeWithTag("hide_compilation_switch").assertIsOn()
    }

    @Test
    fun mainViewModel_updateSettingsTransform_persistsHideStashCompilations() {
        val app = context.applicationContext as android.app.Application
        val vm = MainViewModel(app)
        val db = AppDatabase.getInstance(app)

        vm.updateSettings { it.copy(hideStashCompilations = true) }

        val deadline = System.currentTimeMillis() + 5000L
        while (!vm.settings.value.hideStashCompilations && System.currentTimeMillis() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(25L)
        }
        val dbAfterEnable = kotlinx.coroutines.runBlocking { db.settingsDao().getSettingsOnce()?.hideStashCompilations }
        assertTrue("Expected hideStashCompilations=true in StateFlow (db=$dbAfterEnable)", vm.settings.value.hideStashCompilations)

        var persisted = false
        val dbDeadline = System.currentTimeMillis() + 5000L
        while (!persisted && System.currentTimeMillis() < dbDeadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            persisted = kotlinx.coroutines.runBlocking {
                db.settingsDao().getSettingsOnce()?.hideStashCompilations == true
            }
            if (!persisted) Thread.sleep(25L)
        }
        assertTrue(persisted)

        vm.updateSettings { it.copy(hideStashCompilations = false) }
        val resetDeadline = System.currentTimeMillis() + 5000L
        while (vm.settings.value.hideStashCompilations && System.currentTimeMillis() < resetDeadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(25L)
        }
        assertFalse(vm.settings.value.hideStashCompilations)
    }

    @Test
    fun blockedStudiosCard_hasFixedHeightAndScrollsInternally() {
        val sampleStudios = (1..20).map { "Studio $it" }
        var unblockedName: String? = null
        val studiosState = androidx.compose.runtime.mutableStateOf<List<String>>(emptyList())

        composeTestRule.setContent {
            GVJVaultTheme {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState())
                ) {
                    SettingsFilterSection(
                        enableStudioFilter = true,
                        onEnableStudioFilterChange = {},
                        blockMalePerformers = true,
                        onBlockMalePerformersChange = {},
                        hideStashCompilations = false,
                        onHideStashCompilationsChange = {},
                        blockedStudioNames = studiosState.value,
                        onUnblockStudio = { unblockedName = it },
                        onClearAll = {}
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        // 0 studios -> 300.dp fixed height + centered empty state
        composeTestRule.onNodeWithTag("blocked_studios_card")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsEqualTo(300.dp)
        composeTestRule.onNodeWithTag("blocked_studios_empty_state").assertIsDisplayed()

        // 1 studio -> still 300.dp fixed height
        composeTestRule.runOnUiThread {
            studiosState.value = listOf("Studio 1")
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("blocked_studios_card")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsEqualTo(300.dp)

        // 20 studios -> still 300.dp fixed height + scrollable inside card
        composeTestRule.runOnUiThread {
            studiosState.value = sampleStudios
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("blocked_studios_card")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsEqualTo(300.dp)

        composeTestRule.onNodeWithTag("blocked_studios_list")
            .assertIsDisplayed()
            .performScrollToIndex(19)
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("unblock_studio_button_Studio 20")
            .assertIsDisplayed()
            .performClick()
        assertEquals("Studio 20", unblockedName)
    }

    @Test
    fun compilationFilterPolicy_handlesSeparatorsBoundariesUnicodeSpecialCharsAndValidation() {
        // Multi-word separator variations and underscore boundaries
        assertTrue(CompilationFilterPolicy.matchesTitle("Best-Of 2026"))
        assertTrue(CompilationFilterPolicy.matchesTitle("Best_Of_2026"))
        assertTrue(CompilationFilterPolicy.matchesTitle("Best   Of Summer"))
        assertTrue(CompilationFilterPolicy.matchesTitle("Summer_Compilation"))
        assertTrue(CompilationFilterPolicy.matchesTitle("COMPILATIONS Vol 2"))

        // Strict word boundaries prevent false positives
        assertFalse(CompilationFilterPolicy.matchesTitle("Best Offer Today"))
        assertFalse(CompilationFilterPolicy.matchesTitle("Best Off the Shelf"))
        assertFalse(CompilationFilterPolicy.matchesTitle("Simply the Best"))
        assertFalse(CompilationFilterPolicy.matchesTitle("Decompilation Guide"))
        assertFalse(CompilationFilterPolicy.matchesTitle("BestOfNoSpace"))

        // Empty keyword list never matches
        assertFalse(CompilationFilterPolicy.matchesTitle("Best Of Compilation", emptyList()))
        assertFalse(CompilationFilterPolicy.isEffectivelyEnabled(true, emptyList()))
        assertEquals("0", CompilationFilterPolicy.buildSignature(true, emptyList()))
        assertEquals("0", CompilationFilterPolicy.buildSignature(false, CompilationFilterPolicy.DEFAULT_KEYWORDS))

        // Order- and case-insensitive signatures
        assertEquals(
            CompilationFilterPolicy.buildSignature(true, listOf("Compilation", "  best   of ")),
            CompilationFilterPolicy.buildSignature(true, listOf("Best Of", "compilation"))
        )

        // Arabic and CJK/spaceless scripts
        assertTrue(CompilationFilterPolicy.matchesTitle("مشهد تجميعة صيفية", listOf("تجميعة")))
        assertFalse(CompilationFilterPolicy.matchesTitle("مشهد التجميعة صيفية", listOf("تجميعة")))
        assertTrue(CompilationFilterPolicy.matchesTitle("2026総集編スペシャル", listOf("総集編")))
        assertTrue(
            CompilationFilterPolicy.addKeyword(emptyList(), "集") is CompilationFilterPolicy.AddKeywordResult.Added
        )

        // Regex-special characters do not crash and match literally
        assertTrue(CompilationFilterPolicy.matchesTitle("Studio [BTS] Reel", listOf("[BTS]")))
        assertTrue(CompilationFilterPolicy.matchesTitle("Learning C++ Today", listOf("C++")))
        assertTrue(CompilationFilterPolicy.matchesTitle("Scene a(b test", listOf("a(b")))
        assertFalse(CompilationFilterPolicy.matchesTitle("Studio BTS Reel", listOf("[BTS]")))

        // Validation rules
        assertEquals(CompilationFilterPolicy.AddKeywordResult.Empty, CompilationFilterPolicy.addKeyword(emptyList(), "   "))
        assertEquals(CompilationFilterPolicy.AddKeywordResult.TooShort, CompilationFilterPolicy.addKeyword(emptyList(), "a"))
        assertEquals(
            CompilationFilterPolicy.AddKeywordResult.TooLong,
            CompilationFilterPolicy.addKeyword(emptyList(), "x".repeat(CompilationFilterPolicy.MAX_KEYWORD_LENGTH + 1))
        )
        assertEquals(
            CompilationFilterPolicy.AddKeywordResult.Duplicate,
            CompilationFilterPolicy.addKeyword(listOf("Best Of"), "  best   of ")
        )
        val fullList = (1..CompilationFilterPolicy.MAX_KEYWORDS).map { "kw$it" }
        assertEquals(
            CompilationFilterPolicy.AddKeywordResult.LimitReached,
            CompilationFilterPolicy.addKeyword(fullList, "extra")
        )
    }

    @Test
    fun rawTitleNotificationAndPending_matchBestOfAndCustomKeywordsWithoutCompilationWord() {
        val bestOfRawNotif = NotificationEntity(
            id = "n_best",
            sceneId = "sc_best",
            sceneTitle = "Clean Localized Title",
            sourceType = "ACTOR",
            sourceId = "act_1",
            sourceName = "Jane",
            isJavStash = false,
            sceneJson = serializeStashSceneForNotification(
                StashScene(id = "sc_best", title = "Clean Localized Title", rawTitle = "The Best Of 2026")
            )
        )
        val customRawPending = PendingUpcomingReleaseEntity(
            id = "p_custom",
            sourceKey = "ACTOR_jane",
            sourceType = "ACTOR",
            sourceId = "act_1",
            sourceName = "Jane",
            sceneId = "sc_custom",
            sceneTitle = "Clean Display Title",
            sceneDate = "2026-12-20",
            releaseDateKey = 20261220,
            isJavStash = false,
            sceneJson = serializeStashSceneForNotification(
                StashScene(id = "sc_custom", title = "Clean Display Title", rawTitle = "Special Anthology Cut")
            )
        )

        assertTrue(com.example.network.StashDbApiService.isStashDbCompilationTitleNotification(bestOfRawNotif))
        assertFalse(
            com.example.network.StashDbApiService.isStashDbCompilationTitleNotification(bestOfRawNotif, emptyList())
        )
        assertFalse(com.example.network.StashDbApiService.isStashDbCompilationTitlePendingRelease(customRawPending))
        assertTrue(
            com.example.network.StashDbApiService.isStashDbCompilationTitlePendingRelease(
                customRawPending,
                listOf("Anthology")
            )
        )
    }

    @Test
    fun migration50To51_addsCompilationExcludedKeywordsWithDefaults() {
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(null)
            .callback(object : SupportSQLiteOpenHelper.Callback(50) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE app_settings (id INTEGER NOT NULL PRIMARY KEY, hideStashCompilations INTEGER NOT NULL DEFAULT 0)")
                    db.execSQL("INSERT INTO app_settings (id, hideStashCompilations) VALUES (1, 1)")
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        val helper = FrameworkSQLiteOpenHelperFactory().create(config)
        val db = helper.writableDatabase
        try {
            AppDatabase.MIGRATION_50_51.migrate(db)
            db.query("SELECT compilationExcludedKeywords FROM app_settings WHERE id = 1").use { cursor ->
                assertTrue(cursor.moveToFirst())
                val rawJson = cursor.getString(0)
                assertEquals(listOf("Best Of", "Compilation"), RoomConverters().toStringList(rawJson))
            }
        } finally {
            db.close()
            helper.close()
        }
    }

    @Test
    fun cloudBackupCodec_andSafetyMerge_roundTripCustomAndIntentionalEmptyKeywords() {
        // Default keywords omitted on wire
        val defaultEncoded = CloudBackupCodec.encode(
            links = emptyList(),
            actors = emptyList(),
            studios = emptyList(),
            bookmarkedIds = emptySet(),
            savedCatalogScenes = emptyList(),
            settings = SettingsEntity(),
            compress = false
        )
        assertFalse(defaultEncoded.payload.contains("\"hck\""))
        assertEquals(
            CompilationFilterPolicy.DEFAULT_KEYWORDS,
            CloudBackupCodec.decode(defaultEncoded.payload).getOrThrow().settings!!.compilationExcludedKeywords
        )

        // Custom keywords round-trip
        val customKeywords = listOf("Best Of", "Anthology", "BTS")
        val customEncoded = CloudBackupCodec.encode(
            links = emptyList(),
            actors = emptyList(),
            studios = emptyList(),
            bookmarkedIds = emptySet(),
            savedCatalogScenes = emptyList(),
            settings = SettingsEntity(hideStashCompilations = true, compilationExcludedKeywords = customKeywords),
            compress = false
        )
        assertTrue(customEncoded.payload.contains("\"hck\""))
        assertEquals(
            customKeywords,
            CloudBackupCodec.decode(customEncoded.payload).getOrThrow().settings!!.compilationExcludedKeywords
        )

        // Intentional empty list is encoded explicitly as [] and preserved on decode & merge
        val emptyEncoded = CloudBackupCodec.encode(
            links = emptyList(),
            actors = emptyList(),
            studios = emptyList(),
            bookmarkedIds = emptySet(),
            savedCatalogScenes = emptyList(),
            settings = SettingsEntity(hideStashCompilations = true, compilationExcludedKeywords = emptyList()),
            compress = false
        )
        assertTrue(emptyEncoded.payload.contains("\"hck\":[]"))
        assertEquals(
            emptyList<String>(),
            CloudBackupCodec.decode(emptyEncoded.payload).getOrThrow().settings!!.compilationExcludedKeywords
        )

        val mergedLocalEmpty = CloudSyncSafetyEngine.smartMergeBackup(
            local = DecodedBackupData(emptyList(), emptyList(), emptyList(), emptySet(), emptyList(), settings = SettingsEntity(compilationExcludedKeywords = emptyList())),
            remote = DecodedBackupData(emptyList(), emptyList(), emptyList(), emptySet(), emptyList(), settings = SettingsEntity()),
            preferCloudSettingsWhenLocalUnchanged = false
        ).mergedData.settings!!
        assertEquals(emptyList<String>(), mergedLocalEmpty.compilationExcludedKeywords)

        val mergedRemoteEmpty = CloudSyncSafetyEngine.smartMergeBackup(
            local = DecodedBackupData(emptyList(), emptyList(), emptyList(), emptySet(), emptyList(), settings = SettingsEntity()),
            remote = DecodedBackupData(emptyList(), emptyList(), emptyList(), emptySet(), emptyList(), settings = SettingsEntity(compilationExcludedKeywords = emptyList())),
            preferCloudSettingsWhenLocalUnchanged = true
        ).mergedData.settings!!
        assertEquals(emptyList<String>(), mergedRemoteEmpty.compilationExcludedKeywords)
    }

    @Test
    fun settingsFilterSection_keywordEditorSupportsAddDuplicateErrorRemoveEmptyAndReset() {
        val keywordsState = androidx.compose.runtime.mutableStateOf(CompilationFilterPolicy.DEFAULT_KEYWORDS)
        composeTestRule.setContent {
            GVJVaultTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsFilterSection(
                        enableStudioFilter = true,
                        onEnableStudioFilterChange = {},
                        hideStashCompilations = true,
                        onHideStashCompilationsChange = {},
                        compilationExcludedKeywords = keywordsState.value,
                        onAddCompilationKeyword = { raw ->
                            val res = CompilationFilterPolicy.addKeyword(keywordsState.value, raw)
                            if (res is CompilationFilterPolicy.AddKeywordResult.Added) {
                                keywordsState.value = res.updated
                            }
                            res
                        },
                        onRemoveCompilationKeyword = { kw ->
                            keywordsState.value = CompilationFilterPolicy.removeKeyword(keywordsState.value, kw)
                        },
                        onResetCompilationKeywords = {
                            keywordsState.value = CompilationFilterPolicy.DEFAULT_KEYWORDS
                        },
                        blockedStudioNames = emptyList(),
                        onUnblockStudio = {},
                        onClearAll = {}
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("compilation_keyword_chip_Best Of").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("compilation_keyword_chip_Compilation").assertIsDisplayed()
        composeTestRule.onNodeWithTag("reset_compilation_keywords_button").assertDoesNotExist()

        // Add custom keyword
        composeTestRule.onNodeWithTag("compilation_keyword_input").performScrollTo().performTextInput("Anthology")
        composeTestRule.onNodeWithTag("add_compilation_keyword_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("compilation_keyword_chip_Anthology").assertIsDisplayed()
        composeTestRule.onNodeWithTag("reset_compilation_keywords_button").assertIsDisplayed()

        // Reject duplicate with inline error
        composeTestRule.onNodeWithTag("compilation_keyword_input").performTextInput("  anthology ")
        composeTestRule.onNodeWithTag("add_compilation_keyword_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("compilation_keyword_error").assertIsDisplayed()
        composeTestRule.onNodeWithTag("compilation_keyword_input").performTextClearance()

        // Remove all -> empty state
        composeTestRule.onNodeWithTag("remove_compilation_keyword_Best Of").performClick()
        composeTestRule.onNodeWithTag("remove_compilation_keyword_Compilation").performClick()
        composeTestRule.onNodeWithTag("remove_compilation_keyword_Anthology").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("compilation_keywords_empty_state").assertIsDisplayed()
        assertEquals(emptyList<String>(), keywordsState.value)

        // Reset restores defaults and hides reset button
        composeTestRule.onNodeWithTag("reset_compilation_keywords_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertEquals(CompilationFilterPolicy.DEFAULT_KEYWORDS, keywordsState.value)
        composeTestRule.onNodeWithTag("compilation_keyword_chip_Best Of").assertIsDisplayed()
        composeTestRule.onNodeWithTag("reset_compilation_keywords_button").assertDoesNotExist()
    }

    @Test
    fun mainViewModel_keywordHelpersPersistAndUpdateCacheSignature() {
        val app = context.applicationContext as android.app.Application
        val vm = MainViewModel(app)
        val db = AppDatabase.getInstance(app)

        vm.resetCompilationExcludedKeywords()
        vm.setHideStashCompilations(true)
        val addRes = vm.addCompilationExcludedKeyword("  Anthology  ")
        assertTrue(addRes is CompilationFilterPolicy.AddKeywordResult.Added)
        assertEquals(CompilationFilterPolicy.AddKeywordResult.Duplicate, vm.addCompilationExcludedKeyword("anthology"))

        val deadline = System.currentTimeMillis() + 5000L
        while (!vm.settings.value.compilationExcludedKeywords.contains("Anthology") && System.currentTimeMillis() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(25L)
        }
        val dbAfterAdd = kotlinx.coroutines.runBlocking { db.settingsDao().getSettingsOnce()?.compilationExcludedKeywords }
        assertEquals(
            "db=$dbAfterAdd",
            listOf("Best Of", "Compilation", "Anthology"),
            vm.settings.value.compilationExcludedKeywords
        )
        assertTrue(vm.buildStashCompilationFilterSignature().contains("anthology"))

        vm.removeCompilationExcludedKeyword("Best Of")
        vm.removeCompilationExcludedKeyword("Compilation")
        vm.removeCompilationExcludedKeyword("Anthology")
        var persistedEmpty = false
        val emptyDeadline = System.currentTimeMillis() + 5000L
        while (!persistedEmpty && System.currentTimeMillis() < emptyDeadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            val dbEmpty = kotlinx.coroutines.runBlocking {
                db.settingsDao().getSettingsOnce()?.compilationExcludedKeywords == emptyList<String>()
            }
            persistedEmpty = dbEmpty && vm.settings.value.compilationExcludedKeywords.isEmpty()
            if (!persistedEmpty) Thread.sleep(25L)
        }
        assertTrue(persistedEmpty)
        assertEquals("0", vm.buildStashCompilationFilterSignature())

        // Restore defaults cleanly
        vm.resetCompilationExcludedKeywords()
        vm.setHideStashCompilations(false)
        val restoreDeadline = System.currentTimeMillis() + 5000L
        while (vm.settings.value.compilationExcludedKeywords != CompilationFilterPolicy.DEFAULT_KEYWORDS &&
            System.currentTimeMillis() < restoreDeadline
        ) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(25L)
        }
        assertEquals(CompilationFilterPolicy.DEFAULT_KEYWORDS, vm.settings.value.compilationExcludedKeywords)
    }

    @Test
    fun heroModeSettings_removedFromRootMenuAndHasNoDescriptiveCopy() {
        val app = context.applicationContext as android.app.Application
        val vm = MainViewModel(app)
        composeTestRule.setContent {
            GVJVaultTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsMainMenu(
                        currentSettings = SettingsEntity(heroModeEnabled = true, heroCatalogIds = listOf("a", "b", "c")),
                        onNavigateTo = {}
                    )
                    SettingsDisplayHomePage(
                        hideHomeCatalogSortLabels = true,
                        onHideHomeCatalogSortLabelsChange = {},
                        adaptiveCoverAspectRatio = true,
                        onAdaptiveCoverAspectRatioChange = {},
                        edgeEffectEnabled = false,
                        onEdgeEffectEnabledChange = {},
                        showSceneDurationBadge = true,
                        onShowSceneDurationBadgeChange = {},
                        heroModeEnabled = true,
                        heroCatalogCount = 3,
                        onOpenHeroMode = {}
                    )
                    SettingsHeroModePage(
                        viewModel = vm,
                        currentSettings = SettingsEntity(heroModeEnabled = false)
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("settings_hero_mode_row").assertDoesNotExist()
        composeTestRule.onNodeWithTag("settings_display_home_hero_mode_row").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Latest 4 scenes", substring = true, ignoreCase = true).assertDoesNotExist()
        composeTestRule.onNodeWithText("3 catalogues", substring = true, ignoreCase = true).assertDoesNotExist()
    }

    private fun StashDbApiServiceIsStashDbCompilation(scene: StashScene): Boolean {
        return com.example.network.StashDbApiService.isStashDbCompilationTitleScene(scene)
    }
}
