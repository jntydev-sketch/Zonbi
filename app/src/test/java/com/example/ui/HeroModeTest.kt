package com.example.ui

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.entity.ActorEntity
import com.example.data.local.entity.HeroDisplayStyle
import com.example.data.local.entity.SettingsEntity
import com.example.data.local.entity.StudioEntity
import com.example.data.util.CloudSyncSafetyEngine
import com.example.data.util.HeroModePolicy
import com.example.network.StashScene
import com.example.util.CloudBackupCodec
import com.example.util.DecodedBackupData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HeroModeTest {

    private fun sampleScene(
        id: String,
        title: String = "Scene $id",
        coverUrl: String? = "https://example.com/$id.jpg",
        fallbackCoverUrl: String? = null
    ): StashScene = StashScene(
        id = id,
        title = title,
        coverUrl = coverUrl,
        fallbackCoverUrl = fallbackCoverUrl
    )

    @Test
    fun isHeroReadyToDisplay_enforcesMinimumThreeDistinctValidCatalogues() {
        val valid = setOf("A", "B", "C", "D")

        assertFalse(HeroModePolicy.isHeroReadyToDisplay(enabled = false, selectedIds = listOf("A", "B", "C"), validAvailableIds = valid))
        assertFalse(HeroModePolicy.isHeroReadyToDisplay(enabled = true, selectedIds = listOf("A", "B"), validAvailableIds = valid))
        assertFalse(HeroModePolicy.isHeroReadyToDisplay(enabled = true, selectedIds = listOf("A", "A", "B"), validAvailableIds = valid))
        assertFalse(HeroModePolicy.isHeroReadyToDisplay(enabled = true, selectedIds = listOf("A", "B", "DELETED"), validAvailableIds = valid))

        assertTrue(HeroModePolicy.isHeroReadyToDisplay(enabled = true, selectedIds = listOf("A", "B", "C"), validAvailableIds = valid))
        assertTrue(HeroModePolicy.isHeroReadyToDisplay(enabled = true, selectedIds = listOf("A", "B", "C"), validAvailableIds = null))
    }

    @Test
    fun interleaveTrendingSlides_roundRobinsDeduplicatesSkipsBlankCoversAndRespectsCaps() {
        val scenesByCatalog = mapOf(
            "A" to listOf(
                sampleScene("1"),
                sampleScene("no-cover", coverUrl = "   ", fallbackCoverUrl = null),
                sampleScene("null-cover", coverUrl = "null", fallbackCoverUrl = " NULL "),
                sampleScene("4"),
                sampleScene("7")
            ),
            "B" to listOf(
                sampleScene("1"), // duplicate of A's scene 1
                sampleScene("2"),
                sampleScene("5", coverUrl = null, fallbackCoverUrl = "https://example.com/fb5.jpg")
            ),
            "C" to listOf(
                sampleScene("3"),
                sampleScene("6")
            )
        )

        val slides = HeroModePolicy.interleaveTrendingSlides(
            selectedCatalogIds = listOf("A", "B", "C"),
            scenesByCatalog = scenesByCatalog,
            catalogTitles = mapOf("A" to "Cat A", "B" to "Cat B", "C" to "Cat C"),
            maxPerCatalog = 2,
            maxTotal = 5
        )

        assertEquals(listOf("1", "2", "3", "4", "5"), slides.map { it.scene.id })
        assertEquals("Cat A", slides[0].catalogTitle)
        assertEquals("Cat B", slides[1].catalogTitle)
        assertEquals("Cat C", slides[2].catalogTitle)
    }

    @Test
    fun interleaveTrendingSlides_takesFourScenesFromEverySelectedCatalogue() {
        assertEquals(4, HeroModePolicy.MAX_SCENES_PER_CATALOGUE)
        assertTrue(HeroModePolicy.MAX_TOTAL_HERO_SCENES >= 20)

        val catalogIds = listOf("A", "B", "C", "D", "E")
        val scenesByCatalog = catalogIds.associateWith { catId ->
            (1..6).map { idx -> sampleScene("${catId}_$idx") }
        }

        val slides = HeroModePolicy.interleaveTrendingSlides(
            selectedCatalogIds = catalogIds,
            scenesByCatalog = scenesByCatalog
        )

        assertEquals(20, slides.size)
        for (catId in catalogIds) {
            val idsForCatalog = slides.filter { it.catalogId == catId }.map { it.scene.id }
            assertEquals(listOf("${catId}_1", "${catId}_2", "${catId}_3", "${catId}_4"), idsForCatalog)
        }
    }

    @Test
    fun removeDeletedCatalogFromHero_autoDisablesOnlyWhenDroppingBelowMinimum() {
        val withFour = SettingsEntity(
            heroModeEnabled = true,
            heroCatalogIds = listOf("STASHDB_TRENDING", "JAVSTASH_TRENDING", "SEXMEX_LATEST", "ACTOR:Alice")
        )
        val afterFirstDelete = HeroModePolicy.removeDeletedCatalogFromHero(withFour, "actor:alice")
        assertTrue(afterFirstDelete.heroModeEnabled)
        assertEquals(3, afterFirstDelete.heroCatalogIds.size)

        val afterSecondDelete = HeroModePolicy.removeDeletedCatalogFromHero(afterFirstDelete, "SEXMEX_LATEST")
        assertFalse(afterSecondDelete.heroModeEnabled)
        assertEquals(2, afterSecondDelete.heroCatalogIds.size)

        val withCaseDuplicates = SettingsEntity(
            heroModeEnabled = true,
            heroCatalogIds = listOf("STASHDB_TRENDING", "stashdb_trending", "JAVSTASH_TRENDING", "SEXMEX_LATEST")
        )
        val afterDupDelete = HeroModePolicy.removeDeletedCatalogFromHero(withCaseDuplicates, "SEXMEX_LATEST")
        assertFalse(afterDupDelete.heroModeEnabled)

        val unaffected = HeroModePolicy.removeDeletedCatalogFromHero(withFour, "STUDIO:Unknown")
        assertTrue(unaffected === withFour)
    }

    @Test
    fun buildAvailableCatalogOptions_excludesDeletedAppliesOrderCustomNamesAndDeduplicates() {
        val options = HeroModePolicy.buildAvailableCatalogOptions(
            allActors = listOf(
                ActorEntity(id = "a1", name = "Jane", isJavStash = false),
                ActorEntity(id = "a2", name = "jane", isJavStash = true)
            ),
            allStudios = listOf(
                StudioEntity(id = "s1", name = "Vixen", isJavStash = false),
                StudioEntity(id = "s2", name = "VIXEN", isJavStash = false)
            ),
            customPornhubCatalogues = emptyList(),
            customXhamsterCatalogues = emptyList(),
            deletedCatalogIds = setOf(HeroModePolicy.CATALOG_JAVSTASH_TRENDING.lowercase()),
            catalogOrder = listOf("studio:vixen", HeroModePolicy.CATALOG_SEXMEX_LATEST),
            customCatalogNames = mapOf("STUDIO:Vixen" to "Vixen Official")
        )

        assertEquals(
            listOf("STUDIO:Vixen", HeroModePolicy.CATALOG_SEXMEX_LATEST, HeroModePolicy.CATALOG_STASHDB_TRENDING, "ACTOR:Jane"),
            options.map { it.id }
        )
        assertEquals("Vixen Official", options.first().displayTitle)
        assertTrue(options.first { it.id == HeroModePolicy.CATALOG_STASHDB_TRENDING }.subtitle.contains("Latest"))
        assertTrue(options.first { it.id == HeroModePolicy.CATALOG_SEXMEX_LATEST }.subtitle.contains("Latest"))
        assertEquals(
            listOf("STUDIO:Vixen", "ACTOR:Jane"),
            HeroModePolicy.sanitizeSelectedCatalogIds(
                listOf("studio:vixen", "ACTOR:jane", "ACTOR:Jane"),
                options.map { it.id }.toSet()
            )
        )
    }

    @Test
    fun cloudBackupCodec_andSafetyMerge_preserveHeroModeSettingsNormalizeLegacyStyleAndEnforceMinimum() {
        assertEquals(listOf(HeroDisplayStyle.CARD_STAGE), HeroDisplayStyle.entries)
        assertEquals(HeroDisplayStyle.CARD_STAGE, HeroDisplayStyle.fromId("FULL_WIDTH"))
        assertEquals(HeroDisplayStyle.CARD_STAGE, HeroDisplayStyle.fromId("UNKNOWN_STYLE"))
        assertEquals(HeroDisplayStyle.CARD_STAGE, HeroDisplayStyle.fromId(null))

        val selected = listOf(
            HeroModePolicy.CATALOG_STASHDB_TRENDING,
            HeroModePolicy.CATALOG_JAVSTASH_TRENDING,
            HeroModePolicy.CATALOG_SEXMEX_LATEST
        )
        val originalSettings = SettingsEntity(
            heroModeEnabled = true,
            heroDisplayStyle = "FULL_WIDTH",
            heroCatalogIds = selected
        )

        val encoded = CloudBackupCodec.encode(
            links = emptyList(),
            actors = emptyList(),
            studios = emptyList(),
            bookmarkedIds = emptySet(),
            savedCatalogScenes = emptyList(),
            settings = originalSettings,
            compress = false
        )
        val decoded = CloudBackupCodec.decode(encoded.payload).getOrThrow()
        val restored = decoded.settings!!
        assertTrue(restored.heroModeEnabled)
        assertEquals(HeroDisplayStyle.CARD_STAGE.id, restored.heroDisplayStyle)
        assertEquals(selected, restored.heroCatalogIds)

        // If a remote backup has enabled=true but only 2 catalogues, merge must auto-disable it.
        val invalidRemote = SettingsEntity(
            heroModeEnabled = true,
            heroDisplayStyle = "FULL_WIDTH",
            heroCatalogIds = listOf("STASHDB_TRENDING", "JAVSTASH_TRENDING")
        )
        val merged = CloudSyncSafetyEngine.smartMergeBackup(
            local = DecodedBackupData(emptyList(), emptyList(), emptyList(), emptySet(), emptyList(), settings = SettingsEntity()),
            remote = DecodedBackupData(emptyList(), emptyList(), emptyList(), emptySet(), emptyList(), settings = invalidRemote),
            preferCloudSettingsWhenLocalUnchanged = true
        ).mergedData.settings!!
        assertFalse(merged.heroModeEnabled)
        assertEquals(HeroDisplayStyle.CARD_STAGE.id, merged.heroDisplayStyle)
        assertEquals(2, merged.heroCatalogIds.size)
    }

    @Test
    fun migration48To49_addsHeroModeColumnsWithExpectedDefaults() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(null)
            .callback(object : SupportSQLiteOpenHelper.Callback(48) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE app_settings (id INTEGER NOT NULL PRIMARY KEY, currentTheme TEXT NOT NULL DEFAULT 'Dark')")
                    db.execSQL("INSERT INTO app_settings (id, currentTheme) VALUES (1, 'Dark')")
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        val helper = FrameworkSQLiteOpenHelperFactory().create(config)
        val db = helper.writableDatabase
        try {
            AppDatabase.MIGRATION_48_49.migrate(db)
            db.query("SELECT heroModeEnabled, heroDisplayStyle, heroCatalogIds FROM app_settings WHERE id = 1").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
                assertEquals(HeroDisplayStyle.CARD_STAGE.id, cursor.getString(1))
                assertEquals("", cursor.getString(2))
            }
        } finally {
            db.close()
            helper.close()
        }
    }
}
