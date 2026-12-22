package com.originsnow.config

object ConfigKeys {
    const val LOG_TAG = "OriginSnow"
    const val DUMP_LOG_TAG = "OriginSnowDump"
    const val TARGET_LAUNCHER_PACKAGE = "com.bbk.launcher2"

    const val PREFS_GROUP = "originsnow_prefs"

    const val ENABLED = "enabled"
    const val SNOW_CAPS_ENABLED = "snow_caps_enabled"
    const val ALWAYS_ON_CAPS = "always_on_caps"
    const val CAP_EDGE_CURVE = "cap_edge_curve"
    const val FLAKE_DENSITY = "flake_density"
    const val WIND_STRENGTH = "wind_strength"
    const val CAP_MAX_HEIGHT_DP = "cap_max_height_dp"
    const val MELT_SPEED = "melt_speed"
    const val FPS_CAP = "fps_cap"
    const val SHAKE_TO_CLEAR = "shake_to_clear"
    const val SWIPE_WIND = "swipe_wind"
    const val HIDE_ON_SCALE_ANIM = "hide_on_scale_anim"
    const val ICON_TOP_OFFSET_DP = "icon_top_offset_dp"
    const val WIDGET_TOP_OFFSET_DP = "widget_top_offset_dp"
    const val EXCLUDED_VIEW_FILTERS = "excluded_view_filters"
    const val INCLUDED_VIEW_FILTERS = "included_view_filters"
    const val EXCLUDED_ACTIVITIES = "excluded_activities"
    const val DEBUG_MODE = "debug_mode"

    const val ACTION_DUMP_VIEW_TREE = "com.originsnow.ACTION_DUMP_VIEW_TREE"
    const val ACTION_REFRESH_SHELVES = "com.originsnow.ACTION_REFRESH_SHELVES"
    const val ACTION_CLEAR_SNOW = "com.originsnow.ACTION_CLEAR_SNOW"

    val VALID_FPS_CAPS = listOf(30, 60, 90, 120, 144)

    const val DEFAULT_EXCLUDED_VIEWS =
        "Wallpaper,Scrim,StatusBar,NavigationBar,PageIndicator,DotIndicator,SearchBarBackground,DragLayerBackground,ClockTransparent"

    const val DEFAULT_INCLUDED_VIEWS = ""

    const val DEFAULT_EXCLUDED_ACTIVITIES =
        "Setting,Wallpaper,Picker,Search,Recents,Overview,Theme,Edit,Permission,Dialog,WidgetList,AppStore"
}
