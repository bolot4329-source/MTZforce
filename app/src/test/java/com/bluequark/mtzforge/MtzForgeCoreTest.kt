package com.bluequark.mtzforge

import com.bluequark.mtzforge.core.IconRecolor
import com.bluequark.mtzforge.core.ModuleIcon
import com.bluequark.mtzforge.core.MtzTheme
import com.bluequark.mtzforge.core.Raster
import com.bluequark.mtzforge.core.ThemeIcon
import com.bluequark.mtzforge.shizuku.DonorMetaParser
import com.bluequark.mtzforge.shizuku.DonorOpResult
import com.bluequark.mtzforge.shizuku.DonorTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

    @Test
    fun donorMetaParserParsesHyperOs4MrmAndRejectsUnsafeIds() {
        val mrm = """
            {
              "localId": "927d5573-b4be-4e90-a2af-92ebe407cb22",
              "onlineId": null,
              "assemblyId": "535714a8-2112-4ff9-94ce-65f2b214c013",
              "productId": "535714a8-2112-4ff9-94ce-65f2b214c013",
              "hash": "a249c2c2f90af5d5afd039ddfae173493d55fed7",
              "platform": 17,
              "size": 2257560,
              "authors": {"en_US": "Teni", "fallback": "Teni"},
              "titles": {"en_US": "Moonlit Santa", "ru_RU": "Лунный Санта"},
              "descriptions": {"en_US": "Line 1\nLine 2 \"quoted\""}
            }
        """.trimIndent()
        val parsed = DonorMetaParser.parseMrm(mrm)
        assertNotNull(parsed)
        assertEquals("927d5573-b4be-4e90-a2af-92ebe407cb22", parsed!!.localId)
        assertEquals("535714a8-2112-4ff9-94ce-65f2b214c013", parsed.productId)
        assertEquals("Лунный Санта", parsed.title)
        assertEquals("Teni", parsed.author)
        assertEquals("a249c2c2f90af5d5afd039ddfae173493d55fed7", parsed.originalHash)
        assertEquals(17, parsed.platform)

        // Неподписанные локальные темы (без productId/assemblyId) и опасные пути отклоняются
        assertNull(DonorMetaParser.parseMrm("""{"localId":"1111-2222","productId":null,"assemblyId":null}"""))
        assertNull(DonorMetaParser.parseMrm("""{"localId":"../etc/passwd","productId":"535714a8-2112"}"""))
        assertFalse(DonorMetaParser.isSafeId("../bad"))
        assertTrue(DonorMetaParser.isSafeId("927d5573-b4be-4e90-a2af-92ebe407cb22"))
    }

    @Test
    fun donorMetaParserRoundTripsJsonAndOpResponses() {
        val sample = listOf(
            DonorTheme(
                localId = "927d5573-b4be-4e90-a2af-92ebe407cb22",
                productId = "535714a8-2112-4ff9-94ce-65f2b214c013",
                title = "Moonlit \"Santa\"",
                author = "Teni",
                originalHash = "a249c2c2",
                currentHash = "08f839e9",
                currentSize = 26443031L,
                platform = 17,
                patched = true,
                hasBackup = true,
            )
        )
        val encoded = DonorMetaParser.encodeDonorsResponse(sample)
        val (decoded, err) = DonorMetaParser.decodeDonorsResponse(encoded)
        assertNull(err)
        assertEquals(sample, decoded)

        val (emptyList, errMsg) = DonorMetaParser.decodeDonorsResponse(
            DonorMetaParser.encodeDonorsResponse(emptyList(), "Папка не найдена")
        )
        assertTrue(emptyList.isEmpty())
        assertEquals("Папка не найдена", errMsg)

        val ok = DonorMetaParser.parseOpResponse("OK:26443031:08f839e9f4d35cea")
        assertEquals(DonorOpResult.Ok(26443031L, "08f839e9f4d35cea"), ok)
        val fail = DonorMetaParser.parseOpResponse("ERR:Нет прав")
        assertEquals(DonorOpResult.Error("Нет прав"), fail)
    }
}
