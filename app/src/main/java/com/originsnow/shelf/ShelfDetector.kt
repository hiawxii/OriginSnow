package com.originsnow.shelf

import android.appwidget.AppWidgetHostView
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import com.originsnow.config.CustomIncludeRule
import com.originsnow.config.SnowConfig
import java.lang.ref.WeakReference
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Obfuscation-resilient heuristic shelf detector calibrated for OriginOS 7 (com.bbk.launcher2).
 * Finds app icons (computing true compound-drawable top edges), 2x2 large folders, regular folders,
 * AppWidgetHostViews / Atomic Component cards, and hotseat dock items while avoiding full-screen
 * wrappers, transparent clock-only widgets, and overlapping parent/child duplicates.
 */
class ShelfDetector {

    private val tempLoc = IntArray(2)
    private val tempAncLoc = IntArray(2)

    fun detectShelves(
        root: ViewGroup,
        overlayToSkip: View?,
        config: SnowConfig
    ): List<DetectedShelf> {
        val dm = root.resources.displayMetrics
        val density = dm.density
        val screenW = root.width.toFloat()
        val screenH = root.height.toFloat()

        // Safe vertical band (skip status bar and system gesture pill)
        val statusBarSafeTop = 24f * density
        val navBarSafeBottom = screenH - 8f * density
        val dockTopThreshold = screenH * 0.79f

        val candidates = ArrayList<DetectedShelf>(48)

        fun visit(view: View, depth: Int) {
            if (depth > MAX_TRAVERSAL_DEPTH) return
            if (view === overlayToSkip) return
            if (view.visibility != View.VISIBLE || view.width <= 0 || view.height <= 0) return

            val clsName = view.javaClass.name
            val clsLower = clsName.lowercase(Locale.ROOT)
            val idNameLower = resolveIdNameLower(view)

            // User / default blacklist check
            if (matchesAnyToken(clsLower, idNameLower, config.excludedViewTokens)) {
                // Still traverse children if this is a generic wrapper unless it's a known non-desktop bar
                if (isTerminalExclusion(clsLower, idNameLower)) return
            }

            view.getLocationOnScreen(tempLoc)
            val left = tempLoc[0].toFloat()
            val top = tempLoc[1].toFloat()
            val width = view.width.toFloat()
            val height = view.height.toFloat()
            val right = left + width
            val bottom = top + height

            // Must be at least partially on-screen vertically and horizontally
            if (right <= 8f * density || left >= screenW - 8f * density) return
            if (bottom <= statusBarSafeTop || top >= navBarSafeBottom) return

            val customRule = findCustomIncludeRule(clsLower, idNameLower, config.includedViewRules)
            val detected = classifyView(
                view = view,
                clsName = clsName,
                clsLower = clsLower,
                idNameLower = idNameLower,
                left = left,
                top = top,
                width = width,
                height = height,
                screenW = screenW,
                screenH = screenH,
                dockTopThreshold = dockTopThreshold,
                density = density,
                config = config,
                customRule = customRule
            )

            if (detected != null) {
                candidates.add(detected)
                // Do not descend inside a matched leaf widget/icon/folder to prevent child duplication
                if (detected.type == ShelfType.WIDGET ||
                    detected.type == ShelfType.FOLDER ||
                    detected.type == ShelfType.ICON ||
                    detected.type == ShelfType.DOCK
                ) {
                    return
                }
            }

            if (view is ViewGroup) {
                for (i in 0 until view.childCount) {
                    visit(view.getChildAt(i), depth + 1)
                }
            }
        }

        visit(root, 0)
        return deduplicateOverlaps(candidates, density)
    }

