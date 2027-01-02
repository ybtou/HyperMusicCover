package com.os4.musiccover.island

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ColorOS spread rebound: the released spring overshoots its end by a few percent, and only
 * the clamped progress (scroll, alphas, clock) and the capped nudge (morphs) leave it.
 */
class SpreadReboundTest {
    private val responses = listOf(0.18f, 0.38f, 0.60f)

    /** Runs [spring] to rest and returns how far it went past [target] on arrival. */
    private fun overshoot(spring: Jelly, target: Float, hz: Int): Float {
        var past = 0f
        val dt = 1f / hz
        for (frame in 0 until hz * 3) {
            if (spring.atRest()) break
            spring.step(dt)
            val over = if (target >= 1f) spring.value - target else target - spring.value
            if (over > past) past = over
        }
        return past
    }

    @Test fun scrollAndAlphaProgressStayBetweenTheEnds() {
        var raw = -0.2f
        while (raw <= 1.2f) {
            val p = SpreadRebound.progress(raw)
            assertTrue("progress $p for raw $raw", p >= 0f && p <= 1f)
            raw += 0.01f
        }
        assertEquals(0f, SpreadRebound.progress(-0.03f), 0f)
        assertEquals(0f, SpreadRebound.progress(-0.5f), 0f)
        assertEquals(0.5f, SpreadRebound.progress(0.5f), 0f)
        assertEquals(1f, SpreadRebound.progress(1.04f), 0f)
        assertEquals(1f, SpreadRebound.progress(1.5f), 0f)
    }

    @Test fun openingReboundOvershootsBetweenTwoAndFivePercent() {
        for (response in responses) for (hz in listOf(60, 120)) {
            // A tap or a release with no speed: the spring's own step onto the list.
            val spring = Jelly(response, COLOROS_SPREAD_DAMPING).apply { value = 0f; target = 1f }
            val over = overshoot(spring, 1f, hz)
            assertTrue("opening overshoot $over at $response/$hz", over in 0.02f..0.05f)
            assertTrue(spring.atRest())
            assertEquals(1f, spring.value, 0f)
        }
    }

    @Test fun foldReboundOvershootsBetweenTwoAndFivePercent() {
        for (response in responses) for (hz in listOf(60, 120)) {
            // The list folding home on its own, or a pull home let go with no speed.
            val spring = Jelly(response, COLOROS_FOLD_DAMPING).apply { value = 1f; target = 0f }
            val over = overshoot(spring, 0f, hz)
            assertTrue("fold overshoot $over at $response/$hz", over in 0.02f..0.05f)
            assertTrue(spring.atRest())
            assertEquals(0f, spring.value, 0f)
        }
    }

    @Test fun aHardFlingCannotThrowTheReboundPastFivePercent() {
        for (to in listOf(0f, 1f)) for (response in responses) for (hz in listOf(60, 120)) {
            val damping = if (to == 1f) COLOROS_SPREAD_DAMPING else COLOROS_FOLD_DAMPING
            for (step in 0..20) {
                val p = step / 20f
                for (vy in listOf(-12000f, -3000f, -500f, 0f, 500f, 3000f, 12000f)) {
                    for (span in listOf(180f, 600f)) {
                        val v = SpreadRebound.releaseVelocity(p, vy, span, to, response)
                        val spring = Jelly(response, damping).apply {
                            value = p
                            target = to
                            velocity = v
                        }
                        val over = overshoot(spring, to, hz)
                        assertTrue("overshoot $over to=$to p=$p vy=$vy span=$span R=$response hz=$hz",
                            over >= 0f && over <= 0.05f)
                        assertTrue("did not settle to=$to p=$p vy=$vy R=$response", spring.atRest())
                        assertEquals(to, spring.value, 0f)
                    }
                }
            }
        }
    }

    @Test fun releaseVelocityOnlyPushesTowardTheChosenEndAndIsCapped() {
        // A finger moving up opens; the same flick released toward the fold carries nothing.
        val up = -1500f
        assertTrue(SpreadRebound.releaseVelocity(0.4f, up, 400f, 1f, 0.38f) > 0f)
        assertEquals(0f, SpreadRebound.releaseVelocity(0.4f, up, 400f, 0f, 0.38f), 0f)
        // A finger moving down folds; the same flick released toward the list carries nothing.
        val down = 1500f
        assertTrue(SpreadRebound.releaseVelocity(0.6f, down, 400f, 0f, 0.38f) < 0f)
        assertEquals(0f, SpreadRebound.releaseVelocity(0.6f, down, 400f, 1f, 0.38f), 0f)
        // Never more than the absolute ceiling, from any flick or distance.
        for (to in listOf(0f, 1f)) for (response in responses) for (p in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
            for (vy in listOf(-40000f, -8000f, 0f, 8000f, 40000f)) for (span in listOf(1f, 100f, 900f)) {
                val v = SpreadRebound.releaseVelocity(p, vy, span, to, response)
                assertTrue("speed $v to=$to p=$p vy=$vy", kotlin.math.abs(v) <= SpreadRebound.MAX_RELEASE_SPEED)
                if (to >= 0.5f) assertTrue("direction $v to=$to p=$p vy=$vy", v >= 0f)
                else assertTrue("direction $v to=$to p=$p vy=$vy", v <= 0f)
            }
        }
        // Nothing to travel (span 0) or already at the end: no kick.
        assertEquals(0f, SpreadRebound.releaseVelocity(0.5f, -1500f, 0f, 1f, 0.38f), 0f)
        assertEquals(0f, SpreadRebound.releaseVelocity(1f, -1500f, 400f, 1f, 0.38f), 0f)
        assertEquals(0f, SpreadRebound.releaseVelocity(0f, 1500f, 400f, 0f, 0.38f), 0f)
    }

    @Test fun theReboundNudgeStaysWithinItsCapAndFollowsTheOvershoot() {
        val travel = 500f
        val max = 26f
        assertEquals(0f, SpreadRebound.nudgePx(0.5f, travel, max), 0f)
        assertEquals(0f, SpreadRebound.nudgePx(1f, travel, max), 0f)
        assertEquals(15f, SpreadRebound.nudgePx(1.03f, travel, max), 0.01f)
        assertEquals(-15f, SpreadRebound.nudgePx(-0.03f, travel, max), 0.01f)
        assertEquals(max, SpreadRebound.nudgePx(1.5f, travel, max), 0f)
        assertEquals(-max, SpreadRebound.nudgePx(-0.5f, travel, max), 0f)
        for (raw in listOf(-0.5f, -0.04f, 0f, 0.3f, 1f, 1.04f, 1.5f)) {
            val n = SpreadRebound.nudgePx(raw, travel, max)
            assertTrue("nudge $n for raw $raw", n >= -max && n <= max)
            if (raw in 0f..1f) assertEquals(0f, n, 0f)
        }
    }

    @Test fun dampingStaysInJellysStableOvershootingRange() {
        for (d in listOf(COLOROS_SPREAD_DAMPING, COLOROS_FOLD_DAMPING)) {
            assertTrue("damping $d", d in 0.65f..0.9f && d < 1f)
            val spring = Jelly(0.38f, d).apply { value = 0f; target = 1f }
            for (frame in 0 until 240) spring.step(1f / 120f)
            assertTrue(spring.value.isFinite() && spring.velocity.isFinite())
        }
        // The pull home gets a little more give than the open, so its bounce reads.
        assertTrue(COLOROS_FOLD_DAMPING < COLOROS_SPREAD_DAMPING)
    }
}
