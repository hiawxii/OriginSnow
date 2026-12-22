package com.originsnow.shelf

import android.graphics.RectF
import android.view.View
import java.lang.ref.WeakReference

enum class ShelfType {
    ICON,
    FOLDER,
    WIDGET,
    DOCK,
    CUSTOM
}

data class DetectedShelf(
    val viewIdHash: Int,
    val viewRef: WeakReference<View>,
    val screenRect: RectF,
    val landingY: Float,
    val landingLeft: Float,
    val landingRight: Float,
    val cornerRadiusPx: Float,
    val type: ShelfType,
    val localOffsetLeft: Float,
    val localOffsetTop: Float,
    val landingWidth: Float,
    val suppressed: Boolean,
    val debugLabel: String
)
