package com.example.network

import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.AppIconStyle
import com.example.ui.theme.icons.AppIcons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SavedAndPornhubEnhancementsTest {

    @Test
    fun `upgradeThumbnailToHighRes strips phncdn transform directives and upgrades low-res dimensions`() {
        val mediumTransformUrl =
            "https://ei.phncdn.com/videos/202405/12/452345671/original/(m=eaf8Ggaaaa)(mh=AbC123)12.jpg"
        assertEquals(
            "https://ei.phncdn.com/videos/202405/12/452345671/original/12.jpg",
            PornhubScraper.upgradeThumbnailToHighRes(mediumTransformUrl)
        )

        val smallDimUrl =
            "https://di.phncdn.com/videos/202301/10/123456/240x180/12.jpg"
        assertEquals(
            "https://di.phncdn.com/videos/202301/10/123456/original/12.jpg",
            PornhubScraper.upgradeThumbnailToHighRes(smallDimUrl)
        )

        val protocolRelativeUrl =
            "//ci.phncdn.com/videos/202401/01/999/medium/(m=eGc8Ggaaaa)original_999.jpg"
        assertEquals(
            "https://ci.phncdn.com/videos/202401/01/999/original/original_999.jpg",
            PornhubScraper.upgradeThumbnailToHighRes(protocolRelativeUrl)
        )

        val unrelatedCdnUrl = "https://stashdb.org/images/abc-123"
        assertEquals(unrelatedCdnUrl, PornhubScraper.upgradeThumbnailToHighRes(unrelatedCdnUrl))
    }

    @Test
    fun `catalogue-native avatar predicates isolate Pornhub and xHamster scenes only`() {
        val phScene = StashScene(
            id = "ph_65a1b2c3",
            title = "Pornhub Scene",
            studioId = "pornhub",
            studioName = "PornHub"
        )
        val xhScene = StashScene(
            id = "xh_998877",
            title = "xHamster Scene",
            studioId = "xhamster",
            studioName = "xHamster"
        )
        val stashScene = StashScene(
            id = "88a12345-bbbb-cccc-dddd-1234567890ab",
            title = "StashDB Scene",
            studioId = "studio-1",
            studioName = "Brazzers"
        )
        val javScene = StashScene(
            id = "jav-123",
            title = "SSIS-100",
            studioName = "S1",
            isJavStash = true
        )

        assertTrue(isPornhubCatalogScene(phScene))
        assertFalse(isXhamsterCatalogScene(phScene))
        assertTrue(isPornhubOrXhamsterCatalogScene(phScene))

        assertTrue(isXhamsterCatalogScene(xhScene))
        assertFalse(isPornhubCatalogScene(xhScene))
        assertTrue(isPornhubOrXhamsterCatalogScene(xhScene))

        assertFalse(isPornhubOrXhamsterCatalogScene(stashScene))
        assertFalse(isPornhubOrXhamsterCatalogScene(javScene))

        assertTrue(isStashDbOrJavStashAvatarUrl("https://stashdb.org/images/perf-1"))
        assertTrue(isStashDbOrJavStashAvatarUrl("https://javstash.org/images/perf-2"))
        assertFalse(isStashDbOrJavStashAvatarUrl("https://ei.phncdn.com/pics/users/avatar.jpg"))
        assertFalse(isStashDbOrJavStashAvatarUrl("https://ic-nss.xhcdn.com/a/avatar.jpg"))
    }

    @Test
    fun `multi select icon role resolves cleanly across all Iconsax styles`() {
        assertNotNull(AppIcons.resolve(AppIconRole.MULTI_SELECT, AppIconStyle.OUTLINE, isActive = false))
        assertNotNull(AppIcons.resolve(AppIconRole.MULTI_SELECT, AppIconStyle.BROKEN, isActive = false))
        assertNotNull(AppIcons.resolve(AppIconRole.MULTI_SELECT, AppIconStyle.SOLID, isActive = true))
    }

    @Test
    fun `extractBestSrcSetUrl picks highest resolution descriptor candidate`() {
        val rawSrcSet = "https://ei.phncdn.com/thumb_320.jpg 320w, https://ei.phncdn.com/thumb_1280.jpg 1280w, https://ei.phncdn.com/thumb_640.jpg 640w"
        assertEquals(
            "https://ei.phncdn.com/thumb_1280.jpg",
            PornhubScraper.extractBestSrcSetUrl(rawSrcSet)
        )

        val dprSrcSet = "https://ei.phncdn.com/thumb_1x.jpg 1x, https://ei.phncdn.com/thumb_2x.jpg 2x"
        assertEquals(
            "https://ei.phncdn.com/thumb_2x.jpg",
            PornhubScraper.extractBestSrcSetUrl(dprSrcSet)
        )
    }

    @Test
    fun `PornhubHdCoverState resolves HD cover across id and url representations`() {
        val hdUrl = "https://ei.phncdn.com/videos/202501/01/12345/original/(m=eK9abcd)(mh=XYZ)0.jpg"
        val state = com.example.ui.screens.PornhubHdCoverState(
            hdCoversByViewKey = mapOf("ph65a1b2c3d4e5" to hdUrl)
        )

        val byIdScene = StashScene(
            id = "ph_ph65a1b2c3d4e5",
            title = "Test",
            studioId = "pornhub"
        )
        val byUrlScene = StashScene(
            id = "custom_1",
            title = "Test 2",
            studioId = "pornhub",
            sceneUrls = listOf(StashSceneLink(url = "https://www.pornhub.com/view_video.php?viewkey=ph65a1b2c3d4e5", type = "PornHub"))
        )

        assertEquals(hdUrl, state.resolveHdCover(byIdScene))
        assertEquals(hdUrl, state.resolveHdCover(byUrlScene))
    }
}
