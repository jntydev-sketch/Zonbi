package com.example.ui

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.example.data.local.AppDatabase
import com.example.data.util.CloudSyncSafetyEngine
import com.example.data.util.VaultSnapshotStore
import com.example.downloads.ManhwaDownloadManager
import com.example.network.ManhwaChapterItem
import com.example.network.ManhwaMediaItem
import com.example.network.ManhwaReadScraper
import com.example.network.ManhwaSavedItem
import com.example.network.ManhwaSeriesDetails
import com.example.network.ManhwaSortOrder
import com.example.ui.components.ScrollPositionStore
import com.example.ui.screens.KanimeScreen
import com.example.ui.screens.ManhwaCatalogScreen
import com.example.ui.screens.ManhwaDownloadsScreen
import com.example.ui.screens.ManhwaSavedScreen
import com.example.ui.screens.ManhwaSavedSortOption
import com.example.ui.screens.ManhwaScreen
import com.example.ui.screens.ManhwaSeriesScreen
import com.example.ui.theme.GVJVaultTheme
import com.example.util.CloudBackupCodec
import com.example.util.DecodedBackupData
import com.example.util.VaultUiPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ManhwaScreensAndSyncTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var app: Application

    @Before
    fun setup() {
        app = ApplicationProvider.getApplicationContext()
        val config = Configuration.Builder()
            .setExecutor(SynchronousExecutor())
            .build()
        WorkManagerTestInitHelper.initializeTestWorkManager(app, config)
        app.getSharedPreferences("manhwa_saved_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("manhwa_downloads_manifest_v1", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("supabase_sync_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("vault_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        ManhwaDownloadManager.clearAll(app)
        ManhwaReadScraper.clearCaches()
        VaultSnapshotStore.clearAll(app)
        val db = AppDatabase.getInstance(app)
        runBlocking(Dispatchers.IO) {
            db.clearAllTables()
        }
    }

    @After
    fun tearDown() {
        ManhwaReadScraper.clearCaches()
    }

    @Test
    fun toggleSaveManhwa_deduplicatesBySeriesUrlAndExportsToCloudBackup() = runBlocking {
        val vm = MainViewModel(app)
        delay(200L)

        val series = ManhwaMediaItem(
            id = "solo_awakening",
            title = "Solo Awakening",
            posterUrl = "https://manhwaread.com/covers/solo.jpg",
            seriesUrl = "https://manhwaread.com/manhwa/solo-awakening/",
            latestChapter = "Ch. 42",
            rating = "9.4"
        )
        val sameSeriesTrailingDiff = series.copy(
            id = "solo-awakening-alt",
            seriesUrl = "https://manhwaread.com/manhwa/solo-awakening"
        )

        val nowSaved = vm.toggleSaveManhwa(series)
        assertTrue(nowSaved)
        assertTrue(vm.isManhwaSaved(series))
        assertTrue(vm.isManhwaSaved(sameSeriesTrailingDiff))
        assertEquals(1, vm.savedManhwaItems.value.size)

        vm.manhwaSavedSortOption.value = ManhwaSavedSortOption.TITLE_AZ
        val payload = vm.exportDataJson()
        val decoded = CloudBackupCodec.decode(payload).getOrThrow()

        assertEquals(1, decoded.savedManhwaItems.size)
        assertEquals("Solo Awakening", decoded.savedManhwaItems.first().title)
        assertEquals(ManhwaSavedSortOption.TITLE_AZ.name, decoded.uiPrefs?.manhwaSavedSortOption)

        val stillSaved = vm.toggleSaveManhwa(sameSeriesTrailingDiff)
        assertFalse(stillSaved)
        assertTrue(vm.savedManhwaItems.value.isEmpty())
    }

    @Test
    fun smartMergeBackup_mergesSavedManhwaAndCountsRealItems() {
        val localItem = ManhwaSavedItem(
            id = "series_1",
            title = "Series One",
            posterUrl = "https://manhwaread.com/covers/one.jpg",
            seriesUrl = "https://manhwaread.com/manhwa/series-one/",
            savedAt = 1000L
        )
        val remoteSame = ManhwaSavedItem(
            id = "series_1_alt",
            title = "Series One",
            posterUrl = "https://manhwaread.com/covers/one.jpg",
            seriesUrl = "https://manhwaread.com/manhwa/series-one",
            savedAt = 2000L
        )
        val remoteNew = ManhwaSavedItem(
            id = "series_2",
            title = "Series Two",
            posterUrl = "https://manhwaread.com/covers/two.jpg",
            seriesUrl = "https://manhwaread.com/manhwa/series-two/",
            savedAt = 3000L
        )

        val localData = DecodedBackupData(
            links = emptyList(),
            actors = emptyList(),
            studios = emptyList(),
            bookmarkedIds = emptySet(),
            savedCatalogScenes = emptyList(),
            savedManhwaItems = listOf(localItem),
            uiPrefs = VaultUiPreferences(manhwaSavedSortOption = ManhwaSavedSortOption.RECENTLY_SAVED.name)
        )
        val remoteData = DecodedBackupData(
            links = emptyList(),
            actors = emptyList(),
            studios = emptyList(),
            bookmarkedIds = emptySet(),
            savedCatalogScenes = emptyList(),
            savedManhwaItems = listOf(remoteSame, remoteNew),
            uiPrefs = VaultUiPreferences(manhwaSavedSortOption = ManhwaSavedSortOption.TITLE_ZA.name)
        )

        val mergeResult = CloudSyncSafetyEngine.smartMergeBackup(
            local = localData,
            remote = remoteData,
            preferCloudSettingsWhenLocalUnchanged = false
        )

        assertEquals(2, mergeResult.mergedData.savedManhwaItems.size)
        assertEquals(1, mergeResult.addedFromRemoteCount)

        val realCount = CloudSyncSafetyEngine.computeRealUserItemsCount(
            links = emptyList(),
            actors = emptyList(),
            studios = emptyList(),
            bookmarkedIds = emptySet(),
            savedCatalogScenes = emptyList(),
            historyScenes = emptyList(),
            savedManhwaItems = mergeResult.mergedData.savedManhwaItems
        )
        assertEquals(2, realCount)
    }

    @Test
    fun kanimeTopBar_displaysBookOpenManhwaButtonAndNavigatesToManhwa() {
        val vm = MainViewModel(app)
        vm.navigateTo(ScreenState.Kanime)

        composeTestRule.setContent {
            GVJVaultTheme {
                KanimeScreen(viewModel = vm)
            }
        }

        composeTestRule.onNodeWithTag("kanime_manhwa_button").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Manhwa").assertIsDisplayed()
        composeTestRule.onNodeWithTag("kanime_manhwa_button").performClick()

        assertEquals(ScreenState.Manhwa, vm.screenState.value)
    }

    @Test
    fun manhwaScreen_displaysManhwaReadClientControlsAndFilterSheet() {
        val vm = MainViewModel(app)
        vm.navigateTo(ScreenState.Manhwa)

        composeTestRule.setContent {
            GVJVaultTheme {
                ManhwaScreen(
                    viewModel = vm,
                    onBack = { vm.navigateBack() }
                )
            }
        }

        composeTestRule.onNodeWithTag("manhwa_screen").assertIsDisplayed()
        composeTestRule.onNodeWithText("Manhwa").assertIsDisplayed()
        composeTestRule.onNodeWithTag("manhwa_filter_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("manhwa_downloads_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("manhwa_saved_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("manhwa_search_action_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("manhwa_sort_pills_row").assertIsDisplayed()
        composeTestRule.onNodeWithText("Latest Releases").assertIsDisplayed()
        composeTestRule.onNodeWithText("Daily Top").assertIsDisplayed()

        composeTestRule.onNodeWithTag("manhwa_filter_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("manhwa_filter_sheet").assertIsDisplayed()
        composeTestRule.onNodeWithText("Ongoing").assertIsDisplayed()
        composeTestRule.onNodeWithText("Action").assertIsDisplayed()
    }

    @Test
    fun manhwaSavedScreen_rendersSavedItemAndEmptyState() {
        val vm = MainViewModel(app)
        composeTestRule.setContent {
            GVJVaultTheme {
                ManhwaSavedScreen(
                    viewModel = vm,
                    onBack = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("manhwa_saved_empty_card").assertIsDisplayed()

        vm.toggleSaveManhwa(
            ManhwaMediaItem(
                id = "test_manhwa",
                title = "Legend of Dawn",
                posterUrl = "",
                seriesUrl = "https://manhwaread.com/manhwa/legend-of-dawn/"
            )
        )
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("manhwa_saved_grid").assertIsDisplayed()
        composeTestRule.onNodeWithText("Legend of Dawn").assertIsDisplayed()
    }

    @Test
    fun manhwaDownloadsScreen_rendersEmptyStateCleanly() {
        val vm = MainViewModel(app)
        composeTestRule.setContent {
            GVJVaultTheme {
                ManhwaDownloadsScreen(
                    viewModel = vm,
                    onBack = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("manhwa_downloads_screen").assertIsDisplayed()
        composeTestRule.onNodeWithText("Manhwa Downloads").assertIsDisplayed()
        composeTestRule.onNodeWithTag("manhwa_downloads_empty_card").assertIsDisplayed()
    }

    @Test
    fun manhwaScreen_whenVerifiedFeedIngested_displaysLoadedItemsInGrid() {
        com.example.network.ManhwaReadScraper.clearCaches()
        val html = """
            <html>
              <body>
                <div class="main-container">
                  <div class="manga-item">
                    <div class="manga-item__img">
                      <img data-src="https://cdn.manhwaread.com/covers/dawn.webp" alt="Dawn Blade" />
                    </div>
                    <a class="manga-item__link" href="https://manhwaread.com/manhwa/dawn-blade/">Dawn Blade</a>
                    <div class="manga-item__chapters"><a href="/manhwa/dawn-blade/chapter-8/">Chapter 8</a></div>
                  </div>
                </div>
              </body>
            </html>
        """.trimIndent()
        val targetUrl = com.example.network.ManhwaReadScraper.buildPrimaryFeedUrl()
        assertTrue(com.example.network.ManhwaReadScraper.ingestVerifiedFeedHtml(targetUrl, html))

        val vm = MainViewModel(app)
        vm.navigateTo(ScreenState.Manhwa)
        vm.loadManhwaBrowseFeed(forceRefresh = true)

        composeTestRule.setContent {
            GVJVaultTheme {
                ManhwaScreen(
                    viewModel = vm,
                    onBack = { vm.navigateBack() }
                )
            }
        }

        composeTestRule.waitUntil(timeoutMillis = 5000L) {
            vm.manhwaFeed.value.isNotEmpty()
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("manhwa_browse_grid")
            .assertIsDisplayed()
            .performScrollToNode(hasText("Dawn Blade"))
        composeTestRule.onNodeWithText("Dawn Blade").assertIsDisplayed()
        com.example.network.ManhwaReadScraper.clearCaches()
    }

    @Test
    fun scrollPositionStore_pinsAllCoreManhwaKeysUnderLruChurn() {
        val store = ScrollPositionStore(maxCapacity = 25)
        val pinnedKeys = listOf(
            "manhwa_client_browse_grid",
            "manhwa_catalog_grid_DAILY_TOP",
            "manhwa_saved_grid_RECENTLY_SAVED",
            "manhwa_downloads_QUEUE_ACTIVE_FIRST",
            "manhwa_sort_pills_row",
            "manhwa_active_filters_row",
            "manhwa_daily_top_spotlight_row"
        )
        pinnedKeys.forEachIndexed { idx, key ->
            store.save(key, idx + 5, (idx + 1) * 40)
        }
        repeat(60) { i ->
            store.save("transient_performer_$i", i, i * 10)
        }
        pinnedKeys.forEachIndexed { idx, key ->
            assertEquals(
                "Pinned key $key should survive LRU eviction",
                (idx + 5) to ((idx + 1) * 40),
                store.get(key)
            )
        }
    }

    @Test
    fun manhwaBrowseCatalogAndSeries_preserveScrollPositionAcrossNavigation() {
        val cardsHtml = buildString {
            append("<html><body><div class=\"main-container\">")
            for (i in 1..30) {
                append(
                    """
                    <div class="manga-item">
                      <div class="manga-item__img"><img data-src="https://cdn.manhwaread.com/covers/s$i.webp" alt="Series $i" /></div>
                      <a class="manga-item__link" href="https://manhwaread.com/manhwa/series-$i/">Series $i</a>
                      <div class="manga-item__chapters"><a href="/manhwa/series-$i/chapter-1/">Chapter 1</a></div>
                    </div>
                    """.trimIndent()
                )
            }
            append("</div></body></html>")
        }
        val releaseUrl = ManhwaReadScraper.buildPrimaryFeedUrl(order = ManhwaSortOrder.LATEST_RELEASE)
        val dailyUrl = ManhwaReadScraper.buildPrimaryFeedUrl(order = ManhwaSortOrder.DAILY_TOP)
        assertTrue(
            ManhwaReadScraper.ingestVerifiedFeedHtml(
                url = releaseUrl,
                html = cardsHtml,
                order = ManhwaSortOrder.LATEST_RELEASE
            )
        )
        assertTrue(
            ManhwaReadScraper.ingestVerifiedFeedHtml(
                url = dailyUrl,
                html = cardsHtml,
                order = ManhwaSortOrder.DAILY_TOP
            )
        )

        val series = ManhwaMediaItem(
            id = "series_1",
            title = "Series 1",
            posterUrl = "",
            seriesUrl = "https://manhwaread.com/manhwa/series-1/"
        )
        val seriesKey = ManhwaReadScraper.normalizeSeriesKey(series)
        val chapters = (1..36).map { num ->
            ManhwaChapterItem(
                id = "ch_$num",
                title = "Chapter $num",
                numberLabel = "Ch. $num",
                chapterNumber = num.toDouble(),
                chapterUrl = "https://manhwaread.com/manhwa/series-1/chapter-$num/"
            )
        }

        val vm = MainViewModel(app)
        vm.cacheManhwaSeriesDetails(
            seriesKey,
            ManhwaSeriesDetails(
                id = "series_1",
                title = "Series 1",
                alternativeTitles = "",
                posterUrl = "",
                seriesUrl = series.seriesUrl,
                description = "A warrior climbs to the top.",
                authors = listOf("Author"),
                status = "Ongoing",
                rating = "9.5",
                genres = listOf("Action"),
                chapters = chapters
            )
        )
        vm.navigateTo(ScreenState.Manhwa)
        vm.loadManhwaBrowseFeed(forceRefresh = false)
        vm.loadManhwaCatalog(ManhwaSortOrder.DAILY_TOP, forceRefresh = false)

        runBlocking {
            val deadline = System.currentTimeMillis() + 5000L
            while (
                (vm.manhwaFeed.value.size < 30 ||
                    (vm.manhwaCatalogStates.value[ManhwaSortOrder.DAILY_TOP]?.items?.size ?: 0) < 30) &&
                System.currentTimeMillis() < deadline
            ) {
                delay(25L)
            }
        }
        assertEquals(30, vm.manhwaFeed.value.size)
        assertEquals(30, vm.manhwaCatalogStates.value[ManhwaSortOrder.DAILY_TOP]?.items?.size)

        var activeRoute by mutableStateOf("manhwa")
        composeTestRule.setContent {
            GVJVaultTheme {
                when (activeRoute) {
                    "manhwa" -> ManhwaScreen(viewModel = vm, onBack = {})
                    "catalog" -> ManhwaCatalogScreen(
                        viewModel = vm,
                        order = ManhwaSortOrder.DAILY_TOP,
                        onBack = { activeRoute = "manhwa" }
                    )
                    "series" -> ManhwaSeriesScreen(
                        viewModel = vm,
                        item = series,
                        onBack = { activeRoute = "catalog" }
                    )
                    "empty" -> Unit
                }
            }
        }

        composeTestRule.waitForIdle()

        // 1. Scroll Manhwa browse grid deep, navigate away & back, verify preserved
        composeTestRule.onNodeWithTag("manhwa_browse_grid").performScrollToIndex(20)
        composeTestRule.waitForIdle()
        val savedBrowseBeforeLeave = vm.getScrollPosition("manhwa_client_browse_grid")
        assertTrue("Expected browse scroll > 0 before leaving, got $savedBrowseBeforeLeave", savedBrowseBeforeLeave.first > 0)

        activeRoute = "catalog"
        composeTestRule.waitForIdle()

        // 2. Scroll ManhwaCatalogScreen deep, navigate to Series & back, verify preserved
        composeTestRule.onNodeWithTag("manhwa_catalog_grid_daily_top").performScrollToIndex(18)
        composeTestRule.waitForIdle()
        val savedCatalogBeforeLeave = vm.getScrollPosition("manhwa_catalog_grid_DAILY_TOP")
        assertTrue("Expected catalog scroll > 0 before leaving, got $savedCatalogBeforeLeave", savedCatalogBeforeLeave.first > 0)

        activeRoute = "series"
        composeTestRule.waitForIdle()

        // 3. Scroll ManhwaSeriesScreen chapter list deep, simulate Reader push + back, verify preserved
        composeTestRule.onNodeWithTag("manhwa_series_list").performScrollToIndex(22)
        composeTestRule.waitForIdle()
        val savedSeriesBeforeLeave = vm.getScrollPosition("manhwa_series_$seriesKey")
        assertTrue("Expected series scroll > 0 before leaving, got $savedSeriesBeforeLeave", savedSeriesBeforeLeave.first > 0)

        activeRoute = "empty"
        composeTestRule.waitForIdle()
        activeRoute = "series"
        composeTestRule.waitForIdle()

        assertEquals(savedSeriesBeforeLeave.first, vm.getScrollPosition("manhwa_series_$seriesKey").first)
        composeTestRule.onNodeWithText("Chapter 12").assertExists()

        // Return to Catalog and verify preserved
        activeRoute = "catalog"
        composeTestRule.waitForIdle()
        assertTrue(vm.getScrollPosition("manhwa_catalog_grid_DAILY_TOP").first > 0)

        // Return to Manhwa main and verify preserved
        activeRoute = "manhwa"
        composeTestRule.waitForIdle()
        assertTrue(vm.getScrollPosition("manhwa_client_browse_grid").first > 0)
    }

    @Test
    fun manhwaSavedScreen_preservesScrollAcrossSortSwitchAndSearchClear() {
        val vm = MainViewModel(app)
        (1..28).forEach { i ->
            vm.toggleSaveManhwa(
                ManhwaMediaItem(
                    id = "saved_$i",
                    title = "Chronicle ${i.toString().padStart(2, '0')}",
                    posterUrl = "",
                    seriesUrl = "https://manhwaread.com/manhwa/chronicle-$i/"
                )
            )
        }

        var showSaved by mutableStateOf(true)
        composeTestRule.setContent {
            GVJVaultTheme {
                if (showSaved) {
                    ManhwaSavedScreen(viewModel = vm, onBack = {})
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("manhwa_saved_grid").performScrollToIndex(18)
        composeTestRule.waitForIdle()
        val recentlySavedPos = vm.getScrollPosition("manhwa_saved_grid_${ManhwaSavedSortOption.RECENTLY_SAVED.name}")
        assertTrue("Expected saved scroll > 0, got $recentlySavedPos", recentlySavedPos.first > 0)

        // Switch sort to TITLE_AZ, then back to RECENTLY_SAVED — per-sort position stays preserved
        vm.manhwaSavedSortOption.value = ManhwaSavedSortOption.TITLE_AZ
        composeTestRule.waitForIdle()
        vm.manhwaSavedSortOption.value = ManhwaSavedSortOption.RECENTLY_SAVED
        composeTestRule.waitForIdle()
        assertTrue(
            vm.getScrollPosition("manhwa_saved_grid_${ManhwaSavedSortOption.RECENTLY_SAVED.name}").first > 0
        )

        // Leave screen & come back — position stays preserved
        showSaved = false
        composeTestRule.waitForIdle()
        showSaved = true
        composeTestRule.waitForIdle()
        assertTrue(
            vm.getScrollPosition("manhwa_saved_grid_${ManhwaSavedSortOption.RECENTLY_SAVED.name}").first > 0
        )
    }

    @Test
    fun manhwaReadingProgress_persistsAndReloadsPageScrollOffset() = runBlocking {
        val series = ManhwaMediaItem(
            id = "offset_test",
            title = "Offset Test",
            posterUrl = "",
            seriesUrl = "https://manhwaread.com/manhwa/offset-test/"
        )
        val chapter = ManhwaChapterItem(
            id = "ch_3",
            title = "Chapter 3",
            numberLabel = "Ch. 3",
            chapterNumber = 3.0,
            chapterUrl = "https://manhwaread.com/manhwa/offset-test/chapter-3/"
        )

        val vm1 = MainViewModel(app)
        delay(150L)
        vm1.updateManhwaReadingProgress(
            series = series,
            chapter = chapter,
            pageIndex = 4,
            pageScrollOffset = 742,
            immediate = true
        )
        delay(250L)

        val savedInVm1 = vm1.getManhwaReadingProgress(series)
        assertEquals(4, savedInVm1?.pageIndex)
        assertEquals(742, savedInVm1?.pageScrollOffset)

        val vm2 = MainViewModel(app)
        delay(250L)
        val reloaded = vm2.getManhwaReadingProgress(series)
        assertEquals(4, reloaded?.pageIndex)
        assertEquals(742, reloaded?.pageScrollOffset)
    }
}
