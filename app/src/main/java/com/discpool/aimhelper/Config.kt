package com.discpool.aimhelper

/**
 * Central configuration tuned for Carrom Disc Pool (1080x2400 portrait reference).
 * All positions and radii are RELATIVE (0.0 to 1.0) so they auto-scale to any phone screen.
 *
 * OpenCV HSV ranges: H in [0, 179], S in [0, 255], V in [0, 255].
 */
object Config {

    // -----------------------------------------------------------------------
    // Relative Board ROI (fraction of screen width/height)
    // -----------------------------------------------------------------------
    const val BOARD_REL_LEFT = 0.03
    const val BOARD_REL_TOP = 0.27
    const val BOARD_REL_RIGHT = 0.97
    const val BOARD_REL_BOTTOM = 0.73

    // Extra inward margin inside the outer board rect so wall bounces match rails.
    const val BOARD_INNER_MARGIN_REL = 0.025

    // -----------------------------------------------------------------------
    // Relative Pocket Centers: TL, TR, BL, BR
    // -----------------------------------------------------------------------
    val POCKETS_REL: List<Pair<Double, Double>> = listOf(
        Pair(0.075, 0.305), // Top-Left (TL)
        Pair(0.925, 0.305), // Top-Right (TR)
        Pair(0.075, 0.695), // Bottom-Left (BL)
        Pair(0.925, 0.695)  // Bottom-Right (BR)
    )

    // -----------------------------------------------------------------------
    // Relative Striker Baseline Zone
    // -----------------------------------------------------------------------
    const val STRIKER_BASELINE_Y_MIN = 0.63
    const val STRIKER_BASELINE_Y_MAX = 0.69
    const val STRIKER_CENTER_X_REL = 0.50

    // -----------------------------------------------------------------------
    // Relative Object Radii (fraction of full screen width)
    // -----------------------------------------------------------------------
    const val PUCK_MIN_R_REL = 0.030
    const val PUCK_MAX_R_REL = 0.038

    const val POCKET_MIN_R_REL = 0.045
    const val POCKET_MAX_R_REL = 0.060

    // Striker glow ring wraps slightly outside the striker disc itself.
    const val STRIKER_MIN_R_REL = 0.032
    const val STRIKER_MAX_R_REL = 0.058

    // Exclude any candidate black/white puck within this distance of a pocket center.
    const val POCKET_EXCLUDE_DIST_REL = 0.070

    // Max distance a detected dark pocket may sit from its expected corner coordinate.
    const val POCKET_SEARCH_DIST_REL = 0.070

    // -----------------------------------------------------------------------
    // HSV Thresholds (OpenCV H: 0..179, S: 0..255, V: 0..255)
    // -----------------------------------------------------------------------
    // White puck: low saturation, high brightness
    val WHITE_HSV_LOW = doubleArrayOf(0.0, 0.0, 185.0)
    val WHITE_HSV_HIGH = doubleArrayOf(179.0, 55.0, 255.0)

    // Black puck: low saturation, dark brightness
    val BLACK_HSV_LOW = doubleArrayOf(0.0, 0.0, 15.0)
    val BLACK_HSV_HIGH = doubleArrayOf(179.0, 85.0, 80.0)

    // Striker glowing yellow/gold ring
    val STRIKER_GLOW_HSV_LOW = doubleArrayOf(15.0, 140.0, 190.0)
    val STRIKER_GLOW_HSV_HIGH = doubleArrayOf(35.0, 255.0, 255.0)

    // Dark circular corner pockets (V < 55)
    val POCKET_HSV_LOW = doubleArrayOf(0.0, 0.0, 0.0)
    val POCKET_HSV_HIGH = doubleArrayOf(179.0, 255.0, 55.0)

    // -----------------------------------------------------------------------
    // Hybrid Brightness Verification (inner circle mean S & V)
    // Ensures white vs. black pucks are never swapped under slight color shifts.
    // -----------------------------------------------------------------------
    const val WHITE_MEAN_V_MIN = 165.0
    const val WHITE_MEAN_S_MAX = 80.0
    const val BLACK_MEAN_V_MAX = 95.0
    const val BLACK_MEAN_S_MAX = 110.0

