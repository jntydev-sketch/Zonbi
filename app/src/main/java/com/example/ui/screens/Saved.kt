package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import android.widget.Toast
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.local.entity.LinkEntity
import com.example.network.HosterSourceInspector
import com.example.network.StashDbApiService
import com.example.network.StashScene
import com.example.network.VideoResolvers
import com.example.ui.MainViewModel
import com.example.ui.ScreenState
import com.example.ui.components.AppTophead
import com.example.ui.components.GroupedCard
import com.example.ui.components.ScrollToTopButton
import com.example.ui.components.StreamLinksSheetContent
import com.example.ui.components.NavIconType
import com.example.ui.components.SettingsBottomSheetOptionRow
import com.example.ui.components.SettingsDivider
import com.example.ui.components.SettingsModalBottomSheet
import com.example.ui.components.rememberSettingsColors
import com.example.ui.components.scrollToTopAndReset
import com.example.ui.theme.LocalAccentColor
import com.example.ui.theme.appScaffoldContainerColor
import com.example.ui.theme.appScreenBackground
import com.example.ui.theme.LocalVaultPalette
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.appIcon
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

private enum class SavedSceneActionStep {
    MENU,
    DOWNLOAD_SCENE
}

private enum class SavedDirectPlayStep {
    MENU,
    EXTERNAL_URL
}

enum class SavedSceneSortOption(
    val displayName: String,
    val subtitle: String,
    val iconRole: AppIconRole
) {
    RECENTLY_SAVED("Recently Saved", "Most recently bookmarked scenes first", AppIconRole.BOOKMARK),
    JAV_ONLY("Jav Only", "Show only JAV scenes in your saved collection", AppIconRole.SUBTITLE_CAT),
    SEXMEX("SexMex", "Show only SexMex scenes in your saved collection", AppIconRole.STUDIO),
    PORNHUB("Pornhub", "Show only Pornhub scenes in your saved collection", AppIconRole.VIDEOCAM),
    XHAMSTER("Xhamster", "Show only Xhamster scenes in your saved collection", AppIconRole.VIDEO_LIBRARY),
    ADD_SCENE("Add Scene", "Show manually added scenes only", AppIconRole.ADD_CIRCLE),
    RELEASE_DATE_NEWEST("Release Date (Newest)", "Newest release date first", AppIconRole.CALENDAR),
    RELEASE_DATE_OLDEST("Release Date (Oldest)", "Oldest release date first", AppIconRole.CALENDAR),
    TITLE_AZ("Title (A - Z)", "Alphabetical order from A to Z", AppIconRole.SORT),
    TITLE_ZA("Title (Z - A)", "Alphabetical order from Z to A", AppIconRole.SORT),
    DURATION("Duration", "Longest scene duration first", AppIconRole.MOVIE)
}

