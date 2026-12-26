package com.example.ui.screens.instagram

import android.app.Application
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.network.InstagramApiResult
import com.example.network.InstagramClient
import com.example.network.InstagramPost
import com.example.network.InstagramSession
import com.example.network.InstagramSessionStore
import com.example.network.InstagramStoryItem
import com.example.network.InstagramStoryReel
import com.example.network.InstagramUser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// Feed is the primary hub view; Saved opens from the header button.

enum class InstagramIssueKind {
    NONE,
    AUTH_REQUIRED,
    CHALLENGE_REQUIRED,
    RATE_LIMITED,
    ERROR
}

data class InstagramUiIssue(
    val kind: InstagramIssueKind = InstagramIssueKind.NONE,
    val message: String = "",
    val challengeUrl: String = ""
)

data class InstagramHubUiState(
    val session: InstagramSession = InstagramSession(),
    val feedPosts: List<InstagramPost> = emptyList(),
    val feedNextMaxId: String? = null,
    val feedMoreAvailable: Boolean = false,
    val isFeedLoading: Boolean = false,
    val isFeedLoadingMore: Boolean = false,
    val feedIssue: InstagramUiIssue = InstagramUiIssue(),
    val storyReels: List<InstagramStoryReel> = emptyList(),
    val isStoriesLoading: Boolean = false,
    val storiesError: String? = null,
    val savedPosts: List<InstagramPost> = emptyList(),
    val savedNextMaxId: String? = null,
    val savedMoreAvailable: Boolean = false,
    val isSavedLoading: Boolean = false,
    val isSavedLoadingMore: Boolean = false,
    val savedIssue: InstagramUiIssue = InstagramUiIssue(),
    val hasLoadedFeedOnce: Boolean = false,
    val hasLoadedSavedOnce: Boolean = false,
    val activeStoryReel: InstagramStoryReel? = null,
    val activeStoryItems: List<InstagramStoryItem> = emptyList(),
    val isLoadingStoryItems: Boolean = false,
    val storyError: String? = null,
    val togglingSaveIds: Set<String> = emptySet()
)

data class InstagramProfileUiState(
    val username: String = "",
    val user: InstagramUser? = null,
    val posts: List<InstagramPost> = emptyList(),
    val nextMaxId: String? = null,
    val moreAvailable: Boolean = false,
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val issue: InstagramUiIssue = InstagramUiIssue()
)

class InstagramViewModel(application: Application) : AndroidViewModel(application) {
    private val appContext = application.applicationContext

    private val _hubState = MutableStateFlow(
        InstagramHubUiState(session = InstagramSessionStore.load(appContext))
    )
    val hubState: StateFlow<InstagramHubUiState> = _hubState.asStateFlow()

    private val _profileStates = MutableStateFlow<Map<String, InstagramProfileUiState>>(emptyMap())
    val profileStates: StateFlow<Map<String, InstagramProfileUiState>> = _profileStates.asStateFlow()

    private val upgradedMediaIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    init {
        viewModelScope.launch {
            InstagramSessionStore.session.collect { latest ->
                _hubState.update { it.copy(session = latest) }
            }
        }
    }

    fun ensureInitialLoad() {
        val state = _hubState.value
        if (!state.session.isLoggedIn) return
        if (!state.hasLoadedFeedOnce && !state.isFeedLoading) {
            refreshFeedAndStories(force = false)
        }
    }

    fun ensureSavedLoaded() {
        val state = _hubState.value
        if (!state.session.isLoggedIn) return
        if (!state.hasLoadedSavedOnce && !state.isSavedLoading) {
            refreshSaved(force = false)
        }
    }

    fun onWebSessionCaptured(session: InstagramSession) {
        _hubState.update {
            it.copy(
                session = session,
                feedIssue = InstagramUiIssue(),
                savedIssue = InstagramUiIssue(),
                storiesError = null,
                hasLoadedFeedOnce = false,
                hasLoadedSavedOnce = false
            )
        }
        refreshFeedAndStories(force = true)
    }

    fun signOut() {
        InstagramSessionStore.clearSession(appContext)
        _hubState.value = InstagramHubUiState(session = InstagramSession())
        _profileStates.value = emptyMap()
        Toast.makeText(appContext, "Instagram session cleared", Toast.LENGTH_SHORT).show()
    }

