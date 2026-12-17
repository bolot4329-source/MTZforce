package com.bluequark.mtzforge

import com.bluequark.mtzforge.core.IconRecolor
import com.bluequark.mtzforge.core.ModuleIcon
import com.bluequark.mtzforge.core.MtzTheme
import com.bluequark.mtzforge.core.Raster
import com.bluequark.mtzforge.core.ThemeIcon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

class MtzForgeCoreTest {

    private fun solidIcon(bg: Int, glyph: Int): Raster {
        val r = Raster(64, 64)
        for (y in 0 until 64) {
            for (x in 0 until 64) {
                r[x, y] = if (x in 20..44 && y in 20..44) glyph else bg
            }
        }
        return r
    }

    @Test
    fun iconRecolorDetectsAndRecolorsTwoColors() {
        val blue = 0xFF3A7BD5.toInt()
        val white = 0xFFFFFFFF.toInt()
        val green = 0xFF4CAF50.toInt()
        val src = solidIcon(blue, white)

        val colors = IconRecolor.analyze(src)
        assertTrue("Expected at least 2 colors, got ${colors.palette.size}", colors.palette.size >= 2)
        assertTrue(IconRecolor.dist(colors.bg, blue) < 20.0)

        val out = IconRecolor.recolor(src, colors, mapOf(0 to green))
        assertTrue("Corner should become green", IconRecolor.dist(out[4, 4], green) < 20.0)
        assertTrue("Center glyph should stay white", IconRecolor.dist(out[32, 32], white) < 20.0)
    }

    @Test
    fun iconRecolorThemeIconNameFormatsHyperOsKeys() {
        assertEquals("com.example.app", IconRecolor.themeIconName("com.example.app", null))
        assertEquals("com.example.app.Main", IconRecolor.themeIconName("com.example.app", "com.example.app.Main"))
        assertEquals("com.example.app#org.other.Share", IconRecolor.themeIconName("com.example.app", "org.other.Share"))
    }

    @Test
    fun iconRecolorHexRoundTrip() {
        val c = IconRecolor.parseHex("#1D64D8")
        assertNotNull(c)
        assertEquals("1D64D8", IconRecolor.toHex(c!!))
        assertEquals(null, IconRecolor.parseHex("ZZZ"))
    }

    @Test
    fun mtzThemeWriteReadAndNightModulePreservation() {
        val fakePng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val out = ByteArrayOutputStream()
        MtzTheme.write(
            out = out,
            base = null,
            icons = listOf(ThemeIcon("com.android.chrome", fakePng)),
            removed = emptySet(),
            title = "Test & <Theme>",
            author = "Forge",
            previewPng = fakePng,
            modules = listOf(ModuleIcon("com.android.settings", "drawable", "ic_wifi", fakePng)),
        )
        val bytes = out.toByteArray()
        val pkgs = MtzTheme.listPackages(bytes)
        assertEquals(listOf("com.android.chrome"), pkgs)

        val tmp = File.createTempFile("mtz_test_", ".mtz")
        try {
            tmp.writeBytes(bytes)
            val read = MtzTheme.read(tmp)
            assertEquals("Test &amp; &lt;Theme&gt;", read.title)
            assertEquals(listOf("com.android.chrome"), read.appIcons().map { it.pkg })
        } finally {
            tmp.delete()
        }

        // Проверяем, что rebuildModule дублирует night-xxhdpi и night-xxxhdpi
        val modBytes = MtzTheme.rebuildModule(null, listOf(ModuleIcon("com.android.settings", "drawable", "ic_wifi", fakePng)))
        val entries = mutableSetOf<String>()
        ZipInputStream(ByteArrayInputStream(modBytes)).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                entries += e.name
            }
        }
        assertTrue(entries.contains("res/drawable-xxhdpi/ic_wifi.png"))
        assertTrue(entries.contains("res/drawable-xxxhdpi/ic_wifi.png"))
        assertTrue(entries.contains("res/drawable-night-xxhdpi/ic_wifi.png"))
        assertTrue(entries.contains("res/drawable-night-xxxhdpi/ic_wifi.png"))
    }

    @Test
    fun mtzThemeBelongsToHandlesActivitiesWithoutFalsePositives() {
        assertTrue(MtzTheme.belongsTo("res/drawable-xxhdpi/com.android.contacts.png", "com.android.contacts"))
        assertTrue(MtzTheme.belongsTo("res/drawable-xxhdpi/com.android.contacts.Dialer.png", "com.android.contacts"))
        assertFalse(MtzTheme.belongsTo("res/drawable-xxhdpi/com.android.contacts.intelligence.png", "com.android.contacts"))
        assertEquals("com.android.chrome", MtzTheme.appIconPackage("res/drawable-xxhdpi/com.android.chrome.png"))
        assertEquals(null, MtzTheme.appIconPackage("res/drawable-xxhdpi/com.android.chrome.9.png"))
        assertEquals(null, MtzTheme.appIconPackage("res/drawable-xxhdpi/com.android.chromepng"))
    }

    @Test
    fun sanitizeFileNameReplacesIllegalCharacters() {
        assertEquals("theme", ThemeApply.sanitizeFileName("   "))
        assertEquals("Blue_Quark_2_0", ThemeApply.sanitizeFileName("Blue/Quark:2*0"))
    }
}
