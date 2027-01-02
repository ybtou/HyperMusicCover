package com.os4.musiccover.island

/**
 * ColorOS spread rebound, pure. The released spring's raw value passes its end by a few
 * percent; the scroll, every alpha and the clock read only the clamped [progress], and only
 * the morphs' vertical nudge sees the overshoot, as pixels past the end. A raw value fed to
 * the morph's motion would extrapolate the card's whole frame (MiniCardMorph.containerFrame),
 * while a nudge moves the container without stretching it.
 */
internal object SpreadRebound {
    /** Release speed ceiling, either direction (progress a second): a flick, not a throw. */
    const val MAX_RELEASE_SPEED = 3.2f

    /**
     * Share of the spring's own pace a release may carry: the speed cap for the distance left
     * is share * omega * remaining. With COLOROS_SPREAD_DAMPING / FOLD_DAMPING every start and
     * flick peaks at 3.1%..4.1% overshoot (the springs' own step overshoot is 3.15% / 3.84%).
     * A larger share (ColorOsNotificationMotion.openingVelocity's 1.0) let a hard fling at a
     * slow Settings.SPRING response overshoot past the 5% budget.
     */
    const val VELOCITY_SHARE = 0.3f

    /** The only progress the scroll, the alphas and the clock may read: clamped to the ends. */
    fun progress(raw: Float): Float = raw.coerceIn(0f, 1f)

    /**
     * The speed handed to a freshly released spring, in progress a second: only toward [to]
     * (1 the list, 0 the fold), and at most the spring's own pace for the distance left - the
     * idea of ColorOsNotificationMotion.openingVelocity, made symmetric for the pull home.
     * -velocityY / span: a finger moving up (velocityY negative) opens, a finger moving down
     * folds. [response] is the spring's Settings.SPRING value in seconds.
     */
    fun releaseVelocity(progress: Float, velocityY: Float, span: Float, to: Float, response: Float): Float {
        if (span <= 0f || span.isNaN() || velocityY.isNaN()) return 0f
        val v = (-velocityY / span).coerceIn(-MAX_RELEASE_SPEED, MAX_RELEASE_SPEED)
        val remaining = if (to >= 0.5f) (1f - progress) else progress
        val omega = 2f * Math.PI.toFloat() / response.coerceAtLeast(0.12f)
        val cap = minOf(MAX_RELEASE_SPEED, remaining.coerceIn(0f, 1f) * omega * VELOCITY_SHARE)
        return if (to >= 0.5f) v.coerceIn(0f, cap) else v.coerceIn(-cap, 0f)
    }

    /**
     * A morph's share of the overshoot in pixels: how far [raw] went past its clamped progress,
     * of the row's [travelPx], capped at [maxPx]. Positive is toward the card (MiniCardMorph's
     * nudge); negative is past the island.
     */
    fun nudgePx(raw: Float, travelPx: Float, maxPx: Float): Float =
        ((raw - progress(raw)) * travelPx).coerceIn(-maxPx, maxPx)
}