    private fun classifyView(
        view: View,
        clsName: String,
        clsLower: String,
        idNameLower: String?,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        screenW: Float,
        screenH: Float,
        dockTopThreshold: Float,
        density: Float,
        config: SnowConfig,
        customRule: CustomIncludeRule?
    ): DetectedShelf? {
        val widthDp = width / density
        val heightDp = height / density
        val isFullScreenContainer = width >= screenW * 0.92f && height >= screenH * 0.58f
        if (isFullScreenContainer) return null

        val inDockBand = (top + height * 0.5f) >= dockTopThreshold && widthDp <= 105f && heightDp <= 115f
        val suppressed = config.hideOnScaleAnimations && isAnimatingOrFaded(view)

        // 1. Explicit user include rule takes priority
        if (customRule != null && widthDp >= 28f && heightDp >= 28f) {
            val offsetDp = customRule.topOffsetDpOverride ?: config.widgetTopOffsetDp
            val landingY = top + offsetDp * density
            val cornerRadius = estimateCornerRadius(view, width, height, 0.18f, density)
            return buildShelf(
                view = view,
                clsName = clsName,
                left = left,
                top = top,
                width = width,
                height = height,
                landingLeft = left,
                landingRight = left + width,
                landingY = landingY,
                cornerRadiusPx = cornerRadius,
                type = ShelfType.CUSTOM,
                suppressed = suppressed,
                yOffsetDp = offsetDp
            )
        }

        if (matchesAnyToken(clsLower, idNameLower, config.excludedViewTokens)) {
            return null
        }

        // 2. App Icon via TextView with top compound drawable (standard Android + OriginOS BubbleTextView)
        if (view is TextView && widthDp in 38f..120f && heightDp in 44f..140f) {
            val topDrawable = view.compoundDrawablesRelative[1] ?: view.compoundDrawables[1]
            if (topDrawable != null) {
                val dBounds = topDrawable.bounds
                val dW = (if (dBounds.width() > 0) dBounds.width() else topDrawable.intrinsicWidth).toFloat()
                val dH = (if (dBounds.height() > 0) dBounds.height() else topDrawable.intrinsicHeight).toFloat()
                if (dW >= 28f * density && dH >= 28f * density) {
                    val drawableLocalTop = computeTopCompoundDrawableY(view, topDrawable, dH)
                    val offsetDp = config.iconTopOffsetDp
                    val landingY = top + drawableLocalTop + offsetDp * density
                    val centerX = left + width * 0.5f
                    val halfSpan = min(dW * 0.5f, width * 0.5f)
                    val landingLeft = centerX - halfSpan
                    val landingRight = centerX + halfSpan
                    val cornerRadius = min(dW, dH) * 0.24f // OriginOS rounded squircle icon
                    val shelfType = if (inDockBand) ShelfType.DOCK else ShelfType.ICON

                    return buildShelf(
                        view = view,
                        clsName = clsName,
                        left = left,
                        top = top,
                        width = width,
                        height = height,
                        landingLeft = landingLeft,
                        landingRight = landingRight,
                        landingY = landingY,
                        cornerRadiusPx = cornerRadius,
                        type = shelfType,
                        suppressed = suppressed,
                        yOffsetDp = offsetDp
                    )
                }
            }
        }

        // 3. Widgets & OriginOS Atomic Components / Widget Stacks
        val isAppWidget = view is AppWidgetHostView
        val hasWidgetHint = clsLower.contains("widget") ||
            clsLower.contains("atomic") ||
            clsLower.contains("card") ||
            clsLower.contains("stack") ||
            (idNameLower?.contains("widget") == true)

        if (isAppWidget || (hasWidgetHint && widthDp >= 95f && heightDp >= 64f && widthDp <= screenW / density * 0.94f)) {
            if (widthDp < 80f || heightDp < 52f) return null
            // Skip transparent clock-only widgets unless they carry a visible card surface
            if (!hasVisibleCardSurface(view, depth = 0)) return null

            val cardBounds = findTightestCardBounds(view, left, top, width, height)
            val offsetDp = config.widgetTopOffsetDp
            val landingY = cardBounds.top + offsetDp * density
            val cornerRadius = estimateCornerRadius(
                view,
                cardBounds.width(),
                cardBounds.height(),
                defaultRatio = 0.16f,
                density = density
            )
            return buildShelf(
                view = view,
                clsName = clsName,
                left = left,
                top = top,
                width = width,
                height = height,
                landingLeft = cardBounds.left,
                landingRight = cardBounds.right,
                landingY = landingY,
                cornerRadiusPx = cornerRadius,
                type = ShelfType.WIDGET,
                suppressed = suppressed,
                yOffsetDp = offsetDp
            )
        }

        // 4. 2x2 Large Folders & Regular Folders
        val hasFolderHint = clsLower.contains("folder") ||
            (idNameLower?.contains("folder") == true) ||
            (view.contentDescription?.toString()?.lowercase(Locale.ROOT)?.contains("folder") == true)
        val aspect = width / max(1f, height)
        val isFolderSized = widthDp in 48f..240f && heightDp in 48f..240f && aspect in 0.72f..1.35f
        val hasCardVisual = hasVisibleBackground(view) || view.clipToOutline

        if ((hasFolderHint && isFolderSized) ||
            (view is ViewGroup && widthDp in 110f..220f && heightDp in 110f..220f && aspect in 0.80f..1.25f && hasCardVisual)
        ) {
            val offsetDp = if (widthDp >= 100f) config.widgetTopOffsetDp else config.iconTopOffsetDp
            val landingY = top + view.paddingTop + offsetDp * density
            val padL = view.paddingLeft.toFloat()
            val padR = view.paddingRight.toFloat()
            val landingLeft = left + padL
            val landingRight = left + width - padR
            val cornerRadius = estimateCornerRadius(view, landingRight - landingLeft, height, 0.22f, density)
            val shelfType = if (inDockBand && widthDp < 90f) ShelfType.DOCK else ShelfType.FOLDER

            return buildShelf(
                view = view,
                clsName = clsName,
                left = left,
                top = top,
                width = width,
                height = height,
                landingLeft = landingLeft,
                landingRight = landingRight,
                landingY = landingY,
                cornerRadiusPx = cornerRadius,
                type = shelfType,
                suppressed = suppressed,
                yOffsetDp = offsetDp
            )
        }

        // 5. Compact square-ish ImageViews inside OriginOS custom icon containers
        if (view is ImageView && view.drawable != null &&
            widthDp in 42f..84f && heightDp in 42f..84f && aspect in 0.82f..1.22f
        ) {
            val offsetDp = config.iconTopOffsetDp
            val landingY = top + view.paddingTop + offsetDp * density
            val landingLeft = left + view.paddingLeft
            val landingRight = left + width - view.paddingRight
            val cornerRadius = min(landingRight - landingLeft, height) * 0.24f
            val shelfType = if (inDockBand) ShelfType.DOCK else ShelfType.ICON

            return buildShelf(
                view = view,
                clsName = clsName,
                left = left,
                top = top,
                width = width,
                height = height,
                landingLeft = landingLeft,
                landingRight = landingRight,
                landingY = landingY,
                cornerRadiusPx = cornerRadius,
                type = shelfType,
                suppressed = suppressed,
                yOffsetDp = offsetDp
            )
        }

        return null
    }

