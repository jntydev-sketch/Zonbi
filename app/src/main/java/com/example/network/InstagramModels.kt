package com.example.network

/**
 * Immutable data models for the WebView-session Instagram client.
 */
data class InstagramSession(
    val sessionId: String = "",
    val csrfToken: String = "",
    val dsUserId: String = "",
    val mid: String = "",
    val igDid: String = "",
    val rur: String = "",
    val wwwClaim: String = "",
    val ajaxRolloutHash: String = "",
    val fbDtsg: String = "",
    val lsdToken: String = "",
    val rawCookieHeader: String = "",
    val userAgent: String = DEFAULT_WEB_USER_AGENT,
    val username: String = "",
    val fullName: String = "",
    val profilePicUrl: String = "",
    val savedAtMs: Long = 0L
) {
    val isLoggedIn: Boolean
        get() = sessionId.isNotBlank() && dsUserId.isNotBlank()

    fun buildCookieHeader(): String {
        val parts = linkedMapOf<String, String>()
        rawCookieHeader.split(';').forEach { pair ->
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val k = pair.substring(0, idx).trim()
                val v = pair.substring(idx + 1).trim()
                if (k.isNotEmpty() && v.isNotEmpty()) {
                    parts[k] = v
                }
            }
        }
        if (sessionId.isNotBlank()) parts["sessionid"] = sessionId
        if (csrfToken.isNotBlank()) parts["csrftoken"] = csrfToken
        if (dsUserId.isNotBlank()) parts["ds_user_id"] = dsUserId
        if (mid.isNotBlank()) parts["mid"] = mid
        if (igDid.isNotBlank()) parts["ig_did"] = igDid
        if (rur.isNotBlank()) parts["rur"] = rur
        return parts.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    companion object {
        const val DEFAULT_WEB_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    }
}

data class InstagramUser(
    val id: String,
    val username: String,
    val fullName: String = "",
    val profilePicUrl: String = "",
    val isVerified: Boolean = false,
    val isPrivate: Boolean = false,
    val biography: String = "",
    val externalUrl: String = "",
    val postCount: Int = 0,
    val followerCount: Long = 0L,
    val followingCount: Long = 0L,
    val hasActiveStory: Boolean = false,
    val isFollowedByViewer: Boolean = false,
    val countsKnown: Boolean = true
)

data class InstagramMediaItem(
    val id: String,
    val code: String = "",
    val isVideo: Boolean = false,
    val imageUrl: String = "",
    val videoUrl: String = "",
    val dashManifest: String = "",
    val width: Int = 1,
    val height: Int = 1
) {
    val aspectRatio: Float
        get() = if (width > 0 && height > 0) {
            (width.toFloat() / height.toFloat()).coerceIn(0.42f, 2.2f)
        } else {
            1f
        }
}

data class InstagramPost(
    val id: String,
    val code: String,
    val owner: InstagramUser,
    val caption: String = "",
    val takenAtSeconds: Long = 0L,
    val likeCount: Long = 0L,
    val commentCount: Long = 0L,
    val shareCount: Long = 0L,
    val mediaItems: List<InstagramMediaItem> = emptyList(),
    val hasLiked: Boolean = false,
    val hasSaved: Boolean = false,
    val productType: String = "",
    val likeCountDisabled: Boolean = false
) {
    val isCarousel: Boolean
        get() = mediaItems.size > 1

    val isVideo: Boolean
        get() = mediaItems.size == 1 && mediaItems.first().isVideo

    val isReel: Boolean
        get() = productType.equals("clips", ignoreCase = true) ||
            (productType.isBlank() &&
                mediaItems.size == 1 &&
                mediaItems.first().isVideo &&
                mediaItems.first().let { it.height > it.width })

    val coverUrl: String
        get() = mediaItems.firstOrNull()?.imageUrl.orEmpty()
}

data class InstagramStoryItem(
    val id: String,
    val isVideo: Boolean = false,
    val imageUrl: String = "",
    val videoUrl: String = "",
    val dashManifest: String = "",
    val takenAtSeconds: Long = 0L,
    val expiringAtSeconds: Long = 0L,
    val videoDurationSeconds: Float = 5f
)

data class InstagramStoryReel(
    val user: InstagramUser,
    val items: List<InstagramStoryItem> = emptyList(),
    val latestReelMedia: Long = 0L,
    val seen: Long = 0L
) {
    val hasUnseen: Boolean
        get() = latestReelMedia > 0L && latestReelMedia > seen
}

data class InstagramProfilePayload(
    val user: InstagramUser,
    val posts: List<InstagramPost>,
    val nextMaxId: String? = null,
    val moreAvailable: Boolean = false,
    val postsError: String? = null
)

data class InstagramPagedResult<T>(
    val items: List<T>,
    val nextMaxId: String? = null,
    val moreAvailable: Boolean = false
)

sealed class InstagramApiResult<out T> {
    data class Success<T>(val data: T) : InstagramApiResult<T>()
    data class AuthRequired(val message: String = "Session expired. Please sign in again.") : InstagramApiResult<Nothing>()
    data class ChallengeRequired(
        val message: String = "Instagram requested verification. Open Web Sign-In to complete the check.",
        val challengeUrl: String = ""
    ) : InstagramApiResult<Nothing>()
    data class RateLimited(val message: String = "Instagram rate limit reached. Please wait a moment before retrying.") : InstagramApiResult<Nothing>()
    data class Error(val message: String) : InstagramApiResult<Nothing>()
}
