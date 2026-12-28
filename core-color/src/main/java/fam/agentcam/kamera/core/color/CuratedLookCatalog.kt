package fam.agentcam.kamera.core.color

/**
 * Glanceable look metadata uniting built-in curated 3D LUTs and user-created ColorRecipes.
 *
 * Explicitly strips the 7 video Log-restore LUTs and duplicate "none" entry so photographers
 * only see photo-safe looks with 3-color palette dots and clear semantic labels.
 */
data class LookDescriptor(
    val id: String,
    val titleZh: String,
    val subtitleZh: String,
    val category: LookCategory,
    /** Three ARGB palette dots (shadow, midtone, highlight) for instant visual recognition. */
    val paletteArgb: List<Int>,
    val isCustomRecipe: Boolean = false,
    val recipe: ColorRecipe? = null,
)

enum class LookCategory(val labelZh: String) {
    ORIGINAL("原画"),
    CURATED_CORE("精选核心"),
    DIGITAL_STYLE("数码风格"),
    FILM_STYLE("胶片风格"),
    CUSTOM_RECIPE("自调配方"),
}

object CuratedLookCatalog {

    const val ORIGINAL_ID = "original"

    /** IDs permanently excluded from photo mode (video Log restores + redundant "none"). */
    val EXCLUDED_LEGACY_IDS: Set<String> = setOf(
        "none",
        "log_restore_apple_log2",
        "log_restore_flog2",
        "log_restore_vlog",
        "log_restore_logc4",
        "log_restore_log3g10",
        "log_restore_llog",
        "log_restore_clog3",
    )

    val ORIGINAL_LOOK = LookDescriptor(
        id = ORIGINAL_ID,
        titleZh = "原画",
        subtitleZh = "Khronos PBR Neutral · 诚实记录",
        category = LookCategory.ORIGINAL,
        paletteArgb = listOf(0xFF2B2B2B.toInt(), 0xFF8C8C8C.toInt(), 0xFFF2F2F0.toInt()),
    )

    private data class BuiltInMeta(
        val titleZh: String,
        val subtitleZh: String,
        val category: LookCategory,
        val palette: List<Int>,
    )

    private val builtInMetadata: Map<String, BuiltInMeta> = mapOf(
        // 5 default orthogonal core looks
        "canon_portrait" to BuiltInMeta(
            "人像柔和", "通透暖白肤色 · 柔和过渡", LookCategory.CURATED_CORE,
            listOf(0xFF4A342E.toInt(), 0xFFD69F8A.toInt(), 0xFFF9EAE1.toInt()),
        ),
        "ricoh_positive" to BuiltInMeta(
            "街头高反差", "理光正片 · 浓郁锐利街拍", LookCategory.CURATED_CORE,
            listOf(0xFF1A222B.toInt(), 0xFFC45B37.toInt(), 0xFFE8C87E.toInt()),
        ),
        "cc" to BuiltInMeta(
            "暖调胶片", "富士 Classic Chrome · 克制暖棕", LookCategory.CURATED_CORE,
            listOf(0xFF2E3538.toInt(), 0xFFB88760.toInt(), 0xFFEADCC6.toInt()),
        ),
        "nc" to BuiltInMeta(
            "清冷日系", "富士 Classic Neg · 青绿暗部", LookCategory.CURATED_CORE,
            listOf(0xFF1F3839.toInt(), 0xFF6B938D.toInt(), 0xFFE2E6DA.toInt()),
        ),
        "monochrome" to BuiltInMeta(
            "纯正黑白", "高宽容度单色纪实", LookCategory.CURATED_CORE,
            listOf(0xFF121212.toInt(), 0xFF787878.toInt(), 0xFFEEEEEE.toInt()),
        ),
        // Secondary Digital library
        "standard" to BuiltInMeta(
            "均衡标准", "微增对比 · 自然讨喜", LookCategory.DIGITAL_STYLE,
            listOf(0xFF263038.toInt(), 0xFF7F99A8.toInt(), 0xFFF0EFEA.toInt()),
        ),
        "leica_m9" to BuiltInMeta(
            "徕卡 CCD", "厚重蓝调与德味暗部", LookCategory.DIGITAL_STYLE,
            listOf(0xFF1E293D.toInt(), 0xFF8C6954.toInt(), 0xFFE5DFD5.toInt()),
        ),
        "lumix_s9" to BuiltInMeta(
            "松下 S9", "现代通透影调", LookCategory.DIGITAL_STYLE,
            listOf(0xFF24303C.toInt(), 0xFF6E8FA6.toInt(), 0xFFEDF0F2.toInt()),
        ),
        "pentax_bright" to BuiltInMeta(
            "宾得明亮", "清亮雅致风光色", LookCategory.DIGITAL_STYLE,
            listOf(0xFF2D4339.toInt(), 0xFF7FA682.toInt(), 0xFFF2F5E8.toInt()),
        ),
        "ricoh_negative" to BuiltInMeta(
            "理光负片", "低饱和柔和人文负片", LookCategory.DIGITAL_STYLE,
            listOf(0xFF36393F.toInt(), 0xFF9E9489.toInt(), 0xFFE7E2D9.toInt()),
        ),
        "sony_fl2" to BuiltInMeta(
            "索尼 FL2", "胶片质感微青调", LookCategory.DIGITAL_STYLE,
            listOf(0xFF22333B.toInt(), 0xFF7B9095.toInt(), 0xFFE6E8E3.toInt()),
        ),
        // Secondary Film library
        "film_kodak_portra_400" to BuiltInMeta(
            "柯达 Portra 400", "经典细腻人像暖肤色", LookCategory.FILM_STYLE,
            listOf(0xFF47372D.toInt(), 0xFFC99B7B.toInt(), 0xFFF6E7D4.toInt()),
        ),
        "film_kodak_gold_200" to BuiltInMeta(
            "柯达金 200", "阳光复古琥珀暖色", LookCategory.FILM_STYLE,
            listOf(0xFF4B3321.toInt(), 0xFFD99F4C.toInt(), 0xFFF7E4B5.toInt()),
        ),
        "film_fujifilm_pro_400h" to BuiltInMeta(
            "富士 Pro 400H", "柔雾青白空气感", LookCategory.FILM_STYLE,
            listOf(0xFF2F4442.toInt(), 0xFF8FB3AC.toInt(), 0xFFECF2EE.toInt()),
        ),
        "film_fujifilm_c200" to BuiltInMeta(
            "富士 C200", "日常清新胶片绿", LookCategory.FILM_STYLE,
            listOf(0xFF293B2F.toInt(), 0xFF6E9C74.toInt(), 0xFFE9EBD8.toInt()),
        ),
        "film_kodak_5207" to BuiltInMeta(
            "电影卷 5207", "日光 250D 电影暖青", LookCategory.FILM_STYLE,
            listOf(0xFF1F303B.toInt(), 0xFFB08462.toInt(), 0xFFF0E1C8.toInt()),
        ),
        "film_kodak_5219" to BuiltInMeta(
            "电影卷 5219", "灯光 500T 暗夜霓虹", LookCategory.FILM_STYLE,
            listOf(0xFF162638.toInt(), 0xFF4E7A8C.toInt(), 0xFFE2B484.toInt()),
        ),
        "film_kodak_ektar_100" to BuiltInMeta(
            "柯达 Ektar 100", "高饱和艳丽风光卷", LookCategory.FILM_STYLE,
            listOf(0xFF3D2224.toInt(), 0xFFC74E3E.toInt(), 0xFFF2C879.toInt()),
        ),
        "film_kodak_gc_400" to BuiltInMeta(
            "柯达全能 400", "浓郁颗粒日常胶片", LookCategory.FILM_STYLE,
            listOf(0xFF3E2D24.toInt(), 0xFFC28C5C.toInt(), 0xFFF2DEC0.toInt()),
        ),
    )

