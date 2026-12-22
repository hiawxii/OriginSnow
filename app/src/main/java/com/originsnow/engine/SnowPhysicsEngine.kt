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

class SnowPhysicsEngine(
    private val density: Float,
    initialConfig: SnowConfig
) {
    private class ShelfRuntime(
        var viewIdHash: Int,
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
        val seedPhase: Float,
        var visibilityAlpha: Float = 1f,
        var hasSnow: Boolean = false,
        var peakHeightPx: Float = 0f,
        var regrowProgress: Float = 1f,
        var bonusHeightPx: Float = 0f,
        var missedScans: Int = 0,
        var matchedThisScan: Boolean = false,
        val capPath: Path = Path(),
        val highlightPath: Path = Path(),
        val shadowPath: Path = Path()
    )

    private var config: SnowConfig = initialConfig
    private var viewportW = 0f
    private var viewportH = 0f
    private var elapsedSec = 0f

    private var tiltNormalizedX = 0f
    private var swipeWindPxPerSec = 0f
    private var effectiveWindPxPerSec = 0f

    private var rngState: Int = 0x5A17C93B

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

    // Pre-allocated curve sample buffers (zero allocation inside drawSnowCaps)
    private val sampleX = FloatArray(CURVE_SAMPLES)
    private val sampleBotY = FloatArray(CURVE_SAMPLES)
    private val sampleTopY = FloatArray(CURVE_SAMPLES)
    private val sampleH = FloatArray(CURVE_SAMPLES)

    private val shelves = ArrayList<ShelfRuntime>(40)
    private val reusableLoc = IntArray(2)
    private val debugLabelBgRect = RectF()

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
        color = Color.argb(44, 145, 174, 210)
    }

    private val capBodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(236, 246, 251, 255)
    }

    private val capHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = (1.15f * density).coerceAtLeast(1.2f)
        color = Color.argb(235, 255, 255, 255)
    }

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
        val turnedAlwaysOn = !config.alwaysOnCaps && newConfig.alwaysOnCaps
        config = newConfig
        if (turnedAlwaysOn) {
            for (i in 0 until shelves.size) {
                shelves[i].regrowProgress = 1f
            }
        }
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
        if (absVel > 650f && config.snowCapsEnabled) {
            val shedRatio = ((absVel - 650f) / 3600f).coerceIn(0.03f, 0.24f)
            val directionSign = if (velPxPerSec >= 0f) 1f else -1f
            shedShelvesFromWind(shedRatio, directionSign * min(absVel * 0.14f, 220f * density))
        }
    }

    fun handleTapAt(localX: Float, localY: Float, isLongPress: Boolean) {
        if (!config.snowCapsEnabled) return
        val tapMarginY = (config.capMaxHeightDp + 14f) * density
        val tapMarginX = 10f * density

        for (i in 0 until shelves.size) {
            val s = shelves[i]
            if (s.visibilityAlpha < 0.2f) continue
            val hitX = localX >= s.landingLeft - tapMarginX && localX <= s.landingRight + tapMarginX
            val hitY = localY >= s.landingY - tapMarginY && localY <= s.screenRect.bottom + 8f * density
            if (hitX && hitY) {
                val activeCap = if (config.alwaysOnCaps) s.regrowProgress > 0.2f else s.hasSnow
                if (activeCap) {
                    burstShelf(s, impulseScale = if (isLongPress) 1.55f else 1.0f)
                }
                return
            }
        }
    }

    fun burstAllShelves() {
        if (!config.snowCapsEnabled) return
        for (i in 0 until shelves.size) {
            val s = shelves[i]
            val activeCap = if (config.alwaysOnCaps) s.regrowProgress > 0.2f else s.hasSnow
            if (activeCap) {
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
            s.bonusHeightPx = 0f
            if (config.alwaysOnCaps) {
                s.regrowProgress = 0f
            }
        }
        for (i in MAX_AMBIENT_PARTICLES until MAX_PARTICLES) {
            pActive[i] = false
        }
    }

    fun updateDetectedShelves(detected: List<DetectedShelf>, overlayScreenX: Float, overlayScreenY: Float) {
        val oldByHash = HashMap<Int, ShelfRuntime>(shelves.size * 2 + 1)
        for (i in 0 until shelves.size) {
            val old = shelves[i]
            old.matchedThisScan = false
            oldByHash[old.viewIdHash] = old
        }

        val cellStepPx = (3.5f * density).coerceIn(3f, 14f)
        val matchTol = 12f * density
        val nextList = ArrayList<ShelfRuntime>(detected.size + 8)

        for (i in 0 until detected.size) {
            val d = detected[i]
            val localLeft = d.landingLeft - overlayScreenX
            val localRight = d.landingRight - overlayScreenX
            val localLandingY = d.landingY - overlayScreenY
            val width = (localRight - localLeft).coerceAtLeast(16f)
            val neededBins = (width / cellStepPx).toInt().coerceIn(4, 160)

            var prev = oldByHash[d.viewIdHash]
            if (prev != null && prev.matchedThisScan) {
                prev = null
            }
            // Spatial fallback: preserve snow state if launcher recycled a View at the same slot
            if (prev == null) {
                for (j in 0 until shelves.size) {
                    val cand = shelves[j]
                    if (cand.matchedThisScan) continue
                    if (cand.type == d.type &&
                        abs(cand.landingLeft - localLeft) <= matchTol &&
                        abs(cand.landingY - localLandingY) <= matchTol
                    ) {
                        prev = cand
                        break
                    }
                }
            }

            if (prev != null) {
                prev.matchedThisScan = true
                prev.missedScans = 0
                prev.viewIdHash = d.viewIdHash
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
                val seed = ((d.viewIdHash and 0xFF) / 255f) * 6.2831853f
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
                        seedPhase = seed,
                        visibilityAlpha = if (d.suppressed) 0f else 1f,
                        regrowProgress = 1f
                    )
                )
            }
        }

        for (i in 0 until shelves.size) {
            val old = shelves[i]
            if (old.matchedThisScan) continue
            val v = old.viewRef.get()
            if (v != null && v.isAttachedToWindow && v.visibility == View.VISIBLE && old.missedScans < 3) {
                old.missedScans++
                nextList.add(old)
            }
        }

        shelves.clear()
        shelves.addAll(nextList)
    }

    fun step(dt: Float, overlayScreenX: Float, overlayScreenY: Float) {
        if (viewportW <= 0f || viewportH <= 0f) return
        elapsedSec += dt

        syncLiveShelfPositions(overlayScreenX, overlayScreenY, dt)

        val breeze = (
            sin((elapsedSec * 0.42f).toDouble()).toFloat() * 0.65f +
                sin((elapsedSec * 1.13f + 1.4f).toDouble()).toFloat() * 0.35f
            ) * (28f * density * config.windStrength)
        val tiltWind = tiltNormalizedX * 68f * density * (0.4f + 0.6f * config.windStrength)
        effectiveWindPxPerSec = breeze + tiltWind + swipeWindPxPerSec

        val swipeDecay = (1f - dt * 3.8f).coerceAtLeast(0f)
        swipeWindPxPerSec *= swipeDecay
        if (abs(swipeWindPxPerSec) < 1.5f) swipeWindPxPerSec = 0f

        if (config.snowCapsEnabled) {
            stepShelves(dt)
        }
        stepParticles(dt)
    }

    fun draw(canvas: Canvas) {
        if (viewportW <= 0f || viewportH <= 0f) return
        if (config.snowCapsEnabled) {
            drawSnowCaps(canvas)
        }
        drawParticles(canvas)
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
                val offScreen = s.landingRight <= 0f || s.landingLeft >= viewportW
                s.suppressed = offScreen || (checkAnims && isViewCurrentlyAnimatingOrFaded(view))
            }

            val targetAlpha = if (s.suppressed) 0f else 1f
            val rate = if (targetAlpha < s.visibilityAlpha) 10f else 5.5f
            s.visibilityAlpha += (targetAlpha - s.visibilityAlpha) * (dt * rate).coerceAtMost(1f)
            if (s.visibilityAlpha < 0.01f && targetAlpha == 0f) s.visibilityAlpha = 0f
            if (s.visibilityAlpha > 0.99f && targetAlpha == 1f) s.visibilityAlpha = 1f
        }
    }

    private fun isViewCurrentlyAnimatingOrFaded(view: View): Boolean {
        var cur: View? = view
        var hops = 0
        while (cur != null && hops < 4) {
            if (abs(cur.scaleX - 1f) > 0.14f ||
                abs(cur.scaleY - 1f) > 0.14f ||
                cur.alpha < 0.65f
            ) {
                return true
            }
            cur = cur.parent as? View
            hops++
        }
        return false
    }

    private fun stepShelves(dt: Float) {
        if (config.alwaysOnCaps) {
            for (i in 0 until shelves.size) {
                val s = shelves[i]
                if (s.regrowProgress < 1f) {
                    s.regrowProgress = min(1f, s.regrowProgress + dt * 0.42f)
                }
                if (s.bonusHeightPx > 0f) {
                    s.bonusHeightPx = max(0f, s.bonusHeightPx - dt * 0.45f * density)
                }
                s.hasSnow = s.regrowProgress > 0.02f
            }
            return
        }

        val baseMaxCapPx = config.capMaxHeightDp * density
        val meltPerSecPx = config.meltSpeed * 0.14f * density
        val smoothRate = (dt * 3.8f).coerceAtMost(0.20f)

        for (i in 0 until shelves.size) {
            val s = shelves[i]
            if (!s.hasSnow) continue

            val bins = s.binCount
            val hm = s.heightMap
            val scratch = s.smoothScratch
            val maxCapForShelf = maxCapPxForType(s.type, baseMaxCapPx)
            val cornerBins = (s.cornerRadiusPx / s.cellStepPx).coerceIn(1.5f, bins * 0.44f)

            var maxH = 0f
            for (b in 0 until bins) {
                val cur = hm[b]
                val leftH = if (b > 0) hm[b - 1] else 0f
                val rightH = if (b < bins - 1) hm[b + 1] else 0f

                val avgNeighbor = (leftH + rightH) * 0.5f
                var nextH = cur + (avgNeighbor - cur) * smoothRate

                if (nextH > 0f && meltPerSecPx > 0f) {
                    nextH -= meltPerSecPx * dt
                }

                val localMax = localCornerCapLimit(b, bins, cornerBins, maxCapForShelf)
                if (nextH > localMax) {
                    nextH = localMax
                }

                if (nextH < 0.04f) nextH = 0f
                scratch[b] = nextH
                if (nextH > maxH) maxH = nextH
            }

            for (b in 0 until bins) {
                hm[b] = scratch[b]
            }
            s.peakHeightPx = maxH
            s.hasSnow = maxH > 0.08f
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

            if (isAmbient) {
                if (pX[i] < -marginX) pX[i] += viewportW + marginX * 2f
                else if (pX[i] > viewportW + marginX) pX[i] -= viewportW + marginX * 2f
            }

            if (config.snowCapsEnabled && pVy[i] > 0f && (layer >= 1 || !isAmbient)) {
                if (tryLandOnShelf(i, prevY, nextX, nextY, baseMaxCapPx)) {
                    if (isAmbient) {
                        respawnAmbientParticle(i, atTop = true)
                    } else {
                        pActive[i] = false
                    }
                    continue
                }
            }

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

            val maxCapForShelf = maxCapPxForType(s.type, baseMaxCapPx)

            if (config.alwaysOnCaps) {
                val surfaceY = s.landingY - maxCapForShelf * s.regrowProgress * 0.72f
                if (prevY <= surfaceY + 4f * density && y >= surfaceY) {
                    s.bonusHeightPx = min(maxCapForShelf * 0.16f, s.bonusHeightPx + 0.30f * density)
                    return true
                }
                continue
            }

            val bin = ((x - s.landingLeft) / s.cellStepPx).toInt().coerceIn(0, s.binCount - 1)
            val surfaceY = s.landingY - s.heightMap[bin]

            if (prevY <= surfaceY + 3f * density && y >= surfaceY) {
                val cornerBins = (s.cornerRadiusPx / s.cellStepPx).coerceIn(1.5f, s.binCount * 0.44f)
                val localLimit = localCornerCapLimit(bin, s.binCount, cornerBins, maxCapForShelf)

                if (localLimit <= 0.3f * density || s.heightMap[bin] >= localLimit * 0.96f) {
                    val center = (s.landingLeft + s.landingRight) * 0.5f
                    val push = if (x < center) -1f else 1f
                    pVx[pIndex] += push * (35f * density)
                    pY[pIndex] = surfaceY + 2f * density
                    return false
                }

                val mass = (pRadius[pIndex] * 0.95f).coerceIn(1.0f * density, 3.0f * density)
                depositBin(s, bin, mass, cornerBins, maxCapForShelf)
                depositBin(s, bin - 1, mass * 0.65f, cornerBins, maxCapForShelf)
                depositBin(s, bin + 1, mass * 0.65f, cornerBins, maxCapForShelf)
                depositBin(s, bin - 2, mass * 0.28f, cornerBins, maxCapForShelf)
                depositBin(s, bin + 2, mass * 0.28f, cornerBins, maxCapForShelf)
                s.hasSnow = true
                return true
            }
        }
        return false
    }

    private fun depositBin(
        s: ShelfRuntime,
        bin: Int,
        amount: Float,
        cornerBins: Float,
        maxCapForShelf: Float
    ) {
        if (bin < 0 || bin >= s.binCount) return
        val limit = localCornerCapLimit(bin, s.binCount, cornerBins, maxCapForShelf)
        if (limit <= 0.1f) return
        val next = min(limit, s.heightMap[bin] + amount)
        s.heightMap[bin] = next
        if (next > s.peakHeightPx) {
            s.peakHeightPx = next
        }
    }

    private fun drawSnowCaps(canvas: Canvas) {
        val shadowDropPx = 1.4f * density
        val baseRimInsetPx = 0.6f * density
        val curve = config.capEdgeCurve.coerceIn(0f, 1f)
        val baseMaxCapPx = config.capMaxHeightDp * density
        val alwaysOn = config.alwaysOnCaps

        for (i in 0 until shelves.size) {
            val s = shelves[i]
            if (s.visibilityAlpha <= 0.02f) continue

            val massAlpha = if (alwaysOn) {
                s.regrowProgress.coerceIn(0f, 1f)
            } else {
                if (!s.hasSnow || s.peakHeightPx <= 0.12f * density) continue
                (s.peakHeightPx / (2.0f * density)).coerceIn(0f, 1f)
            }
            val alphaScale = s.visibilityAlpha * massAlpha
            if (alphaScale <= 0.02f) continue

            val left = s.landingLeft
            val right = s.landingRight
            val width = s.landingWidth
            val baseY = s.landingY + baseRimInsetPx
            val r = min(s.cornerRadiusPx, width * 0.44f)

            // Higher capEdgeCurve wraps snow further around rounded OriginOS squircle corners
            val edgeInset = (r * (0.48f - 0.44f * curve)).coerceIn(0f, width * 0.30f)
            val startX = left + edgeInset
            val endX = right - edgeInset
            val span = endX - startX
            if (span < 6f * density) continue

            val maxCapForShelf = maxCapPxForType(s.type, baseMaxCapPx)
            val taperWidth = (0.26f - 0.08f * curve).coerceIn(0.14f, 0.30f)
            val bins = s.binCount
            val hm = s.heightMap
            val step = s.cellStepPx

            var maxDrawnH = 0f
            for (k in 0 until CURVE_SAMPLES) {
                val u = k.toFloat() / (CURVE_SAMPLES - 1).toFloat()
                val x = startX + u * span
                val dxEdge = min(x - left, right - x).coerceAtLeast(0f)

                var drop = 0f
                if (r > 1f && dxEdge < r) {
                    val norm = (r - dxEdge) / r
                    val circleDrop = r * (1f - sqrt((1f - norm * norm).coerceAtLeast(0f)))
                    drop = (circleDrop * (0.10f + 1.15f * curve)).coerceAtMost(r * 0.85f)
                }

                val edgeDist = min(u, 1f - u)
                val t = (edgeDist / taperWidth).coerceIn(0f, 1f)
                val shoulder = sin((t * 1.5707963f).toDouble()).toFloat()

                val h = if (alwaysOn) {
                    val wave = 0.93f +
                        0.07f * sin((u * 3.1415927f + s.seedPhase).toDouble()).toFloat() +
                        0.035f * sin((u * 6.2831853f + s.seedPhase * 1.7f).toDouble()).toFloat()
                    (maxCapForShelf * wave + s.bonusHeightPx) * shoulder * s.regrowProgress
                } else {
                    val fBin = ((x - left) / step) - 0.5f
                    val i0 = fBin.toInt().coerceIn(0, bins - 1)
                    val i1 = (i0 + 1).coerceIn(0, bins - 1)
                    val frac = (fBin - i0).coerceIn(0f, 1f)
                    val rawH = hm[i0] * (1f - frac) + hm[i1] * frac
                    rawH * shoulder
                }

                val botY = baseY + drop
                sampleX[k] = x
                sampleBotY[k] = botY
                sampleH[k] = h
                sampleTopY[k] = botY - h
                if (h > maxDrawnH) maxDrawnH = h
            }

            if (maxDrawnH <= 0.12f * density) continue

            val capPath = s.capPath
            val highlightPath = s.highlightPath
            val shadowPath = s.shadowPath
            capPath.rewind()
            highlightPath.rewind()
            shadowPath.rewind()

            // Top snow contour (left -> right)
            capPath.moveTo(sampleX[0], sampleBotY[0])
            for (k in 0 until CURVE_SAMPLES - 1) {
                val midX = (sampleX[k] + sampleX[k + 1]) * 0.5f
                val midY = (sampleTopY[k] + sampleTopY[k + 1]) * 0.5f
                capPath.quadTo(sampleX[k], sampleTopY[k], midX, midY)
            }
            capPath.lineTo(sampleX[CURVE_SAMPLES - 1], sampleBotY[CURVE_SAMPLES - 1])

            // Bottom contour hugging curved icon edges (right -> left)
            val rimPad = 0.7f * density
            for (k in CURVE_SAMPLES - 1 downTo 1) {
                val midX = (sampleX[k] + sampleX[k - 1]) * 0.5f
                val midY = (sampleBotY[k] + sampleBotY[k - 1]) * 0.5f + rimPad
                capPath.quadTo(sampleX[k], sampleBotY[k] + rimPad, midX, midY)
            }
            capPath.lineTo(sampleX[0], sampleBotY[0])
            capPath.close()

            // Soft top highlight drawn strictly over snowy segments (prevents ghost lines)
            val hlThresh = 0.75f * density
            val hlInset = 0.65f * density
            var inHighlight = false
            for (k in 1 until CURVE_SAMPLES - 1) {
                if (sampleH[k] > hlThresh) {
                    val hx = sampleX[k]
                    val hy = sampleTopY[k] + hlInset
                    if (!inHighlight) {
                        highlightPath.moveTo(hx, hy)
                        inHighlight = true
                    } else {
                        val prevHx = sampleX[k - 1]
                        val prevHy = sampleTopY[k - 1] + hlInset
                        highlightPath.quadTo(prevHx, prevHy, (prevHx + hx) * 0.5f, (prevHy + hy) * 0.5f)
                    }
                } else {
                    inHighlight = false
                }
            }

            shadowPath.set(capPath)
            shadowPath.offset(0f, shadowDropPx)

            capShadowPaint.alpha = (44f * alphaScale).toInt().coerceIn(0, 255)
            capBodyPaint.alpha = (236f * alphaScale).toInt().coerceIn(0, 255)
            capHighlightPaint.alpha = (235f * alphaScale).toInt().coerceIn(0, 255)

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

            debugLandingLinePaint.alpha = if (s.suppressed) 90 else 255
            canvas.drawLine(s.landingLeft, s.landingY, s.landingRight, s.landingY, debugLandingLinePaint)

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
        if (config.alwaysOnCaps) {
            val count = (s.landingWidth / (8f * density)).toInt().coerceIn(5, 18)
            val maxCap = maxCapPxForType(s.type, config.capMaxHeightDp * density) * s.regrowProgress
            for (k in 0 until count) {
                val u = (k + 0.5f) / count.toFloat()
                val px = s.landingLeft + u * s.landingWidth
                val py = s.landingY - maxCap * 0.45f
                val spreadX = (nextFloat01() - 0.5f) * 150f * density * impulseScale
                val liftY = -(40f + nextFloat01() * 115f) * density * impulseScale
                val rad = (1.4f + nextFloat01() * 1.2f) * density
                spawnBurstParticle(px, py, spreadX + swipeWindPxPerSec * 0.3f, liftY, rad)
            }
            s.regrowProgress = 0f
            s.bonusHeightPx = 0f
            return
        }

        val bins = s.binCount
        val hm = s.heightMap
        val step = s.cellStepPx

        for (b in 0 until bins) {
            val h = hm[b]
            if (h <= 0.35f) continue
            hm[b] = 0f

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
        if (config.alwaysOnCaps) {
            for (i in 0 until shelves.size) {
                val s = shelves[i]
                if (s.visibilityAlpha < 0.4f || s.regrowProgress < 0.4f) continue
                s.bonusHeightPx = max(0f, s.bonusHeightPx * (1f - ratio))
                if (nextFloat01() < 0.35f) {
                    val px = s.landingLeft + nextFloat01() * s.landingWidth
                    spawnBurstParticle(
                        x = px,
                        y = s.landingY - 3f * density,
                        vx = windKickVx * (0.75f + nextFloat01() * 0.5f),
                        vy = -(12f + nextFloat01() * 32f) * density,
                        radius = (1.2f + nextFloat01() * 1.0f) * density
                    )
                }
            }
            return
        }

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
            s.hasSnow = maxH > 0.08f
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
            r < 0.34f -> 0
            r < 0.76f -> 1
            else -> 2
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
        val oneMinus = 1f - normalized
        val profile = sqrt((1f - oneMinus * oneMinus).coerceAtLeast(0f))
        return maxCapPx * profile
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
        private const val CURVE_SAMPLES = 25
    }
}
