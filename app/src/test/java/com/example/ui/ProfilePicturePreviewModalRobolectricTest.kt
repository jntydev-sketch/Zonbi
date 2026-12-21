package com.example.ui

import android.os.Build
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import com.example.ui.components.LocalProfilePreviewHost
import com.example.ui.components.ProfilePicturePreviewModal
import com.example.ui.components.ProfilePreviewAction
import com.example.ui.components.ProfilePreviewImage
import com.example.ui.components.ProfilePreviewOverlayHost
import com.example.ui.components.SafeScreenBackHandler
import com.example.ui.components.rememberProfilePreviewHostState
import com.example.ui.theme.GVJVaultTheme
import com.example.ui.theme.icons.AppIconRole
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.haze
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ProfilePicturePreviewModalRobolectricTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun inWindowHostConsumesBackSafelyEvenOnRapidDoubleBackAndAbsorbsCircleTap() {
        var showPreview by mutableStateOf(true)
        var underlyingScreenBackCount = 0
        var dispatcherOwner: androidx.activity.OnBackPressedDispatcherOwner? = null

        composeTestRule.setContent {
            dispatcherOwner = LocalOnBackPressedDispatcherOwner.current
            val hostState = rememberProfilePreviewHostState()
            val hazeState = androidx.compose.runtime.remember { HazeState() }
            GVJVaultTheme {
                CompositionLocalProvider(LocalProfilePreviewHost provides hostState) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .then(
                                    if (hostState.hasActiveEntries && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                        Modifier.haze(state = hazeState)
                                    } else {
                                        Modifier
                                    }
                                )
                        ) {
                            SafeScreenBackHandler {
                                underlyingScreenBackCount++
                            }
                            if (showPreview) {
                                ProfilePicturePreviewModal(
                                    displayName = "Test Performer",
                                    image = ProfilePreviewImage.Actor(rawUrl = ""),
                                    actions = emptyList(),
                                    onDismiss = { showPreview = false }
                                )
                            }
                        }
                        ProfilePreviewOverlayHost(
                            hostState = hostState,
                            blurHazeState = hazeState
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("profile_picture_preview_modal").assertIsDisplayed()
        composeTestRule.onNodeWithTag("profile_picture_preview_title").assertIsDisplayed()
        composeTestRule.onNodeWithTag("profile_picture_preview_image").assertIsDisplayed()

        // Tapping the expanded circle absorbs the tap without closing
        composeTestRule.onNodeWithTag("profile_picture_preview_image").performClick()
        composeTestRule.waitForIdle()
        assertTrue(showPreview)

        // Rapid double Back press during closing animation must NOT leak to underlying screen
        composeTestRule.runOnUiThread {
            dispatcherOwner?.onBackPressedDispatcher?.onBackPressed()
            dispatcherOwner?.onBackPressedDispatcher?.onBackPressed()
        }
        composeTestRule.waitForIdle()

        assertFalse(showPreview)
        assertEquals(0, underlyingScreenBackCount)
    }

    @Test
    fun actionFollowStaysOpenAndEditDismissesBeforeCallback() {
        var showPreview by mutableStateOf(true)
        var isFollowing by mutableStateOf(false)
        var editTriggeredCount = 0

        composeTestRule.setContent {
            val hostState = rememberProfilePreviewHostState()
            GVJVaultTheme {
                CompositionLocalProvider(LocalProfilePreviewHost provides hostState) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        if (showPreview) {
                            ProfilePicturePreviewModal(
                                displayName = "Test Actor",
                                image = ProfilePreviewImage.Actor(rawUrl = ""),
                                actions = listOf(
                                    ProfilePreviewAction(
                                        label = if (isFollowing) "Following" else "Follow",
                                        icon = AppIconRole.HEART,
                                        isActive = isFollowing,
                                        dismissOnClick = false,
                                        testTag = "test_follow_btn",
                                        onClick = { isFollowing = !isFollowing }
                                    ),
                                    ProfilePreviewAction(
                                        label = "Edit Photo",
                                        icon = AppIconRole.EDIT,
                                        dismissOnClick = true,
                                        testTag = "test_edit_btn",
                                        onClick = {
                                            assertFalse(showPreview)
                                            editTriggeredCount++
                                        }
                                    )
                                ),
                                onDismiss = { showPreview = false }
                            )
                        }
                        ProfilePreviewOverlayHost(hostState = hostState)
                    }
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("test_follow_btn").performClick()
        composeTestRule.waitForIdle()
        assertTrue(isFollowing)
        assertTrue(showPreview)
        composeTestRule.onNodeWithText("Following").assertIsDisplayed()

        composeTestRule.onNodeWithTag("test_edit_btn").performClick()
        composeTestRule.waitForIdle()
        assertFalse(showPreview)
        assertEquals(1, editTriggeredCount)
    }

    @Test
    fun verticalSwipeDownDismissesPreviewSmoothly() {
        var showPreview by mutableStateOf(true)

        composeTestRule.setContent {
            val hostState = rememberProfilePreviewHostState()
            GVJVaultTheme {
                CompositionLocalProvider(LocalProfilePreviewHost provides hostState) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        if (showPreview) {
                            ProfilePicturePreviewModal(
                                displayName = "Swipe Actor",
                                image = ProfilePreviewImage.Actor(rawUrl = ""),
                                actions = emptyList(),
                                onDismiss = { showPreview = false }
                            )
                        }
                        ProfilePreviewOverlayHost(hostState = hostState)
                    }
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("profile_picture_preview_modal").performTouchInput {
            swipeDown(startY = centerY, endY = bottom, durationMillis = 120)
        }
        composeTestRule.waitForIdle()

        assertFalse(showPreview)
    }

    @Test
    fun dialogFallbackOpensAndDismissesViaBackdropClick() {
        var showPreview by mutableStateOf(true)

        composeTestRule.setContent {
            GVJVaultTheme {
                if (showPreview) {
                    ProfilePicturePreviewModal(
                        displayName = "Dialog Fallback",
                        image = ProfilePreviewImage.StudioLogo(
                            logoUrl = "",
                            backgroundColor = androidx.compose.ui.graphics.Color.DarkGray,
                            fallbackInitials = "DF"
                        ),
                        actions = emptyList(),
                        onDismiss = { showPreview = false }
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("profile_picture_preview_modal").assertIsDisplayed()
        composeTestRule.onNodeWithTag("profile_picture_preview_modal").performTouchInput {
            click(Offset(12f, 12f))
        }
        composeTestRule.waitForIdle()

        assertFalse(showPreview)
    }
}
