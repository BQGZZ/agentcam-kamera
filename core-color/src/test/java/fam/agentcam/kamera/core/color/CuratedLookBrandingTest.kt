package fam.agentcam.kamera.core.color

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CuratedLookBrandingTest {

    private val brandTokens = listOf(
        "富士", "佳能", "尼康", "索尼", "松下", "宾得", "理光", "徕卡", "哈苏", "奥林巴斯", "柯达",
        "fuji", "canon", "nikon", "sony", "lumix", "panasonic", "pentax", "ricoh", "leica",
        "hasselblad", "olympus", "kodak", "portra", "ektar", "classic chrome", "classic neg", "德味",
    )

    private val all19BuiltInIds = listOf(
        "canon_portrait", "ricoh_positive", "cc", "nc", "monochrome",
        "standard", "leica_m9", "lumix_s9", "pentax_bright", "ricoh_negative", "sony_fl2",
        "film_kodak_portra_400", "film_kodak_gold_200", "film_fujifilm_pro_400h", "film_fujifilm_c200",
        "film_kodak_5207", "film_kodak_5219", "film_kodak_ektar_100", "film_kodak_gc_400",
    )

    @Test
    fun builtInTitlesAndSubtitlesHaveNoBrandWordsOrModelNumbers() {
        // Even if asset fallback names contain brand words, curated metadata must win for built-ins.
        val available = all19BuiltInIds.map { it to "富士 Canon Leica Kodak 400 Portra 备用名" } +
            listOf("none" to "无", "log_restore_clog3" to "CLog3")
        val catalog = CuratedLookCatalog.buildCatalog(available, emptyList())
        assertEquals(19, catalog.size)

        for (item in catalog) {
            val combined = (item.titleZh + " " + item.subtitleZh).lowercase()
            for (token in brandTokens) {
                assertFalse("Brand token '$token' found in ${item.id}: ${item.titleZh} / ${item.subtitleZh}", token in combined)
            }
            assertFalse("Model digits must not appear in title for ${item.id}: ${item.titleZh}", item.titleZh.any { it.isDigit() })
            assertFalse("Model digits must not appear in subtitle for ${item.id}: ${item.subtitleZh}", item.subtitleZh.any { it.isDigit() })
        }
        // Also pure original look stays clean
        val original = CuratedLookCatalog.ORIGINAL_LOOK
        assertFalse(original.titleZh.any { it.isDigit() })
    }

    @Test
    fun titlesAreUniqueAndCategoriesAndOrderUnchanged() {
        val available = all19BuiltInIds.map { it to it }
        val catalog = CuratedLookCatalog.buildCatalog(available, emptyList())
        assertEquals(19, catalog.map { it.id }.toSet().size)
        assertEquals(19, catalog.map { it.titleZh }.toSet().size)
        assertEquals(19, catalog.map { it.subtitleZh }.toSet().size)
        assertEquals(all19BuiltInIds.take(5), catalog.take(5).map { it.id })

        val byId = catalog.associateBy { it.id }
        assertEquals(LookCategory.CURATED_CORE, byId.getValue("cc").category)
        assertEquals(LookCategory.DIGITAL_STYLE, byId.getValue("leica_m9").category)
        assertEquals(LookCategory.FILM_STYLE, byId.getValue("film_kodak_portra_400").category)
        // Palette untouched spot check
        assertEquals(listOf(0xFF2E3538.toInt(), 0xFFB88760.toInt(), 0xFFEADCC6.toInt()), byId.getValue("cc").paletteArgb)
        assertEquals(listOf(0xFF4A342E.toInt(), 0xFFD69F8A.toInt(), 0xFFF9EAE1.toInt()), byId.getValue("canon_portrait").paletteArgb)
    }

    @Test
    fun existingCatalogContractWithCoreColorPipelineFixtureStillHolds() {
        val raw = listOf(
            "none" to "无",
            "log_restore_apple_log2" to "Apple Log 2",
            "log_restore_flog2" to "F-Log2",
            "canon_portrait" to "佳能人像",
            "ricoh_positive" to "理光正片",
            "cc" to "富士CC",
            "nc" to "富士NC",
            "monochrome" to "黑白",
            "film_kodak_portra_400" to "柯达Portra400",
        )
        val catalog = CuratedLookCatalog.buildCatalog(raw, emptyList())
        assertFalse(catalog.any { it.id == "none" })
        assertFalse(catalog.any { it.id.startsWith("log_restore_") })
        assertEquals(6, catalog.size)

        val main5 = CuratedLookCatalog.resolveMainStripLooks(
            catalog,
            listOf("film_kodak_portra_400", "ricoh_positive", "cc", "nc", "monochrome"),
        )
        assertEquals(5, main5.size)
        assertEquals("film_kodak_portra_400", main5.first().id)
    }

    @Test
    fun unknownExternalLutUsesFallbackNameAndGenericSubtitle() {
        val catalog = CuratedLookCatalog.buildCatalog(listOf("user_external_lut_01" to "我的自定义 LUT"), emptyList())
        assertEquals(1, catalog.size)
        assertEquals("我的自定义 LUT", catalog.first().titleZh)
        assertEquals("自定义 / 扩展 3D LUT", catalog.first().subtitleZh)
        assertEquals("user_external_lut_01", catalog.first().id)
    }
}
