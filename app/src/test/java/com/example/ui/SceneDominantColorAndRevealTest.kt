package com.example.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.ui.graphics.Color
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.entity.SettingsEntity
import com.example.ui.components.SceneDominantColorExtractor
import com.example.ui.theme.GoonyThemePalette
import com.example.util.CloudBackupCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SceneDominantColorAndRevealTest {

    @Test
    fun extractor_prefersDominantChromaticRegionOverBlackLetterboxing() {
        val bitmap = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
        for (y in 0 until 48) {
            for (x in 0 until 48) {
                val color = if (y < 8 || y >= 40) {
                    AndroidColor.BLACK
                } else {
                    AndroidColor.rgb(200, 48, 62)
                }
                bitmap.setPixel(x, y, color)
            }
        }
        val extracted = SceneDominantColorExtractor.extractDominantColorFromBitmap(bitmap)
        assertNotNull(extracted)
        val r = AndroidColor.red(extracted!!)
        val g = AndroidColor.green(extracted)
        val b = AndroidColor.blue(extracted)
        assertTrue("Expected red-dominant color, got ($r,$g,$b)", r > g + 60 && r > b + 60)

        val darkPalette = SceneDominantColorExtractor.buildPalette(Color(extracted), GoonyThemePalette.Dark)
        assertTrue(darkPalette.isExtracted)
        assertTrue(darkPalette.headerColor.red > darkPalette.headerColor.blue)

        val lightPalette = SceneDominantColorExtractor.buildPalette(Color(extracted), GoonyThemePalette.Light)
        assertTrue(lightPalette.isExtracted)
        assertTrue(lightPalette.headerColor.red > 0.7f)
    }

    @Test
    fun migration51To52_addsSceneDetailsDominantColorColumnWithDefaultFalse() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(null)
            .callback(object : SupportSQLiteOpenHelper.Callback(51) {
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
            AppDatabase.MIGRATION_51_52.migrate(db)
            db.query("SELECT sceneDetailsDominantColor FROM app_settings WHERE id = 1").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
        } finally {
            db.close()
            helper.close()
        }
    }

    @Test
    fun cloudBackupCodec_roundTripsSceneDetailsDominantColorAndOmitsDefault() {
        val defaultEncoded = CloudBackupCodec.encode(
            links = emptyList(),
            actors = emptyList(),
            studios = emptyList(),
            bookmarkedIds = emptySet(),
            savedCatalogScenes = emptyList(),
            settings = SettingsEntity(sceneDetailsDominantColor = false),
            compress = false
        )
        assertFalse(defaultEncoded.payload.contains("\"sddc\""))
        assertFalse(CloudBackupCodec.decode(defaultEncoded.payload).getOrThrow().settings!!.sceneDetailsDominantColor)

        val enabledEncoded = CloudBackupCodec.encode(
            links = emptyList(),
            actors = emptyList(),
            studios = emptyList(),
            bookmarkedIds = emptySet(),
            savedCatalogScenes = emptyList(),
            settings = SettingsEntity(sceneDetailsDominantColor = true),
            compress = false
        )
        assertTrue(enabledEncoded.payload.contains("\"sddc\":true"))
        assertTrue(CloudBackupCodec.decode(enabledEncoded.payload).getOrThrow().settings!!.sceneDetailsDominantColor)
    }
}
