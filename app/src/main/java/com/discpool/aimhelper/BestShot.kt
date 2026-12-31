package com.discpool.aimhelper

import kotlin.math.acos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Evaluates every (puck, pocket) pair and picks the highest-scoring shot angle.
 * Prefers small cut angles, short distances, and unobstructed paths.
 */
class BestShot(private val physics: Physics = Physics()) {

    private fun isPathBlocked(
        start: Vec2,
        end: Vec2,
        radius: Double,
        others: List<Circle>,
        clearance: Double
    ): Boolean {
        val segLen = hypot(end.x - start.x, end.y - start.y)
        val segDir = physics.normalize(end.x - start.x, end.y - start.y) ?: return false
        if (segLen < 1.0) return false

        for (other in others) {
            val t = physics.rayCircleHit(
                start,
                segDir,
                Vec2(other.x, other.y),
                radius + other.r + clearance
            )
            if (t != null && t > 0.0 && t < segLen) {
                return true
            }
        }
        return false
    }

    /**
     * Find the best shot for [striker] given all candidate [pucks] and 4 corner [pockets].
     * Returns null if no valid cut angle exists.
     */
    fun choose(
        striker: Circle,
        pucks: List<Circle>,
        pockets: List<Circle>,
        boardRect: RectD,
        frameWidth: Double
    ): ShotInfo? {
        if (pucks.isEmpty() || pockets.isEmpty() || boardRect.width <= 1.0) {
            return null
        }

        val playableRect = boardRect.inset(frameWidth * Config.BOARD_INNER_MARGIN_REL)
        val boardDiag = max(1.0, hypot(playableRect.width, playableRect.height))
        val clearance = frameWidth * Config.AIM_BLOCK_CLEARANCE_REL
        val strikerPos = Vec2(striker.x, striker.y)
        val strikerR = if (striker.r > 0.0) striker.r else frameWidth * Config.STRIKER_FALLBACK_R_REL

        var best: ShotInfo? = null
        var bestScore = Double.NEGATIVE_INFINITY

        for (i in pucks.indices) {
            val target = pucks[i]
            val targetPos = Vec2(target.x, target.y)
            val others = pucks.filterIndexed { idx, _ -> idx != i }

            for (pocket in pockets) {
                val pocketPos = Vec2(pocket.x, pocket.y)
                val distPuckToPocket = hypot(pocketPos.x - targetPos.x, pocketPos.y - targetPos.y)
                val uDP = physics.normalize(pocketPos.x - targetPos.x, pocketPos.y - targetPos.y) ?: continue
                if (distPuckToPocket < target.r) continue

                // Ghost point: exact position where striker center touches target along uDP.
                val contactDist = strikerR + target.r
                val ghost = Vec2(
                    targetPos.x - uDP.x * contactDist,
                    targetPos.y - uDP.y * contactDist
                )

                // Ensure ghost point lies inside the playable rails.
                if (!playableRect.contains(ghost.x, ghost.y, margin = strikerR * 0.45)) {
                    continue
                }

                val distStrikerToGhost = hypot(ghost.x - strikerPos.x, ghost.y - strikerPos.y)
                val uSG = physics.normalize(ghost.x - strikerPos.x, ghost.y - strikerPos.y) ?: continue
                if (distStrikerToGhost < 2.0) continue

                // Cut angle alignment: 1.0 = straight in, < 0.30 ≈ > 72° (too steep).
                val dot = uSG.x * uDP.x + uSG.y * uDP.y
                if (dot < Config.BEST_SHOT_MIN_DOT) continue

                val angleDeg = Math.toDegrees(acos(min(1.0, max(-1.0, dot))))

                // Check blocking pucks on both legs of the shot.
                val strikerBlocked = isPathBlocked(strikerPos, ghost, strikerR, others, clearance)
                val puckBlocked = isPathBlocked(targetPos, pocketPos, target.r, others, clearance)
                val clearPath = !(strikerBlocked || puckBlocked)

                var score = (dot * Config.WEIGHT_ANGLE) -
                    ((distPuckToPocket / boardDiag) * Config.WEIGHT_POCKET_DIST) -
                    ((distStrikerToGhost / boardDiag) * Config.WEIGHT_STRIKER_DIST)

                if (!clearPath) {
                    score -= Config.BLOCKED_SHOT_PENALTY
                }

                if (score > bestScore) {
                    bestScore = score
                    best = ShotInfo(
                        aimDir = uSG,
                        targetPuck = target,
                        targetPocket = pocket,
                        ghostPoint = ghost,
                        score = score,
                        angleDeg = angleDeg,
                        clearPath = clearPath
                    )
                }
            }
        }

        return best
    }
}