object SavedSceneSortEngine {
    private val LEADING_TITLE_NOISE_REGEX = Regex("""^[\s\[\]()【】（）［］{}""''“”‘’\-_:.•·|]+""")
    private val WHITESPACE_REGEX = Regex("""\s+""")
    internal val UTC_TIME_ZONE: TimeZone = TimeZone.getTimeZone("UTC")
    private val ISO_DATE_FORMAT = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = UTC_TIME_ZONE
        }
    }

    private data class SortKeyHolder(
        val index: Int,
        val scene: StashScene,
        val keyLong: Long = 0L,
        val bucket: Int = 0,
        val hasValue: Boolean = false,
        val keyText: String = ""
    )

    fun isStrictJavScene(scene: StashScene, link: LinkEntity? = null): Boolean {
        if (StashDbApiService.isExplicitlyNonJavSource(scene)) return false
        if (scene.isJavStash) return true
        if (link?.aspectRatio?.equals("JAV", ignoreCase = true) == true) return true
        return StashDbApiService.isJavScene(scene)
    }

    fun isSexMexSavedScene(scene: StashScene, link: LinkEntity? = null): Boolean {
        if (com.example.util.SexMexCoverCache.isSexMexScene(scene)) return true
        if (link == null) return false
        val linkFields = listOfNotNull(link.stashDbId, link.urlHD, link.url4K, link.urlVR)
        return linkFields.any { raw ->
            val trimmed = raw.trim()
            trimmed.startsWith("sexmex:", ignoreCase = true) ||
                trimmed.contains("sexmex.xxx", ignoreCase = true)
        }
    }

    fun isPornhubSavedScene(scene: StashScene, link: LinkEntity? = null): Boolean {
        if (com.example.network.isPornhubCatalogScene(scene)) return true
        if (link == null) return false
        if (link.stashDbId?.trim()?.startsWith("ph_", ignoreCase = true) == true) return true
        val urls = listOfNotNull(link.urlHD, link.url4K, link.urlVR)
        return urls.any { it.contains("pornhub.com", ignoreCase = true) }
    }

    fun isXhamsterSavedScene(scene: StashScene, link: LinkEntity? = null): Boolean {
        if (com.example.network.isXhamsterCatalogScene(scene)) return true
        if (link == null) return false
        if (link.stashDbId?.trim()?.startsWith("xh_", ignoreCase = true) == true) return true
        val urls = listOfNotNull(link.urlHD, link.url4K, link.urlVR)
        return urls.any { com.example.network.XhamsterScraper.isXhamsterUrl(it) }
    }

    fun normalizeSavedScene(scene: StashScene, link: LinkEntity? = null): StashScene {
        val isJav = isStrictJavScene(scene, link)
        val strictCode = if (isJav) {
            StashDbApiService.extractStrictJavCode(scene) ?: scene.code?.takeIf { it.isNotBlank() }
        } else {
            scene.code
        }
        val resolvedDate = scene.date?.takeIf { it.isNotBlank() } ?: link?.assignedDate?.takeIf { it > 0L }?.let { millis ->
            ISO_DATE_FORMAT.get()?.format(Date(millis))
        }
        val needsPerformerReset = !isJav && (
            scene.femalePerformers.any { it.isJavStash } ||
                scene.allPerformers.any { it.isJavStash }
            )
        return if (scene.isJavStash != isJav || scene.code != strictCode || scene.date != resolvedDate || needsPerformerReset) {
            scene.copy(
                isJavStash = isJav,
                code = strictCode,
                date = resolvedDate,
                femalePerformers = if (needsPerformerReset) {
                    scene.femalePerformers.map { if (it.isJavStash) it.copy(isJavStash = false) else it }
                } else {
                    scene.femalePerformers
                },
                allPerformers = if (needsPerformerReset) {
                    scene.allPerformers.map { if (it.isJavStash) it.copy(isJavStash = false) else it }
                } else {
                    scene.allPerformers
                }
            )
        } else {
            scene
        }
    }

    fun resolveDisplayedCardTitle(scene: StashScene): String {
        return if (scene.isJavStash) {
            StashDbApiService.extractStrictJavCode(scene)
                ?: StashDbApiService.extractJavCode(scene.code, scene.title)?.takeIf { it.isNotBlank() }
                ?: scene.title
        } else {
            scene.title
        }
    }

    fun normalizeTitleSortKey(rawTitle: String?): String {
        val trimmed = rawTitle?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        val stripped = trimmed.replace(LEADING_TITLE_NOISE_REGEX, "").trim()
        val effective = stripped.ifEmpty { trimmed }
        return effective.replace(WHITESPACE_REGEX, " ").lowercase(Locale.US)
    }

    fun compareNaturalStrings(a: String, b: String): Int {
        var ia = 0
        var ib = 0
        val na = a.length
        val nb = b.length
        while (ia < na && ib < nb) {
            val ca = a[ia]
            val cb = b[ib]
            if (ca.isDigit() && cb.isDigit()) {
                var za = ia
                while (za < na && a[za] == '0') za++
                var zb = ib
                while (zb < nb && b[zb] == '0') zb++

                var ea = za
                while (ea < na && a[ea].isDigit()) ea++
                var eb = zb
                while (eb < nb && b[eb].isDigit()) eb++

                val lenA = ea - za
                val lenB = eb - zb
                if (lenA != lenB) return lenA.compareTo(lenB)

                for (k in 0 until lenA) {
                    val diff = a[za + k].compareTo(b[zb + k])
                    if (diff != 0) return diff
                }

                val rawLenA = ea - ia
                val rawLenB = eb - ib
                if (rawLenA != rawLenB) return rawLenA.compareTo(rawLenB)

                ia = ea
                ib = eb
            } else {
                if (ca != cb) return ca.compareTo(cb)
                ia++
                ib++
            }
        }
        return (na - ia).compareTo(nb - ib)
    }

    fun resolveReleaseDateMillis(scene: StashScene, link: LinkEntity? = null): Long? {
        val rawDate = scene.date?.trim().orEmpty()
        if (rawDate.isNotEmpty()) {
            StashDbApiService.parseDateToMillis(rawDate)?.takeIf { it > 0L }?.let { return it }
            VideoResolvers.parsePornhubDateToMillis(rawDate)?.takeIf { it > 0L }?.let { return it }
        }
        return link?.assignedDate?.takeIf { it > 0L }
    }

    fun sortAndFilterSavedScenes(
        savedScenes: List<StashScene>,
        allLinks: List<LinkEntity>,
        sortOption: SavedSceneSortOption,
        searchQuery: String = "",
        blockMalePerformers: Boolean = false
    ): List<StashScene> {
        fun countStreams(link: LinkEntity): Int = listOf(
            link.urlHD, link.url4K, link.urlVR,
            link.magnet, link.magnet4K, link.magnetVR,
            link.torrentUrlHD, link.torrentUrl4K, link.torrentUrlVR
        ).count { !it.isNullOrBlank() }

        fun shouldReplaceLink(existing: LinkEntity?, candidate: LinkEntity): Boolean {
            if (existing == null) return true
            val candidateStreams = countStreams(candidate)
            val existingStreams = countStreams(existing)
            if (candidateStreams != existingStreams) return candidateStreams > existingStreams
            if (candidate.createdAt != existing.createdAt) return candidate.createdAt > existing.createdAt
            return !candidate.stashDbId.isNullOrBlank() && existing.stashDbId.isNullOrBlank()
        }

        val linksByKey = HashMap<String, LinkEntity>(allLinks.size * 2)
        val manualCreatedAtByKey = HashMap<String, Long>()
        for (link in allLinks) {
            val idKey = link.id.trim().lowercase(Locale.US)
            if (idKey.isNotEmpty() && shouldReplaceLink(linksByKey[idKey], link)) {
                linksByKey[idKey] = link
            }
            val stashKey = link.stashDbId?.trim()?.lowercase(Locale.US).orEmpty()
            if (stashKey.isNotEmpty() && shouldReplaceLink(linksByKey[stashKey], link)) {
                linksByKey[stashKey] = link
            } else if (stashKey.isEmpty() && idKey.isNotEmpty()) {
                val prevTime = manualCreatedAtByKey[idKey] ?: Long.MIN_VALUE
                if (link.createdAt > prevTime) {
                    manualCreatedAtByKey[idKey] = link.createdAt
                }
            }
        }

        val normalizedScenes = savedScenes
            .distinctBy { it.id.trim().lowercase(Locale.US) }
            .map { scene ->
                val key = scene.id.trim().lowercase(Locale.US)
                normalizeSavedScene(scene, linksByKey[key])
            }

        val q = searchQuery.trim()
        val searchFiltered = if (q.isEmpty()) {
            normalizedScenes
        } else {
            normalizedScenes.filter { scene ->
                val searchablePerformers = if (blockMalePerformers) {
                    scene.femalePerformers
                } else {
                    scene.allPerformers.ifEmpty { scene.femalePerformers }
                }
                val displayedTitle = resolveDisplayedCardTitle(scene)
                scene.title.contains(q, ignoreCase = true) ||
                    displayedTitle.contains(q, ignoreCase = true) ||
                    scene.rawTitle?.contains(q, ignoreCase = true) == true ||
                    scene.code?.contains(q, ignoreCase = true) == true ||
                    scene.studioName?.contains(q, ignoreCase = true) == true ||
                    scene.parentStudioName?.contains(q, ignoreCase = true) == true ||
                    searchablePerformers.any { it.name.contains(q, ignoreCase = true) }
            }
        }

        return when (sortOption) {
            SavedSceneSortOption.RECENTLY_SAVED -> searchFiltered

            SavedSceneSortOption.JAV_ONLY -> searchFiltered.filter { scene ->
                val key = scene.id.trim().lowercase(Locale.US)
                isStrictJavScene(scene, linksByKey[key])
            }

            SavedSceneSortOption.SEXMEX -> searchFiltered.filter { scene ->
                val key = scene.id.trim().lowercase(Locale.US)
                isSexMexSavedScene(scene, linksByKey[key])
            }

            SavedSceneSortOption.PORNHUB -> searchFiltered.filter { scene ->
                val key = scene.id.trim().lowercase(Locale.US)
                isPornhubSavedScene(scene, linksByKey[key])
            }

            SavedSceneSortOption.XHAMSTER -> searchFiltered.filter { scene ->
                val key = scene.id.trim().lowercase(Locale.US)
                isXhamsterSavedScene(scene, linksByKey[key])
            }

            SavedSceneSortOption.ADD_SCENE -> searchFiltered
                .mapIndexedNotNull { index, scene ->
                    val time = manualCreatedAtByKey[scene.id.trim().lowercase(Locale.US)] ?: return@mapIndexedNotNull null
                    SortKeyHolder(index = index, scene = scene, keyLong = time)
                }
                .sortedWith { a, b ->
                    val cmp = b.keyLong.compareTo(a.keyLong)
                    if (cmp != 0) cmp else a.index.compareTo(b.index)
                }
                .map { it.scene }

            SavedSceneSortOption.RELEASE_DATE_NEWEST -> {
                val todayDateKey = com.example.data.util.SceneReleasePolicy.currentLocalDateKey(UTC_TIME_ZONE)
                searchFiltered
                    .mapIndexed { index, scene ->
                        val link = linksByKey[scene.id.trim().lowercase(Locale.US)]
                        val dateMillis = resolveReleaseDateMillis(scene, link)
                        val dateKey = com.example.data.util.SceneReleasePolicy.parseDateKey(scene.date)
                            ?: dateMillis?.let { com.example.data.util.SceneReleasePolicy.currentLocalDateKey(UTC_TIME_ZONE, it) }
                        val bucket = when {
                            dateKey == null -> 2
                            dateKey > todayDateKey -> 1
                            else -> 0
                        }
                        SortKeyHolder(
                            index = index,
                            scene = scene,
                            keyLong = dateMillis ?: 0L,
                            bucket = bucket,
                            hasValue = dateMillis != null
                        )
                    }
                    .sortedWith { a, b ->
                        when {
                            a.bucket != b.bucket -> a.bucket.compareTo(b.bucket)
                            a.bucket == 0 && a.hasValue && b.hasValue && a.keyLong != b.keyLong -> b.keyLong.compareTo(a.keyLong)
                            a.bucket == 1 && a.hasValue && b.hasValue && a.keyLong != b.keyLong -> a.keyLong.compareTo(b.keyLong)
                            else -> a.index.compareTo(b.index)
                        }
                    }
                    .map { it.scene }
            }

            SavedSceneSortOption.RELEASE_DATE_OLDEST -> searchFiltered
                .mapIndexed { index, scene ->
                    val link = linksByKey[scene.id.trim().lowercase(Locale.US)]
                    val dateMillis = resolveReleaseDateMillis(scene, link)
                    SortKeyHolder(
                        index = index,
                        scene = scene,
                        keyLong = dateMillis ?: 0L,
                        hasValue = dateMillis != null
                    )
                }
                .sortedWith { a, b ->
                    when {
                        !a.hasValue && !b.hasValue -> a.index.compareTo(b.index)
                        !a.hasValue -> 1
                        !b.hasValue -> -1
                        a.keyLong != b.keyLong -> a.keyLong.compareTo(b.keyLong)
                        else -> a.index.compareTo(b.index)
                    }
                }
                .map { it.scene }

            SavedSceneSortOption.TITLE_AZ -> searchFiltered
                .mapIndexed { index, scene ->
                    SortKeyHolder(
                        index = index,
                        scene = scene,
                        keyText = normalizeTitleSortKey(resolveDisplayedCardTitle(scene))
                    )
                }
                .sortedWith { a, b ->
                    when {
                        a.keyText.isEmpty() && b.keyText.isEmpty() -> a.index.compareTo(b.index)
                        a.keyText.isEmpty() -> 1
                        b.keyText.isEmpty() -> -1
                        else -> {
                            val cmp = compareNaturalStrings(a.keyText, b.keyText)
                            if (cmp != 0) cmp else a.index.compareTo(b.index)
                        }
                    }
                }
                .map { it.scene }

            SavedSceneSortOption.TITLE_ZA -> searchFiltered
                .mapIndexed { index, scene ->
                    SortKeyHolder(
                        index = index,
                        scene = scene,
                        keyText = normalizeTitleSortKey(resolveDisplayedCardTitle(scene))
                    )
                }
                .sortedWith { a, b ->
                    when {
                        a.keyText.isEmpty() && b.keyText.isEmpty() -> a.index.compareTo(b.index)
                        a.keyText.isEmpty() -> 1
                        b.keyText.isEmpty() -> -1
                        else -> {
                            val cmp = compareNaturalStrings(b.keyText, a.keyText)
                            if (cmp != 0) cmp else a.index.compareTo(b.index)
                        }
                    }
                }
                .map { it.scene }

            SavedSceneSortOption.DURATION -> searchFiltered
                .mapIndexed { index, scene ->
                    val dur = scene.durationSeconds?.takeIf { it > 0 }
                    SortKeyHolder(
                        index = index,
                        scene = scene,
                        keyLong = dur?.toLong() ?: 0L,
                        hasValue = dur != null
                    )
                }
                .sortedWith { a, b ->
                    when {
                        !a.hasValue && !b.hasValue -> a.index.compareTo(b.index)
                        !a.hasValue -> 1
                        !b.hasValue -> -1
                        a.keyLong != b.keyLong -> b.keyLong.compareTo(a.keyLong)
                        else -> a.index.compareTo(b.index)
                    }
                }
                .map { it.scene }
        }
    }
}