    // Contour geometry filters
    const val MIN_PUCK_CIRCULARITY = 0.55
    const val MIN_POCKET_CIRCULARITY = 0.45
    const val MIN_STRIKER_CIRCULARITY = 0.40
    const val MIN_CONTOUR_AREA_RATIO = 0.45
    const val PUCK_DEDUP_DIST_FACTOR = 1.15
    const val MORPH_KERNEL_SIZE = 5

    // -----------------------------------------------------------------------
    // Physics & BestShot Tuning
    // -----------------------------------------------------------------------
    const val FRICTION = 0.996
    const val WALL_BOUNCE = 0.82
    const val MAX_RAY_STEPS = 3
    const val RAY_MAX_DIST_REL = 1.8

    const val PUCK_FALLBACK_R_REL = 0.034
    const val STRIKER_FALLBACK_R_REL = 0.038
    const val POCKET_HIT_R_REL = 0.052
    const val AIM_BLOCK_CLEARANCE_REL = 0.004

    // Cosine of max allowed cut angle (0.30 ≈ 72°).
    const val BEST_SHOT_MIN_DOT = 0.30
    const val BLOCKED_SHOT_PENALTY = 500.0
    const val WEIGHT_ANGLE = 120.0
    const val WEIGHT_POCKET_DIST = 140.0
    const val WEIGHT_STRIKER_DIST = 60.0

    // -----------------------------------------------------------------------
    // Processing & Overlay Visuals
    // -----------------------------------------------------------------------
    // Process frames at most once every N ms to keep battery & CPU reasonable.
    const val MIN_PROCESS_INTERVAL_MS = 50L // ~20 FPS max

    // Toggle debug outlines for detected board, pockets, and all pucks.
    // Disabled by default so overlay graphics are not re-captured as pucks.
    const val SHOW_DEBUG_DETECTIONS = false

    const val COLOR_TRAJECTORY = "#00FF88"
    const val COLOR_STRIKER = "#00E5FF"
    const val COLOR_WHITE_PUCK = "#F5F5F5"
    const val COLOR_BLACK_PUCK = "#FF9800"
    const val COLOR_POCKET = "#FF3D71"
    const val COLOR_BOARD = "#FFD54F"
    const val COLOR_TARGET_PUCK = "#00E5FF"
    const val COLOR_TARGET_POCKET = "#00E5FF"
    const val COLOR_GHOST_POINT = "#00FF88"
    const val COLOR_HUD_TEXT = "#FFFFFF"
}

/** Simple 2D vector / point. */
data class Vec2(val x: Double, val y: Double)

/** Detected circular object in full-screen pixel coordinates. */
data class Circle(val x: Double, val y: Double, val r: Double)

/** Axis-aligned rectangle in full-screen pixel coordinates. */
data class RectD(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    val width: Double get() = right - left
    val height: Double get() = bottom - top

    fun inset(margin: Double): RectD {
        return if (width - 2 * margin > 10.0 && height - 2 * margin > 10.0) {
            RectD(left + margin, top + margin, right - margin, bottom - margin)
        } else {
            this
        }
    }

    fun contains(px: Double, py: Double, margin: Double = 0.0): Boolean {
        return px in (left + margin)..(right - margin) &&
            py in (top + margin)..(bottom - margin)
    }
}

/** Line segment drawn on the overlay Canvas. */
data class Segment(val start: Vec2, val end: Vec2)

/** All detected objects for a single captured frame. */
data class DetectionResult(
    val boardRect: RectD,
    val pockets: List<Circle>,
    val striker: Circle?,
    val whitePucks: List<Circle>,
    val blackPucks: List<Circle>
)

/** Best shot recommendation computed from the current board state. */
data class ShotInfo(
    val aimDir: Vec2,
    val targetPuck: Circle,
    val targetPocket: Circle,
    val ghostPoint: Vec2,
    val score: Double,
    val angleDeg: Double,
    val clearPath: Boolean
)
