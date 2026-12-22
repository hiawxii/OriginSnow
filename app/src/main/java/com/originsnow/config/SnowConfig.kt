package com.originsnow.config

import android.content.SharedPreferences

data class CustomIncludeRule(
    val tokenLower: String,
    val topOffsetDpOverride: Float?
)

data class SnowConfig(
    val enabled: Boolean = true,
    val snowCapsEnabled: Boolean = true,
    val alwaysOnCaps: Boolean = true,
    val capEdgeCurve: Float = 0.55f,
    val flakeDensity: Int = 120,
    val windStrength: Float = 0.65f,
    val capMaxHeightDp: Float = 11f,
    val meltSpeed: Float = 0.65f,
    val fpsCap: Int = 60,
    val shakeToClear: Boolean = true,
    val swipeWind: Boolean = true,
    val hideOnScaleAnimations: Boolean = true,
    val iconTopOffsetDp: Float = 0f,
    val widgetTopOffsetDp: Float = 0f,
    val excludedViewFiltersRaw: String = ConfigKeys.DEFAULT_EXCLUDED_VIEWS,
    val includedViewFiltersRaw: String = ConfigKeys.DEFAULT_INCLUDED_VIEWS,
    val excludedActivitiesRaw: String = ConfigKeys.DEFAULT_EXCLUDED_ACTIVITIES,
    val debugMode: Boolean = false
) {
    val excludedViewTokens: List<String> = parseSimpleTokens(excludedViewFiltersRaw)
    val excludedActivityTokens: List<String> = parseSimpleTokens(excludedActivitiesRaw)
    val includedViewRules: List<CustomIncludeRule> = parseIncludeRules(includedViewFiltersRaw)

    companion object {
        fun fromPreferences(prefs: SharedPreferences?): SnowConfig {
            if (prefs == null) return SnowConfig()
            return SnowConfig(
                enabled = prefs.getBoolean(ConfigKeys.ENABLED, true),
                snowCapsEnabled = prefs.getBoolean(ConfigKeys.SNOW_CAPS_ENABLED, true),
                alwaysOnCaps = prefs.getBoolean(ConfigKeys.ALWAYS_ON_CAPS, true),
                capEdgeCurve = prefs.getFloat(ConfigKeys.CAP_EDGE_CURVE, 0.55f).coerceIn(0f, 1f),
                flakeDensity = prefs.getInt(ConfigKeys.FLAKE_DENSITY, 120).coerceIn(20, 360),
                windStrength = prefs.getFloat(ConfigKeys.WIND_STRENGTH, 0.65f).coerceIn(0f, 3.0f),
                capMaxHeightDp = prefs.getFloat(ConfigKeys.CAP_MAX_HEIGHT_DP, 11f).coerceIn(3f, 28f),
                meltSpeed = prefs.getFloat(ConfigKeys.MELT_SPEED, 0.65f).coerceIn(0f, 4.0f),
                fpsCap = prefs.getInt(ConfigKeys.FPS_CAP, 60).let { cap ->
                    if (cap in ConfigKeys.VALID_FPS_CAPS) cap else 60
                },
                shakeToClear = prefs.getBoolean(ConfigKeys.SHAKE_TO_CLEAR, true),
                swipeWind = prefs.getBoolean(ConfigKeys.SWIPE_WIND, true),
                hideOnScaleAnimations = prefs.getBoolean(ConfigKeys.HIDE_ON_SCALE_ANIM, true),
                iconTopOffsetDp = prefs.getFloat(ConfigKeys.ICON_TOP_OFFSET_DP, 0f).coerceIn(-16f, 16f),
                widgetTopOffsetDp = prefs.getFloat(ConfigKeys.WIDGET_TOP_OFFSET_DP, 0f).coerceIn(-16f, 16f),
                excludedViewFiltersRaw = prefs.getString(
                    ConfigKeys.EXCLUDED_VIEW_FILTERS,
                    ConfigKeys.DEFAULT_EXCLUDED_VIEWS
                ) ?: ConfigKeys.DEFAULT_EXCLUDED_VIEWS,
                includedViewFiltersRaw = prefs.getString(
                    ConfigKeys.INCLUDED_VIEW_FILTERS,
                    ConfigKeys.DEFAULT_INCLUDED_VIEWS
                ) ?: ConfigKeys.DEFAULT_INCLUDED_VIEWS,
                excludedActivitiesRaw = prefs.getString(
                    ConfigKeys.EXCLUDED_ACTIVITIES,
                    ConfigKeys.DEFAULT_EXCLUDED_ACTIVITIES
                ) ?: ConfigKeys.DEFAULT_EXCLUDED_ACTIVITIES,
                debugMode = prefs.getBoolean(ConfigKeys.DEBUG_MODE, false)
            )
        }

        fun writeToPreferences(editor: SharedPreferences.Editor, config: SnowConfig) {
            editor
                .putBoolean(ConfigKeys.ENABLED, config.enabled)
                .putBoolean(ConfigKeys.SNOW_CAPS_ENABLED, config.snowCapsEnabled)
                .putBoolean(ConfigKeys.ALWAYS_ON_CAPS, config.alwaysOnCaps)
                .putFloat(ConfigKeys.CAP_EDGE_CURVE, config.capEdgeCurve)
                .putInt(ConfigKeys.FLAKE_DENSITY, config.flakeDensity)
                .putFloat(ConfigKeys.WIND_STRENGTH, config.windStrength)
                .putFloat(ConfigKeys.CAP_MAX_HEIGHT_DP, config.capMaxHeightDp)
                .putFloat(ConfigKeys.MELT_SPEED, config.meltSpeed)
                .putInt(ConfigKeys.FPS_CAP, config.fpsCap)
                .putBoolean(ConfigKeys.SHAKE_TO_CLEAR, config.shakeToClear)
                .putBoolean(ConfigKeys.SWIPE_WIND, config.swipeWind)
                .putBoolean(ConfigKeys.HIDE_ON_SCALE_ANIM, config.hideOnScaleAnimations)
                .putFloat(ConfigKeys.ICON_TOP_OFFSET_DP, config.iconTopOffsetDp)
                .putFloat(ConfigKeys.WIDGET_TOP_OFFSET_DP, config.widgetTopOffsetDp)
                .putString(ConfigKeys.EXCLUDED_VIEW_FILTERS, config.excludedViewFiltersRaw)
                .putString(ConfigKeys.INCLUDED_VIEW_FILTERS, config.includedViewFiltersRaw)
                .putString(ConfigKeys.EXCLUDED_ACTIVITIES, config.excludedActivitiesRaw)
                .putBoolean(ConfigKeys.DEBUG_MODE, config.debugMode)
                .apply()
        }

        private fun parseSimpleTokens(raw: String): List<String> =
            raw.split(',', '\n', ';')
                .asSequence()
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() }
                .distinct()
                .toList()

        private fun parseIncludeRules(raw: String): List<CustomIncludeRule> =
            raw.split(',', '\n', ';')
                .asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .mapNotNull { entry ->
                    val colonIndex = entry.lastIndexOf(':')
                    if (colonIndex > 0 && colonIndex < entry.lastIndex) {
                        val token = entry.substring(0, colonIndex).trim().lowercase()
                        val offset = entry.substring(colonIndex + 1).trim().toFloatOrNull()
                        if (token.isNotEmpty()) CustomIncludeRule(token, offset) else null
                    } else {
                        CustomIncludeRule(entry.lowercase(), null)
                    }
                }
                .toList()
    }
}
