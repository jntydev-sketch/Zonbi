package com.example.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.example.network.OnlyhavenCreator
import com.example.network.OnlyhavenMediaItem
import com.example.network.OnlyhavenSavedPost
import com.example.network.OnlyhavenScraper
import com.example.network.PawchiveScraper
import com.example.ui.components.PawchiveVerticalPostPreview
import com.example.ui.screens.OnlyhavenScreen
import com.example.ui.theme.GVJVaultTheme
import com.example.util.CentralCacheRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OnlyhavenPawchiveAuditVerificationTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var app: Application
    private lateinit var viewModel: MainViewModel

    @Before
    fun setup() {
        app = ApplicationProvider.getApplicationContext()
        val config = Configuration.Builder()
            .setExecutor(SynchronousExecutor())
            .build()
        WorkManagerTestInitHelper.initializeTestWorkManager(app, config)
        app.getSharedPreferences("onlyhaven_saved_creators_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("onlyhaven_saved_posts_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("pawchive_saved_creators_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("pawchive_saved_posts_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        viewModel = MainViewModel(app)
    }

    @Test
    fun onlyhavenScraperJsonNullGuardPreventsLiteralNullStrings() {
        val json = JSONObject().apply {
            put("id", "post_null_test")
            put("captionText", JSONObject.NULL)
            put("published", "2026-03-01T12:00:00Z")
            put(
                "creator",
                JSONObject().apply {
                    put("id", "12345")
                    put("name", "clean_creator")
                    put("displayName", JSONObject.NULL)
                    put("service", "onlyfans")
                }
            )
            put(
                "attachments",
                JSONArray().apply {
                    put(
                        JSONObject().apply {
                            put("id", "att_null")
                            put("sha256", "abc123")
                            put("kind", "image")
                            put("mimeType", JSONObject.NULL)
                            put("originalFilename", JSONObject.NULL)
                        }
                    )
                }
            )
        }

        val parsed = OnlyhavenScraper.parseGlobalPostObject(json)
        assertNotNull(parsed)
        assertNull(parsed?.mediaItem?.postCaption)
        assertEquals("clean_creator", parsed?.creatorDisplayName)
        assertEquals("image/jpeg", parsed?.mediaItem?.mimeType)
        assertEquals("", parsed?.mediaItem?.originalFilename)
        assertTrue((parsed?.mediaItem?.publishedAt ?: 0L) > 0L)
    }

    @Test
    fun pawchiveScraperNullGuardThumbnailDetectionAndSafeFileCleanup() {
        val postJson = JSONObject().apply {
            put("id", "p_100")
            put("user", "u_200")
            put("service", "patreon")
            put("title", JSONObject.NULL)
            put("content", JSONObject.NULL)
            put("published", "2026-04-15T08:30:00")
            put(
                "file",
                JSONObject().apply {
                    put("name", JSONObject.NULL)
                    put("path", "/aa/bb/test_image.jpg")
                }
            )
        }

        val parsed = PawchiveScraper.parsePostEntry(postJson)
        assertNotNull(parsed)
        assertEquals("Untitled Post", parsed?.title)
        assertEquals("", parsed?.excerpt)
        assertTrue((parsed?.publishedAt ?: 0L) > 0L)

        assertTrue(PawchiveScraper.isThumbnailOnlyUrl("https://img.pawchive.pw/thumbnail/data/aa/bb/test.jpg"))
        assertFalse(PawchiveScraper.isThumbnailOnlyUrl("https://pawchive.pw/data/aa/bb/test.jpg"))

        val savedMediaDir = File(app.filesDir, "pawchive_saved_media").apply { mkdirs() }
        val insideFile = File(savedMediaDir, "temp_file.jpg").apply { writeText("img") }
        val outsideFile = File(app.filesDir, "important_user_file.txt").apply { writeText("keep") }

        val savedPost = OnlyhavenSavedPost(
            id = "patreon_p_100",
            mediaItem = OnlyhavenMediaItem(
                id = "m_1",
                sha256 = "s_1",
                kind = "image",
                mimeType = "image/jpeg",
                originalFilename = "temp_file.jpg",
                width = 100,
                height = 100,
                durationMs = null,
                thumbnailUrl = Uri.fromFile(insideFile).toString(),
                originalUrl = Uri.fromFile(insideFile).toString(),
                postAttachments = listOf(
                    OnlyhavenMediaItem(
                        id = "m_1",
                        sha256 = "s_1",
                        kind = "image",
                        mimeType = "image/jpeg",
                        originalFilename = "temp_file.jpg",
                        width = 100,
                        height = 100,
                        durationMs = null,
                        thumbnailUrl = Uri.fromFile(insideFile).toString(),
                        originalUrl = Uri.fromFile(insideFile).toString()
                    ),
                    OnlyhavenMediaItem(
                        id = "m_2",
                        sha256 = "s_2",
                        kind = "image",
                        mimeType = "image/jpeg",
                        originalFilename = "outside.txt",
                        width = 100,
                        height = 100,
                        durationMs = null,
                        thumbnailUrl = "",
                        originalUrl = "file://${savedMediaDir.absolutePath}/../important_user_file.txt"
                    )
                )
            ),
            creatorId = "u_200",
            creatorName = "artist",
            creatorService = "patreon"
        )

        PawchiveScraper.deletePersistedMediaForSavedPost(app, savedPost)
        assertFalse("File inside pawchive_saved_media must be deleted on unsave cleanup", insideFile.exists())
        assertTrue("Path traversal outside pawchive_saved_media must never be deleted", outsideFile.exists())
        outsideFile.delete()
    }

    @Test
    fun mainViewModelCreatorMediaCachePreservesPaginationAndTrimsOnMemoryPressure() {
        val creator = OnlyhavenCreator(
            id = "c_1",
            name = "alpha",
            displayName = "Alpha",
            service = "onlyfans",
            profileUrl = "https://cum.st/creators/onlyfans/c_1",
            avatarUrl = "",
            headerUrl = ""
        )
        val item = OnlyhavenMediaItem(
            id = "m_1",
            sha256 = "sha_1",
            kind = "image",
            mimeType = "image/jpeg",
            originalFilename = "1.jpg",
            width = 800,
            height = 1000,
            durationMs = null,
            thumbnailUrl = "https://img.cum.st/1.webp",
            originalUrl = "https://cdn.cum.st/media/1.jpg"
        )

        viewModel.putCachedOnlyhavenCreatorDetails(
            creatorKey = "onlyfans_c_1_recent_collages",
            creator = creator,
            mediaItems = listOf(item),
            currentPage = 3,
            canLoadMore = false
        )

        val cached = viewModel.getCachedOnlyhavenCreatorDetails("onlyfans_c_1_recent_collages")
        assertNotNull(cached)
        assertEquals(3, cached?.currentPage)
        assertFalse(cached?.canLoadMore ?: true)
        assertEquals(1, cached?.mediaItems?.size)

        viewModel.trimProfileScreenCaches(0f)
        assertNull(viewModel.getCachedOnlyhavenCreatorDetails("onlyfans_c_1_recent_collages"))

        CentralCacheRegistry.clearAll()
    }

    @Test
    fun pawchiveVerticalPreviewHandlesSaveAndBackSafely() {
        val creator = OnlyhavenCreator(
            id = "paw_creator_1",
            name = "paw_artist",
            displayName = "Paw Artist",
            service = "patreon",
            profileUrl = "https://pawchive.pw/creators/patreon/paw_creator_1",
            avatarUrl = "",
            headerUrl = ""
        )
        val attachment = OnlyhavenMediaItem(
            id = "att_1",
            sha256 = "paw_sha_1",
            kind = "image",
            mimeType = "image/jpeg",
            originalFilename = "art1.jpg",
            width = 1000,
            height = 1250,
            durationMs = null,
            thumbnailUrl = "https://img.pawchive.pw/thumbnail/data/aa/bb/art1.jpg",
            originalUrl = "https://pawchive.pw/data/aa/bb/art1.jpg",
            postCaption = "Studio update\nDetailed post description",
            postId = "paw_post_77",
            publishedAt = 1730000000000L
        )
        var dismissed = false

        composeTestRule.setContent {
            GVJVaultTheme {
                PawchiveVerticalPostPreview(
                    parentPost = attachment.copy(postAttachments = listOf(attachment)),
                    creator = creator,
                    initialIndex = 0,
                    onDismiss = { dismissed = true },
                    viewModel = viewModel
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("pawchive_vertical_preview_root").assertIsDisplayed()
        composeTestRule.onNodeWithText("Studio update").assertIsDisplayed()
        composeTestRule.onNodeWithTag("preview_save_button").performClick()
        composeTestRule.waitForIdle()
        assertTrue(viewModel.isPawchivePostSaved(attachment, creator.service))

        composeTestRule.onNodeWithTag("preview_back_button").performClick()
        composeTestRule.waitForIdle()
        assertTrue(dismissed)
    }

    @Test
    fun onlyhavenScreenScrollToTopEventClearsActiveSearchOrResetsCleanly() = runBlocking {
        viewModel.setOnlyhavenSearchQuery("luna")
        composeTestRule.setContent {
            GVJVaultTheme {
                OnlyhavenScreen(viewModel = viewModel)
            }
        }
        composeTestRule.waitForIdle()

        assertEquals("luna", viewModel.onlyhavenSearchQuery.value)
        viewModel.triggerScrollToTop("onlyhaven")
        composeTestRule.waitForIdle()
        assertEquals("", viewModel.onlyhavenSearchQuery.value)
    }

    @Test
    fun onlyhavenScrollToTopOnPostsTabClearsPostSearchAndPreservesCreatorSearch() = runBlocking {
        viewModel.setOnlyhavenSearchQuery("creator_q")
        viewModel.setOnlyhavenPostSearchQuery("post_q")
        viewModel.setOnlyhavenActiveTab(1)

        composeTestRule.setContent {
            GVJVaultTheme {
                OnlyhavenScreen(viewModel = viewModel)
            }
        }
        composeTestRule.waitForIdle()

        viewModel.triggerScrollToTop("onlyhaven")
        composeTestRule.waitForIdle()

        assertEquals("", viewModel.onlyhavenPostSearchQuery.value)
        assertEquals("creator_q", viewModel.onlyhavenSearchQuery.value)
    }

    @Test
    fun onlyhavenFilterChangesSetLoadingSynchronouslyAndResetPagination() {
        viewModel.setOnlyhavenSortMode(com.example.network.OnlyhavenSortMode.POST_COUNT)
        assertTrue(viewModel.isOnlyhavenLoading.value)
        assertEquals(1, viewModel.onlyhavenCurrentPage.value)
        assertTrue(viewModel.onlyhavenCanLoadMore.value)
        assertNull(viewModel.onlyhavenErrorMessage.value)

        viewModel.resetOnlyhavenCreatorsFilters()
        assertTrue(viewModel.isOnlyhavenLoading.value)
        assertEquals(com.example.network.OnlyhavenSortMode.POPULARITY, viewModel.onlyhavenSortMode.value)

        viewModel.setOnlyhavenPostMediaFilter(com.example.network.OnlyhavenPostMediaFilter.VIDEOS)
        assertTrue(viewModel.isOnlyhavenPostsLoading.value)
        assertEquals(1, viewModel.onlyhavenPostsCurrentPage.value)
        assertTrue(viewModel.onlyhavenPostsCanLoadMore.value)
        assertNull(viewModel.onlyhavenPostsErrorMessage.value)

        viewModel.resetOnlyhavenPostsFilters()
        assertTrue(viewModel.isOnlyhavenPostsLoading.value)
        assertEquals(com.example.network.OnlyhavenPostMediaFilter.ALL, viewModel.onlyhavenPostMediaFilter.value)
    }

    @Test
    fun onlyhavenAttachmentIndexResolvesTargetVideoInMultiAttachmentPost() {
        val img = OnlyhavenMediaItem(
            id = "att_0",
            sha256 = "sha_0",
            kind = "image",
            mimeType = "image/jpeg",
            originalFilename = "0.jpg",
            width = 100,
            height = 100,
            durationMs = null,
            thumbnailUrl = "https://img.cum.st/0.webp",
            originalUrl = "https://cdn.cum.st/0.jpg"
        )
        val vid = OnlyhavenMediaItem(
            id = "att_1",
            sha256 = "sha_1",
            kind = "video",
            mimeType = "video/mp4",
            originalFilename = "1.mp4",
            width = 100,
            height = 100,
            durationMs = 5000L,
            thumbnailUrl = "https://img.cum.st/1.webp",
            originalUrl = "https://cdn.cum.st/1.mp4"
        )
        val selected = vid.copy(postAttachments = listOf(img, vid))
        assertEquals(1, com.example.ui.screens.resolveOnlyhavenAttachmentIndex(selected))
        assertEquals(0, com.example.ui.screens.resolveOnlyhavenAttachmentIndex(img.copy(postAttachments = listOf(img, vid))))
        assertEquals(0, com.example.ui.screens.resolveOnlyhavenAttachmentIndex(null))
    }

    @Test
    fun onlyhavenServiceLabelsEmptyTitlesAndShortDatesFormatCleanly() {
        assertEquals("CandFans", com.example.ui.components.formatOnlyhavenServiceLabel("candfans"))
        assertEquals("OnlyFans", com.example.ui.components.formatOnlyhavenServiceLabel("ONLYFANS"))
        assertEquals("No posts found", com.example.ui.screens.creatorDetailsEmptyStateTitle(com.example.ui.screens.CreatorMediaTab.ALL))
        assertEquals("No images found", com.example.ui.screens.creatorDetailsEmptyStateTitle(com.example.ui.screens.CreatorMediaTab.IMAGES))
        assertEquals("No videos found", com.example.ui.screens.creatorDetailsEmptyStateTitle(com.example.ui.screens.CreatorMediaTab.VIDEOS))

        val formattedSeconds = com.example.ui.components.formatOnlyhavenShortDate(1730000000L)
        val formattedMillis = com.example.ui.components.formatOnlyhavenShortDate(1730000000000L)
        assertTrue(formattedSeconds.isNotEmpty())
        assertEquals(formattedMillis, formattedSeconds)
    }

    private fun assertNotEqualsLiteralNull(value: String) {
        assertFalse("Field must not coerce JSON null to literal 'null'", value.equals("null", ignoreCase = true))
    }
}