    fun refreshFeedAndStories(force: Boolean = true) {
        val session = InstagramSessionStore.load(appContext)
        if (!session.isLoggedIn) {
            _hubState.update {
                it.copy(
                    feedIssue = InstagramUiIssue(InstagramIssueKind.AUTH_REQUIRED, "Sign in with Instagram Web to load your feed."),
                    isFeedLoading = false,
                    isStoriesLoading = false
                )
            }
            return
        }
        if (!force && _hubState.value.hasLoadedFeedOnce) return

        viewModelScope.launch {
            _hubState.update {
                it.copy(
                    isFeedLoading = true,
                    isStoriesLoading = true,
                    storiesError = null,
                    feedIssue = InstagramUiIssue()
                )
            }

            if (session.username.isBlank()) {
                val me = InstagramClient.fetchCurrentUser(session)
                if (me is InstagramApiResult.Success) {
                    InstagramSessionStore.updateAccountIdentity(
                        context = appContext,
                        username = me.data.username,
                        fullName = me.data.fullName,
                        profilePicUrl = me.data.profilePicUrl
                    )
                }
            }

            val latestAfterIdentity = InstagramSessionStore.load(appContext)
            when (val storiesRes = InstagramClient.fetchStoriesTray(latestAfterIdentity)) {
                is InstagramApiResult.Success -> {
                    _hubState.update {
                        it.copy(
                            storyReels = storiesRes.data,
                            isStoriesLoading = false,
                            storiesError = null
                        )
                    }
                }
                else -> {
                    val issue = mapIssue(storiesRes)
                    _hubState.update {
                        it.copy(
                            isStoriesLoading = false,
                            storiesError = issue.message
                        )
                    }
                }
            }

            val latestAfterStories = InstagramSessionStore.load(appContext)
            when (val feedRes = InstagramClient.fetchTimelineFeed(latestAfterStories, maxId = null)) {
                is InstagramApiResult.Success -> {
                    _hubState.update {
                        it.copy(
                            feedPosts = feedRes.data.items,
                            feedNextMaxId = feedRes.data.nextMaxId,
                            feedMoreAvailable = feedRes.data.moreAvailable,
                            isFeedLoading = false,
                            hasLoadedFeedOnce = true,
                            feedIssue = InstagramUiIssue()
                        )
                    }
                }
                else -> {
                    val issue = mapIssue(feedRes)
                    _hubState.update {
                        it.copy(
                            isFeedLoading = false,
                            hasLoadedFeedOnce = true,
                            feedIssue = issue
                        )
                    }
                }
            }
        }
    }

    fun refreshStoriesOnly() {
        val session = InstagramSessionStore.load(appContext)
        if (!session.isLoggedIn || _hubState.value.isStoriesLoading) return
        viewModelScope.launch {
            _hubState.update { it.copy(isStoriesLoading = true, storiesError = null) }
            when (val storiesRes = InstagramClient.fetchStoriesTray(session)) {
                is InstagramApiResult.Success -> {
                    _hubState.update {
                        it.copy(
                            storyReels = storiesRes.data,
                            isStoriesLoading = false,
                            storiesError = null
                        )
                    }
                }
                else -> {
                    val issue = mapIssue(storiesRes)
                    _hubState.update {
                        it.copy(
                            isStoriesLoading = false,
                            storiesError = issue.message
                        )
                    }
                }
            }
        }
    }

    fun loadMoreFeed() {
        val state = _hubState.value
        val activeSession = InstagramSessionStore.load(appContext)
        if (!activeSession.isLoggedIn || state.isFeedLoading || state.isFeedLoadingMore || !state.feedMoreAvailable) return
        val maxId = state.feedNextMaxId?.takeIf { it.isNotBlank() } ?: return
        viewModelScope.launch {
            _hubState.update { it.copy(isFeedLoadingMore = true, feedIssue = InstagramUiIssue()) }
            when (val res = InstagramClient.fetchTimelineFeed(activeSession, maxId = maxId)) {
                is InstagramApiResult.Success -> {
                    val returnedCursor = res.data.nextMaxId?.takeIf { it.isNotBlank() && it != maxId }
                    _hubState.update { current ->
                        current.copy(
                            feedPosts = (current.feedPosts + res.data.items).distinctBy { it.id },
                            feedNextMaxId = returnedCursor,
                            feedMoreAvailable = res.data.moreAvailable && returnedCursor != null,
                            isFeedLoadingMore = false,
                            feedIssue = InstagramUiIssue()
                        )
                    }
                }
                else -> {
                    _hubState.update { it.copy(isFeedLoadingMore = false, feedIssue = mapIssue(res)) }
                }
            }
        }
    }