    /**
     * Computes the actual top edge of a TextView's top compound drawable in local view coordinates,
     * compensating for paddingTop, drawable.bounds.top insets, and vertical centering gravity.
     */
    private fun computeTopCompoundDrawableY(tv: TextView, drawable: Drawable, drawableHeight: Float): Float {
        val padTop = tv.paddingTop.toFloat()
        val padBottom = tv.paddingBottom.toFloat()
        val boundsTopInset = drawable.bounds.top.coerceAtLeast(0).toFloat()

        val vGravity = tv.gravity and Gravity.VERTICAL_GRAVITY_MASK
        if (vGravity == Gravity.CENTER_VERTICAL) {
            val layoutHeight = tv.layout?.height?.toFloat() ?: (tv.lineHeight.toFloat())
            val totalContent = drawableHeight + tv.compoundDrawablePadding + layoutHeight
            val avail = (tv.height - padTop - padBottom).coerceAtLeast(0f)
            val extraTop = ((avail - totalContent) * 0.5f).coerceAtLeast(0f)
            return padTop + extraTop + boundsTopInset
        }
        return padTop + boundsTopInset
    }

    private fun hasVisibleBackground(view: View): Boolean {
        val bg = view.background ?: return false
        return runCatching { bg.alpha > 20 }.getOrDefault(true)
    }

    /**
     * Checks whether a widget or card container has a visible solid/translucent card surface
     * within its top 3 child levels (distinguishing real widget cards from transparent clock text).
     */
    private fun hasVisibleCardSurface(view: View, depth: Int): Boolean {
        if (hasVisibleBackground(view) || view.clipToOutline) return true
        if (depth >= 3 || view !is ViewGroup) return false
        val parentArea = (view.width * view.height).coerceAtLeast(1)
        for (i in 0 until view.childCount) {
            val child = view.getChildAt(i)
            if (child.visibility != View.VISIBLE) continue
            val childArea = child.width * child.height
            if (childArea >= parentArea * 0.55f && hasVisibleCardSurface(child, depth + 1)) {
                return true
            }
        }
        return false
    }

