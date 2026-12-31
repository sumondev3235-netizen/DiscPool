package com.discpool.aimhelper

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Hybrid OpenCV detector tuned for Carrom Disc Pool (1080x2400 portrait reference).
 * Combines HSV color thresholding + circular contour filtering + inner brightness checks
 * using RELATIVE (0.0..1.0) coordinates so it auto-scales to any phone resolution.
 */
class Detector {

    private data class Candidate(val x: Double, val y: Double, val r: Double, val circularity: Double)

    private val morphKernel: Mat by lazy {
        val k = Config.MORPH_KERNEL_SIZE.coerceAtLeast(3)
        Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(k.toDouble(), k.toDouble()))
    }

    /** Compute the pixel board ROI rectangle from relative config coordinates. */
    fun detectBoardRoi(frameWidth: Int, frameHeight: Int): RectD {
        return RectD(
            left = frameWidth * Config.BOARD_REL_LEFT,
            top = frameHeight * Config.BOARD_REL_TOP,
            right = frameWidth * Config.BOARD_REL_RIGHT,
            bottom = frameHeight * Config.BOARD_REL_BOTTOM
        )
    }

    /**
     * Build a cleaned binary mask matching [lowHsv]..[highHsv].
     * Caller MUST release the returned Mat.
     */
    private fun buildHsvMask(hsv: Mat, lowHsv: DoubleArray, highHsv: DoubleArray): Mat {
        val mask = Mat()
        try {
            Core.inRange(
                hsv,
                Scalar(lowHsv[0], lowHsv[1], lowHsv[2]),
                Scalar(highHsv[0], highHsv[1], highHsv[2]),
                mask
            )
            Imgproc.morphologyEx(mask, mask, Imgproc.MORPH_OPEN, morphKernel)
            Imgproc.morphologyEx(mask, mask, Imgproc.MORPH_CLOSE, morphKernel)
            return mask
        } catch (e: Exception) {
            mask.release()
            throw e
        }
    }

    /**
     * Extract circular contour candidates from a binary mask inside [minR]..[maxR].
     * Returns coordinates shifted by ([offsetX], [offsetY]).
     */
    private fun findCircularCandidates(
        mask: Mat,
        minR: Double,
        maxR: Double,
        minCircularity: Double,
        offsetX: Double = 0.0,
        offsetY: Double = 0.0
    ): List<Candidate> {
        val contours = mutableListOf<MatOfPoint>()
        val hierarchy = Mat()
        val result = mutableListOf<Candidate>()
        val minArea = PI * minR * minR * Config.MIN_CONTOUR_AREA_RATIO

        try {
            Imgproc.findContours(
                mask,
                contours,
                hierarchy,
                Imgproc.RETR_EXTERNAL,
                Imgproc.CHAIN_APPROX_SIMPLE
            )

            for (cnt in contours) {
                val area = Imgproc.contourArea(cnt)
                if (area < minArea) continue

                val cnt2f = MatOfPoint2f(*cnt.toArray())
                try {
                    val perimeter = Imgproc.arcLength(cnt2f, true)
                    if (perimeter <= 0.0) continue

                    val circularity = (4.0 * PI * area) / (perimeter * perimeter)
                    if (circularity < minCircularity) continue

                    val center = Point()
                    val radiusArr = FloatArray(1)
                    Imgproc.minEnclosingCircle(cnt2f, center, radiusArr)
                    val r = radiusArr[0].toDouble()
                    if (r < minR || r > maxR) continue

                    val enclosingArea = PI * r * r
                    if (enclosingArea <= 0.0 || (area / enclosingArea) < Config.MIN_CONTOUR_AREA_RATIO) {
                        continue
                    }

                    result.add(Candidate(center.x + offsetX, center.y + offsetY, r, circularity))
                } finally {
                    cnt2f.release()
                }
            }
        } finally {
            hierarchy.release()
            for (cnt in contours) cnt.release()
        }

        return result
    }

    /**
     * Detect the 4 dark corner pockets (V < 55, radius 0.045*W..0.060*W) near their
     * expected relative centers. Falls back to the relative center if occluded.
     */
    fun detectPockets(hsvMat: Mat, frameWidth: Int, frameHeight: Int): List<Circle> {
        val minR = frameWidth * Config.POCKET_MIN_R_REL
        val maxR = frameWidth * Config.POCKET_MAX_R_REL
        val defaultR = (minR + maxR) * 0.5
        val searchDist = frameWidth * Config.POCKET_SEARCH_DIST_REL

        val mask = buildHsvMask(hsvMat, Config.POCKET_HSV_LOW, Config.POCKET_HSV_HIGH)
        val candidates = try {
            findCircularCandidates(mask, minR, maxR, Config.MIN_POCKET_CIRCULARITY)
        } finally {
            mask.release()
        }

        val used = mutableSetOf<Int>()
        val pockets = mutableListOf<Circle>()

        for ((rx, ry) in Config.POCKETS_REL) {
            val expX = frameWidth * rx
            val expY = frameHeight * ry

            var bestIdx = -1
            var bestDist = searchDist
            for (i in candidates.indices) {
                if (i in used) continue
                val d = hypot(candidates[i].x - expX, candidates[i].y - expY)
                if (d < bestDist) {
                    bestDist = d
                    bestIdx = i
                }
            }

            if (bestIdx >= 0) {
                used.add(bestIdx)
                val c = candidates[bestIdx]
                pockets.add(Circle(c.x, c.y, c.r))
            } else {
                pockets.add(Circle(expX, expY, defaultR))
            }
        }

        return pockets
    }

    /**
     * Detect the striker along the bottom baseline (y: 0.63..0.69 of screen height).
     * 1) Primary: glowing yellow/gold ring HSV (H:15-35, S:140-255, V:190-255).
     * 2) Fallback: bright white circular puck inside the baseline zone.
     */
    fun detectStriker(
        hsvMat: Mat,
        boardRect: RectD,
        frameWidth: Int,
        frameHeight: Int
    ): Circle? {
        val yMin = (frameHeight * Config.STRIKER_BASELINE_Y_MIN).roundToInt().coerceIn(0, frameHeight - 2)
        val yMax = (frameHeight * Config.STRIKER_BASELINE_Y_MAX).roundToInt().coerceIn(yMin + 1, frameHeight)
        val xMin = boardRect.left.roundToInt().coerceIn(0, frameWidth - 2)
        val xMax = boardRect.right.roundToInt().coerceIn(xMin + 1, frameWidth)

        // Expand slightly vertically so the top/bottom arc of the circular ring isn't clipped.
        val padY = (frameWidth * 0.035).roundToInt()
        val cropTop = (yMin - padY).coerceIn(0, frameHeight - 2)
        val cropBottom = (yMax + padY).coerceIn(cropTop + 1, frameHeight)
        val baselineRoiRect = Rect(xMin, cropTop, xMax - xMin, cropBottom - cropTop)

        val baselineHsv = hsvMat.submat(baselineRoiRect)
        val centerX = frameWidth * Config.STRIKER_CENTER_X_REL

        try {
            // Pass 1: glowing yellow/gold ring around the striker.
            val glowMinR = frameWidth * Config.STRIKER_MIN_R_REL
            val glowMaxR = frameWidth * Config.STRIKER_MAX_R_REL
            val glowMask = buildHsvMask(
                baselineHsv,
                Config.STRIKER_GLOW_HSV_LOW,
                Config.STRIKER_GLOW_HSV_HIGH
            )
            val glowCandidates = try {
                findCircularCandidates(
                    glowMask,
                    glowMinR,
                    glowMaxR,
                    Config.MIN_STRIKER_CIRCULARITY,
                    offsetX = xMin.toDouble(),
                    offsetY = cropTop.toDouble()
                ).filter { it.y in yMin.toDouble()..yMax.toDouble() }
            } finally {
                glowMask.release()
            }

            if (glowCandidates.isNotEmpty()) {
                val best = glowCandidates.minByOrNull { abs(it.x - centerX) }!!
                return Circle(best.x, best.y, best.r)
            }

            // Pass 2: fallback white puck inside the baseline zone.
            val puckMinR = frameWidth * Config.PUCK_MIN_R_REL
            val puckMaxR = frameWidth * Config.PUCK_MAX_R_REL
            val whiteMask = buildHsvMask(
                baselineHsv,
                Config.WHITE_HSV_LOW,
                Config.WHITE_HSV_HIGH
            )
            val whiteCandidates = try {
                findCircularCandidates(
                    whiteMask,
                    puckMinR,
                    puckMaxR,
                    Config.MIN_PUCK_CIRCULARITY,
                    offsetX = xMin.toDouble(),
                    offsetY = cropTop.toDouble()
                ).filter { it.y in yMin.toDouble()..yMax.toDouble() }
            } finally {
                whiteMask.release()
            }

            if (whiteCandidates.isNotEmpty()) {
                val best = whiteCandidates.minByOrNull { abs(it.x - centerX) }!!
                return Circle(best.x, best.y, best.r)
            }
        } finally {
            baselineHsv.release()
        }

        return null
    }

    /**
     * Deduplicate overlapping candidates, keeping the highest circularity detection.
     */
    private fun dedupeCandidates(candidates: List<Candidate>, minR: Double): List<Candidate> {
        val sorted = candidates.sortedByDescending { it.circularity }
        val kept = mutableListOf<Candidate>()
        val dedupDist = minR * Config.PUCK_DEDUP_DIST_FACTOR

        for (c in sorted) {
            val overlaps = kept.any { hypot(c.x - it.x, c.y - it.y) <= max(dedupDist, max(c.r, it.r)) }
            if (!overlaps) kept.add(c)
        }
        return kept
    }

    /**
     * Hybrid puck detection inside [boardRect]:
     * 1) Combines white HSV mask, black HSV mask, and value-channel brightness masks.
     * 2) Filters by circular contour geometry and relative radius (0.030*W..0.038*W).
     * 3) Excludes the 4 large corner pockets (position + radius) and the striker.
     * 4) Measures mean inner-circle (S, V) brightness to reliably classify white vs black.
     */
    fun detectPucksHybrid(
        hsvMat: Mat,
        boardRect: RectD,
        frameWidth: Int,
        pockets: List<Circle>,
        striker: Circle?
    ): Pair<List<Circle>, List<Circle>> {
        val roiLeft = boardRect.left.roundToInt().coerceIn(0, hsvMat.cols() - 2)
        val roiTop = boardRect.top.roundToInt().coerceIn(0, hsvMat.rows() - 2)
        val roiRight = boardRect.right.roundToInt().coerceIn(roiLeft + 1, hsvMat.cols())
        val roiBottom = boardRect.bottom.roundToInt().coerceIn(roiTop + 1, hsvMat.rows())
        val roiRect = Rect(roiLeft, roiTop, roiRight - roiLeft, roiBottom - roiTop)

        val puckMinR = frameWidth * Config.PUCK_MIN_R_REL
        val puckMaxR = frameWidth * Config.PUCK_MAX_R_REL
        val pocketMinR = frameWidth * Config.POCKET_MIN_R_REL
        val pocketExcludeDist = frameWidth * Config.POCKET_EXCLUDE_DIST_REL

        val hsvRoi = hsvMat.submat(roiRect)
        val vChannel = Mat()
        val allCandidates = mutableListOf<Candidate>()

        try {
            // Source 1: White HSV mask
            val whiteMask = buildHsvMask(hsvRoi, Config.WHITE_HSV_LOW, Config.WHITE_HSV_HIGH)
            try {
                allCandidates.addAll(
                    findCircularCandidates(
                        whiteMask, puckMinR, puckMaxR, Config.MIN_PUCK_CIRCULARITY,
                        offsetX = roiLeft.toDouble(), offsetY = roiTop.toDouble()
                    )
                )
            } finally {
                whiteMask.release()
            }

            // Source 2: Black HSV mask
            val blackMask = buildHsvMask(hsvRoi, Config.BLACK_HSV_LOW, Config.BLACK_HSV_HIGH)
            try {
                allCandidates.addAll(
                    findCircularCandidates(
                        blackMask, puckMinR, puckMaxR, Config.MIN_PUCK_CIRCULARITY,
                        offsetX = roiLeft.toDouble(), offsetY = roiTop.toDouble()
                    )
                )
            } finally {
                blackMask.release()
            }

            // Source 3: Brightness (V channel) fallback for slight lighting/color shifts
            Core.extractChannel(hsvRoi, vChannel, 2)
            val brightThresh = Mat()
            val darkThresh = Mat()
            try {
                Imgproc.threshold(vChannel, brightThresh, 185.0, 255.0, Imgproc.THRESH_BINARY)
                Imgproc.morphologyEx(brightThresh, brightThresh, Imgproc.MORPH_OPEN, morphKernel)
                Imgproc.morphologyEx(brightThresh, brightThresh, Imgproc.MORPH_CLOSE, morphKernel)
                allCandidates.addAll(
                    findCircularCandidates(
                        brightThresh, puckMinR, puckMaxR, Config.MIN_PUCK_CIRCULARITY,
                        offsetX = roiLeft.toDouble(), offsetY = roiTop.toDouble()
                    )
                )

                Imgproc.threshold(vChannel, darkThresh, 80.0, 255.0, Imgproc.THRESH_BINARY_INV)
                Imgproc.morphologyEx(darkThresh, darkThresh, Imgproc.MORPH_OPEN, morphKernel)
                Imgproc.morphologyEx(darkThresh, darkThresh, Imgproc.MORPH_CLOSE, morphKernel)
                allCandidates.addAll(
                    findCircularCandidates(
                        darkThresh, puckMinR, puckMaxR, Config.MIN_PUCK_CIRCULARITY,
                        offsetX = roiLeft.toDouble(), offsetY = roiTop.toDouble()
                    )
                )
            } finally {
                brightThresh.release()
                darkThresh.release()
            }

            // Filter out pockets (by radius & proximity) and striker overlap before classifying.
            val filtered = allCandidates.filter { c ->
                if (c.r >= pocketMinR) return@filter false
                val nearPocket = pockets.any { p -> hypot(c.x - p.x, c.y - p.y) <= pocketExcludeDist }
                if (nearPocket) return@filter false
                if (striker != null && hypot(c.x - striker.x, c.y - striker.y) <= striker.r * 0.95) {
                    return@filter false
                }
                true
            }

            val deduped = dedupeCandidates(filtered, puckMinR)

            // Final hybrid brightness classification using inner 0.65*r circle mean (S, V).
            val whites = mutableListOf<Circle>()
            val blacks = mutableListOf<Circle>()

            for (c in deduped) {
                val localX = (c.x - roiLeft).roundToInt().coerceIn(0, hsvRoi.cols() - 1)
                val localY = (c.y - roiTop).roundToInt().coerceIn(0, hsvRoi.rows() - 1)
                val sampleR = max(3, (c.r * 0.65).roundToInt())

                val sampleRect = Rect(
                    (localX - sampleR).coerceAtLeast(0),
                    (localY - sampleR).coerceAtLeast(0),
                    min(hsvRoi.cols(), localX + sampleR) - (localX - sampleR).coerceAtLeast(0),
                    min(hsvRoi.rows(), localY + sampleR) - (localY - sampleR).coerceAtLeast(0)
                )
                if (sampleRect.width <= 0 || sampleRect.height <= 0) continue

                val patch = hsvRoi.submat(sampleRect)
                val patchMask = Mat.zeros(patch.size(), CvType.CV_8UC1)
                try {
                    val mc = Point((localX - sampleRect.x).toDouble(), (localY - sampleRect.y).toDouble())
                    Imgproc.circle(patchMask, mc, sampleR, Scalar(255.0), -1)
                    val meanHsv = Core.mean(patch, patchMask)
                    val meanS = meanHsv.`val`[1]
                    val meanV = meanHsv.`val`[2]

                    when {
                        meanV >= Config.WHITE_MEAN_V_MIN && meanS <= Config.WHITE_MEAN_S_MAX ->
                            whites.add(Circle(c.x, c.y, c.r))
                        meanV <= Config.BLACK_MEAN_V_MAX && meanS <= Config.BLACK_MEAN_S_MAX ->
                            blacks.add(Circle(c.x, c.y, c.r))
                    }
                } finally {
                    patch.release()
                    patchMask.release()
                }
            }

            return Pair(whites, blacks)
        } finally {
            vChannel.release()
            hsvRoi.release()
        }
    }

    /**
     * Run full detection pipeline on an RGBA OpenCV Mat from MediaProjection.
     * Converts RGBA -> RGB -> HSV once per frame for speed.
     */
    fun detectAll(rgbaMat: Mat): DetectionResult {
        val frameW = rgbaMat.cols()
        val frameH = rgbaMat.rows()
        val boardRect = detectBoardRoi(frameW, frameH)

        val rgbMat = Mat()
        val hsvMat = Mat()
        try {
            Imgproc.cvtColor(rgbaMat, rgbMat, Imgproc.COLOR_RGBA2RGB)
            Imgproc.cvtColor(rgbMat, hsvMat, Imgproc.COLOR_RGB2HSV)

            val pockets = detectPockets(hsvMat, frameW, frameH)
            val striker = detectStriker(hsvMat, boardRect, frameW, frameH)
            val (whites, blacks) = detectPucksHybrid(hsvMat, boardRect, frameW, pockets, striker)

            return DetectionResult(
                boardRect = boardRect,
                pockets = pockets,
                striker = striker,
                whitePucks = whites,
                blackPucks = blacks
            )
        } finally {
            rgbMat.release()
            hsvMat.release()
        }
    }
}