    fun refreshSaved(force: Boolean = true) {
        val session = InstagramSessionStore.load(appContext)
        if (!session.isLoggedIn) {
            _hubState.update {
                it.copy(
                    savedIssue = InstagramUiIssue(InstagramIssueKind.AUTH_REQUIRED, "Sign in with Instagram Web to view saved posts."),
                    isSavedLoading = false
                )
            }
            return
        }
        if (!force && _hubState.value.hasLoadedSavedOnce) return

        viewModelScope.launch {
            _hubState.update { it.copy(isSavedLoading = true, savedIssue = InstagramUiIssue()) }
            when (val res = InstagramClient.fetchSavedPosts(session, maxId = null)) {
                is InstagramApiResult.Success -> {
                    _hubState.update {
                        it.copy(
                            savedPosts = res.data.items,
                            savedNextMaxId = res.data.nextMaxId,
                            savedMoreAvailable = res.data.moreAvailable,
                            isSavedLoading = false,
                            hasLoadedSavedOnce = true,
                            savedIssue = InstagramUiIssue()
                        )
                    }
                }
                else -> {
                    _hubState.update {
                        it.copy(
                            isSavedLoading = false,
                            hasLoadedSavedOnce = true,
                            savedIssue = mapIssue(res)
                        )
                    }
                }
            }
        }
    }

    fun loadMoreSaved() {
        val state = _hubState.value
        if (!state.session.isLoggedIn || state.isSavedLoading || state.isSavedLoadingMore || !state.savedMoreAvailable) return
        val maxId = state.savedNextMaxId ?: return
        viewModelScope.launch {
            _hubState.update { it.copy(isSavedLoadingMore = true) }
            when (val res = InstagramClient.fetchSavedPosts(state.session, maxId = maxId)) {
                is InstagramApiResult.Success -> {
                    _hubState.update { current ->
                        current.copy(
                            savedPosts = (current.savedPosts + res.data.items).distinctBy { it.id },
                            savedNextMaxId = res.data.nextMaxId,
                            savedMoreAvailable = res.data.moreAvailable,
                            isSavedLoadingMore = false
                        )
                    }
                }
                else -> {
                    _hubState.update { it.copy(isSavedLoadingMore = false, savedIssue = mapIssue(res)) }
                }
            }
        }
    }

    fun openStoryForUser(user: InstagramUser, existingReel: InstagramStoryReel? = null) {
        val session = InstagramSessionStore.load(appContext)
        if (!session.isLoggedIn) return
        val reel = existingReel ?: _hubState.value.storyReels.firstOrNull { it.user.id == user.id }
            ?: InstagramStoryReel(user = user)
        if (reel.items.isNotEmpty()) {
            _hubState.update {
                it.copy(
                    activeStoryReel = reel,
                    activeStoryItems = reel.items,
                    isLoadingStoryItems = false,
                    storyError = null
                )
            }
            return
        }
        _hubState.update {
            it.copy(
                activeStoryReel = reel,
                activeStoryItems = emptyList(),
                isLoadingStoryItems = true,
                storyError = null
            )
        }
        viewModelScope.launch {
            when (val res = InstagramClient.fetchStoryReelMedia(session, reel.user.id, reel.user.username)) {
                is InstagramApiResult.Success -> {
                    if (_hubState.value.activeStoryReel?.user?.id == reel.user.id) {
                        _hubState.update { state ->
                            val updatedTray = state.storyReels.map { r ->
                                if (r.user.id == reel.user.id) r.copy(items = res.data) else r
                            }
                            state.copy(
                                storyReels = updatedTray,
                                activeStoryItems = res.data,
                                isLoadingStoryItems = false,
                                storyError = if (res.data.isEmpty()) "No active stories available." else null
                            )
                        }
                    }
                }
                else -> {
                    if (_hubState.value.activeStoryReel?.user?.id == reel.user.id) {
                        val issue = mapIssue(res)
                        _hubState.update {
                            it.copy(
                                isLoadingStoryItems = false,
                                storyError = issue.message
                            )
                        }
                    }
                }
            }
        }
    }

