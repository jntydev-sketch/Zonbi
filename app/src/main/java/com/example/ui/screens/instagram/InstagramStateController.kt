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
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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
    val feedLoadedAtMs: Long = 0L,
    val storiesLoadedAtMs: Long = 0L,
    val savedLoadedAtMs: Long = 0L,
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
    val postsError: String? = null,
    val reels: List<InstagramPost> = emptyList(),
    val reelsNextMaxId: String? = null,
    val reelsMoreAvailable: Boolean = false,
    val isReelsLoading: Boolean = false,
    val isReelsLoadingMore: Boolean = false,
    val hasLoadedReelsOnce: Boolean = false,
    val reelsError: String? = null,
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val loadedAtMs: Long = 0L,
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
    private val upgradedStoryIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    private var feedRefreshJob: Job? = null
    private var feedLoadMoreJob: Job? = null
    private var feedGeneration: Long = 0L

    private var savedRefreshJob: Job? = null
    private var savedLoadMoreJob: Job? = null
    private var savedGeneration: Long = 0L

    private var storyLoadJob: Job? = null
    private val profileLoadJobs = mutableMapOf<String, Job>()
    private val profileLoadMoreJobs = mutableMapOf<String, Job>()
    private val profileReelsJobs = mutableMapOf<String, Job>()
    private val profileOrder = ArrayDeque<String>()

    companion object {
        private const val MAX_CACHED_PROFILES = 15
        private const val CACHE_TTL_MS = InstagramSessionStore.CACHE_TTL_MS
    }

    init {
        evictExpiredCacheIfNeeded()
        viewModelScope.launch {
            InstagramSessionStore.session.collect { latest ->
                _hubState.update { it.copy(session = latest) }
            }
        }
    }

    private fun evictExpiredCacheIfNeeded(nowMs: Long = System.currentTimeMillis()): Boolean {
        val state = _hubState.value
        val persistedExpired = InstagramSessionStore.isCacheExpired(appContext, nowMs)
        val hasCachedData = state.feedPosts.isNotEmpty() ||
            state.savedPosts.isNotEmpty() ||
            state.storyReels.isNotEmpty() ||
            _profileStates.value.isNotEmpty()
        val anySliceExpired = (state.feedLoadedAtMs > 0L && nowMs - state.feedLoadedAtMs >= CACHE_TTL_MS) ||
            (state.savedLoadedAtMs > 0L && nowMs - state.savedLoadedAtMs >= CACHE_TTL_MS) ||
            (state.storiesLoadedAtMs > 0L && nowMs - state.storiesLoadedAtMs >= CACHE_TTL_MS)

        if (persistedExpired || anySliceExpired) {
            InstagramClient.clearCache(nowMs)
            upgradedMediaIds.clear()
            upgradedStoryIds.clear()
            if (hasCachedData || persistedExpired) {
                _profileStates.value = emptyMap()
                profileOrder.clear()
                _hubState.update {
                    it.copy(
                        feedPosts = emptyList(),
                        feedNextMaxId = null,
                        feedMoreAvailable = false,
                        hasLoadedFeedOnce = false,
                        feedLoadedAtMs = 0L,
                        storyReels = emptyList(),
                        storiesLoadedAtMs = 0L,
                        savedPosts = emptyList(),
                        savedNextMaxId = null,
                        savedMoreAvailable = false,
                        hasLoadedSavedOnce = false,
                        savedLoadedAtMs = 0L
                    )
                }
                InstagramSessionStore.clearCacheTimestamp(appContext)
            }
            return true
        }
        InstagramClient.evictExpiredCacheIfNeeded(nowMs)
        return false
    }

    fun ensureInitialLoad() {
        evictExpiredCacheIfNeeded()
        val state = _hubState.value
        if (!state.session.isLoggedIn) return
        if (!state.hasLoadedFeedOnce && !state.isFeedLoading) {
            refreshFeedAndStories(force = false)
        }
    }

    fun ensureSavedLoaded() {
        evictExpiredCacheIfNeeded()
        val state = _hubState.value
        if (!state.session.isLoggedIn) return
        if (!state.hasLoadedSavedOnce && !state.isSavedLoading) {
            refreshSaved(force = false)
        }
    }

    fun onWebSessionCaptured(session: InstagramSession, refreshFeed: Boolean = true) {
        val previousUserId = _hubState.value.session.dsUserId
        val switchedAccount = previousUserId.isNotBlank() && previousUserId != session.dsUserId
        if (switchedAccount) {
            cancelAllJobs()
            InstagramClient.clearCache()
            upgradedMediaIds.clear()
            upgradedStoryIds.clear()
            _profileStates.value = emptyMap()
            profileOrder.clear()
            _hubState.value = InstagramHubUiState(session = session)
        } else {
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
        }
        if (refreshFeed) {
            refreshFeedAndStories(force = true)
        }
    }

    fun signOut() {
        cancelAllJobs()
        InstagramClient.clearCache()
        upgradedMediaIds.clear()
        upgradedStoryIds.clear()
        InstagramSessionStore.clearSession(appContext)
        _hubState.value = InstagramHubUiState(session = InstagramSession())
        _profileStates.value = emptyMap()
        profileOrder.clear()
        Toast.makeText(appContext, "Instagram session cleared", Toast.LENGTH_SHORT).show()
    }

    private fun cancelAllJobs() {
        feedRefreshJob?.cancel()
        feedLoadMoreJob?.cancel()
        savedRefreshJob?.cancel()
        savedLoadMoreJob?.cancel()
        storyLoadJob?.cancel()
        profileLoadJobs.values.forEach { it.cancel() }
        profileLoadMoreJobs.values.forEach { it.cancel() }
        profileReelsJobs.values.forEach { it.cancel() }
        profileLoadJobs.clear()
        profileLoadMoreJobs.clear()
        profileReelsJobs.clear()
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

        feedLoadMoreJob?.cancel()
        feedRefreshJob?.cancel()
        val gen = ++feedGeneration

        feedRefreshJob = viewModelScope.launch {
            _hubState.update {
                it.copy(
                    isFeedLoading = true,
                    isFeedLoadingMore = false,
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

            val latestSession = InstagramSessionStore.load(appContext)
            if (gen != feedGeneration || latestSession.sessionId != session.sessionId) return@launch

            // Fetch Stories and Feed concurrently so slow Stories never stall the Feed.
            coroutineScope {
                val storiesDeferred = async { InstagramClient.fetchStoriesTray(latestSession) }
                val feedDeferred = async { InstagramClient.fetchTimelineFeed(latestSession, maxId = null) }

                val storiesRes = storiesDeferred.await()
                if (gen == feedGeneration) {
                    when (storiesRes) {
                        is InstagramApiResult.Success -> {
                            val now = System.currentTimeMillis()
                            InstagramSessionStore.markCacheFresh(appContext, now)
                            _hubState.update {
                                it.copy(
                                    storyReels = storiesRes.data,
                                    isStoriesLoading = false,
                                    storiesError = null,
                                    storiesLoadedAtMs = now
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

                val feedRes = feedDeferred.await()
                if (gen == feedGeneration) {
                    val bridgedStories = InstagramClient.getCachedBridgeStories(latestSession.dsUserId)
                    when (feedRes) {
                        is InstagramApiResult.Success -> {
                            val incoming = feedRes.data.items
                            val now = System.currentTimeMillis()
                            InstagramSessionStore.markCacheFresh(appContext, now)
                            var keptExisting = false
                            _hubState.update { current ->
                                val adoptStories = bridgedStories != null && current.storyReels.isEmpty()
                                val base = if (incoming.isEmpty() && current.feedPosts.isNotEmpty()) {
                                    keptExisting = true
                                    current.copy(
                                        isFeedLoading = false,
                                        hasLoadedFeedOnce = true,
                                        feedLoadedAtMs = now,
                                        feedIssue = InstagramUiIssue()
                                    )
                                } else {
                                    current.copy(
                                        feedPosts = incoming,
                                        feedNextMaxId = feedRes.data.nextMaxId,
                                        feedMoreAvailable = feedRes.data.moreAvailable,
                                        isFeedLoading = false,
                                        hasLoadedFeedOnce = true,
                                        feedLoadedAtMs = now,
                                        feedIssue = InstagramUiIssue()
                                    )
                                }
                                if (adoptStories && bridgedStories != null) {
                                    base.copy(
                                        storyReels = bridgedStories,
                                        isStoriesLoading = false,
                                        storiesError = null,
                                        storiesLoadedAtMs = now
                                    )
                                } else base
                            }
                            if (keptExisting) {
                                Toast.makeText(
                                    appContext,
                                    "Instagram returned no new posts right now.",
                                    Toast.LENGTH_SHORT
                                ).show()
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
        val gen = feedGeneration
        feedLoadMoreJob?.cancel()
        val existingIds = state.feedPosts.mapTo(HashSet()) { it.id }
        feedLoadMoreJob = viewModelScope.launch {
            _hubState.update { it.copy(isFeedLoadingMore = true, feedIssue = InstagramUiIssue()) }
            when (val res = InstagramClient.fetchTimelineFeed(activeSession, maxId = maxId, existingIds = existingIds)) {
                is InstagramApiResult.Success -> {
                    if (gen != feedGeneration) return@launch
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
                    if (gen != feedGeneration) return@launch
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

        savedLoadMoreJob?.cancel()
        savedRefreshJob?.cancel()
        val gen = ++savedGeneration

        savedRefreshJob = viewModelScope.launch {
            _hubState.update {
                it.copy(
                    isSavedLoading = true,
                    isSavedLoadingMore = false,
                    savedIssue = InstagramUiIssue()
                )
            }
            when (val res = InstagramClient.fetchSavedPosts(session, maxId = null)) {
                is InstagramApiResult.Success -> {
                    if (gen != savedGeneration) return@launch
                    val now = System.currentTimeMillis()
                    InstagramSessionStore.markCacheFresh(appContext, now)
                    _hubState.update {
                        it.copy(
                            savedPosts = res.data.items,
                            savedNextMaxId = res.data.nextMaxId,
                            savedMoreAvailable = res.data.moreAvailable,
                            isSavedLoading = false,
                            hasLoadedSavedOnce = true,
                            savedLoadedAtMs = now,
                            savedIssue = InstagramUiIssue()
                        )
                    }
                }
                else -> {
                    if (gen != savedGeneration) return@launch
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
        val activeSession = InstagramSessionStore.load(appContext)
        if (!activeSession.isLoggedIn || state.isSavedLoading || state.isSavedLoadingMore || !state.savedMoreAvailable) return
        val maxId = state.savedNextMaxId?.takeIf { it.isNotBlank() } ?: return
        val gen = savedGeneration
        savedLoadMoreJob?.cancel()
        savedLoadMoreJob = viewModelScope.launch {
            _hubState.update { it.copy(isSavedLoadingMore = true, savedIssue = InstagramUiIssue()) }
            when (val res = InstagramClient.fetchSavedPosts(activeSession, maxId = maxId)) {
                is InstagramApiResult.Success -> {
                    if (gen != savedGeneration) return@launch
                    val returnedCursor = res.data.nextMaxId?.takeIf { it.isNotBlank() && it != maxId }
                    _hubState.update { current ->
                        current.copy(
                            savedPosts = (current.savedPosts + res.data.items).distinctBy { it.id },
                            savedNextMaxId = returnedCursor,
                            savedMoreAvailable = res.data.moreAvailable && returnedCursor != null,
                            isSavedLoadingMore = false,
                            savedIssue = InstagramUiIssue()
                        )
                    }
                }
                else -> {
                    if (gen != savedGeneration) return@launch
                    _hubState.update { it.copy(isSavedLoadingMore = false, savedIssue = mapIssue(res)) }
                }
            }
        }
    }

    fun openStoryForUser(user: InstagramUser, existingReel: InstagramStoryReel? = null, forceRefresh: Boolean = false) {
        val session = InstagramSessionStore.load(appContext)
        if (!session.isLoggedIn) return
        val reel = existingReel ?: _hubState.value.storyReels.firstOrNull { it.user.id == user.id }
            ?: InstagramStoryReel(user = user)
        if (!forceRefresh && reel.items.isNotEmpty()) {
            _hubState.update {
                it.copy(
                    activeStoryReel = reel,
                    activeStoryItems = reel.items,
                    isLoadingStoryItems = false,
                    storyError = null
                )
            }
            markStoryReelSeen(reel.user.id)
            return
        }
        storyLoadJob?.cancel()
        _hubState.update {
            it.copy(
                activeStoryReel = reel,
                activeStoryItems = emptyList(),
                isLoadingStoryItems = true,
                storyError = null
            )
        }
        storyLoadJob = viewModelScope.launch {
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
                        if (res.data.isNotEmpty()) {
                            markStoryReelSeen(reel.user.id)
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

    fun retryActiveStory() {
        val reel = _hubState.value.activeStoryReel ?: return
        openStoryForUser(reel.user, reel.copy(items = emptyList()), forceRefresh = true)
    }

    fun openNextStoryReel(): Boolean {
        val state = _hubState.value
        val activeId = state.activeStoryReel?.user?.id ?: return false
        val idx = state.storyReels.indexOfFirst { it.user.id == activeId }
        if (idx < 0 || idx + 1 >= state.storyReels.size) {
            dismissStoryViewer()
            return false
        }
        val next = state.storyReels[idx + 1]
        openStoryForUser(next.user, next)
        return true
    }

    fun markStoryReelSeen(userId: String) {
        _hubState.update { state ->
            val updated = state.storyReels.map { reel ->
                if (reel.user.id == userId && reel.latestReelMedia > reel.seen) {
                    reel.copy(seen = reel.latestReelMedia)
                } else {
                    reel
                }
            }
            val updatedActive = state.activeStoryReel?.let { active ->
                if (active.user.id == userId && active.latestReelMedia > active.seen) {
                    active.copy(seen = active.latestReelMedia)
                } else active
            }
            state.copy(storyReels = updated, activeStoryReel = updatedActive)
        }
    }

    fun upgradeStoryMediaIfNeeded(reelUserId: String, item: InstagramStoryItem) {
        if (!item.isVideo || item.dashManifest.isNotBlank() || item.id.isBlank()) return
        if (!upgradedStoryIds.add(item.id)) return
        val session = InstagramSessionStore.load(appContext)
        if (!session.isLoggedIn) return

        viewModelScope.launch {
            val res = InstagramClient.fetchMediaInfo(session, item.id)
            if (res is InstagramApiResult.Success) {
                val upgradedMedia = res.data.mediaItems.firstOrNull { it.isVideo }
                val newDash = upgradedMedia?.dashManifest.orEmpty()
                val newVideo = upgradedMedia?.videoUrl.orEmpty()
                if (newDash.isNotBlank() || newVideo.isNotBlank()) {
                    _hubState.update { state ->
                        val updatedItems = if (state.activeStoryReel?.user?.id == reelUserId) {
                            state.activeStoryItems.map { s ->
                                if (s.id == item.id) {
                                    s.copy(
                                        dashManifest = newDash.ifBlank { s.dashManifest },
                                        videoUrl = newVideo.ifBlank { s.videoUrl }
                                    )
                                } else s
                            }
                        } else state.activeStoryItems
                        val updatedTray = state.storyReels.map { r ->
                            if (r.user.id == reelUserId) {
                                r.copy(
                                    items = r.items.map { s ->
                                        if (s.id == item.id) {
                                            s.copy(
                                                dashManifest = newDash.ifBlank { s.dashManifest },
                                                videoUrl = newVideo.ifBlank { s.videoUrl }
                                            )
                                        } else s
                                    }
                                )
                            } else r
                        }
                        state.copy(activeStoryItems = updatedItems, storyReels = updatedTray)
                    }
                }
            } else {
                upgradedStoryIds.remove(item.id)
            }
        }
    }

    fun dismissStoryViewer() {
        storyLoadJob?.cancel()
        _hubState.update {
            it.copy(
                activeStoryReel = null,
                activeStoryItems = emptyList(),
                isLoadingStoryItems = false,
                storyError = null
            )
        }
    }

    private fun canonicalProfileKey(rawUsername: String, session: InstagramSession): String {
        val cleaned = rawUsername.trim().removePrefix("@").lowercase()
        if (cleaned.isBlank()) return ""
        return if (cleaned == "me" || (session.dsUserId.isNotBlank() && cleaned == session.dsUserId)) {
            session.username.lowercase().ifBlank { cleaned }
        } else {
            cleaned
        }
    }

    private fun putProfileState(key: String, value: InstagramProfileUiState) {
        profileOrder.remove(key)
        profileOrder.addLast(key)
        val keysToEvict = mutableListOf<String>()
        while (profileOrder.size > MAX_CACHED_PROFILES) {
            val evicted = profileOrder.removeFirst()
            if (evicted != key) {
                keysToEvict.add(evicted)
            }
        }
        _profileStates.update { map ->
            val mutable = map.toMutableMap()
            keysToEvict.forEach { mutable.remove(it) }
            mutable[key] = value
            mutable
        }
    }

    fun resolveProfileStateKey(rawUsername: String): String {
        val session = InstagramSessionStore.load(appContext)
        return canonicalProfileKey(rawUsername, session)
    }

    fun loadProfile(rawUsername: String, force: Boolean = false) {
        val session = InstagramSessionStore.load(appContext)
        val rawKey = rawUsername.trim().removePrefix("@").lowercase()
        val key = canonicalProfileKey(rawUsername, session)
        if (rawKey.isBlank()) {
            putProfileState(
                "",
                InstagramProfileUiState(
                    username = "",
                    isLoading = false,
                    issue = InstagramUiIssue(InstagramIssueKind.ERROR, "Invalid Instagram username.")
                )
            )
            return
        }
        if (!session.isLoggedIn) {
            putProfileState(
                key,
                InstagramProfileUiState(
                    username = key,
                    issue = InstagramUiIssue(InstagramIssueKind.AUTH_REQUIRED, "Sign in with Instagram Web to view @$key.")
                )
            )
            return
        }
        evictExpiredCacheIfNeeded()
        val existing = _profileStates.value[key]
        val existingExpired = existing != null && existing.loadedAtMs > 0L &&
            (System.currentTimeMillis() - existing.loadedAtMs >= CACHE_TTL_MS)
        if (!force && existing != null && !existingExpired && (existing.isLoading || existing.user != null)) return

        profileLoadMoreJobs[key]?.cancel()
        profileLoadJobs[key]?.cancel()
        profileLoadJobs[key] = viewModelScope.launch {
            val cur = _profileStates.value[key] ?: InstagramProfileUiState(username = key)
            putProfileState(key, cur.copy(isLoading = true, isLoadingMore = false, issue = InstagramUiIssue()))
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
                    val prev = _profileStates.value[key]
                    val now = System.currentTimeMillis()
                    InstagramSessionStore.markCacheFresh(appContext, now)
                    putProfileState(
                        key,
                        InstagramProfileUiState(
                            username = resolvedUser.username.ifBlank { key },
                            user = resolvedUser,
                            posts = res.data.posts,
                            nextMaxId = res.data.nextMaxId,
                            moreAvailable = res.data.moreAvailable,
                            postsError = res.data.postsError,
                            reels = if (force) emptyList() else prev?.reels.orEmpty(),
                            reelsNextMaxId = if (force) null else prev?.reelsNextMaxId,
                            reelsMoreAvailable = if (force) false else (prev?.reelsMoreAvailable == true),
                            hasLoadedReelsOnce = if (force) false else (prev?.hasLoadedReelsOnce == true),
                            isLoading = false,
                            loadedAtMs = now,
                            issue = InstagramUiIssue()
                        )
                    )
                }
                else -> {
                    val issue = mapIssue(res)
                    val curState = _profileStates.value[key] ?: InstagramProfileUiState(username = key)
                    putProfileState(key, curState.copy(isLoading = false, issue = issue))
                }
            }
        }
    }

    fun loadMoreProfilePosts(rawUsername: String) {
        val session = InstagramSessionStore.load(appContext)
        val key = canonicalProfileKey(rawUsername, session)
        val state = _profileStates.value[key] ?: return
        val userId = state.user?.id?.takeIf { it.isNotBlank() } ?: return
        val maxId = state.nextMaxId?.takeIf { it.isNotBlank() } ?: return
        if (state.isLoading || state.isLoadingMore || !state.moreAvailable || !session.isLoggedIn) return

        profileLoadMoreJobs[key]?.cancel()
        val existingIds = state.posts.mapTo(HashSet()) { it.id }
        profileLoadMoreJobs[key] = viewModelScope.launch {
            _profileStates.update { map ->
                val cur = map[key] ?: return@update map
                map + (key to cur.copy(isLoadingMore = true, issue = InstagramUiIssue(), postsError = null))
            }
            when (val res = InstagramClient.fetchUserPosts(session, userId, maxId, state.user.username, fallbackOwner = state.user, existingIds = existingIds)) {
                is InstagramApiResult.Success -> {
                    val returnedCursor = res.data.nextMaxId?.takeIf { it.isNotBlank() && it != maxId }
                    _profileStates.update { map ->
                        val cur = map[key] ?: return@update map
                        map + (key to cur.copy(
                            posts = (cur.posts + res.data.items).distinctBy { it.id },
                            nextMaxId = returnedCursor,
                            moreAvailable = res.data.moreAvailable && returnedCursor != null,
                            isLoadingMore = false,
                            issue = InstagramUiIssue(),
                            postsError = null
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

    fun loadProfileReels(rawUsername: String, force: Boolean = false) {
        val session = InstagramSessionStore.load(appContext)
        val key = canonicalProfileKey(rawUsername, session)
        val state = _profileStates.value[key] ?: return
        val user = state.user ?: return
        if (user.id.isBlank() || (user.isPrivate && user.id != session.dsUserId && !user.isFollowedByViewer)) return
        if (!force && (state.isReelsLoading || state.hasLoadedReelsOnce)) return
        if (!session.isLoggedIn) return

        profileReelsJobs[key]?.cancel()
        profileReelsJobs[key] = viewModelScope.launch {
            _profileStates.update { map ->
                val cur = map[key] ?: return@update map
                map + (key to cur.copy(isReelsLoading = true, reelsError = null))
            }
            when (val res = InstagramClient.fetchUserReels(session, user.id, null, user.username, fallbackOwner = user)) {
                is InstagramApiResult.Success -> {
                    _profileStates.update { map ->
                        val cur = map[key] ?: return@update map
                        map + (key to cur.copy(
                            reels = res.data.items,
                            reelsNextMaxId = res.data.nextMaxId,
                            reelsMoreAvailable = res.data.moreAvailable,
                            isReelsLoading = false,
                            hasLoadedReelsOnce = true,
                            reelsError = null
                        ))
                    }
                }
                else -> {
                    val issue = mapIssue(res)
                    _profileStates.update { map ->
                        val cur = map[key] ?: return@update map
                        val fallback = cur.posts.filter { it.isReel || it.isVideo }
                        map + (key to cur.copy(
                            reels = fallback,
                            isReelsLoading = false,
                            hasLoadedReelsOnce = true,
                            reelsError = if (fallback.isEmpty()) issue.message else null
                        ))
                    }
                }
            }
        }
    }

    fun loadMoreProfileReels(rawUsername: String) {
        val session = InstagramSessionStore.load(appContext)
        val key = canonicalProfileKey(rawUsername, session)
        val state = _profileStates.value[key] ?: return
        val user = state.user ?: return
        val maxId = state.reelsNextMaxId?.takeIf { it.isNotBlank() } ?: return
        if (state.isReelsLoading || state.isReelsLoadingMore || !state.reelsMoreAvailable || !session.isLoggedIn) return

        profileReelsJobs[key]?.cancel()
        profileReelsJobs[key] = viewModelScope.launch {
            _profileStates.update { map ->
                val cur = map[key] ?: return@update map
                map + (key to cur.copy(isReelsLoadingMore = true, reelsError = null))
            }
            when (val res = InstagramClient.fetchUserReels(session, user.id, maxId, user.username, fallbackOwner = user)) {
                is InstagramApiResult.Success -> {
                    val returnedCursor = res.data.nextMaxId?.takeIf { it.isNotBlank() && it != maxId }
                    _profileStates.update { map ->
                        val cur = map[key] ?: return@update map
                        map + (key to cur.copy(
                            reels = (cur.reels + res.data.items).distinctBy { it.id },
                            reelsNextMaxId = returnedCursor,
                            reelsMoreAvailable = res.data.moreAvailable && returnedCursor != null,
                            isReelsLoadingMore = false,
                            reelsError = null
                        ))
                    }
                }
                else -> {
                    val issue = mapIssue(res)
                    _profileStates.update { map ->
                        val cur = map[key] ?: return@update map
                        map + (key to cur.copy(isReelsLoadingMore = false, reelsError = issue.message))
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
        val previousSaved = post.hasSaved
        val targetSaved = !previousSaved
        val previousSavedList = _hubState.value.savedPosts

        fun applySavedFlag(savedFlag: Boolean, restoreSavedList: List<InstagramPost>? = null) {
            _hubState.update { state ->
                val updatedFeed = state.feedPosts.map { p ->
                    if (p.id == post.id) p.copy(hasSaved = savedFlag) else p
                }
                val updatedSaved = when {
                    restoreSavedList != null -> restoreSavedList
                    savedFlag -> (listOf(post.copy(hasSaved = true)) + state.savedPosts).distinctBy { it.id }
                    else -> state.savedPosts.filterNot { it.id == post.id }
                }
                state.copy(
                    feedPosts = updatedFeed,
                    savedPosts = updatedSaved
                )
            }
            _profileStates.update { map ->
                map.mapValues { (_, profile) ->
                    profile.copy(
                        posts = profile.posts.map { p ->
                            if (p.id == post.id) p.copy(hasSaved = savedFlag) else p
                        },
                        reels = profile.reels.map { p ->
                            if (p.id == post.id) p.copy(hasSaved = savedFlag) else p
                        }
                    )
                }
            }
        }

        // Optimistic update for snappy UI while sending real request to Instagram
        applySavedFlag(targetSaved)
        _hubState.update { it.copy(togglingSaveIds = it.togglingSaveIds + post.id) }

        viewModelScope.launch {
            when (val res = InstagramClient.toggleSavePost(session, post.id, targetSaved, post.code)) {
                is InstagramApiResult.Success -> {
                    val nowSaved = res.data
                    if (nowSaved != targetSaved) {
                        applySavedFlag(nowSaved, if (!nowSaved) null else previousSavedList)
                    }
                    _hubState.update { it.copy(togglingSaveIds = it.togglingSaveIds - post.id) }
                    Toast.makeText(
                        appContext,
                        if (nowSaved) "Saved to Instagram bookmarks" else "Removed from Instagram bookmarks",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                else -> {
                    val issue = mapIssue(res)
                    applySavedFlag(previousSaved, previousSavedList)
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
                val upgraded = res.data
                // Preserve the current in-state hasSaved flag so we never resurrect an unbookmarked post
                _hubState.update { state ->
                    state.copy(
                        feedPosts = state.feedPosts.map { existing ->
                            if (existing.id == post.id) upgraded.copy(hasSaved = existing.hasSaved) else existing
                        },
                        savedPosts = state.savedPosts.map { existing ->
                            if (existing.id == post.id) upgraded.copy(hasSaved = existing.hasSaved) else existing
                        }
                    )
                }
                _profileStates.update { map ->
                    map.mapValues { (_, profile) ->
                        profile.copy(
                            posts = profile.posts.map { existing ->
                                if (existing.id == post.id) upgraded.copy(hasSaved = existing.hasSaved) else existing
                            },
                            reels = profile.reels.map { existing ->
                                if (existing.id == post.id) upgraded.copy(hasSaved = existing.hasSaved) else existing
                            }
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
