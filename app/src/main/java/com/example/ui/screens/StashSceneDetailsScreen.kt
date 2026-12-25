package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.R
import com.example.data.local.entity.parseStudioLogoConfigs
import com.example.network.StashPerformer
import com.example.network.StashScene
import com.example.ui.EmbeddedSceneStreams
import com.example.ui.MainViewModel
import com.example.ui.ScreenState
import com.example.ui.components.AppMotion
import com.example.ui.components.AppTophead
import com.example.ui.components.DownloadQualityPickerSheet
import com.example.ui.components.GroupedCard
import com.example.ui.components.NavIconType
import com.example.ui.components.SettingsBottomSheetActionRow
import com.example.ui.components.SettingsBottomSheetDragHandle
import com.example.ui.components.SettingsBottomSheetOptionRow
import com.example.ui.components.SettingsDivider
import com.example.ui.components.SettingsModalBottomSheet
import com.example.ui.components.StreamLinksSheetContent
import com.example.ui.components.isAppLightTheme
import com.example.ui.components.rememberSettingsColors
import com.example.ui.theme.LocalAccentColor
import com.example.ui.theme.LocalBetaTestPrivacy
import com.example.ui.theme.LocalVaultPalette
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.appIcon
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Clean, high-polish StashDB Scene Details screen matching the exact design language
 * and structure from the user request and screenshot.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun StashSceneDetailsScreen(
    viewModel: MainViewModel,
    scene: StashScene,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val palette = LocalVaultPalette.current
    val accent = LocalAccentColor.current
    val isBetaTest = LocalBetaTestPrivacy.current

    com.example.ui.components.SafeScreenBackHandler(onBack = onBack)

    var currentScene by remember(scene.id) { mutableStateOf(sanitizeDetailsScene(scene)) }
    LaunchedEffect(scene) {
        currentScene = mergeEnrichedSceneMetadata(currentScene, sanitizeDetailsScene(scene))
    }
    val latestCurrentScene by rememberUpdatedState(currentScene)

    val currentSettings by viewModel.settings.collectAsStateWithLifecycle()
    val latestSettings by rememberUpdatedState(currentSettings)

    val allLinks by viewModel.allLinks.collectAsStateWithLifecycle()
    val allActors by viewModel.allActors.collectAsStateWithLifecycle()
    val savedCatalogScenes by viewModel.savedCatalogScenes.collectAsStateWithLifecycle()
    val sessionSceneStreams by viewModel.sessionSceneStreams.collectAsStateWithLifecycle()

    var showDownloadQualitySheet by rememberSaveable(currentScene.id) { mutableStateOf(false) }
    var showCompletedDownloadSheet by rememberSaveable(currentScene.id) { mutableStateOf(false) }
    var showStreamLinksSheet by rememberSaveable(currentScene.id) { mutableStateOf(false) }
    var pendingUnfollowPerformerKey by rememberSaveable(currentScene.id) { mutableStateOf<String?>(null) }
    var pendingUnfollowStudioName by rememberSaveable(currentScene.id) { mutableStateOf<String?>(null) }
    var pendingUnfollowStudioId by rememberSaveable(currentScene.id) { mutableStateOf<String?>(null) }
    var pendingUnfollowStudioIsJav by rememberSaveable(currentScene.id) { mutableStateOf(false) }
    var selectedSexMexPerformerKey by rememberSaveable(currentScene.id) { mutableStateOf<String?>(null) }
    var directPreviewPhotoIndex by rememberSaveable(currentScene.id) { mutableStateOf<Int?>(null) }

    val activeSceneDownload by remember(viewModel, currentScene.id) {
        viewModel.downloadsBySceneId
            .map { it[currentScene.id] }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = viewModel.downloadsBySceneId.value[currentScene.id])

    LaunchedEffect(showCompletedDownloadSheet, activeSceneDownload) {
        if (showCompletedDownloadSheet && activeSceneDownload == null) {
            showCompletedDownloadSheet = false
        }
    }

    // Shared studio logo state resolved once across hero badge & studio hierarchy section
    var sharedResolvedPrimaryLogoUrl by remember(currentScene.id) { mutableStateOf<String?>(null) }

    val studioLogoConfigs = remember(currentSettings.studioLogoConfigsJson) {
        parseStudioLogoConfigs(currentSettings.studioLogoConfigsJson)
    }

    val manualLinkForScene = remember(allLinks, currentScene.id, scene.id) {
        val idsToCheck = setOf(currentScene.id.trim().lowercase(Locale.US), scene.id.trim().lowercase(Locale.US)).filter { it.isNotEmpty() }
        allLinks.firstOrNull { link ->
            link.stashDbId.isNullOrBlank() && link.id.trim().lowercase(Locale.US) in idsToCheck
        }
    }
    val latestManualLink by rememberUpdatedState(manualLinkForScene)

    LaunchedEffect(savedCatalogScenes, manualLinkForScene) {
        if (manualLinkForScene != null) {
            val updated = savedCatalogScenes.firstOrNull {
                it.id.trim().equals(manualLinkForScene.id.trim(), ignoreCase = true)
            }
            if (updated != null && updated != currentScene) {
                currentScene = mergeEnrichedSceneMetadata(currentScene, updated)
            }
        }
    }

    val isPornhubScene = remember(
        currentScene.id,
        currentScene.studioId,
        currentScene.studioName,
        currentScene.studioUrl,
        currentScene.sceneUrls
    ) {
        com.example.network.StudioTrailerExtractor.isPornhubScene(currentScene)
    }
    val isXhamsterScene = remember(
        currentScene.id,
        currentScene.studioId,
        currentScene.studioName,
        currentScene.studioUrl,
        currentScene.sceneUrls
    ) {
        com.example.network.isXhamsterCatalogScene(currentScene)
    }
    val isCatalogueNativeAvatarScene = isPornhubScene || isXhamsterScene

    val effectiveSceneForExtractors = remember(currentScene, allActors) {
        com.example.data.util.ActorPhotoFraming.applyActorNameOverrides(currentScene, allActors)
    }
    val latestEffectiveScene by rememberUpdatedState(effectiveSceneForExtractors)

    var photosetResult by remember(scene.id, isCatalogueNativeAvatarScene) {
        mutableStateOf(
            if (isCatalogueNativeAvatarScene) null
            else com.example.network.Vipercrape.getCachedPhotosetForScene(effectiveSceneForExtractors)
        )
    }

    val transitionSettledState = com.example.ui.components.LocalScreenTransitionSettledState.current

    val effectivePerformerNamesKey = remember(effectiveSceneForExtractors) {
        (effectiveSceneForExtractors.femalePerformers + effectiveSceneForExtractors.allPerformers)
            .map { it.name.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString(",")
    }

    LaunchedEffect(scene.id) {
        com.example.ui.components.awaitScreenTransitionSettled(transitionSettledState)
        viewModel.markSceneNotificationsAsRead(scene.id)
    }

    var initialPhotosetAttempted by remember(scene.id) { mutableStateOf(false) }
    var lastPhotosetPerformerKey by remember(scene.id) { mutableStateOf<String?>(null) }

    LaunchedEffect(scene.id) {
        com.example.ui.components.awaitScreenTransitionSettled(transitionSettledState)
        val activeSettings = latestSettings
        val baseScene = latestCurrentScene
        if (isCatalogueNativeAvatarScene) {
            photosetResult = null
            initialPhotosetAttempted = true
            if (isPornhubScene) {
                val phUrl = com.example.util.PornhubCoverCache.resolveVideoPageUrl(baseScene)
                val cachedHd = viewModel.getCachedPornhubHdCover(baseScene)
                if (!cachedHd.isNullOrBlank() && cachedHd != latestCurrentScene.coverUrl) {
                    val prevCover = latestCurrentScene.coverUrl?.takeIf { it.isNotBlank() && it != cachedHd }
                    currentScene = latestCurrentScene.copy(
                        coverUrl = cachedHd,
                        fallbackCoverUrl = prevCover ?: latestCurrentScene.fallbackCoverUrl
                    )
                }
                val snapshotBeforeFetch = latestCurrentScene
                val needsWatchPageMeta = cachedHd.isNullOrBlank() ||
                    snapshotBeforeFetch.durationSeconds == null ||
                    snapshotBeforeFetch.previewVideoUrl.isNullOrBlank()
                if (!phUrl.isNullOrBlank() && needsWatchPageMeta) {
                    val meta = runCatching {
                        com.example.network.VideoResolvers.extractPornhubMetadata(phUrl)
                    }.getOrNull()
                    if (meta != null && isActive) {
                        val currentSnap = latestCurrentScene
                        viewModel.cacheResolvedPornhubWatchMetadata(currentSnap, meta)
                        val hdCover = meta.coverUrl?.trim()?.takeIf { it.startsWith("http", ignoreCase = true) }
                        val resolvedDur = meta.durationSeconds?.takeIf { it > 0 }
                        val resolvedPreview = meta.previewVideoUrl?.trim()?.takeIf { it.startsWith("http", ignoreCase = true) }
                        val resolvedFallback = currentSnap.coverUrl?.takeIf {
                            !hdCover.isNullOrBlank() && it.isNotBlank() && it != hdCover
                        } ?: currentSnap.fallbackCoverUrl
                        currentScene = currentSnap.copy(
                            coverUrl = hdCover ?: currentSnap.coverUrl,
                            fallbackCoverUrl = resolvedFallback,
                            durationSeconds = currentSnap.durationSeconds ?: resolvedDur,
                            previewVideoUrl = currentSnap.previewVideoUrl?.takeIf { it.isNotBlank() } ?: resolvedPreview
                        )
                    }
                }
            }
            return@LaunchedEffect
        }
        val isJavStash = baseScene.isJavStash
        val key = if (isJavStash) {
            activeSettings.javstashApiKey.ifBlank { com.example.data.TestDefaults.JAVSTASH_KEY }
        } else {
            activeSettings.stashDbApiKey.ifBlank { com.example.data.TestDefaults.STASHDB_KEY }
        }
        val isSexMexScene = !isJavStash && (
            baseScene.studioId.equals("sexmex", ignoreCase = true) ||
                baseScene.studioName.equals("SexMex", ignoreCase = true) ||
                baseScene.id.contains("sexmex", ignoreCase = true)
            )

        try {
            if (isSexMexScene) {
                val initialSnapshot = latestEffectiveScene
                val initialHasInfo = initialSnapshot.femalePerformers.isNotEmpty() ||
                    initialSnapshot.allPerformers.isNotEmpty() ||
                    initialSnapshot.title.isNotBlank()
                val initialPhotosetDeferred = if (photosetResult == null && initialHasInfo) {
                    async {
                        com.example.network.Vipercrape.extractPhotosetForScene(
                            scene = initialSnapshot,
                            preferOriginalDirect = activeSettings.highQualityJavPhotoset
                        )
                    }
                } else {
                    null
                }

                val enrichedSexMex = com.example.network.StashDbApiService.enrichScenePerformersFromStashDb(latestCurrentScene, key)
                if (isActive) {
                    currentScene = mergeEnrichedSceneMetadata(latestCurrentScene, enrichedSexMex)
                }
                val updatedEffectiveScene = latestEffectiveScene
                val initialExtracted = initialPhotosetDeferred?.await()
                if (isActive && photosetResult == null && initialExtracted != null && initialExtracted.items.isNotEmpty()) {
                    photosetResult = initialExtracted
                }
                val needsRetry = isActive && photosetResult == null &&
                    (initialPhotosetDeferred == null || hasNewPhotosetSearchInputs(initialSnapshot, updatedEffectiveScene))
                if (needsRetry) {
                    val extracted = com.example.network.Vipercrape.extractPhotosetForScene(
                        scene = updatedEffectiveScene,
                        preferOriginalDirect = latestSettings.highQualityJavPhotoset
                    )
                    if (isActive && photosetResult == null && extracted != null && extracted.items.isNotEmpty()) {
                        photosetResult = extracted
                    }
                }
            } else {
                val initialSnapshot = latestEffectiveScene
                val initialIsJav = com.example.network.StashDbApiService.isJavScene(initialSnapshot)
                val initialHasJavInputs = initialIsJav && (
                    !com.example.network.StashDbApiService.extractStrictJavCode(initialSnapshot).isNullOrBlank() ||
                        com.example.network.Vipercrape.extractJavContentIds(initialSnapshot).isNotEmpty() ||
                        (initialSnapshot.isJavStash && !com.example.network.StashDbApiService.extractJavCode(initialSnapshot.code, initialSnapshot.title).isNullOrBlank())
                    )
                val initialHasWesternInputs = !initialIsJav && (
                    initialSnapshot.femalePerformers.isNotEmpty() ||
                        initialSnapshot.allPerformers.isNotEmpty() ||
                        initialSnapshot.title.isNotBlank()
                    )
                val initialPhotosetDeferred = if (photosetResult == null && (initialHasJavInputs || initialHasWesternInputs)) {
                    async {
                        com.example.network.Vipercrape.extractPhotosetForScene(
                            scene = initialSnapshot,
                            preferOriginalDirect = activeSettings.highQualityJavPhotoset
                        )
                    }
                } else {
                    null
                }

                val snapForFetch = latestCurrentScene
                if (latestManualLink == null && (
                        snapForFetch.studioUrl.isNullOrBlank() ||
                            snapForFetch.director.isNullOrBlank() ||
                            snapForFetch.details.isNullOrBlank() ||
                            snapForFetch.parentStudioName.isNullOrBlank() ||
                            snapForFetch.code.isNullOrBlank() ||
                            snapForFetch.tagNames.isEmpty() ||
                            snapForFetch.durationSeconds == null
                        )
                ) {
                    val res = com.example.network.StashDbApiService.fetchSceneById(
                        id = scene.id,
                        apiKey = key,
                        isJavStash = isJavStash,
                        blockMalePerformers = latestSettings.blockMalePerformers
                    )
                    val full = res.getOrNull()
                    if (full != null && isActive) {
                        currentScene = mergeEnrichedSceneMetadata(latestCurrentScene, full)
                    }
                }

                val updatedEffectiveScene = latestEffectiveScene
                val initialExtracted = initialPhotosetDeferred?.await()
                if (isActive && photosetResult == null && initialExtracted != null && initialExtracted.items.isNotEmpty()) {
                    photosetResult = initialExtracted
                }
                val needsRetry = isActive && photosetResult == null &&
                    (initialPhotosetDeferred == null || hasNewPhotosetSearchInputs(initialSnapshot, updatedEffectiveScene))
                if (needsRetry) {
                    val extracted = com.example.network.Vipercrape.extractPhotosetForScene(
                        scene = updatedEffectiveScene,
                        preferOriginalDirect = latestSettings.highQualityJavPhotoset
                    )
                    if (isActive && photosetResult == null && extracted != null && extracted.items.isNotEmpty()) {
                        photosetResult = extracted
                    }
                }
            }
        } finally {
            lastPhotosetPerformerKey = effectivePerformerNamesKey
            initialPhotosetAttempted = true
        }
    }

    LaunchedEffect(scene.id, initialPhotosetAttempted, effectivePerformerNamesKey) {
        if (!initialPhotosetAttempted || isCatalogueNativeAvatarScene) return@LaunchedEffect
        if (photosetResult != null || effectivePerformerNamesKey == lastPhotosetPerformerKey) return@LaunchedEffect
        lastPhotosetPerformerKey = effectivePerformerNamesKey
        val extracted = com.example.network.Vipercrape.extractPhotosetForScene(
            scene = latestEffectiveScene,
            preferOriginalDirect = latestSettings.highQualityJavPhotoset
        )
        if (isActive && photosetResult == null && extracted != null && extracted.items.isNotEmpty()) {
            photosetResult = extracted
        }
    }

    LaunchedEffect(currentScene) {
        viewModel.updateResolvedSceneMetadata(currentScene)
    }

    val isSaved = remember(savedCatalogScenes, allLinks, currentScene, scene) {
        com.example.data.util.SceneSavePolicy.isSceneSaved(currentScene, savedCatalogScenes, allLinks) ||
            com.example.data.util.SceneSavePolicy.isSceneSaved(scene, savedCatalogScenes, allLinks)
    }

    val embeddedStreams = remember(currentScene, allLinks, sessionSceneStreams) {
        viewModel.getEmbeddedStreamsForScene(currentScene, allLinks, sessionSceneStreams)
    }

    val latestEmbeddedStreams by rememberUpdatedState(embeddedStreams)

    var showStreamSaveModeDialog by rememberSaveable(currentScene.id) { mutableStateOf(false) }
    var draftMagnetHD by rememberSaveable(currentScene.id) { mutableStateOf(embeddedStreams.magnetHD) }
    var draftMagnet4K by rememberSaveable(currentScene.id) { mutableStateOf(embeddedStreams.magnet4K) }
    var draftUrlHD by rememberSaveable(currentScene.id) { mutableStateOf(embeddedStreams.urlHD) }
    var draftUrl4K by rememberSaveable(currentScene.id) { mutableStateOf(embeddedStreams.url4K) }
    var draftMagnetVR by rememberSaveable(currentScene.id) { mutableStateOf(embeddedStreams.magnetVR) }
    var draftUrlVR by rememberSaveable(currentScene.id) { mutableStateOf(embeddedStreams.urlVR) }
    var seededDraftForSheet by remember(currentScene.id) { mutableStateOf(false) }

    LaunchedEffect(showStreamLinksSheet, currentScene.id, embeddedStreams) {
        if (showStreamLinksSheet) {
            val isDraftEmpty = draftMagnetHD.isBlank() && draftMagnet4K.isBlank() &&
                draftUrlHD.isBlank() && draftUrl4K.isBlank() &&
                draftMagnetVR.isBlank() && draftUrlVR.isBlank()
            if (!seededDraftForSheet || isDraftEmpty) {
                draftMagnetHD = embeddedStreams.magnetHD
                draftMagnet4K = embeddedStreams.magnet4K
                draftUrlHD = embeddedStreams.urlHD
                draftUrl4K = embeddedStreams.url4K
                draftMagnetVR = embeddedStreams.magnetVR
                draftUrlVR = embeddedStreams.urlVR
                seededDraftForSheet = true
            }
        } else {
            seededDraftForSheet = false
        }
    }

    if (showStreamLinksSheet) {
        val settingsColors = rememberSettingsColors()
        com.example.ui.components.UnifiedAnimatedBottomSheet(
            onDismissRequest = { showStreamLinksSheet = false },
            containerColor = settingsColors.sheetBackground,
            contentColor = settingsColors.textPrimary,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            scrimColor = Color.Black.copy(alpha = if (settingsColors.isLight) 0.40f else 0.65f),
            dragHandle = { SettingsBottomSheetDragHandle(colors = settingsColors) },
            modifier = Modifier.testTag("scene_details_stream_bottom_sheet")
        ) {
            val animatedDismiss = com.example.ui.components.LocalBottomSheetDismiss.current ?: { showStreamLinksSheet = false }
            StreamLinksSheetContent(
                magnetHD = draftMagnetHD,
                onMagnetHDChange = { draftMagnetHD = it },
                magnet4K = draftMagnet4K,
                onMagnet4KChange = { draftMagnet4K = it },
                urlHD = draftUrlHD,
                onUrlHDChange = { draftUrlHD = it },
                url4K = draftUrl4K,
                onUrl4KChange = { draftUrl4K = it },
                magnetVR = draftMagnetVR,
                onMagnetVRChange = { draftMagnetVR = it },
                urlVR = draftUrlVR,
                onUrlVRChange = { draftUrlVR = it },
                onCancel = animatedDismiss,
                onSave = { showStreamSaveModeDialog = true },
                modifier = Modifier
                    .animateContentSize(animationSpec = AppMotion.DefaultIntSizeSpec)
                    .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
            )
        }
    }

    if (showStreamSaveModeDialog) {
        val pendingStreams = EmbeddedSceneStreams(
            magnetHD = draftMagnetHD.trim(),
            magnet4K = draftMagnet4K.trim(),
            urlHD = draftUrlHD.trim(),
            url4K = draftUrl4K.trim(),
            magnetVR = draftMagnetVR.trim(),
            urlVR = draftUrlVR.trim()
        )
        val settingsColors = rememberSettingsColors()
        SettingsModalBottomSheet(
            title = stringResource(R.string.scene_details_save_streams_title),
            subtitle = stringResource(R.string.scene_details_save_streams_subtitle),
            onDismissRequest = { showStreamSaveModeDialog = false },
            colors = settingsColors
        ) {
            GroupedCard(
                colors = settingsColors,
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 16.dp)
            ) {
                Text(
                    text = stringResource(R.string.scene_details_save_streams_message),
                    color = settingsColors.textSecondary,
                    fontSize = 14.sp,
                    lineHeight = 20.sp
                )
            }
            Spacer(modifier = Modifier.height(14.dp))
            SettingsBottomSheetActionRow(
                secondaryLabel = stringResource(R.string.scene_details_watch_only),
                onSecondaryClick = {
                    viewModel.attachStreamsForWatchOnly(currentScene, pendingStreams)
                    showStreamSaveModeDialog = false
                    showStreamLinksSheet = false
                    showDownloadQualitySheet = false
                    viewModel.cancelDownloadPreparation()
                    Toast.makeText(
                        context,
                        context.getString(R.string.scene_details_streams_attached_toast),
                        Toast.LENGTH_SHORT
                    ).show()
                },
                primaryLabel = stringResource(R.string.scene_details_save_scene_and_links),
                onPrimaryClick = {
                    viewModel.saveSceneWithEmbeddedStreams(currentScene, pendingStreams)
                    showStreamSaveModeDialog = false
                    showStreamLinksSheet = false
                    showDownloadQualitySheet = false
                    viewModel.cancelDownloadPreparation()
                    Toast.makeText(
                        context,
                        context.getString(R.string.scene_details_streams_saved_toast),
                        Toast.LENGTH_SHORT
                    ).show()
                },
                useAccentPrimary = true,
                secondaryTestTag = "stream_dialog_watch_only",
                primaryTestTag = "stream_dialog_save_scene_and_links",
                colors = settingsColors
            )
        }
    }

    if (showDownloadQualitySheet) {
        val downloadPreparationState by viewModel.downloadPreparationState.collectAsStateWithLifecycle()
        DownloadQualityPickerSheet(
            sceneTitle = currentScene.title,
            preparationState = downloadPreparationState,
            onDismiss = {
                showDownloadQualitySheet = false
                viewModel.cancelDownloadPreparation()
            },
            onRetry = {
                viewModel.prepareSceneDownloadOptions(currentScene)
            },
            onOpenStreamLinks = {
                showDownloadQualitySheet = false
                viewModel.cancelDownloadPreparation()
                showStreamLinksSheet = true
            },
            onOpenSettings = {
                showDownloadQualitySheet = false
                viewModel.cancelDownloadPreparation()
                viewModel.navigateTo(ScreenState.Settings)
            },
            onConfirmDownload = { selectedOption, allOptions ->
                showDownloadQualitySheet = false
                viewModel.cancelDownloadPreparation()
                viewModel.enqueuePreparedDownload(
                    scene = currentScene,
                    selectedOption = selectedOption,
                    allOptions = allOptions
                ) { outcome ->
                    val label = if (!selectedOption.isMagnet && !selectedOption.hosterName.isNullOrBlank()) {
                        selectedOption.hosterName
                    } else {
                        selectedOption.qualityKey
                    }
                    val msg = when (outcome) {
                        MainViewModel.EnqueueDownloadOutcome.QUEUED ->
                            context.getString(R.string.scene_details_download_queued_toast, label)
                        MainViewModel.EnqueueDownloadOutcome.REQUEUED ->
                            context.getString(R.string.scene_details_download_requeued_toast, label)
                        MainViewModel.EnqueueDownloadOutcome.ALREADY_IN_QUEUE ->
                            context.getString(R.string.scene_details_download_already_queued_toast)
                        MainViewModel.EnqueueDownloadOutcome.ALREADY_COMPLETED ->
                            context.getString(R.string.scene_details_download_already_completed_toast)
                    }
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }
            },
            onConfirmAlbumClips = { parentOption, selectedClips ->
                showDownloadQualitySheet = false
                viewModel.cancelDownloadPreparation()
                viewModel.enqueueAlbumClipsDownload(
                    scene = currentScene,
                    parentOption = parentOption,
                    selectedClips = selectedClips
                ) { queuedCount, skippedCount ->
                    val msg = when {
                        queuedCount == 0 ->
                            context.getString(R.string.scene_details_clips_already_queued_toast)
                        queuedCount == 1 && skippedCount == 0 ->
                            context.getString(R.string.scene_details_clips_queued_one_toast)
                        skippedCount > 0 ->
                            context.getString(R.string.scene_details_clips_queued_partial_toast, queuedCount, skippedCount)
                        else ->
                            context.getString(R.string.scene_details_clips_queued_all_toast, queuedCount)
                    }
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }
            },
            inlineStreamLinksContent = { onClose ->
                LaunchedEffect(currentScene.id) {
                    val fresh = latestEmbeddedStreams
                    draftMagnetHD = fresh.magnetHD
                    draftMagnet4K = fresh.magnet4K
                    draftUrlHD = fresh.urlHD
                    draftUrl4K = fresh.url4K
                    draftMagnetVR = fresh.magnetVR
                    draftUrlVR = fresh.urlVR
                }
                StreamLinksSheetContent(
                    magnetHD = draftMagnetHD,
                    onMagnetHDChange = { draftMagnetHD = it },
                    magnet4K = draftMagnet4K,
                    onMagnet4KChange = { draftMagnet4K = it },
                    urlHD = draftUrlHD,
                    onUrlHDChange = { draftUrlHD = it },
                    url4K = draftUrl4K,
                    onUrl4KChange = { draftUrl4K = it },
                    magnetVR = draftMagnetVR,
                    onMagnetVRChange = { draftMagnetVR = it },
                    urlVR = draftUrlVR,
                    onUrlVRChange = { draftUrlVR = it },
                    onCancel = onClose,
                    onSave = { showStreamSaveModeDialog = true }
                )
            }
        )
    }

    if (showCompletedDownloadSheet) {
        activeSceneDownload?.let { activeDownload ->
            val settingsColors = rememberSettingsColors()
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            SettingsModalBottomSheet(
                title = stringResource(R.string.scene_details_offline_ready_title),
                subtitle = com.example.downloads.DownloadStorage.formatBytes(activeDownload.totalBytes),
                onDismissRequest = { showCompletedDownloadSheet = false },
                sheetState = sheetState,
                colors = settingsColors
            ) {
                GroupedCard(colors = settingsColors) {
                    SettingsBottomSheetOptionRow(
                        title = stringResource(R.string.scene_details_play_offline),
                        subtitle = com.example.downloads.DownloadStorage.formatBytes(activeDownload.totalBytes),
                        iconRole = AppIconRole.PLAY,
                        selected = true,
                        colors = settingsColors,
                        trailing = {},
                        onClick = {
                            showCompletedDownloadSheet = false
                            viewModel.playDownloadedScene(activeDownload) {
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.scene_details_offline_missing_toast),
                                    Toast.LENGTH_SHORT
                                ).show()
                                viewModel.retryDownload(activeDownload.id)
                            }
                        }
                    )
                    SettingsDivider(colors = settingsColors)
                    SettingsBottomSheetOptionRow(
                        title = stringResource(R.string.scene_details_open_downloads),
                        iconRole = AppIconRole.DOWNLOAD_LIST,
                        showChevron = true,
                        colors = settingsColors,
                        onClick = {
                            showCompletedDownloadSheet = false
                            viewModel.navigateTo(ScreenState.Downloads)
                        }
                    )
                }
            }
        }
    }

    val isCurrentSceneSexMex = remember(
        currentScene.id,
        currentScene.isJavStash,
        currentScene.studioId,
        currentScene.studioName
    ) {
        !currentScene.isJavStash && (
            currentScene.studioId.equals("sexmex", ignoreCase = true) ||
                currentScene.studioName.equals("SexMex", ignoreCase = true) ||
                currentScene.id.contains("sexmex", ignoreCase = true)
            )
    }
    val isStashDbOrJavStashScene = !isCurrentSceneSexMex

    val allPerformers = remember(currentScene, currentSettings.blockMalePerformers) {
        val list = if (currentScene.allPerformers.isNotEmpty()) {
            currentScene.allPerformers
        } else {
            currentScene.femalePerformers
        }
        list
            .filter { it.name.trim().isNotEmpty() }
            .filter { com.example.network.StashDbApiService.isPerformerAllowed(it, currentSettings.blockMalePerformers) }
            .distinctBy { it.id.ifBlank { it.name.trim().lowercase(Locale.US) } }
    }

    val pendingUnfollowPerformer = remember(pendingUnfollowPerformerKey, allPerformers) {
        val keyVal = pendingUnfollowPerformerKey ?: return@remember null
        allPerformers.firstOrNull {
            it.id.ifBlank { it.name.trim().lowercase(Locale.US) } == keyVal
        }
    }
    val selectedSexMexPerformer = remember(selectedSexMexPerformerKey, allPerformers) {
        val keyVal = selectedSexMexPerformerKey ?: return@remember null
        allPerformers.firstOrNull {
            it.id.ifBlank { it.name.trim().lowercase(Locale.US) } == keyVal
        }
    }

    val formattedDuration = remember(currentScene.durationSeconds) {
        formatDurationSeconds(currentScene.durationSeconds)
    }

    val pornhubHdCoverState = LocalPornhubHdCoverState.current
    val resolvedDominantCoverUrl = remember(
        isPornhubScene,
        pornhubHdCoverState.hdCoversByViewKey,
        currentScene.id,
        currentScene.coverUrl,
        currentScene.studioUrl,
        currentScene.sceneUrls
    ) {
        val hdOverride = if (isPornhubScene) pornhubHdCoverState.resolveHdCover(currentScene) else null
        hdOverride?.takeIf { it.isNotBlank() }
            ?: currentScene.coverUrl?.trim().orEmpty()
    }
    remember(context) {
        com.example.ui.components.SceneDetailsCardStylePreferences.hydrate(context)
        true
    }
    val stageCardsEnabled by com.example.ui.components.SceneDetailsCardStylePreferences.stageCardsEnabled
        .collectAsStateWithLifecycle()
    val dominantColorSource by com.example.ui.components.SceneDetailsCardStylePreferences.dominantColorSource
        .collectAsStateWithLifecycle()
    val keepStageCardWhilePlaying by com.example.ui.components.SceneDetailsCardStylePreferences.keepStageCardWhilePlaying
        .collectAsStateWithLifecycle()
    val hidePlayButton by com.example.ui.components.SceneDetailsCardStylePreferences.hidePlayButton
        .collectAsStateWithLifecycle()

    val resolvedDominantStudioLogoUrl = remember(
        currentScene.studioLogo,
        currentScene.studioName,
        currentScene.parentStudioName,
        currentScene.studioId,
        currentScene.id,
        sharedResolvedPrimaryLogoUrl,
        isPornhubScene,
        isXhamsterScene
    ) {
        val rawStudioName = currentScene.studioName?.trim().orEmpty()
            .ifEmpty { currentScene.parentStudioName?.trim().orEmpty() }
        val fallbackPlatformLogo = when {
            isPornhubScene ||
                rawStudioName.equals("PornHub", ignoreCase = true) ||
                currentScene.studioId.equals("pornhub", ignoreCase = true) ->
                com.example.network.PornhubScraper.PORNHUB_LANDSCAPE_LOGO_URL
            isXhamsterScene ||
                rawStudioName.equals("xHamster", ignoreCase = true) ||
                currentScene.studioId.equals("xhamster", ignoreCase = true) ->
                com.example.network.XhamsterCatalogScraper.XHAMSTER_LOGO_URL
            rawStudioName.equals("SexMex", ignoreCase = true) ||
                currentScene.studioId.equals("sexmex", ignoreCase = true) ||
                currentScene.id.contains("sexmex", ignoreCase = true) ->
                com.example.network.SexMexScraper.SEXMEX_LOGO_URL
            else -> null
        }
        currentScene.studioLogo?.trim()?.takeIf { it.isNotEmpty() }
            ?: sharedResolvedPrimaryLogoUrl?.trim()?.takeIf { it.isNotEmpty() }
            ?: com.example.network.StashDbApiService.getCachedStudioLogo(rawStudioName)?.takeIf { it.isNotBlank() }
            ?: fallbackPlatformLogo
            ?: ""
    }
    val dominantPrimaryUrl = if (
        dominantColorSource == com.example.ui.components.DominantColorSource.STUDIO_LOGO &&
        resolvedDominantStudioLogoUrl.isNotBlank()
    ) {
        resolvedDominantStudioLogoUrl
    } else {
        resolvedDominantCoverUrl
    }
    val dominantFallbackUrl = if (
        dominantColorSource == com.example.ui.components.DominantColorSource.STUDIO_LOGO
    ) {
        resolvedDominantCoverUrl.ifBlank { currentScene.fallbackCoverUrl }
    } else {
        currentScene.fallbackCoverUrl
    }
    val dominantPalette = com.example.ui.components.rememberSceneDominantPalette(
        coverUrl = dominantPrimaryUrl,
        fallbackCoverUrl = dominantFallbackUrl,
        enabled = currentSettings.sceneDetailsDominantColor,
        themePalette = palette,
        fallbackPalette = null
    )
    val useDominantTheme = currentSettings.sceneDetailsDominantColor && dominantPalette.isExtracted
    val applyDominantBackdrop = currentSettings.sceneDetailsDominantColor
    val stageIsLight = isAppLightTheme()
    // Activate Stage-Style card geometry from Frame 0 whenever Dominant Color + Stage-Style
    // are enabled so cards never shrink/jump from full-bleed after async color extraction completes.
    val useStageCardsStyle = applyDominantBackdrop && stageCardsEnabled
    val effectiveHeaderTint = if (useDominantTheme) dominantPalette.onContainerColor else palette.textPrimary
    val effectiveTextPrimary = if (useDominantTheme) dominantPalette.onContainerColor else palette.textPrimary
    val effectiveTextSecondary = if (useDominantTheme) dominantPalette.onContainerSecondaryColor else palette.textSecondary
    val backdropBrush = remember(
        dominantPalette.topBackdropColor,
        dominantPalette.midBackdropColor,
        dominantPalette.bottomBackdropColor
    ) {
        Brush.verticalGradient(
            0.0f to dominantPalette.topBackdropColor,
            0.42f to dominantPalette.midBackdropColor,
            1.0f to dominantPalette.bottomBackdropColor
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .then(
                if (applyDominantBackdrop) {
                    Modifier.background(backdropBrush)
                } else {
                    Modifier.background(palette.bg)
                }
            )
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = Color.Transparent,
            topBar = {
                AppTophead(
                    title = stringResource(R.string.scene_details_title),
                    navIconType = NavIconType.BACK,
                    onNavClick = onBack,
                    showBorder = false,
                    containerColor = if (applyDominantBackdrop) dominantPalette.headerColor else null,
                    titleColor = if (useDominantTheme) dominantPalette.onContainerColor else null,
                    actions = {
                        if (manualLinkForScene != null) {
                            com.example.ui.components.HeaderActionIconButton(
                                onClick = {
                                    viewModel.navigateTo(ScreenState.AddEditLink(linkId = manualLinkForScene.id))
                                },
                                modifier = Modifier.testTag("scene_details_edit_manual_button")
                            ) { iconSize, _ ->
                                Icon(
                                    imageVector = appIcon(AppIconRole.EDIT),
                                    contentDescription = stringResource(R.string.scene_details_edit_scene_cd),
                                    tint = effectiveHeaderTint,
                                    modifier = Modifier.size(iconSize)
                                )
                            }
                        }

                        com.example.ui.components.HeaderActionIconButton(
                            onClick = { showStreamLinksSheet = true },
                            modifier = Modifier.testTag("scene_details_add_streams_button")
                        ) { iconSize, _ ->
                            Icon(
                                imageVector = appIcon(AppIconRole.EDIT, isActive = embeddedStreams.hasAnyStream),
                                contentDescription = stringResource(R.string.scene_details_add_streams_cd),
                                tint = effectiveHeaderTint,
                                modifier = Modifier.size(iconSize)
                            )
                        }

                        SceneDetailsDownloadActionButton(
                            viewModel = viewModel,
                            currentScene = currentScene,
                            iconTint = effectiveHeaderTint,
                            onShowCompletedSheet = { showCompletedDownloadSheet = true },
                            onShowQualitySheet = {
                                showDownloadQualitySheet = true
                                viewModel.prepareSceneDownloadOptions(currentScene)
                            }
                        )

                        com.example.ui.components.HeaderActionIconButton(
                            onClick = { viewModel.quickSaveHomeCatalogScene(currentScene) },
                            modifier = Modifier.testTag("scene_details_save_top_button")
                        ) { iconSize, _ ->
                            Icon(
                                imageVector = appIcon(AppIconRole.BOOKMARK, isActive = isSaved),
                                contentDescription = if (isSaved) {
                                    stringResource(R.string.scene_details_saved_cd)
                                } else {
                                    stringResource(R.string.scene_details_save_cd)
                                },
                                tint = effectiveHeaderTint,
                                modifier = Modifier.size(iconSize)
                            )
                        }
                    }
                )
            }
        ) { paddingValues ->
            val sceneDetailsScrollState = com.example.ui.components.rememberRestorableScrollState(
                scrollKey = "scene_details_${currentScene.id}",
                viewModel = viewModel
            )
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .verticalScroll(sceneDetailsScrollState)
                    .testTag("stash_scene_details_container")
            ) {
                SceneDetailsHeroSection(
                    viewModel = viewModel,
                    currentScene = currentScene,
                    isPornhubScene = isPornhubScene,
                    isXhamsterScene = isXhamsterScene,
                    isCatalogueNativeAvatarScene = isCatalogueNativeAvatarScene,
                    logoOnDetails = true,
                    javstashApiKey = currentSettings.javstashApiKey,
                    enableVideoPlayerGestures = true,
                    lockInlinePlayerPortrait = true,
                    sharedResolvedPrimaryLogoUrl = sharedResolvedPrimaryLogoUrl,
                    onPrimaryLogoResolved = { url ->
                        if (!url.isNullOrBlank()) {
                            sharedResolvedPrimaryLogoUrl = url
                        }
                    },
                    useStageCardsStyle = useStageCardsStyle,
                    stageIsLight = stageIsLight,
                    keepStageCardWhilePlaying = keepStageCardWhilePlaying,
                    dominantPlayButtonColor = if (useDominantTheme) dominantPalette.playButtonColor else null,
                    onDominantPlayButtonColor = if (useDominantTheme) dominantPalette.onPlayButtonColor else null,
                    hidePlayButton = hidePlayButton
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                ) {
                    val untitledFallback = stringResource(R.string.scene_details_untitled)
                    val displayTitle = remember(currentScene.isJavStash, currentScene.code, currentScene.title, untitledFallback) {
                        if (currentScene.isJavStash) {
                            com.example.network.StashDbApiService.extractJavCode(currentScene.code, currentScene.title)
                                ?.takeIf { it.isNotBlank() }
                                ?: currentScene.title.ifBlank { untitledFallback }
                        } else {
                            currentScene.title.ifBlank { untitledFallback }
                        }
                    }
                    Text(
                        text = displayTitle,
                        color = effectiveTextPrimary,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 28.sp,
                        modifier = Modifier.testTag("scene_details_title")
                    )

                    val dateText = currentScene.date?.takeIf { it.isNotBlank() }
                    val isUpcomingScene = remember(currentScene.date) {
                        com.example.data.util.SceneReleasePolicy.isUpcomingScene(currentScene)
                    }
                    if (dateText != null || formattedDuration != null || isUpcomingScene) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("scene_details_date_time_row"),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f, fill = false)
                            ) {
                                if (!dateText.isNullOrBlank()) {
                                    Text(
                                        text = dateText,
                                        color = if (isUpcomingScene) accent else effectiveTextSecondary,
                                        fontSize = 14.sp,
                                        fontWeight = if (isUpcomingScene) FontWeight.SemiBold else FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.testTag("scene_details_date_text")
                                    )
                                }
                                if (isUpcomingScene) {
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = accent.copy(alpha = 0.14f),
                                        border = androidx.compose.foundation.BorderStroke(
                                            width = 0.8.dp,
                                            color = accent.copy(alpha = 0.34f)
                                        ),
                                        modifier = Modifier.testTag("scene_details_prerelease_badge")
                                    ) {
                                        Text(
                                            text = stringResource(R.string.scene_details_prerelease),
                                            color = accent,
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            letterSpacing = 0.2.sp,
                                            maxLines = 1,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.5.dp)
                                        )
                                    }
                                }
                            }
                            if (!formattedDuration.isNullOrBlank()) {
                                Spacer(modifier = Modifier.width(12.dp))
                                Text(
                                    text = formattedDuration,
                                    color = effectiveTextSecondary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    modifier = Modifier.testTag("scene_details_duration_text")
                                )
                            }
                        }
                    }

                    SceneDetailsDescriptionSection(
                        rawDetails = currentScene.details,
                        isPornhubScene = isPornhubScene,
                        translateDescriptions = currentSettings.translateDescriptions,
                        descriptionTargetLang = currentSettings.descriptionTargetLang
                    )

                    val photosetItems = if (isPornhubScene) emptyList() else photosetResult?.items.orEmpty()
                    SceneDetailsPhotosetSection(
                        viewModel = viewModel,
                        currentScene = currentScene,
                        photosetItems = photosetItems,
                        isPornhubScene = isPornhubScene,
                        highQualityJavPhotoset = currentSettings.highQualityJavPhotoset,
                        isBetaTest = isBetaTest,
                        onOpenFullGallery = {
                            viewModel.openScenePhotoset(
                                scene = currentScene,
                                items = photosetItems,
                                initialPreviewIndex = null
                            )
                        },
                        onOpenPhotoIndex = { idx -> directPreviewPhotoIndex = idx },
                        useStageCardsStyle = useStageCardsStyle,
                        stageIsLight = stageIsLight
                    )

                    SceneDetailsPerformersSection(
                        viewModel = viewModel,
                        currentScene = currentScene,
                        allPerformers = allPerformers,
                        isCatalogueNativeAvatarScene = isCatalogueNativeAvatarScene,
                        isCurrentSceneSexMex = isCurrentSceneSexMex,
                        isStashDbOrJavStashScene = isStashDbOrJavStashScene,
                        isBetaTest = isBetaTest,
                        javstashApiKey = currentSettings.javstashApiKey,
                        stashDbApiKey = currentSettings.stashDbApiKey,
                        onRequestUnfollowPerformer = { perf ->
                            pendingUnfollowPerformerKey = perf.id.ifBlank { perf.name.trim().lowercase(Locale.US) }
                        },
                        onSelectSexMexPerformer = { perf, _, _ ->
                            selectedSexMexPerformerKey = perf.id.ifBlank { perf.name.trim().lowercase(Locale.US) }
                        },
                        headingColor = effectiveTextPrimary,
                        nameColor = effectiveTextPrimary
                    )

                    SceneDetailsStudioSectionContainer(
                        viewModel = viewModel,
                        currentScene = currentScene,
                        studioLogoConfigs = studioLogoConfigs,
                        isBetaTest = isBetaTest,
                        isStashDbOrJavStashScene = isStashDbOrJavStashScene,
                        stashDbApiKey = currentSettings.stashDbApiKey,
                        javstashApiKey = currentSettings.javstashApiKey,
                        sharedResolvedPrimaryLogoUrl = sharedResolvedPrimaryLogoUrl,
                        onPrimaryLogoResolved = { url ->
                            if (!url.isNullOrBlank()) {
                                sharedResolvedPrimaryLogoUrl = url
                            }
                        },
                        onRequestUnfollowStudio = { studioId, studioName, isJavStash ->
                            pendingUnfollowStudioId = studioId
                            pendingUnfollowStudioName = studioName
                            pendingUnfollowStudioIsJav = isJavStash
                        }
                    )

                    if (currentScene.tagNames.isNotEmpty()) {
                        SceneDetailsTagsSection(
                            sceneId = currentScene.id,
                            tags = currentScene.tagNames,
                            onTagClick = { tagName ->
                                viewModel.openHomeCatalogTag(currentScene, tagName)
                            },
                            useStageCardsStyle = useStageCardsStyle,
                            stageIsLight = stageIsLight,
                            headingColor = effectiveTextPrimary,
                            dominantCardColor = if (useDominantTheme) dominantPalette.cardColor else null,
                            dominantChipColor = if (useDominantTheme) dominantPalette.chipColor else null,
                            dominantContentColor = if (useDominantTheme) dominantPalette.onContainerColor else null
                        )
                    }

                    val targetStudioUrl = remember(
                        currentScene.studioUrl,
                        currentScene.sceneUrls,
                        currentScene.studioName,
                        currentScene.parentStudioName,
                        currentScene.id
                    ) {
                        com.example.network.StashDbApiService.selectBestStudioUrlForScene(currentScene)
                    }

                    if (targetStudioUrl != null) {
                        Spacer(modifier = Modifier.height(24.dp))
                        Text(
                            text = stringResource(R.string.scene_details_links_heading),
                            color = effectiveTextPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(10.dp))

                        val linkCardShape = RoundedCornerShape(
                            if (useStageCardsStyle) {
                                com.example.ui.components.SceneStageCardTokens.CornerRadius
                            } else {
                                10.dp
                            }
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(linkCardShape)
                                .then(
                                    if (useStageCardsStyle) {
                                        Modifier
                                            .background(
                                                com.example.ui.components.SceneStageCardTokens.cardBrush(stageIsLight)
                                            )
                                            .border(
                                                width = com.example.ui.components.SceneStageCardTokens.BorderWidth,
                                                color = com.example.ui.components.SceneStageCardTokens.borderColor(stageIsLight),
                                                shape = linkCardShape
                                            )
                                    } else {
                                        Modifier
                                    }
                                )
                                .clickable {
                                    val parsed = runCatching { Uri.parse(targetStudioUrl.trim()) }.getOrNull()
                                    val scheme = parsed?.scheme?.lowercase(Locale.US)
                                    if (parsed != null && (scheme == "http" || scheme == "https")) {
                                        try {
                                            val intent = Intent(Intent.ACTION_VIEW, parsed)
                                            context.startActivity(intent)
                                        } catch (_: Exception) {
                                            Toast.makeText(
                                                context,
                                                context.getString(R.string.scene_details_cannot_open_link),
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    } else {
                                        Toast.makeText(
                                            context,
                                            context.getString(R.string.scene_details_cannot_open_link),
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                }
                                .padding(
                                    horizontal = if (useStageCardsStyle) 14.dp else 0.dp,
                                    vertical = if (useStageCardsStyle) 12.dp else 10.dp
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Icon(
                                imageVector = appIcon(AppIconRole.STUDIO),
                                contentDescription = stringResource(R.string.scene_details_studio_link_cd),
                                tint = effectiveTextPrimary,
                                modifier = Modifier.size(24.dp)
                            )

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.scene_details_studio_heading),
                                    color = effectiveTextPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = targetStudioUrl,
                                    color = effectiveTextSecondary,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    val navBarBottomInset = LocalNavBarBottomInset.current
                    Spacer(
                        modifier = Modifier
                            .navigationBarsPadding()
                            .height(navBarBottomInset)
                    )
                }
            }
        }

        selectedSexMexPerformer?.let { chosen ->
            SexMexPerformerBrowseBottomSheet(
                onDismiss = { selectedSexMexPerformerKey = null },
                onBrowseStashDb = {
                    selectedSexMexPerformerKey = null
                    viewModel.openHomeCatalogActor(currentScene, chosen)
                },
                onBrowseSexMex = {
                    selectedSexMexPerformerKey = null
                    viewModel.openSexMexPerformer(chosen)
                }
            )
        }

        pendingUnfollowPerformer?.let { perf ->
            val cleanName = cleanPerformerName(perf.name).ifBlank { perf.name }
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            val settingsColors = rememberSettingsColors()
            SettingsModalBottomSheet(
                title = stringResource(R.string.scene_details_unfollow_title),
                subtitle = stringResource(R.string.scene_details_unfollow_actor_subtitle, cleanName),
                onDismissRequest = { pendingUnfollowPerformerKey = null },
                sheetState = sheetState,
                colors = settingsColors,
                modifier = Modifier.testTag("unfollow_performer_sheet")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Button(
                        onClick = {
                            viewModel.toggleSaveActor(perf)
                            pendingUnfollowPerformerKey = null
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("confirm_unfollow_performer_button")
                    ) {
                        Text(stringResource(R.string.scene_details_unfollow_confirm), fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(
                        onClick = { pendingUnfollowPerformerKey = null },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.scene_details_cancel), color = settingsColors.textPrimary)
                    }
                    Spacer(modifier = Modifier.height(24.dp))
                }
            }
        }

        pendingUnfollowStudioName?.let { studioName ->
            val studioIdToUnfollow = pendingUnfollowStudioId
            val isJavToUnfollow = pendingUnfollowStudioIsJav
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            val settingsColors = rememberSettingsColors()
            SettingsModalBottomSheet(
                title = stringResource(R.string.scene_details_unfollow_title),
                subtitle = stringResource(R.string.scene_details_unfollow_studio_subtitle, studioName),
                onDismissRequest = {
                    pendingUnfollowStudioName = null
                    pendingUnfollowStudioId = null
                    pendingUnfollowStudioIsJav = false
                },
                sheetState = sheetState,
                colors = settingsColors,
                modifier = Modifier.testTag("unfollow_studio_sheet")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Button(
                        onClick = {
                            viewModel.toggleSaveStudio(
                                studioId = studioIdToUnfollow,
                                studioName = studioName,
                                isJavStash = isJavToUnfollow
                            )
                            pendingUnfollowStudioName = null
                            pendingUnfollowStudioId = null
                            pendingUnfollowStudioIsJav = false
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("confirm_unfollow_studio_button")
                    ) {
                        Text(stringResource(R.string.scene_details_unfollow_confirm), fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(
                        onClick = {
                            pendingUnfollowStudioName = null
                            pendingUnfollowStudioId = null
                            pendingUnfollowStudioIsJav = false
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.scene_details_cancel), color = settingsColors.textPrimary)
                    }
                    Spacer(modifier = Modifier.height(24.dp))
                }
            }
        }

        val previewPhotos = photosetResult?.items.orEmpty()
        var retainedDirectPreviewIndex by rememberSaveable(currentScene.id) { mutableStateOf(0) }
        LaunchedEffect(directPreviewPhotoIndex) {
            if (directPreviewPhotoIndex != null) {
                retainedDirectPreviewIndex = directPreviewPhotoIndex ?: 0
            }
        }
        AnimatedVisibility(
            visible = directPreviewPhotoIndex != null && previewPhotos.isNotEmpty(),
            enter = AppMotion.DefaultFadeIn,
            exit = AppMotion.DefaultFadeOut,
            modifier = Modifier
                .fillMaxSize()
                .zIndex(60f)
        ) {
            val startIdx = (directPreviewPhotoIndex ?: retainedDirectPreviewIndex)
                .coerceIn(0, (previewPhotos.size - 1).coerceAtLeast(0))
            val previewPerformers = remember(currentScene.femalePerformers, allPerformers) {
                currentScene.femalePerformers.ifEmpty { allPerformers }
            }
            key(startIdx) {
                PhotosetPreviewOverlay(
                    viewModel = viewModel,
                    items = previewPhotos,
                    femalePerformers = previewPerformers,
                    isJavStash = currentScene.isJavStash,
                    initialIndex = startIdx,
                    onClose = { directPreviewPhotoIndex = null }
                )
            }
        }
    }
}

/**
 * Isolates `downloadsBySceneId` observation to the single 32dp top-bar icon so active download
 * progress updates do not recompose the rest of Scene Details.
 */
@Composable
private fun SceneDetailsDownloadActionButton(
    viewModel: MainViewModel,
    currentScene: StashScene,
    iconTint: Color,
    onShowCompletedSheet: () -> Unit,
    onShowQualitySheet: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val palette = LocalVaultPalette.current
    val accent = LocalAccentColor.current

    val sceneDownload by remember(viewModel, currentScene.id) {
        viewModel.downloadsBySceneId
            .map { it[currentScene.id] }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = viewModel.downloadsBySceneId.value[currentScene.id])

    val download = sceneDownload
    val isDownloadActive = download != null &&
        com.example.data.local.entity.DownloadStatus.isPendingOrActive(download.status)
    val isDownloadCompleted = download?.status == com.example.data.local.entity.DownloadStatus.COMPLETED

    com.example.ui.components.HeaderActionIconButton(
        onClick = {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            when {
                isDownloadCompleted -> onShowCompletedSheet()
                isDownloadActive -> viewModel.navigateTo(ScreenState.Downloads)
                else -> onShowQualitySheet()
            }
        },
        modifier = Modifier.testTag("scene_details_download_top_button")
    ) { iconSize, showCircles ->
        Box(
            modifier = Modifier.size(if (showCircles) 28.dp else 32.dp),
            contentAlignment = Alignment.Center
        ) {
            if (download != null && download.status == com.example.data.local.entity.DownloadStatus.DOWNLOADING) {
                val frac = (download.progressPercent / 100f).coerceIn(0f, 1f)
                CircularProgressIndicator(
                    progress = { frac },
                    modifier = Modifier.size(if (showCircles) 24.dp else 28.dp),
                    color = accent,
                    trackColor = palette.border,
                    strokeWidth = 2.4.dp
                )
                Text(
                    text = "${download.progressPercent}",
                    color = accent,
                    fontSize = 8.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            } else if (isDownloadActive) {
                CircularProgressIndicator(
                    modifier = Modifier.size(if (showCircles) 22.dp else 26.dp),
                    color = accent,
                    trackColor = palette.border,
                    strokeWidth = 2.dp
                )
                Icon(
                    imageVector = appIcon(AppIconRole.DOWNLOAD, isActive = true),
                    contentDescription = stringResource(R.string.scene_details_download_queued_cd),
                    tint = accent,
                    modifier = Modifier.size(if (showCircles) 12.dp else 14.dp)
                )
            } else {
                Icon(
                    imageVector = if (isDownloadCompleted) {
                        appIcon(AppIconRole.CHECK_CIRCLE, isActive = true)
                    } else {
                        appIcon(AppIconRole.DOWNLOAD)
                    },
                    contentDescription = if (isDownloadCompleted) {
                        stringResource(R.string.scene_details_downloaded_offline_cd)
                    } else {
                        stringResource(R.string.scene_details_download_scene_cd)
                    },
                    tint = if (isDownloadCompleted) accent else iconTint,
                    modifier = Modifier.size(iconSize)
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SexMexPerformerBrowseBottomSheet(
    onDismiss: () -> Unit,
    onBrowseStashDb: () -> Unit,
    onBrowseSexMex: () -> Unit
) {
    val accent = LocalAccentColor.current
    val palette = LocalVaultPalette.current
    val settingsColors = rememberSettingsColors()
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val circleBg = if (settingsColors.isLight) settingsColors.buttonContainer else palette.cardBg

    SettingsModalBottomSheet(
        title = stringResource(R.string.scene_details_browse_performer_title),
        subtitle = stringResource(R.string.scene_details_browse_performer_subtitle),
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        colors = settingsColors,
        modifier = Modifier.testTag("sexmex_performer_browse_sheet")
    ) {
        GroupedCard(colors = settingsColors) {
            SettingsBottomSheetOptionRow(
                title = stringResource(R.string.scene_details_browse_stashdb),
                showChevron = true,
                colors = settingsColors,
                leadingContent = {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(settingsColors.buttonContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = appIcon(AppIconRole.STORAGE),
                            contentDescription = stringResource(R.string.scene_details_source_stashdb),
                            tint = accent,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                },
                modifier = Modifier.testTag("sexmex_browse_option_stashdb"),
                onClick = onBrowseStashDb
            )

            SettingsDivider(colors = settingsColors)

            SettingsBottomSheetOptionRow(
                title = stringResource(R.string.scene_details_browse_sexmex),
                showChevron = true,
                colors = settingsColors,
                leadingContent = {
                    val sexMexLogoReq = remember(context) {
                        ImageRequest.Builder(context)
                            .data(com.example.network.SexMexScraper.SEXMEX_LOGO_URL)
                            .size(96, 96)
                            .crossfade(true)
                            .build()
                    }
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(circleBg)
                            .border(1.dp, settingsColors.divider, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        AsyncImage(
                            model = sexMexLogoReq,
                            contentDescription = stringResource(R.string.scene_details_source_sexmex),
                            placeholder = painterResource(id = R.drawable.ic_sexmex),
                            error = painterResource(id = R.drawable.ic_sexmex),
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(6.dp)
                        )
                    }
                },
                modifier = Modifier.testTag("sexmex_browse_option_sexmex"),
                onClick = onBrowseSexMex
            )
        }
    }
}

/**
 * Merges incoming scene metadata without discarding previously enriched fields (details, director,
 * parentStudioName, studioUrl, studioLogo, coverUrl, fallbackCoverUrl, previewVideoUrl, rawTitle,
 * code, performers, or sceneUrls) for the same scene ID.
 */
internal fun sanitizeDetailsScene(scene: StashScene): StashScene {
    val sexMexClean = com.example.network.SexMexScraper.sanitizeSexMexScenePerformers(scene)
    if (!com.example.network.StashDbApiService.isExplicitlyNonJavSource(sexMexClean)) return sexMexClean
    val needsReset = sexMexClean.isJavStash ||
        sexMexClean.femalePerformers.any { it.isJavStash } ||
        sexMexClean.allPerformers.any { it.isJavStash }
    if (!needsReset) return sexMexClean
    return sexMexClean.copy(
        isJavStash = false,
        femalePerformers = sexMexClean.femalePerformers.map { if (it.isJavStash) it.copy(isJavStash = false) else it },
        allPerformers = sexMexClean.allPerformers.map { if (it.isJavStash) it.copy(isJavStash = false) else it }
    )
}

internal fun mergeEnrichedSceneMetadata(existing: StashScene, incoming: StashScene): StashScene {
    val cleanIncoming = sanitizeDetailsScene(incoming)
    val cleanExisting = sanitizeDetailsScene(existing)
    if (cleanExisting.id != cleanIncoming.id) return cleanIncoming
    if (cleanExisting == cleanIncoming) return cleanExisting

    val incomingDetails = cleanIncoming.details?.trim().orEmpty()
    val existingDetails = cleanExisting.details?.trim().orEmpty()
    val bestDetails = when {
        incomingDetails.isBlank() -> cleanExisting.details
        existingDetails.isBlank() -> cleanIncoming.details
        incomingDetails.length >= existingDetails.length -> cleanIncoming.details
        else -> cleanExisting.details
    }

    val incomingCover = cleanIncoming.coverUrl?.trim()?.takeIf { it.isNotBlank() }
    val existingCover = cleanExisting.coverUrl?.trim()?.takeIf { it.isNotBlank() }
    val existingWasUpgraded = !cleanExisting.fallbackCoverUrl.isNullOrBlank() &&
        existingCover != null &&
        incomingCover != null &&
        incomingCover.equals(cleanExisting.fallbackCoverUrl?.trim(), ignoreCase = true)
    val bestCover = if (existingWasUpgraded) existingCover else (incomingCover ?: existingCover)
    val bestFallbackCover = if (existingWasUpgraded) {
        cleanExisting.fallbackCoverUrl
    } else {
        cleanIncoming.fallbackCoverUrl?.takeIf { it.isNotBlank() } ?: cleanExisting.fallbackCoverUrl
    }

    val merged = cleanIncoming.copy(
        title = cleanIncoming.title.takeIf { it.isNotBlank() } ?: cleanExisting.title,
        rawTitle = cleanIncoming.rawTitle?.takeIf { it.isNotBlank() } ?: cleanExisting.rawTitle,
        details = bestDetails,
        date = cleanIncoming.date?.takeIf { it.isNotBlank() } ?: cleanExisting.date,
        coverUrl = bestCover,
        fallbackCoverUrl = bestFallbackCover,
        previewVideoUrl = cleanIncoming.previewVideoUrl?.takeIf { it.isNotBlank() } ?: cleanExisting.previewVideoUrl,
        studioId = cleanIncoming.studioId?.takeIf { it.isNotBlank() } ?: cleanExisting.studioId,
        studioName = cleanIncoming.studioName?.takeIf { it.isNotBlank() } ?: cleanExisting.studioName,
        studioLogo = cleanIncoming.studioLogo?.takeIf { it.isNotBlank() } ?: cleanExisting.studioLogo,
        studioUrl = cleanIncoming.studioUrl?.takeIf { it.isNotBlank() } ?: cleanExisting.studioUrl,
        parentStudioId = cleanIncoming.parentStudioId?.takeIf { it.isNotBlank() } ?: cleanExisting.parentStudioId,
        parentStudioName = cleanIncoming.parentStudioName?.takeIf { it.isNotBlank() } ?: cleanExisting.parentStudioName,
        director = cleanIncoming.director?.takeIf { it.isNotBlank() } ?: cleanExisting.director,
        code = cleanIncoming.code?.takeIf { it.isNotBlank() } ?: cleanExisting.code,
        durationSeconds = cleanIncoming.durationSeconds ?: cleanExisting.durationSeconds,
        femalePerformers = cleanIncoming.femalePerformers.ifEmpty { cleanExisting.femalePerformers },
        allPerformers = cleanIncoming.allPerformers.ifEmpty { cleanExisting.allPerformers },
        tagNames = cleanIncoming.tagNames.ifEmpty { cleanExisting.tagNames },
        sceneUrls = (cleanIncoming.sceneUrls + cleanExisting.sceneUrls)
            .distinctBy { it.url.trim().lowercase(Locale.US) }
    )
    return sanitizeDetailsScene(merged)
}

private val parenAliasRegex = Regex("\\s*\\([^)]*\\)")
private val bracketAliasRegex = Regex("\\s*\\[[^]]*\\]")
private const val MAX_CLEAN_PERFORMER_CACHE_SIZE = 512
private val cleanPerformerNameLru = object : LinkedHashMap<String, String>(128, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean {
        return size > MAX_CLEAN_PERFORMER_CACHE_SIZE
    }
}
private val cleanPerformerNameLock = Any()

/**
 * Strips aliases or descriptions in parentheses or brackets from performer names.
 * e.g. "Joseph Justice (GI Joev)" -> "Joseph Justice"
 */
fun cleanPerformerName(name: String): String {
    if (name.isEmpty()) return ""
    synchronized(cleanPerformerNameLock) {
        cleanPerformerNameLru[name]?.let { return it }
    }
    val cleaned = if (!name.contains('(') && !name.contains('[')) {
        name.trim()
    } else {
        name
            .replace(parenAliasRegex, "")
            .replace(bracketAliasRegex, "")
            .trim()
    }
    synchronized(cleanPerformerNameLock) {
        cleanPerformerNameLru[name] = cleaned
    }
    return cleaned
}

/**
 * Formats duration in seconds to "MM:SS" or "H:MM:SS".
 */
fun formatDurationSeconds(seconds: Int?): String? {
    if (seconds == null || seconds <= 0) return null
    val hours = seconds / 3600
    val minutes = (seconds % 3600) / 60
    val secs = seconds % 60
    return if (hours > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, secs)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, secs)
    }
}

internal fun hasNewPhotosetSearchInputs(before: StashScene, after: StashScene): Boolean {
    if (before === after) return false
    if (!after.code.orEmpty().trim().equals(before.code.orEmpty().trim(), ignoreCase = true) && !after.code.isNullOrBlank()) return true
    if (!after.title.trim().equals(before.title.trim(), ignoreCase = true) && after.title.isNotBlank()) return true
    if (com.example.network.StashDbApiService.isJavScene(after) != com.example.network.StashDbApiService.isJavScene(before)) return true
    val beforeJavIds = com.example.network.Vipercrape.extractJavContentIds(before).toSet()
    val afterJavIds = com.example.network.Vipercrape.extractJavContentIds(after).toSet()
    if ((afterJavIds - beforeJavIds).isNotEmpty()) return true
    val beforePerformers = (before.femalePerformers + before.allPerformers)
        .map { cleanPerformerName(it.name).lowercase(Locale.US) }
        .filter { it.isNotEmpty() }
        .toSet()
    val afterPerformers = (after.femalePerformers + after.allPerformers)
        .map { cleanPerformerName(it.name).lowercase(Locale.US) }
        .filter { it.isNotEmpty() }
        .toSet()
    if ((afterPerformers - beforePerformers).isNotEmpty()) return true
    if (before.studioName.isNullOrBlank() && (!after.studioName.isNullOrBlank() || !after.parentStudioName.isNullOrBlank())) return true
    if (before.date.isNullOrBlank() && !after.date.isNullOrBlank()) return true
    val beforeViper = before.sceneUrls.any { it.url.contains("viper", ignoreCase = true) }
    val afterViper = after.sceneUrls.any { it.url.contains("viper", ignoreCase = true) }
    return !beforeViper && afterViper
}