    fun dismissStoryViewer() {
        _hubState.update {
            it.copy(
                activeStoryReel = null,
                activeStoryItems = emptyList(),
                isLoadingStoryItems = false,
                storyError = null
            )
        }
    }

    fun loadProfile(rawUsername: String, force: Boolean = false) {
        val key = rawUsername.trim().removePrefix("@").lowercase()
        if (key.isBlank()) {
            _profileStates.update { map ->
                map + ("" to InstagramProfileUiState(
                    username = "",
                    isLoading = false,
                    issue = InstagramUiIssue(InstagramIssueKind.ERROR, "Invalid Instagram username.")
                ))
            }
            return
        }
        val session = InstagramSessionStore.load(appContext)
        if (!session.isLoggedIn) {
            _profileStates.update { map ->
                map + (key to InstagramProfileUiState(
                    username = key,
                    issue = InstagramUiIssue(InstagramIssueKind.AUTH_REQUIRED, "Sign in with Instagram Web to view @$key.")
                ))
            }
            return
        }
        val existing = _profileStates.value[key]
        if (!force && existing != null && (existing.isLoading || existing.user != null)) return

        viewModelScope.launch {
            _profileStates.update { map ->
                val cur = map[key] ?: InstagramProfileUiState(username = key)
                map + (key to cur.copy(isLoading = true, issue = InstagramUiIssue()))
            }
            when (val res = InstagramClient.fetchUserProfile(session, key)) {
                is InstagramApiResult.Success -> {
                    val resolvedUser = res.data.user
                    if (resolvedUser.id == session.dsUserId && session.username.isBlank() && resolvedUser.username.isNotBlank()) {
                        InstagramSessionStore.updateAccountIdentity(
                            context = appContext,
                            username = resolvedUser.username,
                            fullName = resolvedUser.fullName,
                            profilePicUrl = resolvedUser.profilePicUrl
                        )
                    }
                    _profileStates.update { map ->
                        map + (key to InstagramProfileUiState(
                            username = resolvedUser.username.ifBlank { key },
                            user = resolvedUser,
                            posts = res.data.posts,
                            nextMaxId = res.data.nextMaxId,
                            moreAvailable = res.data.moreAvailable,
                            isLoading = false,
                            issue = InstagramUiIssue()
                        ))
                    }
                }
                else -> {
                    val issue = mapIssue(res)
                    _profileStates.update { map ->
                        val cur = map[key] ?: InstagramProfileUiState(username = key)
                        map + (key to cur.copy(isLoading = false, issue = issue))
                    }
                }
            }
        }
    }

    fun loadMoreProfilePosts(rawUsername: String) {
        val key = rawUsername.trim().removePrefix("@").lowercase()
        val state = _profileStates.value[key] ?: return
        val userId = state.user?.id?.takeIf { it.isNotBlank() } ?: return
        val maxId = state.nextMaxId?.takeIf { it.isNotBlank() } ?: return
        if (state.isLoading || state.isLoadingMore || !state.moreAvailable) return
        val session = InstagramSessionStore.load(appContext)
        if (!session.isLoggedIn) return

        viewModelScope.launch {
            _profileStates.update { map ->
                val cur = map[key] ?: return@update map
                map + (key to cur.copy(isLoadingMore = true, issue = InstagramUiIssue()))
            }
            when (val res = InstagramClient.fetchUserPosts(session, userId, maxId, state.user.username)) {
                is InstagramApiResult.Success -> {
                    val returnedCursor = res.data.nextMaxId?.takeIf { it.isNotBlank() && it != maxId }
                    _profileStates.update { map ->
                        val cur = map[key] ?: return@update map
                        map + (key to cur.copy(
                            posts = (cur.posts + res.data.items).distinctBy { it.id },
                            nextMaxId = returnedCursor,
                            moreAvailable = res.data.moreAvailable && returnedCursor != null,
                            isLoadingMore = false,
                            issue = InstagramUiIssue()
                        ))
                    }
                }
                else -> {
                    val issue = mapIssue(res)
                    _profileStates.update { map ->
                        val cur = map[key] ?: return@update map
                        map + (key to cur.copy(isLoadingMore = false, issue = issue))
                    }
                }
            }
        }
    }