    /**
     * AppWidgetHostViews often carry outer cell padding; find the inner visual card surface if present
     * so snow lands precisely on the rounded card top rather than floating in empty cell padding.
     */
    private fun findTightestCardBounds(
        root: View,
        rootLeft: Float,
        rootTop: Float,
        rootWidth: Float,
        rootHeight: Float
    ): RectF {
        val fallback = RectF(
            rootLeft + root.paddingLeft,
            rootTop + root.paddingTop,
            rootLeft + rootWidth - root.paddingRight,
            rootTop + rootHeight - root.paddingBottom
        )
        if (hasVisibleBackground(root) || root.clipToOutline || root !is ViewGroup) {
            return fallback
        }
        val rootArea = (rootWidth * rootHeight).coerceAtLeast(1f)
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i)
            if (child.visibility != View.VISIBLE || child.width <= 0 || child.height <= 0) continue
            val childArea = child.width.toFloat() * child.height.toFloat()
            if (childArea >= rootArea * 0.50f && (hasVisibleBackground(child) || child.clipToOutline)) {
                child.getLocationOnScreen(tempAncLoc)
                return RectF(
                    tempAncLoc[0].toFloat(),
                    tempAncLoc[1].toFloat(),
                    tempAncLoc[0] + child.width.toFloat(),
                    tempAncLoc[1] + child.height.toFloat()
                )
            }
        }
        return fallback
    }

    private fun estimateCornerRadius(
        view: View,
        width: Float,
        height: Float,
        defaultRatio: Float,
        density: Float
    ): Float {
        val bg = view.background
        if (bg is GradientDrawable) {
            val r = runCatching { bg.cornerRadius }.getOrDefault(0f)
            if (r > 1f) return min(r, min(width, height) * 0.45f)
        }
        return (min(width, height) * defaultRatio).coerceIn(6f * density, 28f * density)
    }

    /**
     * Suppresses snow caps while OriginOS Fluid Motion / Spring Animations scale or fade icons/cells.
     */
    private fun isAnimatingOrFaded(view: View): Boolean {
        var cur: View? = view
        var hops = 0
        while (cur != null && hops < 4) {
            if (abs(cur.scaleX - 1f) > 0.035f ||
                abs(cur.scaleY - 1f) > 0.035f ||
                cur.alpha < 0.90f
            ) {
                return true
            }
            cur = cur.parent as? View
            hops++
        }
        return false
    }

    private fun buildShelf(
        view: View,
        clsName: String,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        landingLeft: Float,
        landingRight: Float,
        landingY: Float,
        cornerRadiusPx: Float,
        type: ShelfType,
        suppressed: Boolean,
        yOffsetDp: Float
    ): DetectedShelf {
        val shortClass = clsName.substringAfterLast('.')
        val label = String.format(Locale.US, "%s [%s] y%+.0fdp", shortClass, type.name, yOffsetDp)
        return DetectedShelf(
            viewIdHash = System.identityHashCode(view),
            viewRef = WeakReference(view),
            screenRect = RectF(left, top, left + width, top + height),
            landingY = landingY,
            landingLeft = landingLeft,
            landingRight = landingRight,
            cornerRadiusPx = cornerRadiusPx,
            type = type,
            localOffsetLeft = landingLeft - left,
            localOffsetTop = landingY - top,
            landingWidth = (landingRight - landingLeft).coerceAtLeast(16f),
            suppressed = suppressed,
            debugLabel = label
        )
    }

    /**
     * Removes redundant overlapping shelves (preferring ICON/DOCK/WIDGET over duplicate wrappers).
     */
    private fun deduplicateOverlaps(input: List<DetectedShelf>, density: Float): List<DetectedShelf> {
        if (input.size <= 1) return input
        val tol = 8f * density
        val result = ArrayList<DetectedShelf>(input.size)
        for (candidate in input) {
            var duplicate = false
            for (existing in result) {
                val closeTop = abs(candidate.landingY - existing.landingY) <= tol
                val overlapL = max(candidate.landingLeft, existing.landingLeft)
                val overlapR = min(candidate.landingRight, existing.landingRight)
                val minW = min(candidate.landingWidth, existing.landingWidth).coerceAtLeast(1f)
                if (closeTop && (overlapR - overlapL) > minW * 0.65f) {
                    duplicate = true
                    break
                }
            }
            if (!duplicate) {
                result.add(candidate)
            }
        }
        return result
    }

    private fun resolveIdNameLower(view: View): String? {
        val id = view.id
        if (id == View.NO_ID || (id ushr 24) == 0) return null
        return runCatching { view.resources.getResourceEntryName(id).lowercase(Locale.ROOT) }.getOrNull()
    }

    private fun matchesAnyToken(clsLower: String, idLower: String?, tokens: List<String>): Boolean {
        for (token in tokens) {
            if (clsLower.contains(token) || (idLower != null && idLower.contains(token))) {
                return true
            }
        }
        return false
    }

    private fun findCustomIncludeRule(
        clsLower: String,
        idLower: String?,
        rules: List<CustomIncludeRule>
    ): CustomIncludeRule? {
        for (rule in rules) {
            if (clsLower.contains(rule.tokenLower) ||
                (idLower != null && idLower.contains(rule.tokenLower))
            ) {
                return rule
            }
        }
        return null
    }

    private fun isTerminalExclusion(clsLower: String, idLower: String?): Boolean {
        return clsLower.contains("statusbar") ||
            clsLower.contains("navigationbar") ||
            clsLower.contains("pageindicator") ||
            (idLower?.contains("indicator") == true)
    }

    companion object {
        private const val MAX_TRAVERSAL_DEPTH = 16
    }
}