/**
 * Dedicated Saved Scenes screen navigated from the Bookmark icon in the Home top bar.
 * Displays saved catalog scenes and manual Add Scene entries in a 2-column grid matching Actor.kt's exact design language,
 * with Add (+), Sort (ModalBottomSheet with Jav Only), and Search actions in the top head.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SavedScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val palette = LocalVaultPalette.current
    val accent = LocalAccentColor.current
    val onAccentColor = remember(accent) {
        if (accent.luminance() > 0.55f) Color(0xFF141418) else Color.White
    }
    val focusManager = LocalFocusManager.current
    val navBarBottomInset = LocalNavBarBottomInset.current
    val coroutineScope = rememberCoroutineScope()

    val savedCatalogScenes by viewModel.savedCatalogScenes.collectAsStateWithLifecycle()
    val allLinks by viewModel.allLinks.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val downloadPreparationState by viewModel.downloadPreparationState.collectAsStateWithLifecycle()

    val stringSetSaver = remember {
        listSaver<Set<String>, String>(
            save = { it.toList() },
            restore = { it.toSet() }
        )
    }

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var isSearchExpanded by rememberSaveable { mutableStateOf(searchQuery.isNotEmpty()) }
    var wasSearchExpandedBeforeSelection by rememberSaveable { mutableStateOf(false) }
    var currentSort by rememberSaveable { mutableStateOf(SavedSceneSortOption.RECENTLY_SAVED) }
    var showSortSheet by rememberSaveable { mutableStateOf(false) }

    var isSelectionMode by rememberSaveable { mutableStateOf(false) }
    var selectedSceneIds by rememberSaveable(stateSaver = stringSetSaver) { mutableStateOf<Set<String>>(emptySet()) }
    var longPressedSceneId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingDeleteSceneIds by rememberSaveable(stateSaver = stringSetSaver) { mutableStateOf<Set<String>>(emptySet()) }
    var showDirectPlaySheet by rememberSaveable { mutableStateOf(false) }
    var directPlayStep by rememberSaveable { mutableStateOf(SavedDirectPlayStep.MENU) }
    var externalStreamUrlInput by rememberSaveable { mutableStateOf("") }
    var externalStreamUrlError by rememberSaveable { mutableStateOf<String?>(null) }

    val normalizedSelectedKeys = remember(selectedSceneIds) {
        selectedSceneIds.mapTo(HashSet()) { it.trim().lowercase(Locale.US) }
    }

    val exitSelectionMode: () -> Unit = {
        isSelectionMode = false
        selectedSceneIds = emptySet()
        isSearchExpanded = wasSearchExpandedBeforeSelection && searchQuery.isNotEmpty()
    }

    val clipboardManager = LocalClipboardManager.current
    val localVideoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        viewModel.clearBackgroundLockSuppression()
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            viewModel.playLocalVideoUri(uri)
        }
    }

    LaunchedEffect(Unit) {
        viewModel.hydrateCompactSavedScenesIfNeeded()
    }

    val activeVisibleScenes = remember(
        savedCatalogScenes,
        allLinks,
        currentSort,
        searchQuery,
        settings.blockMalePerformers
    ) {
        SavedSceneSortEngine.sortAndFilterSavedScenes(
            savedScenes = savedCatalogScenes,
            allLinks = allLinks,
            sortOption = currentSort,
            searchQuery = searchQuery,
            blockMalePerformers = settings.blockMalePerformers
        )
    }

    // Cache the last computed result per sort mode so AnimatedContent does not re-run sorting
    // synchronously for the outgoing mode during sort transitions.
    val cachedModeScenes = remember { mutableStateMapOf<SavedSceneSortOption, List<StashScene>>() }
    LaunchedEffect(activeVisibleScenes, currentSort) {
        cachedModeScenes[currentSort] = activeVisibleScenes
    }

    LaunchedEffect(savedCatalogScenes) {
        if (selectedSceneIds.isNotEmpty()) {
            val validKeys = savedCatalogScenes.mapTo(HashSet()) { it.id.trim().lowercase(Locale.US) }
            val pruned = selectedSceneIds.filterTo(LinkedHashSet()) { it.trim().lowercase(Locale.US) in validKeys }
            if (pruned.size != selectedSceneIds.size) {
                selectedSceneIds = pruned
            }
        }
        if (savedCatalogScenes.isEmpty() && isSelectionMode) {
            exitSelectionMode()
        }
        longPressedSceneId?.let { activeId ->
            val exists = savedCatalogScenes.any { it.id.trim().equals(activeId.trim(), ignoreCase = true) }
            if (!exists) {
                longPressedSceneId = null
                viewModel.cancelDownloadPreparation()
            }
        }
    }

    com.example.ui.components.SafeScreenBackHandler {
        when {
            isSelectionMode -> exitSelectionMode()
            else -> com.example.ui.components.handleScreenBack(
                hasActiveOverlay = false,
                onDismissOverlay = {},
                isSearchExpanded = isSearchExpanded,
                searchQuery = searchQuery,
                onClearSearch = { searchQuery = "" },
                onCollapseSearch = { isSearchExpanded = false },
                clearSearchOnHeaderBack = false,
                onExitScreen = onBack
            )
        }
    }

    val allVisibleSelected = remember(activeVisibleScenes, normalizedSelectedKeys) {
        activeVisibleScenes.isNotEmpty() && activeVisibleScenes.all {
            it.id.trim().lowercase(Locale.US) in normalizedSelectedKeys
        }
    }

    val savedTopBarSubtitle = when {
        savedCatalogScenes.isEmpty() -> null
        currentSort != SavedSceneSortOption.RECENTLY_SAVED -> {
            if (activeVisibleScenes.size == 1) {
                stringResource(R.string.saved_screen_filter_count_single, currentSort.displayName)
            } else {
                stringResource(
                    R.string.saved_screen_filter_count_plural,
                    currentSort.displayName,
                    activeVisibleScenes.size
                )
            }
        }
        searchQuery.isNotBlank() -> {
            if (activeVisibleScenes.size == 1) {
                stringResource(R.string.saved_screen_count_single)
            } else {
                stringResource(R.string.saved_screen_count_plural, activeVisibleScenes.size)
            }
        }
        else -> {
            if (savedCatalogScenes.size == 1) {
                stringResource(R.string.saved_screen_count_single)
            } else {
                stringResource(R.string.saved_screen_count_plural, savedCatalogScenes.size)
            }
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize().appScreenBackground(palette.bg),
        containerColor = appScaffoldContainerColor(palette.bg),
        contentWindowInsets = WindowInsets.statusBars,
        topBar = {
            if (isSelectionMode) {
                AppTophead(
                    title = if (selectedSceneIds.isEmpty()) {
                        stringResource(R.string.saved_screen_select_scenes_title)
                    } else {
                        stringResource(R.string.saved_screen_selected_count, selectedSceneIds.size)
                    },
                    subtitle = null,
                    navIconType = NavIconType.CLOSE,
                    navContentDescription = stringResource(R.string.saved_screen_exit_multi_select_cd),
                    navTestTag = "saved_multi_select_close_button",
                    onNavClick = exitSelectionMode,
                    showBorder = false,
                    actions = {
                        com.example.ui.components.HeaderActionIconButton(
                            onClick = {
                                selectedSceneIds = if (allVisibleSelected) {
                                    emptySet()
                                } else {
                                    activeVisibleScenes.mapTo(LinkedHashSet()) { it.id }
                                }
                            },
                            enabled = activeVisibleScenes.isNotEmpty(),
                            modifier = Modifier.testTag("saved_screen_select_all_button")
                        ) { iconSize, _ ->
                            Icon(
                                imageVector = appIcon(AppIconRole.CHECK_CIRCLE, isActive = allVisibleSelected),
                                contentDescription = stringResource(
                                    if (allVisibleSelected) R.string.saved_screen_deselect_all_cd
                                    else R.string.saved_screen_select_all_cd
                                ),
                                tint = if (allVisibleSelected) accent else palette.textPrimary,
                                modifier = Modifier.size(iconSize)
                            )
                        }

                        com.example.ui.components.HeaderActionIconButton(
                            onClick = {
                                val targets = savedCatalogScenes.filter {
                                    it.id.trim().lowercase(Locale.US) in normalizedSelectedKeys
                                }
                                if (targets.isNotEmpty()) {
                                    pendingDeleteSceneIds = targets.mapTo(LinkedHashSet()) { it.id }
                                }
                            },
                            enabled = selectedSceneIds.isNotEmpty(),
                            modifier = Modifier.testTag("saved_screen_delete_selected_button")
                        ) { iconSize, _ ->
                            Icon(
                                imageVector = appIcon(AppIconRole.DELETE),
                                contentDescription = stringResource(R.string.saved_screen_delete_selected_cd),
                                tint = if (selectedSceneIds.isNotEmpty()) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    palette.textMuted.copy(alpha = 0.45f)
                                },
                                modifier = Modifier.size(iconSize)
                            )
                        }
                    }
                )
            } else {
                AppTophead(
                    title = stringResource(R.string.saved_screen_title),
                    subtitle = savedTopBarSubtitle,
                    navIconType = NavIconType.BACK,
                    onNavClick = {
                        com.example.ui.components.handleScreenBack(
                            hasActiveOverlay = false,
                            onDismissOverlay = {},
                            isSearchExpanded = isSearchExpanded,
                            searchQuery = searchQuery,
                            onClearSearch = { searchQuery = "" },
                            onCollapseSearch = { isSearchExpanded = false },
                            clearSearchOnHeaderBack = true,
                            onExitScreen = onBack
                        )
                    },
                    searchQuery = searchQuery,
                    onSearchQueryChange = { searchQuery = it },
                    isSearchExpanded = isSearchExpanded,
                    onSearchExpandedChange = { isSearchExpanded = it },
                    searchPlaceholder = stringResource(R.string.saved_screen_search_placeholder),
                    searchTestTag = "saved_screen_search_input",
                    onSearchSubmit = {
                        focusManager.clearFocus()
                    },
                    showBorder = false,
                    actions = {
                        // Direct Play (Local File or External Stream URL) Button
                        com.example.ui.components.HeaderActionIconButton(
                            onClick = {
                                directPlayStep = SavedDirectPlayStep.MENU
                                externalStreamUrlError = null
                                showDirectPlaySheet = true
                            },
                            modifier = Modifier.testTag("saved_screen_direct_play_button")
                        ) { iconSize, _ ->
                            Icon(
                                imageVector = appIcon(AppIconRole.PLAY),
                                contentDescription = stringResource(R.string.saved_screen_direct_play_cd),
                                tint = palette.textPrimary,
                                modifier = Modifier.size(iconSize)
                            )
                        }

                        // Add Scene (+) Button
                        com.example.ui.components.HeaderActionIconButton(
                            onClick = {
                                viewModel.navigateTo(ScreenState.AddEditLink(linkId = null))
                            },
                            modifier = Modifier.testTag("saved_screen_add_scene_button")
                        ) { iconSize, _ ->
                            Icon(
                                imageVector = appIcon(AppIconRole.ADD),
                                contentDescription = stringResource(R.string.saved_screen_add_scene_cd),
                                tint = palette.textPrimary,
                                modifier = Modifier.size(iconSize)
                            )
                        }

                        // Sort Button -> Opens ModalBottomSheet
                        val sortContentDescription = if (currentSort != SavedSceneSortOption.RECENTLY_SAVED) {
                            stringResource(R.string.saved_screen_sort_active_cd, currentSort.displayName)
                        } else {
                            stringResource(R.string.saved_screen_sort_cd)
                        }
                        com.example.ui.components.HeaderActionIconButton(
                            onClick = { showSortSheet = true },
                            modifier = Modifier.testTag("saved_screen_sort_button"),
                            overlay = if (currentSort != SavedSceneSortOption.RECENTLY_SAVED) {
                                { circles ->
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(
                                                top = if (circles) 8.dp else 10.dp,
                                                end = if (circles) 8.dp else 10.dp
                                            )
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(accent)
                                            .border(1.dp, palette.surface, CircleShape)
                                    )
                                }
                            } else null
                        ) { iconSize, _ ->
                            Icon(
                                imageVector = appIcon(AppIconRole.SORT),
                                contentDescription = sortContentDescription,
                                tint = palette.textPrimary,
                                modifier = Modifier.size(iconSize)
                            )
                        }

                        com.example.ui.components.TopheadSearchActionButton(
                            isExpanded = isSearchExpanded,
                            onToggle = {
                                if (isSearchExpanded) {
                                    isSearchExpanded = false
                                    searchQuery = ""
                                } else {
                                    isSearchExpanded = true
                                }
                            },
                            contentDescription = stringResource(R.string.saved_screen_search_cd),
                            iconSize = 22.dp,
                            testTag = "saved_screen_search_button"
                        )
                    }
                )
            }
        }
    ) { paddingValues ->
        AnimatedContent(
            targetState = currentSort,
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            transitionSpec = {
                (
                    com.example.ui.components.AppMotion.DefaultFadeIn +
                        scaleIn(
                            initialScale = 0.975f,
                            animationSpec = com.example.ui.components.AppMotion.DefaultFloatSpec
                        )
                    ) togetherWith (
                    com.example.ui.components.AppMotion.DefaultFadeOut +
                        scaleOut(
                            targetScale = 0.985f,
                            animationSpec = com.example.ui.components.AppMotion.DefaultFloatSpec
                        )
                    ) using SizeTransform(clip = false)
            },
            label = "saved_scenes_mode_transition"
        ) { activeSortMode ->
            val modeScenes = if (activeSortMode == currentSort) {
                activeVisibleScenes
            } else {
                cachedModeScenes[activeSortMode] ?: activeVisibleScenes
            }

            if (modeScenes.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(
                            start = 28.dp,
                            end = 28.dp,
                            top = 56.dp,
                            bottom = navBarBottomInset + 24.dp
                        ),
                    contentAlignment = Alignment.TopCenter
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = appIcon(
                                when (activeSortMode) {
                                    SavedSceneSortOption.JAV_ONLY -> AppIconRole.SUBTITLE_CAT
                                    SavedSceneSortOption.SEXMEX -> AppIconRole.STUDIO
                                    SavedSceneSortOption.PORNHUB -> AppIconRole.VIDEOCAM
                                    SavedSceneSortOption.XHAMSTER -> AppIconRole.VIDEO_LIBRARY
                                    else -> AppIconRole.BOOKMARK
                                }
                            ),
                            contentDescription = null,
                            tint = palette.textMuted,
                            modifier = Modifier.size(48.dp)
                        )
                        Text(
                            text = when {
                                searchQuery.isNotBlank() -> stringResource(R.string.saved_empty_search, searchQuery)
                                activeSortMode == SavedSceneSortOption.JAV_ONLY -> stringResource(R.string.saved_empty_jav)
                                activeSortMode == SavedSceneSortOption.SEXMEX -> stringResource(R.string.saved_empty_sexmex)
                                activeSortMode == SavedSceneSortOption.PORNHUB -> stringResource(R.string.saved_empty_pornhub)
                                activeSortMode == SavedSceneSortOption.XHAMSTER -> stringResource(R.string.saved_empty_xhamster)
                                activeSortMode == SavedSceneSortOption.ADD_SCENE -> stringResource(R.string.saved_empty_add_scene)
                                else -> stringResource(R.string.saved_empty_all)
                            },
                            color = palette.textPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center
                        )
                        when {
                            searchQuery.isNotBlank() -> {
                                TextButton(
                                    onClick = { searchQuery = "" },
                                    modifier = Modifier.testTag("saved_empty_clear_search_button")
                                ) {
                                    Text(
                                        text = stringResource(R.string.saved_empty_clear_search),
                                        color = accent,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                            activeSortMode != SavedSceneSortOption.RECENTLY_SAVED -> {
                                TextButton(
                                    onClick = { currentSort = SavedSceneSortOption.RECENTLY_SAVED },
                                    modifier = Modifier.testTag("saved_empty_reset_filter_button")
                                ) {
                                    Text(
                                        text = stringResource(R.string.saved_empty_show_all),
                                        color = accent,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                            else -> {
                                Text(
                                    text = stringResource(R.string.saved_empty_hint),
                                    color = palette.textMuted,
                                    fontSize = 13.sp,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                }
            } else {
                val modeScrollKey = remember(activeSortMode) { "saved_scenes_grid_${activeSortMode.name}" }
                val modeGridState = com.example.ui.components.rememberRestorableLazyGridState(
                    scrollKey = modeScrollKey,
                    viewModel = viewModel,
                    itemCount = modeScenes.size,
                    isSearchActive = searchQuery.isNotBlank()
                )
                LaunchedEffect(modeGridState.isScrollInProgress) {
                    if (modeGridState.isScrollInProgress) {
                        focusManager.clearFocus()
                    }
                }
                val showScrollToTop by remember {
                    derivedStateOf {
                        modeGridState.firstVisibleItemIndex > 4 ||
                            (modeGridState.firstVisibleItemIndex > 0 && modeGridState.firstVisibleItemScrollOffset > 120)
                    }
                }
                Box(modifier = Modifier.fillMaxSize()) {
                    LazyVerticalGrid(
                        state = modeGridState,
                        columns = GridCells.Fixed(2),
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("saved_scenes_grid"),
                        contentPadding = PaddingValues(
                            start = 14.dp,
                            end = 14.dp,
                            top = 8.dp,
                            bottom = navBarBottomInset + 24.dp
                        ),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        itemsIndexed(
                            items = modeScenes,
                            key = { index, scene ->
                                scene.id.trim().lowercase(Locale.US).ifBlank { "saved_blank_$index" }
                            },
                            contentType = { _, _ -> "saved_scene_card" }
                        ) { _, scene ->
                            val sceneKey = scene.id.trim().lowercase(Locale.US)
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .animateItem(
                                        fadeInSpec = com.example.ui.components.AppMotion.DefaultFloatSpec,
                                        placementSpec = com.example.ui.components.AppMotion.DefaultIntOffsetSpec,
                                        fadeOutSpec = com.example.ui.components.AppMotion.DefaultFloatSpec
                                    )
                            ) {
                                val isSelected = sceneKey in normalizedSelectedKeys
                                CompactCatalogLinkCard(
                                    scene = scene,
                                    onActorClick = { perf ->
                                        if (perf != null) {
                                            viewModel.openHomeCatalogActor(scene, perf)
                                        }
                                    },
                                    onStudioClick = {
                                        viewModel.openHomeCatalogStudio(scene)
                                    },
                                    onCardClick = {
                                        if (isSelectionMode) {
                                            selectedSceneIds = if (isSelected) {
                                                selectedSceneIds.filterNotTo(LinkedHashSet()) {
                                                    it.trim().lowercase(Locale.US) == sceneKey
                                                }
                                            } else {
                                                selectedSceneIds + scene.id
                                            }
                                        } else {
                                            viewModel.navigateTo(ScreenState.StashSceneDetails(scene))
                                        }
                                    },
                                    onLongPressOverride = {
                                        longPressedSceneId = scene.id
                                    },
                                    isMultiSelectMode = isSelectionMode,
                                    isSelectedInMultiSelect = isSelected,
                                    onRequestSexMexCoverRefresh = { sexMexScene ->
                                        viewModel.requestSexMexCoverRefresh(sexMexScene)
                                    },
                                    onRequestPornhubCoverRefresh = { phScene ->
                                        viewModel.requestPornhubCoverRefresh(phScene)
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }

                    ScrollToTopButton(
                        visible = showScrollToTop && activeSortMode == currentSort,
                        onClick = {
                            coroutineScope.launch {
                                modeGridState.scrollToTopAndReset(modeScrollKey, viewModel)
                            }
                        },
                        modifier = Modifier.align(Alignment.BottomEnd),
                        size = 42.dp,
                        bottomPadding = navBarBottomInset + 16.dp,
                        endPadding = 18.dp
                    )
                }
            }
        }
    }

    if (showSortSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val settingsColors = rememberSettingsColors()
        SettingsModalBottomSheet(
            title = stringResource(R.string.saved_sort_sheet_title),
            onDismissRequest = { showSortSheet = false },
            sheetState = sheetState,
            colors = settingsColors,
            trailingAction = if (currentSort != SavedSceneSortOption.RECENTLY_SAVED) {
                {
                    val animatedDismiss = com.example.ui.components.LocalBottomSheetDismiss.current ?: {
                        showSortSheet = false
                    }
                    Box(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .heightIn(min = 48.dp)
                            .clip(CircleShape)
                            .testTag("saved_sort_reset_button")
                            .clickable(role = Role.Button) {
                                currentSort = SavedSceneSortOption.RECENTLY_SAVED
                                animatedDismiss()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .height(36.dp)
                                .clip(CircleShape)
                                .background(settingsColors.buttonContainer)
                                .padding(horizontal = 14.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = stringResource(R.string.saved_sort_reset),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = accent
                            )
                        }
                    }
                }
            } else {
                null
            },
            modifier = Modifier.testTag("saved_sort_bottom_sheet")
        ) {
            val animatedDismiss = com.example.ui.components.LocalBottomSheetDismiss.current ?: {
                showSortSheet = false
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                GroupedCard(colors = settingsColors) {
                    SavedSceneSortOption.entries.forEachIndexed { index, mode ->
                        if (index > 0) {
                            SettingsDivider(colors = settingsColors)
                        }
                        val isSelected = currentSort == mode
                        SettingsBottomSheetOptionRow(
                            title = mode.displayName,
                            iconRole = mode.iconRole,
                            selected = isSelected,
                            colors = settingsColors,
                            modifier = Modifier.testTag("saved_sort_option_${mode.name.lowercase()}"),
                            onClick = {
                                if (currentSort != mode) {
                                    currentSort = mode
                                }
                                animatedDismiss()
                            }
                        )
                    }
                }
            }
        }
    }

    val activeLongPressedScene = remember(longPressedSceneId, savedCatalogScenes) {
        val targetId = longPressedSceneId ?: return@remember null
        savedCatalogScenes.firstOrNull { it.id.trim().equals(targetId.trim(), ignoreCase = true) }
    }
    activeLongPressedScene?.let { targetScene ->
        val settingsColors = rememberSettingsColors()
        var sheetStep by rememberSaveable(targetScene.id) { mutableStateOf(SavedSceneActionStep.MENU) }
        val defaultSceneTitle = stringResource(R.string.saved_action_default_scene)
        val sceneDisplayTitle = remember(targetScene, defaultSceneTitle) {
            SavedSceneSortEngine.resolveDisplayedCardTitle(targetScene).ifBlank { defaultSceneTitle }
        }
        val matchedLink = remember(targetScene.id, allLinks) {
            val targetKey = targetScene.id.trim().lowercase(Locale.US)
            allLinks.firstOrNull { link ->
                link.id.trim().lowercase(Locale.US) == targetKey ||
                    link.stashDbId?.trim()?.lowercase(Locale.US) == targetKey
            }
        }
        val matchedManualLinkId = remember(targetScene.id, allLinks) {
            val targetKey = targetScene.id.trim().lowercase(Locale.US)
            allLinks.firstOrNull { link ->
                link.stashDbId.isNullOrBlank() && link.id.trim().lowercase(Locale.US) == targetKey
            }?.id
        }
        val magnetHint = stringResource(R.string.saved_action_magnet_hint)
        val attachedSourceHint = remember(matchedLink, magnetHint) {
            val urls = listOfNotNull(
                matchedLink?.urlHD?.takeIf { it.isNotBlank() },
                matchedLink?.url4K?.takeIf { it.isNotBlank() },
                matchedLink?.urlVR?.takeIf { it.isNotBlank() }
            )
            val firstHoster = urls.firstNotNullOfOrNull { HosterSourceInspector.detectHosterLabel(it) }
            when {
                !firstHoster.isNullOrBlank() -> firstHoster
                !matchedLink?.magnet.isNullOrBlank() ||
                    !matchedLink?.magnet4K.isNullOrBlank() ||
                    !matchedLink?.magnetVR.isNullOrBlank() -> magnetHint
                else -> null
            }
        }
        val dismissSheet: () -> Unit = {
            longPressedSceneId = null
            viewModel.cancelDownloadPreparation()
        }
        val returnToMenu: () -> Unit = {
            viewModel.cancelDownloadPreparation()
            sheetStep = SavedSceneActionStep.MENU
        }

        com.example.ui.components.UnifiedAnimatedBottomSheet(
            onDismissRequest = dismissSheet,
            containerColor = settingsColors.sheetBackground,
            contentColor = settingsColors.textPrimary,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            scrimColor = Color.Black.copy(alpha = if (settingsColors.isLight) 0.40f else 0.65f),
            dragHandle = { com.example.ui.components.SettingsBottomSheetDragHandle(colors = settingsColors) },
            modifier = Modifier.testTag("saved_scene_actions_bottom_sheet")
        ) {
            BackHandler(
                enabled = !com.example.ui.components.LocalBottomSheetIsDismissing.current &&
                    sheetStep != SavedSceneActionStep.MENU
            ) {
                returnToMenu()
            }
            val animatedDismiss = com.example.ui.components.LocalBottomSheetDismiss.current ?: dismissSheet
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .animateContentSize(
                        animationSpec = com.example.ui.components.AppMotion.DefaultIntSizeSpec
                    )
                    .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                    .padding(horizontal = com.example.ui.components.SettingsTokens.PageGutter)
                    .padding(top = 4.dp, bottom = 16.dp)
            ) {
                AnimatedContent(
                    targetState = sheetStep,
                    transitionSpec = {
                        val expanding = targetState != SavedSceneActionStep.MENU
                        val enter = com.example.ui.components.AppMotion.DefaultFadeIn +
                            slideInVertically(com.example.ui.components.AppMotion.DefaultIntOffsetSpec) {
                                if (expanding) it / 10 else -it / 10
                            }
                        val exit = com.example.ui.components.AppMotion.DefaultFadeOut +
                            slideOutVertically(com.example.ui.components.AppMotion.DefaultIntOffsetSpec) {
                                if (expanding) -it / 10 else it / 10
                            }
                        (enter togetherWith exit) using SizeTransform(
                            clip = false,
                            sizeAnimationSpec = { _, _ -> com.example.ui.components.AppMotion.DefaultIntSizeSpec }
                        )
                    },
                    label = "saved_scene_actions_expand_transition"
                ) { step ->
                    when (step) {
                        SavedSceneActionStep.MENU -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .verticalScroll(rememberScrollState())
                            ) {
                                com.example.ui.components.SettingsBottomSheetHeader(
                                    title = stringResource(R.string.saved_action_sheet_title),
                                    subtitle = sceneDisplayTitle,
                                    onClose = animatedDismiss,
                                    colors = settingsColors
                                )
                                Spacer(modifier = Modifier.height(14.dp))
                                GroupedCard(colors = settingsColors) {
                                    SettingsBottomSheetOptionRow(
                                        title = stringResource(R.string.saved_action_download),
                                        iconRole = AppIconRole.DOWNLOAD,
                                        selected = false,
                                        showChevron = true,
                                        colors = settingsColors,
                                        trailing = {
                                            if (!attachedSourceHint.isNullOrBlank()) {
                                                Box(
                                                    modifier = Modifier
                                                        .clip(CircleShape)
                                                        .background(settingsColors.buttonContainer)
                                                        .padding(horizontal = 10.dp, vertical = 4.dp)
                                                ) {
                                                    Text(
                                                        text = attachedSourceHint,
                                                        color = accent,
                                                        fontSize = 11.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        maxLines = 1
                                                    )
                                                }
                                            }
                                        },
                                        modifier = Modifier.testTag("saved_sheet_download_scene_option"),
                                        onClick = {
                                            viewModel.prepareSceneDownloadOptions(targetScene)
                                            sheetStep = SavedSceneActionStep.DOWNLOAD_SCENE
                                        }
                                    )
                                    SettingsDivider(colors = settingsColors)
                                    SettingsBottomSheetOptionRow(
                                        title = stringResource(R.string.saved_action_select_multiple),
                                        iconRole = AppIconRole.MULTI_SELECT,
                                        colors = settingsColors,
                                        modifier = Modifier.testTag("saved_sheet_multi_select_option"),
                                        onClick = {
                                            val chosenId = targetScene.id
                                            wasSearchExpandedBeforeSelection = isSearchExpanded
                                            isSearchExpanded = false
                                            isSelectionMode = true
                                            selectedSceneIds = setOf(chosenId)
                                            animatedDismiss()
                                        }
                                    )
                                }

                                Spacer(modifier = Modifier.height(12.dp))

                                GroupedCard(colors = settingsColors) {
                                    SettingsBottomSheetOptionRow(
                                        title = stringResource(R.string.saved_action_delete),
                                        iconRole = AppIconRole.DELETE,
                                        danger = true,
                                        colors = settingsColors,
                                        modifier = Modifier.testTag("saved_sheet_delete_scene_option"),
                                        onClick = {
                                            val chosenId = targetScene.id
                                            pendingDeleteSceneIds = setOf(chosenId)
                                            animatedDismiss()
                                        }
                                    )
                                }
                            }
                        }

                        SavedSceneActionStep.DOWNLOAD_SCENE -> {
                            val streamsSavedMsg = stringResource(R.string.saved_toast_streams_saved)
                            val streamsSaveFailedMsg = stringResource(R.string.saved_toast_streams_save_failed)
                            com.example.ui.components.DownloadQualityPickerContent(
                                sceneTitle = sceneDisplayTitle,
                                preparationState = downloadPreparationState,
                                onDismiss = animatedDismiss,
                                onRetry = {
                                    viewModel.prepareSceneDownloadOptions(targetScene)
                                },
                                onOpenStreamLinks = {
                                    val target = targetScene
                                    val manualId = matchedManualLinkId
                                    animatedDismiss()
                                    if (!manualId.isNullOrBlank()) {
                                        viewModel.navigateTo(ScreenState.AddEditLink(linkId = manualId))
                                    } else {
                                        viewModel.navigateTo(ScreenState.StashSceneDetails(target))
                                    }
                                },
                                onOpenSettings = {
                                    animatedDismiss()
                                    viewModel.navigateTo(ScreenState.Settings)
                                },
                                onConfirmDownload = { selectedOption, allOptions ->
                                    val target = targetScene
                                    animatedDismiss()
                                    viewModel.enqueuePreparedDownload(
                                        scene = target,
                                        selectedOption = selectedOption,
                                        allOptions = allOptions
                                    ) { outcome ->
                                        val label = if (!selectedOption.isMagnet && !selectedOption.hosterName.isNullOrBlank()) {
                                            selectedOption.hosterName
                                        } else {
                                            selectedOption.qualityKey
                                        }
                                        val msg = when (outcome) {
                                            MainViewModel.EnqueueDownloadOutcome.QUEUED -> appContext.getString(R.string.scene_details_download_queued_toast, label)
                                            MainViewModel.EnqueueDownloadOutcome.REQUEUED -> appContext.getString(R.string.scene_details_download_requeued_toast, label)
                                            MainViewModel.EnqueueDownloadOutcome.ALREADY_IN_QUEUE -> appContext.getString(R.string.scene_details_download_already_queued_toast)
                                            MainViewModel.EnqueueDownloadOutcome.ALREADY_COMPLETED -> appContext.getString(R.string.scene_details_download_already_completed_toast)
                                        }
                                        Toast.makeText(appContext, msg, Toast.LENGTH_SHORT).show()
                                    }
                                },
                                onConfirmAlbumClips = { parentOption, selectedClips ->
                                    val target = targetScene
                                    animatedDismiss()
                                    viewModel.enqueueAlbumClipsDownload(
                                        scene = target,
                                        parentOption = parentOption,
                                        selectedClips = selectedClips
                                    ) { queuedCount, skippedCount ->
                                        val msg = when {
                                            queuedCount == 0 -> appContext.getString(R.string.scene_details_clips_already_queued_toast)
                                            queuedCount == 1 && skippedCount == 0 -> appContext.getString(R.string.scene_details_clips_queued_one_toast)
                                            skippedCount > 0 -> appContext.getString(R.string.scene_details_clips_queued_partial_toast, queuedCount, skippedCount)
                                            else -> appContext.getString(R.string.scene_details_clips_queued_all_toast, queuedCount)
                                        }
                                        Toast.makeText(appContext, msg, Toast.LENGTH_SHORT).show()
                                    }
                                },
                                inlineStreamLinksContent = if (matchedManualLinkId.isNullOrBlank()) {
                                    { onClose ->
                                        val currentStreams = remember(targetScene, allLinks) {
                                            viewModel.getEmbeddedStreamsForScene(targetScene, links = allLinks)
                                        }
                                        var hasEdited by remember(targetScene.id) { mutableStateOf(false) }
                                        var draftMagnetHD by remember(targetScene.id) { mutableStateOf(currentStreams.magnetHD) }
                                        var draftMagnet4K by remember(targetScene.id) { mutableStateOf(currentStreams.magnet4K) }
                                        var draftUrlHD by remember(targetScene.id) { mutableStateOf(currentStreams.urlHD) }
                                        var draftUrl4K by remember(targetScene.id) { mutableStateOf(currentStreams.url4K) }
                                        var draftMagnetVR by remember(targetScene.id) { mutableStateOf(currentStreams.magnetVR) }
                                        var draftUrlVR by remember(targetScene.id) { mutableStateOf(currentStreams.urlVR) }

                                        LaunchedEffect(currentStreams) {
                                            if (!hasEdited) {
                                                draftMagnetHD = currentStreams.magnetHD
                                                draftMagnet4K = currentStreams.magnet4K
                                                draftUrlHD = currentStreams.urlHD
                                                draftUrl4K = currentStreams.url4K
                                                draftMagnetVR = currentStreams.magnetVR
                                                draftUrlVR = currentStreams.urlVR
                                            }
                                        }

                                        StreamLinksSheetContent(
                                            magnetHD = draftMagnetHD,
                                            onMagnetHDChange = { hasEdited = true; draftMagnetHD = it },
                                            magnet4K = draftMagnet4K,
                                            onMagnet4KChange = { hasEdited = true; draftMagnet4K = it },
                                            urlHD = draftUrlHD,
                                            onUrlHDChange = { hasEdited = true; draftUrlHD = it },
                                            url4K = draftUrl4K,
                                            onUrl4KChange = { hasEdited = true; draftUrl4K = it },
                                            magnetVR = draftMagnetVR,
                                            onMagnetVRChange = { hasEdited = true; draftMagnetVR = it },
                                            urlVR = draftUrlVR,
                                            onUrlVRChange = { hasEdited = true; draftUrlVR = it },
                                            onCancel = onClose,
                                            onSave = {
                                                val updated = com.example.ui.EmbeddedSceneStreams(
                                                    magnetHD = draftMagnetHD.trim(),
                                                    magnet4K = draftMagnet4K.trim(),
                                                    urlHD = draftUrlHD.trim(),
                                                    url4K = draftUrl4K.trim(),
                                                    magnetVR = draftMagnetVR.trim(),
                                                    urlVR = draftUrlVR.trim()
                                                )
                                                viewModel.saveSceneWithEmbeddedStreams(
                                                    scene = targetScene,
                                                    streams = updated,
                                                    clearEmptyStreams = true,
                                                    preserveOrderIfExists = true
                                                ) { success ->
                                                    Toast.makeText(
                                                        appContext,
                                                        if (success) streamsSavedMsg else streamsSaveFailedMsg,
                                                        Toast.LENGTH_SHORT
                                                    ).show()
                                                }
                                                onClose()
                                            },
                                            applyHorizontalPadding = false
                                        )
                                    }
                                } else null,
                                onBackToMenu = returnToMenu,
                                applyHorizontalPadding = false
                            )
                        }
                    }
                }
            }
        }
    }

    val pendingDeleteScenes = remember(pendingDeleteSceneIds, savedCatalogScenes) {
        if (pendingDeleteSceneIds.isEmpty()) {
            emptyList()
        } else {
            val keys = pendingDeleteSceneIds.mapTo(HashSet()) { it.trim().lowercase(Locale.US) }
            savedCatalogScenes.filter { it.id.trim().lowercase(Locale.US) in keys }
        }
    }
    LaunchedEffect(pendingDeleteSceneIds, pendingDeleteScenes) {
        if (pendingDeleteSceneIds.isNotEmpty() && pendingDeleteScenes.isEmpty()) {
            pendingDeleteSceneIds = emptySet()
        }
    }
    if (pendingDeleteScenes.isNotEmpty()) {
        val deleteTargets = pendingDeleteScenes
        val isBatch = deleteTargets.size > 1
        val singleTitle = remember(deleteTargets) {
            deleteTargets.firstOrNull()?.let { SavedSceneSortEngine.resolveDisplayedCardTitle(it) }.orEmpty()
        }
        com.example.ui.components.SettingsConfirmBottomSheet(
            title = if (isBatch) {
                stringResource(R.string.saved_delete_many_title, deleteTargets.size)
            } else {
                stringResource(R.string.saved_delete_one_title)
            },
            message = if (isBatch) {
                stringResource(R.string.saved_delete_many_message, deleteTargets.size)
            } else {
                stringResource(R.string.saved_delete_one_message, singleTitle)
            },
            confirmLabel = stringResource(R.string.saved_delete_confirm),
            cancelLabel = stringResource(R.string.saved_delete_cancel),
            isDanger = true,
            dismissOnConfirm = true,
            iconRole = AppIconRole.DELETE,
            cancelTestTag = "saved_cancel_delete_button",
            confirmTestTag = "saved_confirm_delete_button",
            onConfirm = {
                viewModel.deleteSavedScenes(deleteTargets) { removedCount ->
                    if (isSelectionMode) {
                        exitSelectionMode()
                    }
                    val msg = if (removedCount == 1) {
                        appContext.getString(R.string.saved_toast_removed_one)
                    } else {
                        appContext.getString(R.string.saved_toast_removed_many, removedCount)
                    }
                    Toast.makeText(appContext, msg, Toast.LENGTH_SHORT).show()
                }
            },
            onDismissRequest = { pendingDeleteSceneIds = emptySet() },
            modifier = Modifier.testTag("saved_delete_confirm_dialog")
        )
    }

    if (showDirectPlaySheet) {
        val dismissDirectPlaySheet = {
            showDirectPlaySheet = false
            directPlayStep = SavedDirectPlayStep.MENU
            externalStreamUrlError = null
        }

        SettingsModalBottomSheet(
            title = stringResource(
                if (directPlayStep == SavedDirectPlayStep.MENU) R.string.saved_direct_play_menu_title
                else R.string.saved_direct_play_url_title
            ),
            subtitle = stringResource(
                if (directPlayStep == SavedDirectPlayStep.MENU) R.string.saved_direct_play_menu_subtitle
                else R.string.saved_direct_play_url_subtitle
            ),
            onDismissRequest = dismissDirectPlaySheet,
            modifier = Modifier.testTag("saved_direct_play_sheet")
        ) {
            val animatedDismissDirectPlay = com.example.ui.components.LocalBottomSheetDismiss.current ?: dismissDirectPlaySheet
            BackHandler(
                enabled = !com.example.ui.components.LocalBottomSheetIsDismissing.current &&
                    directPlayStep != SavedDirectPlayStep.MENU
            ) {
                externalStreamUrlError = null
                directPlayStep = SavedDirectPlayStep.MENU
            }
            AnimatedContent(
                targetState = directPlayStep,
                transitionSpec = {
                    if (targetState == SavedDirectPlayStep.EXTERNAL_URL) {
                        (fadeIn(tween(220)) + slideInVertically(tween(240)) { it / 12 }) togetherWith
                            fadeOut(tween(150))
                    } else {
                        fadeIn(tween(200)) togetherWith fadeOut(tween(150))
                    }
                },
                label = "saved_direct_play_step_transition"
            ) { step ->
                when (step) {
                    SavedDirectPlayStep.MENU -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                        ) {
                            GroupedCard {
                                SettingsBottomSheetOptionRow(
                                    title = stringResource(R.string.saved_direct_play_local_title),
                                    subtitle = stringResource(R.string.saved_direct_play_local_subtitle),
                                    iconRole = AppIconRole.VIDEO_LIBRARY,
                                    onClick = {
                                        animatedDismissDirectPlay()
                                        viewModel.suppressNextBackgroundLock()
                                        runCatching {
                                            localVideoPickerLauncher.launch(arrayOf("video/*"))
                                        }.onFailure {
                                            viewModel.clearBackgroundLockSuppression()
                                            Toast.makeText(
                                                appContext,
                                                appContext.getString(R.string.saved_toast_picker_error),
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    },
                                    modifier = Modifier.testTag("saved_direct_play_local_option")
                                )
                                SettingsDivider()
                                SettingsBottomSheetOptionRow(
                                    title = stringResource(R.string.saved_direct_play_external_title),
                                    subtitle = stringResource(R.string.saved_direct_play_external_subtitle),
                                    iconRole = AppIconRole.URL_LINK,
                                    onClick = {
                                        externalStreamUrlError = null
                                        directPlayStep = SavedDirectPlayStep.EXTERNAL_URL
                                    },
                                    modifier = Modifier.testTag("saved_direct_play_url_option")
                                )
                            }
                        }
                    }

                    SavedDirectPlayStep.EXTERNAL_URL -> {
                        val settingsColors = rememberSettingsColors()
                        val submitExternalUrl = {
                            val err = viewModel.playExternalStreamUrl(externalStreamUrlInput)
                            if (err == null) {
                                externalStreamUrlInput = ""
                                animatedDismissDirectPlay()
                            } else {
                                externalStreamUrlError = err
                            }
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            OutlinedTextField(
                                value = externalStreamUrlInput,
                                onValueChange = {
                                    externalStreamUrlInput = it
                                    if (externalStreamUrlError != null) {
                                        externalStreamUrlError = null
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("saved_external_stream_url_input"),
                                placeholder = {
                                    Text(
                                        text = stringResource(R.string.saved_direct_play_placeholder),
                                        color = palette.textMuted,
                                        fontSize = 14.sp
                                    )
                                },
                                singleLine = true,
                                isError = externalStreamUrlError != null,
                                shape = RoundedCornerShape(14.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedTextColor = palette.textPrimary,
                                    unfocusedTextColor = palette.textPrimary,
                                    focusedContainerColor = settingsColors.cardContainer,
                                    unfocusedContainerColor = settingsColors.cardContainer,
                                    focusedBorderColor = accent,
                                    unfocusedBorderColor = palette.border,
                                    errorBorderColor = MaterialTheme.colorScheme.error,
                                    cursorColor = accent
                                ),
                                trailingIcon = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (externalStreamUrlInput.isNotEmpty()) {
                                            IconButton(
                                                onClick = {
                                                    externalStreamUrlInput = ""
                                                    externalStreamUrlError = null
                                                },
                                                modifier = Modifier.testTag("saved_external_stream_clear_button")
                                            ) {
                                                Icon(
                                                    imageVector = appIcon(AppIconRole.CANCEL_CLOSE),
                                                    contentDescription = stringResource(R.string.saved_direct_play_clear_cd),
                                                    tint = palette.textMuted,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        }
                                        IconButton(
                                            onClick = {
                                                val clip = clipboardManager.getText()?.text?.trim().orEmpty()
                                                if (clip.isNotEmpty()) {
                                                    externalStreamUrlInput = clip
                                                    externalStreamUrlError = null
                                                } else {
                                                    Toast.makeText(
                                                        appContext,
                                                        appContext.getString(R.string.saved_toast_clipboard_empty),
                                                        Toast.LENGTH_SHORT
                                                    ).show()
                                                }
                                            },
                                            modifier = Modifier.testTag("saved_external_stream_paste_button")
                                        ) {
                                            Icon(
                                                imageVector = appIcon(AppIconRole.PASTE),
                                                contentDescription = stringResource(R.string.saved_direct_play_paste_cd),
                                                tint = accent,
                                                modifier = Modifier.size(19.dp)
                                            )
                                        }
                                    }
                                },
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Uri,
                                    imeAction = ImeAction.Go
                                ),
                                keyboardActions = KeyboardActions(
                                    onGo = { submitExternalUrl() }
                                )
                            )

                            if (!externalStreamUrlError.isNullOrBlank()) {
                                Text(
                                    text = externalStreamUrlError.orEmpty(),
                                    color = MaterialTheme.colorScheme.error,
                                    fontSize = 12.5.sp,
                                    modifier = Modifier.padding(horizontal = 4.dp)
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        externalStreamUrlError = null
                                        directPlayStep = SavedDirectPlayStep.MENU
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .testTag("saved_external_stream_back_button"),
                                    shape = CircleShape,
                                    border = BorderStroke(1.dp, palette.border)
                                ) {
                                    Text(
                                        text = stringResource(R.string.saved_direct_play_back),
                                        color = palette.textPrimary,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 14.sp
                                    )
                                }

                                Button(
                                    onClick = submitExternalUrl,
                                    enabled = externalStreamUrlInput.isNotBlank(),
                                    modifier = Modifier
                                        .weight(1.4f)
                                        .height(48.dp)
                                        .testTag("saved_external_stream_play_button"),
                                    shape = CircleShape,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = accent,
                                        contentColor = onAccentColor,
                                        disabledContainerColor = accent.copy(alpha = 0.35f),
                                        disabledContentColor = onAccentColor.copy(alpha = 0.7f)
                                    )
                                ) {
                                    Icon(
                                        imageVector = appIcon(AppIconRole.PLAY),
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = stringResource(R.string.saved_direct_play_now),
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 14.sp
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
