package com.example.data.util

import com.example.data.local.entity.ActorEntity
import com.example.network.StashPerformer
import com.example.network.StashScene
import com.example.network.Vipercrape
import com.example.util.CloudBackupCodec
import com.example.util.DecodedBackupData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ActorNameOverrideAndSyncTest {

    @Test
    fun applyActorNameOverrides_replacesNamesByStashIdAndOriginalNameWhileScopingSource() {
        val renamedStashActor = ActorEntity(
            id = "local-1",
            stashDbId = "stash-uuid-1",
            name = "Jane Effective",
            originalName = "Jane Original",
            nameUpdatedAt = 1000L,
            isJavStash = false
        )
        val renamedJavActor = ActorEntity(
            id = "local-2",
            stashDbId = "jav-uuid-2",
            name = "Yua Effective",
            originalName = "Yua Original",
            nameUpdatedAt = 2000L,
            isJavStash = true
        )

        val stashScene = StashScene(
            id = "scene-1",
            title = "Sample Scene",
            isJavStash = false,
            femalePerformers = listOf(
                StashPerformer(id = "stash-uuid-1", name = "Jane Original", isJavStash = false),
                StashPerformer(id = "unknown-id", name = "Jane Original", isJavStash = false),
                StashPerformer(id = "jav-uuid-2", name = "Yua Original", isJavStash = false)
            ),
            allPerformers = listOf(
                StashPerformer(id = "stash-uuid-1", name = "Jane Original", isJavStash = false)
            )
        )

        val overriddenStash = ActorPhotoFraming.applyActorNameOverrides(
            stashScene,
            listOf(renamedStashActor, renamedJavActor)
        )

        assertEquals("Jane Effective", overriddenStash.femalePerformers[0].name)
        assertEquals("Jane Effective", overriddenStash.femalePerformers[1].name)
        // JAV override must NOT leak onto a non-JAV StashDB scene
        assertEquals("Yua Original", overriddenStash.femalePerformers[2].name)
        assertEquals("Jane Effective", overriddenStash.allPerformers[0].name)

        val javScene = StashScene(
            id = "jav-scene-1",
            title = "SSIS-001",
            isJavStash = true,
            femalePerformers = listOf(
                StashPerformer(id = "jav-uuid-2", name = "Yua Original", isJavStash = true)
            )
        )
        val overriddenJav = ActorPhotoFraming.applyActorNameOverrides(
            javScene,
            listOf(renamedStashActor, renamedJavActor)
        )
        assertEquals("Yua Effective", overriddenJav.femalePerformers[0].name)
    }

    @Test
    fun cloudBackupCodec_roundTripsOriginalNameAndTimestamp() {
        val actor = ActorEntity(
            id = "a-1",
            stashDbId = "stash-uuid-9",
            name = "Custom Name",
            imageUrl = "https://example.com/photo.jpg",
            originalImageUrl = "https://example.com/photo.jpg",
            isJavStash = true,
            originalName = "Original Jav Name",
            nameUpdatedAt = 123456789L
        )
        val encoded = CloudBackupCodec.encode(
            links = emptyList(),
            actors = listOf(actor),
            studios = emptyList(),
            bookmarkedIds = emptySet(),
            savedCatalogScenes = emptyList(),
            compress = false
        )
        val decoded = CloudBackupCodec.decode(encoded.payload).getOrThrow()
        assertEquals(1, decoded.actors.size)
        val restored = decoded.actors.first()
        assertEquals("Custom Name", restored.name)
        assertEquals("Original Jav Name", restored.originalName)
        assertEquals(123456789L, restored.nameUpdatedAt)
        assertTrue(restored.isJavStash)
    }

    @Test
    fun smartMergeBackup_propagatesNewerRemoteRenameAndResetWithoutDuplicates() {
        val localUntouched = ActorEntity(
            id = "local-id",
            stashDbId = "stash-uuid-7",
            name = "Original Name",
            isJavStash = false,
            originalName = null,
            nameUpdatedAt = 0L
        )
        val remoteRenamed = ActorEntity(
            id = "remote-id",
            stashDbId = "stash-uuid-7",
            name = "Renamed Name",
            isJavStash = false,
            originalName = "Original Name",
            nameUpdatedAt = 5000L
        )

        val merged1 = CloudSyncSafetyEngine.smartMergeBackup(
            local = DecodedBackupData(emptyList(), listOf(localUntouched), emptyList(), emptySet(), emptyList()),
            remote = DecodedBackupData(emptyList(), listOf(remoteRenamed), emptyList(), emptySet(), emptyList()),
            preferCloudSettingsWhenLocalUnchanged = false
        )
        assertEquals(1, merged1.mergedData.actors.size)
        assertEquals("Renamed Name", merged1.mergedData.actors.first().name)
        assertEquals("Original Name", merged1.mergedData.actors.first().originalName)
        assertEquals(5000L, merged1.mergedData.actors.first().nameUpdatedAt)

        // Remote resets back to original name at a newer timestamp -> reset wins
        val remoteReset = remoteRenamed.copy(
            name = "Original Name",
            originalName = null,
            nameUpdatedAt = 9000L
        )
        val merged2 = CloudSyncSafetyEngine.smartMergeBackup(
            local = DecodedBackupData(emptyList(), listOf(remoteRenamed), emptyList(), emptySet(), emptyList()),
            remote = DecodedBackupData(emptyList(), listOf(remoteReset), emptyList(), emptySet(), emptyList()),
            preferCloudSettingsWhenLocalUnchanged = false
        )
        assertEquals(1, merged2.mergedData.actors.size)
        assertEquals("Original Name", merged2.mergedData.actors.first().name)
        assertNull(merged2.mergedData.actors.first().originalName)
        assertEquals(9000L, merged2.mergedData.actors.first().nameUpdatedAt)
    }

    @Test
    fun vipercrapeInvalidateCacheForActorNames_completesSafely() {
        Vipercrape.invalidateCacheForActorNames("Jane Original", "Jane Effective", "")
        assertTrue(true)
    }
}
