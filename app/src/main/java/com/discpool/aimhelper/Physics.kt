package com.discpool.aimhelper

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * 2D ray-circle collision, wall bounce reflection, and multi-step trajectory predictor.
 * Pure visual math — never touches or injects any game input.
 */
class Physics(
    private val friction: Double = Config.FRICTION,
    private val wallBounce: Double = Config.WALL_BOUNCE
) {

    /** Normalize a 2D vector to unit length, or return null if near zero. */
    fun normalize(vx: Double, vy: Double): Vec2? {
        val mag = hypot(vx, vy)
        if (mag < 1e-8) return null
        return Vec2(vx / mag, vy / mag)
    }

    /**
     * Analytic ray-circle intersection solving |(p0 + t*d) - c|^2 = r^2.
     * Returns smallest forward t > eps, or null if no forward hit occurs.
     */
    fun rayCircleHit(p0: Vec2, d: Vec2, c: Vec2, r: Double): Double? {
        val ox = p0.x - c.x
        val oy = p0.y - c.y

        val a = d.x * d.x + d.y * d.y
        if (a < 1e-10) return null

        val b = 2.0 * (ox * d.x + oy * d.y)
        val cVal = (ox * ox + oy * oy) - (r * r)
        val discriminant = b * b - 4.0 * a * cVal
        if (discriminant < 0.0) return null

        val sqrtDisc = sqrt(discriminant)
        val t1 = (-b - sqrtDisc) / (2.0 * a)
        val t2 = (-b + sqrtDisc) / (2.0 * a)
        val eps = 1e-4

        return when {
            t1 > eps -> t1
            t2 > eps -> t2
            else -> null
        }
    }

    /**
     * Return smallest positive distance t where ray p + t*d hits any edge of rect.
     * Returns Double.POSITIVE_INFINITY if no wall intersection exists.
     */
    fun wallHit(p: Vec2, d: Vec2, rect: RectD): Double {
        var tMin = Double.POSITIVE_INFINITY
        val eps = 1e-6

        if (abs(d.x) > eps) {
            val tLeft = (rect.left - p.x) / d.x
            if (tLeft > 1e-4) tMin = min(tMin, tLeft)
            val tRight = (rect.right - p.x) / d.x
            if (tRight > 1e-4) tMin = min(tMin, tRight)
        }

        if (abs(d.y) > eps) {
            val tTop = (rect.top - p.y) / d.y
            if (tTop > 1e-4) tMin = min(tMin, tTop)
            val tBottom = (rect.bottom - p.y) / d.y
            if (tBottom > 1e-4) tMin = min(tMin, tBottom)
        }

        return tMin
    }

    /**
     * Reflect unit direction d across whichever wall of rect contains hitPoint.
     */
    fun reflect(d: Vec2, hitPoint: Vec2, rect: RectD): Vec2 {
        val dLeft = abs(hitPoint.x - rect.left)
        val dRight = abs(hitPoint.x - rect.right)
        val dTop = abs(hitPoint.y - rect.top)
        val dBottom = abs(hitPoint.y - rect.bottom)

        val minDist = min(min(dLeft, dRight), min(dTop, dBottom))
        val nx = if (minDist == dLeft || minDist == dRight) -d.x else d.x
        val ny = if (minDist == dTop || minDist == dBottom) -d.y else d.y

        return normalize(nx, ny) ?: d
    }

    /**
     * Predict up to [maxSteps] trajectory segments starting from [striker] along [aimDir].
     * Handles:
     * - Puck collisions (transfers motion along collision_point -> puck_center)
     * - Corner pocket capture (terminates at pocket center)
     * - Cushion wall bounces (reflects ray with energy damping)
     */
    fun predict(
        striker: Circle,
        aimDir: Vec2,
        pucks: List<Circle>,
        pockets: List<Circle>,
        boardRect: RectD,
        frameWidth: Double,
        maxSteps: Int = Config.MAX_RAY_STEPS
    ): List<Segment> {
        var dir = normalize(aimDir.x, aimDir.y) ?: return emptyList()
        val playableRect = boardRect.inset(frameWidth * Config.BOARD_INNER_MARGIN_REL)
        val remaining = pucks.toMutableList()
        val segments = mutableListOf<Segment>()

        var pos = Vec2(striker.x, striker.y)
        var movingR = if (striker.r > 0.0) striker.r else frameWidth * Config.STRIKER_FALLBACK_R_REL
        var energy = 1.0
        val defaultPocketR = frameWidth * Config.POCKET_HIT_R_REL
        val baseMaxDist = boardRect.width * Config.RAY_MAX_DIST_REL

        for (step in 0 until max(1, maxSteps)) {
            if (energy < 0.08) break

            val activeRect = playableRect.inset(movingR)
            val maxDist = baseMaxDist * max(0.25, energy)

            // 1. Nearest puck collision (combined radii for exact rim contact).
            var bestPuckIdx = -1
            var bestPuckT = Double.POSITIVE_INFINITY
            for (i in remaining.indices) {
                val p = remaining[i]
                val pr = if (p.r > 0.0) p.r else frameWidth * Config.PUCK_FALLBACK_R_REL
                val t = rayCircleHit(pos, dir, Vec2(p.x, p.y), movingR + pr)
                if (t != null && t < bestPuckT) {
                    bestPuckT = t
                    bestPuckIdx = i
                }
            }

            // 2. Nearest corner pocket capture.
            var bestPocket: Circle? = null
            var bestPocketT = Double.POSITIVE_INFINITY
            for (pocket in pockets) {
                val pr = if (pocket.r > 0.0) pocket.r else defaultPocketR
                val t = rayCircleHit(pos, dir, Vec2(pocket.x, pocket.y), pr)
                if (t != null && t < bestPocketT) {
                    bestPocketT = t
                    bestPocket = pocket
                }
            }

            // 3. Nearest wall bounce.
            val wallT = wallHit(pos, dir, activeRect)

            val nearestT = min(min(bestPuckT, bestPocketT), min(wallT, maxDist))

            if (nearestT == maxDist || !nearestT.isFinite()) {
                val endPt = Vec2(pos.x + dir.x * maxDist, pos.y + dir.y * maxDist)
                segments.add(Segment(pos, endPt))
                break
            }

            // Case A: Puck collision -> transfer direction to struck puck.
            if (bestPuckIdx >= 0 && nearestT == bestPuckT) {
                val hitPt = Vec2(pos.x + dir.x * bestPuckT, pos.y + dir.y * bestPuckT)
                segments.add(Segment(pos, hitPt))

                val target = remaining.removeAt(bestPuckIdx)
                val nextDir = normalize(target.x - hitPt.x, target.y - hitPt.y) ?: break

                energy *= friction.pow(bestPuckT) * 0.90
                pos = Vec2(target.x, target.y)
                movingR = if (target.r > 0.0) target.r else frameWidth * Config.PUCK_FALLBACK_R_REL
                dir = nextDir
                continue
            }

            // Case B: Pocket reached -> stop at pocket center.
            if (bestPocket != null && nearestT == bestPocketT) {
                segments.add(Segment(pos, Vec2(bestPocket.x, bestPocket.y)))
                break
            }

            // Case C: Wall bounce -> reflect and nudge slightly inward to avoid re-hitting.
            val wallPt = Vec2(pos.x + dir.x * wallT, pos.y + dir.y * wallT)
            segments.add(Segment(pos, wallPt))

            energy *= friction.pow(wallT) * wallBounce
            dir = reflect(dir, wallPt, activeRect)
            pos = Vec2(wallPt.x + dir.x * 1.5, wallPt.y + dir.y * 1.5)
        }

        return segments
    }
}