    fun isExcludedLegacyLut(id: String): Boolean =
        id in EXCLUDED_LEGACY_IDS || id.startsWith("log_restore_")

    /**
     * Builds the complete curated look catalog from available built-in LUT IDs + custom recipes.
     * Optional [baseLutSamplerForId] lets custom recipes render swatches through their base LUT first.
     */
    fun buildCatalog(
        availableBuiltInIds: List<Pair<String, String>>,
        customRecipes: List<ColorRecipe>,
        baseLutSamplerForId: ((String) -> ((FloatArray) -> FloatArray)?)? = null,
    ): List<LookDescriptor> {
        val out = ArrayList<LookDescriptor>()
        val builtInMap = LinkedHashMap<String, LookDescriptor>()

        for ((id, fallbackName) in availableBuiltInIds) {
            if (isExcludedLegacyLut(id)) continue
            val meta = builtInMetadata[id]
            builtInMap[id] = if (meta != null) {
                LookDescriptor(
                    id = id,
                    titleZh = meta.titleZh,
                    subtitleZh = meta.subtitleZh,
                    category = meta.category,
                    paletteArgb = meta.palette,
                )
            } else {
                LookDescriptor(
                    id = id,
                    titleZh = fallbackName.ifBlank { id },
                    subtitleZh = "自定义 / 扩展 3D LUT",
                    category = LookCategory.DIGITAL_STYLE,
                    paletteArgb = listOf(0xFF2B2D42.toInt(), 0xFF8D99AE.toInt(), 0xFFEDF2F4.toInt()),
                )
            }
        }

        // Order: curated core first, then custom recipes, then digital & film secondary library
        val orderedIds = listOf("canon_portrait", "ricoh_positive", "cc", "nc", "monochrome")
        for (id in orderedIds) {
            builtInMap.remove(id)?.let { out += it }
        }
        for (recipe in customRecipes) {
            out += LookDescriptor(
                id = recipe.id,
                titleZh = recipe.name,
                subtitleZh = "自调色彩配方",
                category = LookCategory.CUSTOM_RECIPE,
                paletteArgb = recipe.previewPaletteArgb(
                    baseLutSample = recipe.baseLutId?.let { id -> baseLutSamplerForId?.invoke(id) },
                ),
                isCustomRecipe = true,
                recipe = recipe,
            )
        }
        out.addAll(builtInMap.values)
        return out
    }

    /** Resolves the 5 pinned looks shown on the main camera strip (after Original). */
    fun resolveMainStripLooks(
        catalog: List<LookDescriptor>,
        pinnedIds: List<String>,
        maxCount: Int = 5,
    ): List<LookDescriptor> {
        val byId = catalog.associateBy { it.id }
        val chosen = LinkedHashMap<String, LookDescriptor>()
        for (id in pinnedIds) {
            if (chosen.size >= maxCount) break
            byId[id]?.let { chosen[id] = it }
        }
        for (item in catalog) {
            if (chosen.size >= maxCount) break
            if (item.id !in chosen) chosen[item.id] = item
        }
        return chosen.values.toList()
    }
}
