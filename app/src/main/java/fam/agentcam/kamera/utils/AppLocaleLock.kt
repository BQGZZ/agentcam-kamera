package fam.agentcam.kamera.utils

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/**
 * Chinese-only locale lock (AGT product decision: Simplified Chinese only for current release).
 *
 * Wraps Activity/Application base contexts with an explicit zh_CN Configuration so string resources
 * resolve values-zh-rCN instead of falling back to English default values/strings.xml on non-zh
 * system locales or previously persisted per-app locale overrides. Also pins JVM default locale so
 * locale-sensitive display helpers (e.g. LUT nameMap lookup) consistently use Chinese names.
 */
object AppLocaleLock {
    const val LOCALE_TAG: String = "zh-CN"

    fun lockedLocale(): Locale = Locale.SIMPLIFIED_CHINESE

    fun wrap(base: Context): Context {
        val locale = lockedLocale()
        Locale.setDefault(locale)
        val config = Configuration(base.resources.configuration).apply {
            setLocale(locale)
        }
        return base.createConfigurationContext(config)
    }
}