    fun toggleBookmark(post: InstagramPost) {
        val session = InstagramSessionStore.load(appContext)
        if (!session.isLoggedIn) {
            Toast.makeText(appContext, "Sign in with Instagram first", Toast.LENGTH_SHORT).show()
            return
        }
        if (post.id in _hubState.value.togglingSaveIds) return
        val targetSaved = !post.hasSaved

        viewModelScope.launch {
            _hubState.update { it.copy(togglingSaveIds = it.togglingSaveIds + post.id) }
            when (val res = InstagramClient.toggleSavePost(session, post.id, targetSaved)) {
                is InstagramApiResult.Success -> {
                    val nowSaved = res.data
                    _hubState.update { state ->
                        val updatedFeed = state.feedPosts.map { p ->
                            if (p.id == post.id) p.copy(hasSaved = nowSaved) else p
                        }
                        val updatedSaved = if (nowSaved) {
                            (listOf(post.copy(hasSaved = true)) + state.savedPosts).distinctBy { it.id }
                        } else {
                            state.savedPosts.filterNot { it.id == post.id }
                        }
                        state.copy(
                            feedPosts = updatedFeed,
                            savedPosts = updatedSaved,
                            togglingSaveIds = state.togglingSaveIds - post.id
                        )
                    }
                    _profileStates.update { map ->
                        map.mapValues { (_, profile) ->
                            profile.copy(
                                posts = profile.posts.map { p ->
                                    if (p.id == post.id) p.copy(hasSaved = nowSaved) else p
                                }
                            )
                        }
                    }
                    Toast.makeText(
                        appContext,
                        if (nowSaved) "Saved to Instagram bookmarks" else "Removed from Instagram bookmarks",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                else -> {
                    val issue = mapIssue(res)
                    _hubState.update { it.copy(togglingSaveIds = it.togglingSaveIds - post.id) }
                    Toast.makeText(appContext, issue.message, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun upgradePostMediaIfNeeded(post: InstagramPost) {
        val needsUpgrade = post.mediaItems.any { it.isVideo && it.dashManifest.isBlank() }
        if (!needsUpgrade || !upgradedMediaIds.add(post.id)) return
        val session = InstagramSessionStore.load(appContext)
        if (!session.isLoggedIn) return

        viewModelScope.launch {
            val res = InstagramClient.fetchMediaInfo(session, post.id)
            if (res is InstagramApiResult.Success) {
                val upgraded = res.data.copy(hasSaved = post.hasSaved || res.data.hasSaved)
                _hubState.update { state ->
                    state.copy(
                        feedPosts = state.feedPosts.map { if (it.id == post.id) upgraded else it },
                        savedPosts = state.savedPosts.map { if (it.id == post.id) upgraded else it }
                    )
                }
                _profileStates.update { map ->
                    map.mapValues { (_, profile) ->
                        profile.copy(
                            posts = profile.posts.map { if (it.id == post.id) upgraded else it }
                        )
                    }
                }
            } else {
                upgradedMediaIds.remove(post.id)
            }
        }
    }

    private fun mapIssue(result: InstagramApiResult<*>): InstagramUiIssue {
        return when (result) {
            is InstagramApiResult.AuthRequired -> InstagramUiIssue(InstagramIssueKind.AUTH_REQUIRED, result.message)
            is InstagramApiResult.ChallengeRequired -> InstagramUiIssue(
                kind = InstagramIssueKind.CHALLENGE_REQUIRED,
                message = result.message,
                challengeUrl = result.challengeUrl
            )
            is InstagramApiResult.RateLimited -> InstagramUiIssue(InstagramIssueKind.RATE_LIMITED, result.message)
            is InstagramApiResult.Error -> InstagramUiIssue(InstagramIssueKind.ERROR, result.message)
            is InstagramApiResult.Success -> InstagramUiIssue()
        }
    }
}
