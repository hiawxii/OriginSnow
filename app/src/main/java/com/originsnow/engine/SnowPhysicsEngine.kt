package com.originsnow.engine

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import com.originsnow.config.SnowConfig
import com.originsnow.shelf.DetectedShelf
import com.originsnow.shelf.ShelfType
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * High-performance snow particle and per-shelf heightMap accumulator tuned for OriginOS 7
 * (1260x2800 LTPO AMOLED up to 144 Hz).
 *
 * Strictly zero object allocations inside step() and draw():
 * - Falling and burst particles live in pre-allocated primitive FloatArray / IntArray / BooleanArray pools.
 * - Per-shelf heightMaps, smoothing buffers, Paths, and RectFs are allocated only during shelf refresh.
 */
class SnowPhysicsEngine(
    private val density: Float,
    initialConfig: SnowConfig
) {
    private class ShelfRuntime(
        val viewIdHash: Int,
        var viewRef: WeakReference<View>,
        var type: ShelfType,
        var debugLabel: String,
        var localOffsetLeft: Float,
        var localOffsetTop: Float,
        var landingLeft: Float,
        var landingRight: Float,
        var landingY: Float,
        var landingWidth: Float,
        var cornerRadiusPx: Float,
        var suppressed: Boolean,
        val screenRect: RectF,
        val cellStepPx: Float,
        var heightMap: FloatArray,
        var smoothScratch: FloatArray,
        var binCount: Int,
        var visibilityAlpha: Float = 1f,
        var hasSnow: Boolean = false,
        var peakHeightPx: Float = 0f,
        val capPath: Path = Path(),
        val highlightPath: Path = Path(),
        val shadowPath: Path = Path()
    )

    private var config: SnowConfig = initialConfig
    private var viewportW = 0f
    private var viewportH = 0f
    private var elapsedSec = 0f

    // Wind & sensor state
    private var tiltNormalizedX = 0f
    private var swipeWindPxPerSec = 0f
    private var effectiveWindPxPerSec = 0f

    // Fast allocation-free XorShift32 PRNG
    private var rngState: Int = 0x5A17C93B

    // Pre-allocated particle pools (ambient falling flakes + burst/shed/overflow flakes)
    private val pActive = BooleanArray(MAX_PARTICLES)
    private val pAmbient = BooleanArray(MAX_PARTICLES)
    private val pX = FloatArray(MAX_PARTICLES)
    private val pY = FloatArray(MAX_PARTICLES)
    private val pVx = FloatArray(MAX_PARTICLES)
    private val pVy = FloatArray(MAX_PARTICLES)
    private val pRadius = FloatArray(MAX_PARTICLES)
    private val pAlpha = FloatArray(MAX_PARTICLES)
    private val pPhase = FloatArray(MAX_PARTICLES)
    private val pFreq = FloatArray(MAX_PARTICLES)
    private val pLayer = IntArray(MAX_PARTICLES)
    private val pLife = FloatArray(MAX_PARTICLES)
    private var burstCursor = MAX_AMBIENT_PARTICLES

    // Active runtime shelves (iterated by index to avoid iterator allocations)
    private val shelves = ArrayList<ShelfRuntime>(40)
    private val reusableLoc = IntArray(2)
    private val debugLabelBgRect = RectF()

    // Paints tuned for OriginOS 7 Liquid Glass / Light-and-Shadow aesthetic
    private val flakeHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(228, 240, 255)
    }

    private val flakeCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }

    private val capShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(46, 150, 178, 212)
    }

    private val capBodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(226, 245, 250, 255)
    }

    private val capHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = (1.35f * density).coerceAtLeast(1.5f)
        color = Color.argb(242, 255, 255, 255)
    }

    // Debug overlay paints
    private val debugBoxFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val debugBoxStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = (1.5f * density).coerceAtLeast(2f)
    }
    private val debugLandingLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = (2.6f * density).coerceAtLeast(3f)
        strokeCap = Paint.Cap.ROUND
        color = Color.rgb(0, 255, 210)
    }
    private val debugLabelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(190, 14, 18, 26)
    }
    private val debugLabelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
        textSize = 9.5f * density
    }

    init {
        if (viewportW > 0f && viewportH > 0f) {
            syncAmbientPoolCount(randomizeY = true)
        }
    }

    fun setViewportSize(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        val wasUninitialized = viewportW <= 0f || viewportH <= 0f
        viewportW = width.toFloat()
        viewportH = height.toFloat()
        if (wasUninitialized) {
            syncAmbientPoolCount(randomizeY = true)
        }
    }

    fun updateConfig(newConfig: SnowConfig) {
        config = newConfig
        syncAmbientPoolCount(randomizeY = false)
    }

    fun updateTilt(tiltX: Float) {
        tiltNormalizedX = tiltX.coerceIn(-1f, 1f)
    }

    fun applyHorizontalSwipeImpulse(velPxPerSec: Float) {
        if (!config.swipeWind) return
        val scaled = (velPxPerSec * 0.24f).coerceIn(-680f * density, 680f * density)
        swipeWindPxPerSec = (swipeWindPxPerSec * 0.45f + scaled * 0.55f)
            .coerceIn(-760f * density, 760f * density)

        val absVel = abs(velPxPerSec)
        if (absVel > 650f) {
            val shedRatio = ((absVel - 650f) / 3600f).coerceIn(0.03f, 0.24f)
            val directionSign = if (velPxPerSec >= 0f) 1f else -1f
            shedShelvesFromWind(shedRatio, directionSign * min(absVel * 0.14f, 220f * density))
        }
    }

    fun handleTapAt(localX: Float, localY: Float, isLongPress: Boolean) {
        val tapMarginY = (config.capMaxHeightDp + 14f) * density
        val tapMarginX = 10f * density

        for (i in 0 until shelves.size) {
            val s = shelves[i]
            if (s.visibilityAlpha < 0.2f) continue
            val hitX = localX >= s.landingLeft - tapMarginX && localX <= s.landingRight + tapMarginX
            val hitY = localY >= s.landingY - tapMarginY && localY <= s.screenRect.bottom + 8f * density
            if (hitX && hitY) {
                if (s.hasSnow) {
                    burstShelf(s, impulseScale = if (isLongPress) 1.55f else 1.0f)
                }
                return
            }
        }
    }

    fun burstAllShelves() {
        for (i in 0 until shelves.size) {
            val s = shelves[i]
            if (s.hasSnow) {
                burstShelf(s, impulseScale = 1.35f)
            }
        }
    }

    fun clearAllSnow() {
        for (i in 0 until shelves.size) {
            val s = shelves[i]
            for (b in 0 until s.binCount) {
                s.heightMap[b] = 0f
            }
            s.hasSnow = false
            s.peakHeightPx = 0f
        }
        for (i in MAX_AMBIENT_PARTICLES until MAX_PARTICLES) {
            pActive[i] = false
        }
    }

    /**
     * Merges freshly scanned shelves while preserving accumulated heightMaps by view identity hash.
     */
    fun updateDetectedShelves(detected: List<DetectedShelf>, overlayScreenX: Float, overlayScreenY: Float) {
        val oldByHash = HashMap<Int, ShelfRuntime>(shelves.size * 2 + 1)
        for (i in 0 until shelves.size) {
            val old = shelves[i]
            oldByHash[old.viewIdHash] = old
        }

        val cellStepPx = (3.5f * density).coerceIn(3f, 14f)
        val nextList = ArrayList<ShelfRuntime>(detected.size)

        for (i in 0 until detected.size) {
            val d = detected[i]
            val localLeft = d.landingLeft - overlayScreenX
            val localRight = d.landingRight - overlayScreenX
            val localLandingY = d.landingY - overlayScreenY
            val width = (localRight - localLeft).coerceAtLeast(16f)
            val neededBins = (width / cellStepPx).toInt().coerceIn(4, 160)

            val prev = oldByHash[d.viewIdHash]
            if (prev != null) {
                prev.viewRef = d.viewRef
                prev.type = d.type
                prev.debugLabel = d.debugLabel
                prev.localOffsetLeft = d.localOffsetLeft
                prev.localOffsetTop = d.localOffsetTop
                prev.landingLeft = localLeft
                prev.landingRight = localRight
                prev.landingY = localLandingY
                prev.landingWidth = width
                prev.cornerRadiusPx = d.cornerRadiusPx
                prev.suppressed = d.suppressed
                prev.screenRect.set(
                    d.screenRect.left - overlayScreenX,
                    d.screenRect.top - overlayScreenY,
                    d.screenRect.right - overlayScreenX,
                    d.screenRect.bottom - overlayScreenY
                )
                if (prev.binCount != neededBins) {
                    val resampled = FloatArray(neededBins)
                    resampleHeightMap(prev.heightMap, prev.binCount, resampled, neededBins)
                    prev.heightMap = resampled
                    prev.smoothScratch = FloatArray(neededBins)
                    prev.binCount = neededBins
                }
                nextList.add(prev)
            } else {
                nextList.add(
                    ShelfRuntime(
                        viewIdHash = d.viewIdHash,
                        viewRef = d.viewRef,
                        type = d.type,
                        debugLabel = d.debugLabel,
                        localOffsetLeft = d.localOffsetLeft,
                        localOffsetTop = d.localOffsetTop,
                        landingLeft = localLeft,
                        landingRight = localRight,
                        landingY = localLandingY,
                        landingWidth = width,
                        cornerRadiusPx = d.cornerRadiusPx,
                        suppressed = d.suppressed,
                        screenRect = RectF(
                            d.screenRect.left - overlayScreenX,
                            d.screenRect.top - overlayScreenY,
                            d.screenRect.right - overlayScreenX,
                            d.screenRect.bottom - overlayScreenY
                        ),
                        cellStepPx = cellStepPx,
                        heightMap = FloatArray(neededBins),
                        smoothScratch = FloatArray(neededBins),
                        binCount = neededBins,
                        visibilityAlpha = if (d.suppressed) 0f else 1f
                    )
                )
            }
        }

        shelves.clear()
        shelves.addAll(nextList)
    }

    /**
     * Advances simulation by dt seconds with zero object allocation.
     */
    fun step(dt: Float, overlayScreenX: Float, overlayScreenY: Float) {
        if (viewportW <= 0f || viewportH <= 0f) return
        elapsedSec += dt

        // 1. Live scroll & Fluid Motion animation tracking via getLocationOnScreen()
        syncLiveShelfPositions(overlayScreenX, overlayScreenY, dt)

        // 2. Compute net horizontal wind (gentle breeze + tilt drift + decaying swipe impulse)
        val breeze = (
            sin((elapsedSec * 0.42f).toDouble()).toFloat() * 0.65f +
                sin((elapsedSec * 1.13f + 1.4f).toDouble()).toFloat() * 0.35f
            ) * (28f * density * config.windStrength)
        val tiltWind = tiltNormalizedX * 68f * density * (0.4f + 0.6f * config.windStrength)
        effectiveWindPxPerSec = breeze + tiltWind + swipeWindPxPerSec

        // Exponential decay of swipe wind
        val swipeDecay = (1f - dt * 3.8f).coerceAtLeast(0f)
        swipeWindPxPerSec *= swipeDecay
        if (abs(swipeWindPxPerSec) < 1.5f) swipeWindPxPerSec = 0f

        // 3. Step shelf heightMaps (neighbor smoothing, corner overflow, melting)
        stepShelves(dt)

        // 4. Step falling and burst particles + shelf landing collision
        stepParticles(dt)
    }

    /**
     * Renders snow caps, layered falling flakes, and optional Debug Mode overlays.
     * Strictly zero allocations inside this method.
     */
    fun draw(canvas: Canvas) {
        if (viewportW <= 0f || viewportH <= 0f) return

        // 1. Draw rounded Liquid-Glass-friendly snow caps on active shelves
        drawSnowCaps(canvas)

        // 2. Draw falling and burst snow particles
        drawParticles(canvas)

        // 3. Optional Debug Mode overlay
        if (config.debugMode) {
            drawDebugOverlay(canvas)
        }
    }

    private fun syncLiveShelfPositions(overlayScreenX: Float, overlayScreenY: Float, dt: Float) {
        val checkAnims = config.hideOnScaleAnimations
        for (i in 0 until shelves.size) {
            val s = shelves[i]
            val view = s.viewRef.get()
            if (view == null || !view.isAttachedToWindow || view.visibility != View.VISIBLE) {
                s.suppressed = true
            } else {
                view.getLocationOnScreen(reusableLoc)
                val newViewLeft = reusableLoc[0] - overlayScreenX
                val newViewTop = reusableLoc[1] - overlayScreenY
                val dx = newViewLeft - s.screenRect.left
                val dy = newViewTop - s.screenRect.top
                if (dx != 0f || dy != 0f) {
                    s.screenRect.offset(dx, dy)
                    s.landingLeft = newViewLeft + s.localOffsetLeft
                    s.landingRight = s.landingLeft + s.landingWidth
                    s.landingY = newViewTop + s.localOffsetTop
                }
                s.suppressed = checkAnims && isViewCurrentlyAnimatingOrFaded(view)
            }

            val targetAlpha = if (s.suppressed) 0f else 1f
            val rate = if (targetAlpha < s.visibilityAlpha) 11f else 5.5f
            s.visibilityAlpha += (targetAlpha - s.visibilityAlpha) * (dt * rate).coerceAtMost(1f)
            if (s.visibilityAlpha < 0.01f && targetAlpha == 0f) s.visibilityAlpha = 0f
            if (s.visibilityAlpha > 0.99f && targetAlpha == 1f) s.visibilityAlpha = 1f
        }
    }

    private fun isViewCurrentlyAnimatingOrFaded(view: View): Boolean {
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

    private fun stepShelves(dt: Float) {
        val baseMaxCapPx = config.capMaxHeightDp * density
        val meltPerSecPx = config.meltSpeed * 0.55f * density
        val smoothRate = (dt * 6.5f).coerceAtMost(0.32f)

        for (i in 0 until shelves.size) {
            val s = shelves[i]
            if (!s.hasSnow) continue

            val bins = s.binCount
            val hm = s.heightMap
            val scratch = s.smoothScratch
            val maxCapForShelf = maxCapPxForType(s.type, baseMaxCapPx)
            val cornerBins = (s.cornerRadiusPx / s.cellStepPx).coerceIn(1.5f, bins * 0.42f)

            var maxH = 0f
            for (b in 0 until bins) {
                val cur = hm[b]
                val leftH = if (b > 0) hm[b - 1] else 0f
                val rightH = if (b < bins - 1) hm[b + 1] else 0f

                // Neighbor smoothing for natural dome curvature
                val avgNeighbor = (leftH + rightH) * 0.5f
                var nextH = cur + (avgNeighbor - cur) * smoothRate

                // Gradual melt
                if (nextH > 0f && meltPerSecPx > 0f) {
                    nextH -= meltPerSecPx * dt
                }

                // Rounded corner envelope cap so snow slides naturally off curved icon/card shoulders
                val localMax = localCornerCapLimit(b, bins, cornerBins, maxCapForShelf)
                if (nextH > localMax) {
                    val excess = nextH - localMax
                    nextH = localMax
                    // Occasionally spawn a gentle sliding flake off rounded shoulders
                    if ((b <= 2 || b >= bins - 3) && excess > 0.28f * density && nextFloat01() < 0.16f) {
                        val slideDir = if (b <= 2) -1f else 1f
                        val spawnX = s.landingLeft + (b + 0.5f) * s.cellStepPx
                        spawnBurstParticle(
                            x = spawnX,
                            y = s.landingY - nextH * 0.5f,
                            vx = slideDir * (22f + nextFloat01() * 34f) * density,
                            vy = (18f + nextFloat01() * 28f) * density,
                            radius = (1.3f + nextFloat01() * 1.1f) * density
                        )
                    }
                }

                if (nextH < 0.08f) nextH = 0f
                scratch[b] = nextH
                if (nextH > maxH) maxH = nextH
            }

            // Copy smoothed buffer back into heightMap
            for (b in 0 until bins) {
                hm[b] = scratch[b]
            }
            s.peakHeightPx = maxH
            s.hasSnow = maxH > 0.15f
        }
    }

    private fun stepParticles(dt: Float) {
        val marginX = 36f * density
        val gravityBurst = 240f * density
        val baseMaxCapPx = config.capMaxHeightDp * density

        for (i in 0 until MAX_PARTICLES) {
            if (!pActive[i]) continue

            val prevY = pY[i]
            val layer = pLayer[i]
            val layerScale = when (layer) {
                0 -> 0.58f
                1 -> 0.85f
                else -> 1.15f
            }

            val isAmbient = pAmbient[i]
            if (isAmbient) {
                val flutter = sin((elapsedSec * pFreq[i] + pPhase[i]).toDouble()).toFloat() *
                    (18f * density * layerScale)
                val targetVx = effectiveWindPxPerSec * layerScale + flutter
                pVx[i] = pVx[i] + (targetVx - pVx[i]) * (dt * 4.5f).coerceAtMost(1f)
            } else {
                // Burst/shed particles arc under gravity and wind
                pVy[i] = (pVy[i] + gravityBurst * dt).coerceAtMost(320f * density)
                pVx[i] = pVx[i] + (effectiveWindPxPerSec * 0.5f - pVx[i]) * (dt * 2.2f).coerceAtMost(1f)
                pLife[i] -= dt
                if (pLife[i] <= 0f) {
                    pActive[i] = false
                    continue
                }
            }

            val nextX = pX[i] + pVx[i] * dt
            val nextY = prevY + pVy[i] * dt
            pX[i] = nextX
            pY[i] = nextY

            // Horizontal wrap for ambient flakes
            if (isAmbient) {
                if (pX[i] < -marginX) pX[i] += viewportW + marginX * 2f
                else if (pX[i] > viewportW + marginX) pX[i] -= viewportW + marginX * 2f
            }

            // Shelf landing collision (mid and foreground flakes deposit snow; background flakes pass behind visually)
            if (pVy[i] > 0f && (layer >= 1 || !isAmbient)) {
                if (tryLandOnShelf(i, prevY, nextX, nextY, baseMaxCapPx)) {
                    if (isAmbient) {
                        respawnAmbientParticle(i, atTop = true)
                    } else {
                        pActive[i] = false
                    }
                    continue
                }
            }

            // Bottom / off-screen exit
            if (nextY > viewportH + 16f * density ||
                (!isAmbient && (nextX < -marginX * 2f || nextX > viewportW + marginX * 2f))
            ) {
                if (isAmbient) {
                    respawnAmbientParticle(i, atTop = true)
                } else {
                    pActive[i] = false
                }
            }
        }
    }

    private fun tryLandOnShelf(
        pIndex: Int,
        prevY: Float,
        x: Float,
        y: Float,
        baseMaxCapPx: Float
    ): Boolean {
        val shelfCount = shelves.size
        for (sIdx in 0 until shelfCount) {
            val s = shelves[sIdx]
            if (s.visibilityAlpha < 0.45f) continue
            if (x < s.landingLeft || x > s.landingRight) continue

            val bin = ((x - s.landingLeft) / s.cellStepPx).toInt().coerceIn(0, s.binCount - 1)
            val surfaceY = s.landingY - s.heightMap[bin]

            // Check downward crossing onto the snow cap or shelf top edge
            if (prevY <= surfaceY + 3f * density && y >= surfaceY) {
                val maxCapForShelf = maxCapPxForType(s.type, baseMaxCapPx)
                val cornerBins = (s.cornerRadiusPx / s.cellStepPx).coerceIn(1.5f, s.binCount * 0.42f)
                val localLimit = localCornerCapLimit(bin, s.binCount, cornerBins, maxCapForShelf)

                if (s.heightMap[bin] >= localLimit * 0.96f) {
                    // Cap is full here: let flake slide gently outward instead of building an unnatural wall
                    val center = (s.landingLeft + s.landingRight) * 0.5f
                    val push = if (x < center) -1f else 1f
                    pVx[pIndex] += push * (35f * density)
                    pY[pIndex] = surfaceY + 2f * density
                    return false
                }

                // Deposit snow mass into hit bin + gentle shoulder spread
                val mass = (pRadius[pIndex] * 0.62f).coerceIn(0.6f * density, 2.2f * density)
                val hm = s.heightMap
                hm[bin] = min(localLimit, hm[bin] + mass)
                if (bin > 0) {
                    hm[bin - 1] = min(
                        localCornerCapLimit(bin - 1, s.binCount, cornerBins, maxCapForShelf),
                        hm[bin - 1] + mass * 0.36f
                    )
                }
                if (bin < s.binCount - 1) {
                    hm[bin + 1] = min(
                        localCornerCapLimit(bin + 1, s.binCount, cornerBins, maxCapForShelf),
                        hm[bin + 1] + mass * 0.36f
                    )
                }
                s.hasSnow = true
                if (hm[bin] > s.peakHeightPx) {
                    s.peakHeightPx = hm[bin]
                }
                return true
            }
        }
        return false
    }

    private fun drawSnowCaps(canvas: Canvas) {
        val shadowDropPx = 1.8f * density
        val baseRimInsetPx = 0.8f * density

        for (i in 0 until shelves.size) {
            val s = shelves[i]
            if (!s.hasSnow || s.visibilityAlpha <= 0.02f) continue

            val bins = s.binCount
            if (bins < 3) continue
            val hm = s.heightMap
            val step = s.cellStepPx
            val left = s.landingLeft
            val right = s.landingRight
            val baseY = s.landingY + baseRimInsetPx
            val cornerR = min(s.cornerRadiusPx, s.landingWidth * 0.42f)

            val capPath = s.capPath
            val highlightPath = s.highlightPath
            val shadowPath = s.shadowPath
            capPath.rewind()
            highlightPath.rewind()
            shadowPath.rewind()

            // Start cleanly at left rounded shoulder (guaranteed startX < endX even on narrow shelves)
            val edgeInset = min(min(cornerR * 0.20f, 3f * density), s.landingWidth * 0.25f)
            val startX = left + edgeInset
            val endX = right - edgeInset
            capPath.moveTo(startX, baseY)
            highlightPath.moveTo(startX, baseY - hm[0] * 0.7f)

            var prevX = startX
            var prevTopY = baseY - hm[0]
            capPath.lineTo(prevX, prevTopY)

            for (b in 0 until bins) {
                val cx = (left + (b + 0.5f) * step).coerceIn(startX, endX)
                val h = hm[b]
                val topY = baseY - h
                val midX = (prevX + cx) * 0.5f
                val midY = (prevTopY + topY) * 0.5f
                capPath.quadTo(prevX, prevTopY, midX, midY)
                highlightPath.quadTo(prevX, prevTopY + 0.6f * density, midX, midY + 0.6f * density)
                prevX = cx
                prevTopY = topY
            }

            capPath.lineTo(endX, baseY)
            highlightPath.lineTo(endX, baseY - hm[bins - 1] * 0.5f)

            // Soft bottom edge hugging the icon/card top contour
            val midBaseX = (startX + endX) * 0.5f
            capPath.quadTo(midBaseX, baseY + 1.1f * density, startX, baseY)
            capPath.close()

            // Subtle underside shadow for depth against OriginOS Liquid Glass light cards
            shadowPath.set(capPath)
            shadowPath.offset(0f, shadowDropPx)

            val alphaScale = s.visibilityAlpha
            capShadowPaint.alpha = (46f * alphaScale).toInt().coerceIn(0, 255)
            capBodyPaint.alpha = (224f * alphaScale).toInt().coerceIn(0, 255)
            capHighlightPaint.alpha = (242f * alphaScale).toInt().coerceIn(0, 255)

            canvas.drawPath(shadowPath, capShadowPaint)
            canvas.drawPath(capPath, capBodyPaint)
            canvas.drawPath(highlightPath, capHighlightPaint)
        }
    }

    private fun drawParticles(canvas: Canvas) {
        for (i in 0 until MAX_PARTICLES) {
            if (!pActive[i]) continue

            val x = pX[i]
            val y = pY[i]
            val r = pRadius[i]
            var alpha = pAlpha[i]
            if (!pAmbient[i]) {
                alpha *= (pLife[i] / 1.4f).coerceIn(0f, 1f)
            }
            if (alpha <= 0.02f) continue

            // Soft outer halo for mid/near flakes (Liquid Glass soft bloom without BlurMaskFilter cost)
            if (pLayer[i] >= 1) {
                flakeHaloPaint.alpha = (alpha * 78f).toInt().coerceIn(0, 255)
                canvas.drawCircle(x, y, r * 1.9f, flakeHaloPaint)
            }
            flakeCorePaint.alpha = (alpha * 238f).toInt().coerceIn(0, 255)
            canvas.drawCircle(x, y, r, flakeCorePaint)
        }
    }

    private fun drawDebugOverlay(canvas: Canvas) {
        val textPadH = 3.5f * density
        val textPadV = 2.0f * density
        val textHeight = debugLabelTextPaint.textSize

        for (i in 0 until shelves.size) {
            val s = shelves[i]
            val baseColor = when (s.type) {
                ShelfType.ICON -> Color.rgb(66, 196, 255)
                ShelfType.FOLDER -> Color.rgb(255, 196, 61)
                ShelfType.WIDGET -> Color.rgb(165, 118, 255)
                ShelfType.DOCK -> Color.rgb(84, 232, 148)
                ShelfType.CUSTOM -> Color.rgb(255, 110, 160)
            }

            debugBoxFillPaint.color = Color.argb(
                if (s.suppressed) 22 else 46,
                Color.red(baseColor),
                Color.green(baseColor),
                Color.blue(baseColor)
            )
            debugBoxStrokePaint.color = Color.argb(
                if (s.suppressed) 110 else 220,
                Color.red(baseColor),
                Color.green(baseColor),
                Color.blue(baseColor)
            )

            canvas.drawRoundRect(s.screenRect, s.cornerRadiusPx * 0.4f, s.cornerRadiusPx * 0.4f, debugBoxFillPaint)
            canvas.drawRoundRect(s.screenRect, s.cornerRadiusPx * 0.4f, s.cornerRadiusPx * 0.4f, debugBoxStrokePaint)

            // Bright horizontal line at the exact computed landing edge
            debugLandingLinePaint.alpha = if (s.suppressed) 90 else 255
            canvas.drawLine(s.landingLeft, s.landingY, s.landingRight, s.landingY, debugLandingLinePaint)

            // Compact tag showing short class name + detected type + Y-offset
            val labelW = debugLabelTextPaint.measureText(s.debugLabel)
            val labelLeft = s.landingLeft.coerceIn(4f * density, (viewportW - labelW - textPadH * 2f).coerceAtLeast(4f * density))
            val labelTop = (s.landingY - textHeight - textPadV * 2f - 2f * density).coerceAtLeast(2f * density)
            debugLabelBgRect.set(
                labelLeft,
                labelTop,
                labelLeft + labelW + textPadH * 2f,
                labelTop + textHeight + textPadV * 2f
            )
            canvas.drawRoundRect(debugLabelBgRect, 3f * density, 3f * density, debugLabelBgPaint)
            canvas.drawText(
                s.debugLabel,
                labelLeft + textPadH,
                labelTop + textHeight + textPadV * 0.5f,
                debugLabelTextPaint
            )
        }
    }

    private fun burstShelf(s: ShelfRuntime, impulseScale: Float) {
        val bins = s.binCount
        val hm = s.heightMap
        val step = s.cellStepPx

        for (b in 0 until bins) {
            val h = hm[b]
            if (h <= 0.35f) continue
            hm[b] = 0f

            // Spawn proportional puff particles from this bin
            if (b % 2 == 0 || h > 4f * density) {
                val px = s.landingLeft + (b + 0.5f) * step
                val py = s.landingY - h * 0.5f
                val spreadX = (nextFloat01() - 0.5f) * 150f * density * impulseScale
                val liftY = -(40f + nextFloat01() * 115f) * density * impulseScale
                val rad = (1.3f + (h / (12f * density)).coerceIn(0f, 1.4f)) * density
                spawnBurstParticle(px, py, spreadX + swipeWindPxPerSec * 0.3f, liftY, rad)
            }
        }
        s.hasSnow = false
        s.peakHeightPx = 0f
    }

    private fun shedShelvesFromWind(ratio: Float, windKickVx: Float) {
        for (i in 0 until shelves.size) {
            val s = shelves[i]
            if (!s.hasSnow || s.visibilityAlpha < 0.4f) continue
            val bins = s.binCount
            val hm = s.heightMap
            val step = s.cellStepPx
            var maxH = 0f

            for (b in 0 until bins) {
                val h = hm[b]
                if (h <= 0.5f) continue
                val removed = h * ratio
                val remaining = (h - removed).coerceAtLeast(0f)
                hm[b] = remaining
                if (remaining > maxH) maxH = remaining

                if (removed > 0.35f * density && nextFloat01() < 0.25f) {
                    spawnBurstParticle(
                        x = s.landingLeft + (b + 0.5f) * step,
                        y = s.landingY - remaining,
                        vx = windKickVx * (0.75f + nextFloat01() * 0.5f),
                        vy = -(12f + nextFloat01() * 35f) * density,
                        radius = (1.2f + nextFloat01() * 1.1f) * density
                    )
                }
            }
            s.peakHeightPx = maxH
            s.hasSnow = maxH > 0.15f
        }
    }

    private fun spawnBurstParticle(x: Float, y: Float, vx: Float, vy: Float, radius: Float) {
        val idx = burstCursor
        burstCursor++
        if (burstCursor >= MAX_PARTICLES) {
            burstCursor = MAX_AMBIENT_PARTICLES
        }
        pActive[idx] = true
        pAmbient[idx] = false
        pX[idx] = x
        pY[idx] = y
        pVx[idx] = vx
        pVy[idx] = vy
        pRadius[idx] = radius.coerceIn(1.0f * density, 3.4f * density)
        pAlpha[idx] = 0.72f + nextFloat01() * 0.24f
        pPhase[idx] = nextFloat01() * 6.283185f
        pFreq[idx] = 1.8f + nextFloat01() * 2.0f
        pLayer[idx] = 2
        pLife[idx] = 1.1f + nextFloat01() * 1.0f
    }

    private fun syncAmbientPoolCount(randomizeY: Boolean) {
        if (viewportW <= 0f || viewportH <= 0f) return
        val target = config.flakeDensity.coerceIn(20, MAX_AMBIENT_PARTICLES)
        for (i in 0 until MAX_AMBIENT_PARTICLES) {
            if (i < target) {
                if (!pActive[i] || randomizeY) {
                    pActive[i] = true
                    pAmbient[i] = true
                    respawnAmbientParticle(i, atTop = !randomizeY)
                }
            } else {
                pActive[i] = false
            }
        }
    }

    private fun respawnAmbientParticle(index: Int, atTop: Boolean) {
        val r = nextFloat01()
        val layer = when {
            r < 0.34f -> 0 // Far background: tiny, gentle, translucent
            r < 0.76f -> 1 // Mid layer: medium, lands on shelves
            else -> 2      // Foreground: soft bloom, lands on shelves
        }
        pLayer[index] = layer
        pX[index] = nextFloat01() * viewportW
        pY[index] = if (atTop) -(nextFloat01() * 80f * density + 6f * density) else nextFloat01() * viewportH
        pRadius[index] = when (layer) {
            0 -> (1.15f + nextFloat01() * 0.75f) * density
            1 -> (1.85f + nextFloat01() * 1.10f) * density
            else -> (2.75f + nextFloat01() * 1.35f) * density
        }
        pVy[index] = when (layer) {
            0 -> (28f + nextFloat01() * 22f) * density
            1 -> (48f + nextFloat01() * 34f) * density
            else -> (72f + nextFloat01() * 44f) * density
        }
        pVx[index] = effectiveWindPxPerSec * (0.6f + layer * 0.25f)
        pAlpha[index] = when (layer) {
            0 -> 0.34f + nextFloat01() * 0.22f
            1 -> 0.58f + nextFloat01() * 0.24f
            else -> 0.76f + nextFloat01() * 0.20f
        }
        pPhase[index] = nextFloat01() * 6.283185f
        pFreq[index] = 0.85f + nextFloat01() * 1.55f
        pLife[index] = 1f
    }

    private fun maxCapPxForType(type: ShelfType, baseMaxCapPx: Float): Float {
        return when (type) {
            ShelfType.ICON -> baseMaxCapPx * 0.85f
            ShelfType.DOCK -> baseMaxCapPx * 0.78f
            ShelfType.FOLDER -> baseMaxCapPx * 0.96f
            ShelfType.WIDGET -> baseMaxCapPx * 1.05f
            ShelfType.CUSTOM -> baseMaxCapPx
        }
    }

    private fun localCornerCapLimit(
        bin: Int,
        totalBins: Int,
        cornerBins: Float,
        maxCapPx: Float
    ): Float {
        val distFromEdge = min(bin + 0.5f, (totalBins - bin) - 0.5f)
        if (distFromEdge >= cornerBins) return maxCapPx
        val normalized = (distFromEdge / cornerBins).coerceIn(0f, 1f)
        // Smooth circular shoulder taper so snow hugs OriginOS squircle corners
        val oneMinus = 1f - normalized
        val profile = sqrt((1f - oneMinus * oneMinus).coerceAtLeast(0f))
        return maxCapPx * (0.14f + 0.86f * profile)
    }

    private fun resampleHeightMap(src: FloatArray, srcCount: Int, dst: FloatArray, dstCount: Int) {
        if (srcCount <= 0 || dstCount <= 0) return
        for (i in 0 until dstCount) {
            val srcPos = (i.toFloat() / max(1, dstCount - 1)) * max(0, srcCount - 1)
            val idx0 = srcPos.toInt().coerceIn(0, srcCount - 1)
            val idx1 = (idx0 + 1).coerceIn(0, srcCount - 1)
            val frac = srcPos - idx0
            dst[i] = src[idx0] * (1f - frac) + src[idx1] * frac
        }
    }

    private fun nextFloat01(): Float {
        var x = rngState
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        rngState = x
        return ((x ushr 8) and 0xFFFFFF) / 16777216f
    }

    companion object {
        private const val MAX_AMBIENT_PARTICLES = 360
        private const val MAX_BURST_PARTICLES = 240
        private const val MAX_PARTICLES = MAX_AMBIENT_PARTICLES + MAX_BURST_PARTICLES
    }
}
