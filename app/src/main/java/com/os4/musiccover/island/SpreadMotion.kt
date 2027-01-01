package com.os4.musiccover.island

import com.os4.musiccover.Main
import com.os4.musiccover.Gen
import com.os4.musiccover.Settings
import com.os4.musiccover.Xp
import com.os4.musiccover.cover.CoverMorphMotion
import android.graphics.Matrix
import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Moved out of MiniPlayerController as it was (MiniPlayerController plan, M1), and given only
 * what it uses of the controller (M2, MiniPlayerParts.kt). See the section comments below for
 * what it is.
 */
internal class SpreadMotion(
    private val views: RowViews,
    private val rowState: RowState,
    private val edits: RowEdits,
    private val rowHost: RowHost,
    private val flightState: FlightState,
    private val motions: Motions,
    // Made before this part: the stack it spreads into and the motions it ends or waits on.
    private val stackHost: StackHost,
    private val cardExchange: CardExchange,
    private val groupMotion: GroupMotion,
    private val swapMotion: SwapMotion,
    /** Made after this part: read while the row spreads, not when this is built. */
    private val noteMorphRef: () -> NoteMorphMotion,
) {
    private val noteMorphMotion get() = noteMorphRef()
    // ------------------------------------------------------------ the whole row out as the stack's list

    /**
     * The stack island opened ColorOS's way (2026-09-30, the user's call). Opened on its own -
     * the ordinary notifications out of the fold, the other islands left in the row - a card
     * then opened from one of those came up over the list. ColorOS's list state has no capsules
     * at all: so here the whole row goes out as the lock screen's own cards while the stack is its
     * list. The music goes up into the media card, each focus island into its row, the islands
     * with no place in the row fade in with the list, and the stack island's own place fades as
     * its rows come out of the fold. Pulled down, the list folds back and every card comes down
     * into its own place - the old "each to its own island" (Group), for the whole row.
     *
     * One progress runs all of it: where the stack's scroll is between the islands' end (the
     * folded stack, NUMBER) and the cards' end (the list), read every frame. Opening, that is the
     * stack's own scroll to its list; closing, the finger's pull and the stack's own settling
     * after it (NumState's hands-up keeps it from resting half way). So the finger, the list and
     * every island move as one and turn as one, with no spring of their own to disagree.
     */

    class Spread(val items: List<SpreadItem>, val stackSeat: Int, val stacked: Boolean) {
        var phase = SPREAD_WAIT
        var since = 0L
        /** The stack's scroll at the islands' end and at the cards' end of this motion. */
        var islandsY = 0
        var cardsY = 0
        /** Frames the scroll has stood still, nothing moving it. */
        var still = 0
        var lastY = Int.MIN_VALUE
        var progress = 0f
        var rawProgress = 0f
        /** The stacked cards may need to catch up when the OEM scroll jumps to its end. */
        var visualAt = 0L
        /** Stuck between the two, the stack was sent to the nearer end once. */
        var nudged = false
        /** The stack's measured focus rows before the spread's came in (NumState.focusCount). */
        var focusBefore: Int? = null
        /** Open, the list's place was read again and the stack sent there once. */
        var reaimed = false
        /** The stack's own drag was on it last frame; and the let-go already sent it home. */
        var wasDragged = false
        var letGoSent = false
        /** Pulled open by a finger still on the island: it scrolls the stack (followFinger). */
        var finger: SpreadFinger? = null
        var collapseFinger: SpreadCollapseFinger? = null
        /** The screen went off or into the doze while it was open; and when it came back on. */
        var slept = false
        var wokeAt = 0L
        /** NumState.inNumber as watchOpen last read it, set when the list opened: a fold is its change to true. */
        var lastInNumber: Boolean? = null
        var lastFrameAt = 0L
        /** The progress the clock was last asked to follow (ClockRoom.roomForRows). */
        var clockP = Float.NaN
        /**
         * Stacked (HyperOS): the row's progress on MiniCardMorph's own CoverMorphMotion, stepped
         * with Settings.SPRING. ColorOS runs on [spring] instead; the two never share a frame.
         */
        var ease: CoverMorphMotion? = null
        var easeAt = 0L
        /**
         * ColorOS: the whole row on a Jelly spring at the media island's own response
         * (Settings.SPRING) with a little more give (COLOROS_SPREAD_DAMPING / FOLD_DAMPING), so
         * the spread opens and folds with the media island's timing and overshoots its end once.
         * Its raw value may leave [0, 1]; only the clamped progress reaches the scroll, the
         * alphas and the clock, and the overshoot reaches the morphs as a small vertical nudge.
         */
        var spring: Jelly? = null
        var springAt = 0L
        /** Where [spring] is going: 1 the list, 0 the fold. Kept across a finger's release. */
        var springTo = 1f
        /** When the landed list last asked the stack for LIST (FOLD_FINISH_MS throttle). */
        var listAskedAt = 0L
        /** When the landed fold last asked the stack to count itself folded. */
        var foldAskedAt = 0L
        /** ColorOS: how many ordinary notifications the list holds (NumState.normalCount). */
        var notificationCount = 0
        /** ColorOS: let go, the progress goes on from the finger's on its own spring (Enhanced letGo). */
        var letGo: Jelly? = null
        var letGoLast = 0L
        /**
         * ColorOS: the capsule is the list's first card (its proxy, scale 1.0 in
         * getStackViewScaleInCapsuleState) - the pill morphs into that row and back.
         */
        var lead: MiniCardMorph? = null
        var leadWhyLogged = false
        var leadRow: View? = null
        /**
         * How far up the finger has the capsule (ColorOS's drag, rubber-banded): held at the
         * commit and gone as the card comes out; let go short, it springs home on [nudgeBack].
         */
        var leadNudge = 0f
        var nudgeBack: Jelly? = null
        var nudgeLast = 0L
        /** The capsule's rest place as the pull began: both ends of the morph are there. */
        var home: CoverMorphMotion.Box? = null
        var footerBottom: Float? = null
        var footerFill = 0f
        var foldMorphEnd: Float? = null
        /**
         * ColorOS's fold into the capsule, on its own spring (ColorOS 17 StackToCapsule:
         * response 0.45, damping 0.999) rather than the stack's scroll.
         */
        var fold: Jelly? = null
        var foldLast = 0L
        /** Folding: each card's place in the list as the fold began: centre x, top, width, height. */
        var closeFrom: Map<View, FloatArray>? = null
        val rearHandoff = ColorOsSpreadHandoff()
    }

    var spread: Spread? = null

    /**
     * The list was open when the phone was unlocked: it opens again on the next lock screen, once
     * the row is up with the stack island in it ([reopenKeptList]). Folded, it is not kept.
     */
    private var listKept = false
    private var listKeptShownAt = 0L

    fun reopenKeptList(shown: Boolean) {
        if (!listKept) return
        val now = android.os.SystemClock.uptimeMillis()
        val awake = !MiniPlayerScene.aodActive && Main.screenOnCached()
        if (!shown || !awake || spread != null || views.player?.visibility != View.VISIBLE) {
            listKeptShownAt = 0L
            return
        }
        if (STACK_ISLAND in rowState.islandKeys && LockIslands.foldsNatively()) {
            listKept = false
            listKeptShownAt = 0L
            views.handler.post { if (spread == null) openSpread("kept over the unlock") }
            return
        }
        // Up without the stack island - its notifications went meanwhile: nothing to open.
        if (listKeptShownAt == 0L) listKeptShownAt = now
        else if (now - listKeptShownAt > LIST_KEPT_WAIT_MS) listKept = false
    }

    fun spreadCollapseAt(x: Float, y: Float): Boolean {
        val s = spread ?: return false
        if (s.phase != SPREAD_OPEN && s.phase != SPREAD_CLOSING) return false
        val stack = stackHost.notificationStack() ?: return false
        val rect = android.graphics.Rect()
        return (0 until stack.childCount).any { i ->
            val row = stack.getChildAt(i)
            (row.javaClass.name.contains("ExpandableNotificationRow") ||
                s.items.any { it.native === row }) && row.isShown && row.alpha > 0f &&
                row.getGlobalVisibleRect(rect) && rect.contains(x.toInt(), y.toInt())
        }
    }

    fun beginSpreadCollapse(startY: Float): Boolean {
        val s = spread ?: return false
        if (s.phase != SPREAD_OPEN && s.phase != SPREAD_CLOSING) return false
        if (!s.stacked) {
            // ColorOS: the pull home starts from the cards as the list draws them (Enhanced's
            // closeFromList), then the finger drives the fold until it is let go.
            if (s.phase == SPREAD_OPEN) {
                val islandsY = NumState.scrollTo("NUMBER") ?: return false
                closeFromList(s, islandsY, NumState.position() ?: s.cardsY)
            }
            s.collapseFinger = SpreadCollapseFinger(startY, s.progress, collapseRange(s))
            s.since = android.os.SystemClock.uptimeMillis()
            s.visualAt = s.since
            s.still = 0
            s.nudged = false
            s.letGoSent = true
            s.fold = null
            s.foldLast = 0L
            s.foldAskedAt = 0L
            spreadTrace("spread collapse owned by islands")
            return true
        }
        if (s.phase == SPREAD_OPEN) {
            s.islandsY = NumState.scrollTo("NUMBER") ?: s.islandsY
            startSpreadMorphs(s, toCards = false)
            s.phase = SPREAD_CLOSING
        }
        s.collapseFinger = SpreadCollapseFinger(startY, s.progress, collapseRange(s))
        s.since = android.os.SystemClock.uptimeMillis()
        s.visualAt = s.since
        s.still = 0
        s.nudged = false
        s.letGoSent = true
        spreadTrace("spread collapse owned by islands")
        return true
    }

    /**
     * How far a pull down takes the list home. Stacked, the PR's 220dp. Plain, from the stack
     * island's card to its place in the row: the card stays under the finger. Left to the
     * stack's own drag, a short pull down was the stack's fold, which ran home on its own spring
     * and left the finger behind (#73, filmed 2026-10-14).
     */
    private fun collapseRange(s: Spread): Float {
        val fallback = views.dp(220f).toFloat()
        if (s.stacked) return fallback
        val pill = s.home ?: views.player?.restBoxOnScreen() ?: return fallback
        val row = (s.leadRow?.takeIf { it.isAttachedToWindow }
            ?: s.items.firstOrNull { it.lead }?.native?.takeIf { it.isAttachedToWindow }
            ?: s.items.firstOrNull { it.native != null }?.native?.takeIf { it.isAttachedToWindow })
            ?: return fallback
        val xy = IntArray(2).also(row::getLocationOnScreen)
        return kotlin.math.abs(pill.y - xy[1]).coerceAtLeast(views.dp(120f).toFloat())
    }

    fun moveSpreadCollapse(y: Float) {
        val s = spread ?: return
        val finger = s.collapseFinger?.takeIf { !it.ended } ?: return
        finger.y = y
        val p = finger.progress()
        NumState.setScroll((s.islandsY + (s.cardsY - s.islandsY) * p).roundToInt())
    }

    fun endSpreadCollapse(velocityY: Float, cancelled: Boolean) {
        val s = spread ?: return
        val finger = s.collapseFinger?.takeIf { !it.ended } ?: return
        finger.target = if (MiniPlayerStackGesture.commits(
                finger.y - finger.startY, velocityY, views.density(), cancelled)) 0f else 1f
        if (!s.stacked) {
            // ColorOS: let go, the list goes home on ColorOS's fold spring (enhanced foldColorOs:
            // StackToCapsule response 0.45, damping 0.999) from where the finger left it; a
            // short pull springs back open on the same spring. The velocity is kept as a start
            // speed limit (ColorOsNotificationMotion.openingVelocity's idea).
            val p = finger.progress().coerceIn(0f, 1f)
            finger.ended = true
            val now = android.os.SystemClock.uptimeMillis()
            if (finger.target == 0f) {
                s.fold = Jelly(SPREAD_ROW_RESPONSE, SPREAD_ROW_DAMPING).apply {
                    value = p
                    target = 0f
                    if (!cancelled && finger.range > 0f) velocity = (-velocityY / finger.range).coerceIn(0f, 3f)
                }
                if (NumState.inNumber != true) NumState.goTo("NUMBER", why = "colorOS fold")
            } else {
                // Back open: the same fold spring returns, the fold pose's gathered geometry is
                // released so the cards follow the progress again.
                s.foldMorphEnd = null
                s.fold = Jelly(SPREAD_ROW_RESPONSE, SPREAD_FOLD_DAMPING).apply {
                    value = p
                    target = 1f
                }
            }
            s.foldLast = now
            s.foldAskedAt = now
            s.still = 0
            return
        }
        // From the finger's last place and speed: down the screen is toward the islands (0).
        val m = finger.motion
        m.value = finger.progress().coerceIn(0f, 1f)
        m.response = Settings.SPRING.get()
        m.damping = 0.8f
        m.velocity = if (cancelled || finger.range <= 0f) 0f
            else (-velocityY / finger.range).coerceIn(-COLLAPSE_RELEASE_SPEED, COLLAPSE_RELEASE_SPEED)
        m.target = finger.target
        finger.ended = true
        s.still = 0
        NumState.goTo(if (finger.target == 0f) "NUMBER" else "LIST", why = "island collapse released")
    }

    /** For `op mini`. */
    fun describeSpread(): String = spread?.let { s ->
        "spread ph=${s.phase} p=${"%.2f".format(s.rawProgress)}/${"%.2f".format(s.progress)} " +
            "y=${s.lastY} ${s.islandsY}->${s.cardsY} " +
            "stack=${s.stackSeat} focus=${s.focusBefore}->${NumState.focusCount()} items=" + s.items.joinToString(",") {
                "${it.key.takeLast(6)}:${it.seat}${if (it.morph?.active == true) "m" else ""}" +
                    "${if (it.native != null) "n" else ""}${if (it.wasOut) "o" else ""}"
            }
    } ?: "spread none"

    private val spreadListener = object : MiniCardMorph.Listener {
        override fun canSettle(morph: MiniCardMorph, toNative: Boolean) = true
        override fun artBridged() = false
        override fun onSettled(morph: MiniCardMorph, toNative: Boolean, completed: Boolean) {}
    }

    /**
     * Busy for a lone stacked card's list, from a pull: the motions that keep it from starting (M0,
     * the subset as it was).
     */
    private fun busyForStackSpread(): Boolean = spread != null ||
        rowState.morph != null || motions.exchanging || motions.noteMorphing || motions.grouping ||
        motions.flying

    /** ColorOS's capsule opens its notification list the same way as the stacked row. */
    private fun colorOs(): Boolean = MiniPlayerConfig.colorOs(rowState.config)

    /** Even a lone stacked card uses the list whose downward pull returns it to its island. */
    fun beginStackSpread(startY: Float): Boolean {
        if (!views.stackedStyle() && !colorOs() || rowState.islandKeys.isEmpty() || busyForStackSpread() ||
            views.player?.visibility != View.VISIBLE) return false
        // The music alone, and no notification in the stack either: there is no list to spread
        // out to. The stack read its fold again a moment after the lift, the spread folded with
        // it, and the card went back into the pill by itself every time (Xiaomi 13, 2026-10-14).
        // Pulled up as the row style pulls it: into the card, and the card chosen.
        if (rowState.islandKeys.all { it == MUSIC_ISLAND } && !stackHasRows()) return false
        openSpread("stack swipe", SpreadFinger(startY))
        return spread != null
    }

    /** Any notification row in the lock screen's stack, folded away or not - the music's aside. */
    private fun stackHasRows(): Boolean {
        val stack = stackHost.notificationStack() ?: return true
        for (i in 0 until stack.childCount) {
            val row = stack.getChildAt(i)
            if (!row.javaClass.name.contains("ExpandableNotificationRow")) continue
            val media = runCatching {
                val entry = Xp.callMethod(row, "getEntry")
                (Xp.getObjectField(entry, "mSbn") as? android.service.notification.StatusBarNotification)
                    ?.notification?.extras?.containsKey(android.app.Notification.EXTRA_MEDIA_SESSION) == true
            }.getOrDefault(false)
            if (!media) return true
        }
        return false
    }

    /**
     * The stack island tapped with one app's notifications in it: that app's newest one opened,
     * as a tap on its own row opens it - the row's click (NotificationClicker), which wakes,
     * asks the keyguard to go first where it has to, and starts the notification's intent. A
     * spread out to a list of one app's notifications was a step on the way to the same place.
     * False when there is more than one app, nothing to open, or no row to click: then it opens.
     */
    fun openSingleApp(why: String): Boolean {
        val key = LockIslands.stackSingleAppLead() ?: return false
        val stack = stackHost.notificationStack() ?: return false
        var row: View? = null
        for (i in 0 until stack.childCount) {
            val child = stack.getChildAt(i)
            if (!child.javaClass.name.contains("ExpandableNotificationRow")) continue
            // Its own row, never its group's: the group's click expands the group instead.
            row = if (stackHost.rowKey(child) == key) child else stackHost.childRows(child).firstOrNull { stackHost.rowKey(it) == key }
            if (row != null) break
        }
        if (row == null || !row.hasOnClickListeners()) {
            MiniPlayerRuntime.noteTouch("open app ($why): no row for ${key.takeLast(6)}, spread instead")
            return false
        }
        MiniPlayerRuntime.noteTouch("open app ($why): ${key.substringAfter('|').substringBefore('|')}")
        // The row's own listener (ExpandableNotificationRowInjector$1) only posts the click to a
        // flow, whose collector dropped it for a row folded away: tapped, nothing happened
        // (2026-10-07). NotificationClicker, which the flow ends in, is the injector's
        // clickListener (NotificationRowBinderImpl): called straight, as the flow would.
        val clicker = runCatching {
            Xp.getObjectField(Xp.callMethod(row, "getInjector"), "clickListener") as? View.OnClickListener
        }.getOrNull()
        if (clicker != null) clicker.onClick(row) else row.performClick()
        return true
    }

    /**
     * Busy for the whole row out as the stack's list (a spread already out is asked first, on its
     * own): the motions that keep it from starting (M0, the subset as it was).
     */
    private fun busyForSpread(): Boolean = rowState.morph != null || motions.exchanging || motions.noteMorphing || motions.grouping ||
        motions.flying

    /**
     * The stack island tapped or pulled open: the whole row out. With another motion under way -
     * a card out, a switch, a flight - only the stack opens, as it did before (openStack).
     */
    fun openSpread(why: String, finger: SpreadFinger? = null) { android.os.Trace.beginSection("MC openSpread"); try {
        if (spread != null) return
        val busy = busyForSpread()
        if (busy || views.player?.visibility != View.VISIBLE) {
            MiniPlayerRuntime.noteTouch("spread refused ($why): busy=$busy; the stack alone")
            LockIslands.openStack(why)
            return
        }
        swapMotion.endSwap()
        rowHost.endRow()
        rowHost.resetIslandDrag()
        views.clearSmallNudge()
        val big = rowState.selectedIsland
        val small = rowState.smallKey
        fun seatOf(key: String) = when (key) {
            big -> SEAT_BIG
            small -> SEAT_SMALL
            else -> SEAT_HIDDEN
        }
        // A page up behind the lock screen (高德's map, a countdown) goes: the list opens on the
        // plain lock screen, the page's notification one of its cards (the user, 2026-09-30).
        LockIslands.closeSceneForList()
        // Out as their cards already: in the list as they are, and home with the rest when it
        // folds - into no place of the row's, fading with the list as the placeless ones do.
        val out = LockIslands.releasedKeys().filter {
            it != STACK_ISLAND && it !in rowState.islandKeys && stackHost.rowFor(it) != null
        }
        val items = rowState.islandKeys.filter { it != STACK_ISLAND }.flatMap { key ->
            listOf(SpreadItem(key, seatOf(key))) +
                if (LockIslands.isAppGroup(key)) LockIslands.membersOf(key)
                    .map { SpreadItem(it, SEAT_HIDDEN) } else emptyList()
        } + out.map { SpreadItem(it, SEAT_HIDDEN, wasOut = true) }
        val stackSeat = if (STACK_ISLAND in rowState.islandKeys) seatOf(STACK_ISLAND) else SEAT_NONE
        // The stack island goes out as the others do, into its newest notification's row as the
        // list opens. Without it the island only faded where it stood while the rows came out
        // of the fold (#73): the one island in the row with no way out.
        val lead = if (stackSeat == SEAT_BIG || stackSeat == SEAT_SMALL)
            listOf(SpreadItem(STACK_ISLAND, stackSeat)) else emptyList()
        // ColorOS: the capsule itself is the list's first card (Spread.lead below), so the stack
        // island is not one of the row's morphs there; stacked keeps its own into its newest row.
        val s = Spread(if (views.stackedStyle()) lead + items else items, stackSeat, views.stackedStyle())
        s.since = android.os.SystemClock.uptimeMillis()
        // Read before the spread's rows come in (setSpread runs the pipeline on the next frame).
        s.focusBefore = NumState.focusCount()
        s.finger = finger
        if (!s.stacked) {
            // Before the list moves the row: open, the capsule's rest rode up with the
            // notifications, and the card folded into a capsule over its place (Enhanced).
            s.home = views.player?.restBoxOnScreen()
            s.notificationCount = NumState.normalCount() ?: 0
            s.rearHandoff.listOpened(MiniPlayerRuntime.stackGesture)
        }
        spread = s
        // A card held where it landed goes with the list from here.
        stackHost.releaseNativeScrollPin()
        views.player?.setInteractionsEnabled(false)
        // Every focus notification's row into the stack, out of sight till its morph takes it.
        LockIslands.setSpread(true)
        if (!s.stacked) startOpenGuard()
        spreadTrace("spread asked ($why): " + describeSpread())
        MiniPlayerRuntime.noteTouch("spread ($why) items=${items.size} stack=${s.stackSeat}")
        Gen.unframe(spreadFrame)
        Gen.frame(spreadFrame)
    } finally { android.os.Trace.endSection() } }

    val spreadFrame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) { android.os.Trace.beginSection("MC spread"); try {
            val s = spread ?: return
            if (rowState.destroyed || !Main.keyguardLocked() || MiniPlayerScene.keyguardGoingAway) {
                // Open, it opens again on the next lock screen (the user, 2026-10-24).
                listKept = s.phase == SPREAD_OPEN && s.progress >= 0.5f
                endSpread(folded = s.progress < 0.5f, why = "lock screen gone")
                return
            }
            // No frames for a while: the screen was off.
            val frameAt = android.os.SystemClock.uptimeMillis()
            if (s.lastFrameAt != 0L && frameAt - s.lastFrameAt > SPREAD_SLEEP_GAP_MS) s.slept = true
            s.lastFrameAt = frameAt
            if (!s.stacked && (s.phase == SPREAD_OPENING || s.phase == SPREAD_OPEN) &&
                !s.rearHandoff.scrolling && s.rearHandoff.scroll(MiniPlayerRuntime.stackGesture, MiniPlayerRuntime.stackSwipedUp)) {
                // A second upward gesture belongs to native scrolling from here (Enhanced).
                spreadTrace("spread rows released to user scroll while ph=${s.phase}")
            }
            when (s.phase) {
                SPREAD_WAIT -> waitSpread(s)
                SPREAD_OPEN -> watchOpen(s)
                else -> moveSpread(s)
            }
            // Native property updates also run at pre-draw. Once our matrices stop changing,
            // keep traversals alive until handback instead of displaying a stale native pose.
            if (!s.stacked && s.phase == SPREAD_OPEN && spreadRear.isNotEmpty()) stackHost.notificationStack()?.invalidate()
            if (spread === s) Gen.frame(this)
        } finally { android.os.Trace.endSection() } }
    }

    /**
     * The focus rows coming into the stack: once they are all laid out - or ROW_WAIT_MS has
     * passed - the stack is asked for its list. Not before: the list's place is worked out once,
     * from the rows there when it is asked for (keyguard-list-state), and asked early it left
     * them out and the cards came up over the list.
     */
    private fun waitSpread(s: Spread) {
        var ready = true
        var coming = 0
        for (item in s.items) {
            // A card out already is in the list as it is.
            if (item.key == MUSIC_ISLAND || item.wasOut) continue
            if (LockIslands.noteFor(item.key)?.focus == true) coming++
            val row = stackHost.rowFor(item.key)
            if (row == null || !row.isAttachedToWindow || !row.isLaidOut || row.width <= 0 || row.height <= 0) {
                ready = false
                continue
            }
            stackHost.hideRow(row)
        }
        // Laid out is not yet measured by the stack: its sample (the list's place is worked out
        // from it) counts them a layout pass later. Asked in between, the list's place left them
        // out, and the stack came to rest as its pile - the list one time, the pile the next
        // (the user, 2026-09-30). The sample's count taking them is also the stack's own answer
        // to them coming in (its flows are synchronous): the list asked after that is not undone.
        val measured = s.focusBefore?.let { before -> NumState.focusCount()?.let { it >= before + coming } } ?: true
        val waited = android.os.SystemClock.uptimeMillis() - s.since
        if ((!ready || !measured) && waited < ROW_WAIT_MS) return
        // Let go before the rows were in, short of opening: nothing opened.
        val finger = s.finger
        if (finger != null && finger.ended && !finger.toList) {
            endSpread(folded = true, why = "let go before the list")
            return
        }
        if (finger?.ended == true) s.finger = null
        if (!s.stacked) {
            waitSpreadColorOs(s, waited, ready, measured)
            return
        }
        val held = s.finger
        s.islandsY = NumState.scrollTo("NUMBER") ?: NumState.position() ?: 0
        // ColorOS: scrollFor("LIST") unclamped - listScroll() clamps to maxScroll (239 vs LIST's
        // 240 here), and landing 1px short left SystemUI reading STACK (the pile), hiding the
        // ordinary cards. Stacked keeps listScroll() clamped as before.
        s.cardsY = if (s.stacked) (NumState.listScroll() ?: s.islandsY)
            else (NumState.scrollTo("LIST") ?: NumState.listScroll() ?: s.islandsY)
        startSpreadMorphs(s, toCards = true)
        s.phase = SPREAD_OPENING
        s.since = android.os.SystemClock.uptimeMillis()
        s.visualAt = s.since
        s.still = 0
        s.lastY = Int.MIN_VALUE
        // Under a finger the stack goes where it takes it (followFinger), from where it is now.
        // On a tap open the stack is asked to LIST by SystemUI itself (goTo LIST): that takes
        // SystemUI out of NUMBER (exitNumState) and runs its own row fades. Finger-driven stays
        // on followFinger's scroll, as upstream.
        LockIslands.openStack("spread", scroll = held == null)
        if (!s.stacked) {
            // ColorOS: the open runs from wherever it is to the list on a Jelly spring at the
            // media island's own response (Settings.SPRING), damped at COLOROS_SPREAD_DAMPING
            // (ColorOS's capsule-to-stack bounce with a touch more give) so it overshoots the
            // list once and settles. Created before the first pose, as the ease it replaces was,
            // so a degenerate first read still animates in over real frames.
            s.spring = Jelly(Settings.SPRING.get(), COLOROS_SPREAD_DAMPING).apply {
                value = s.progress.coerceIn(0f, 1f)
                velocity = 0f
                target = 1f
            }
            s.springTo = 1f
            s.springAt = 0L
        }
        if (held != null) {
            // From the pill to the row as it is now, and on by the scroll still to come: the
            // row rides the stack's scroll up to its place in the list.
            held.span = if (s.stacked) 0f
                else collapseRange(s) + kotlin.math.abs(s.cardsY - s.islandsY)
            // Started from where the pill was lifted to, not from its rest: the lift is already
            // part of the way out.
            held.base = held.pulled() - if (s.stacked) 0f else held.lift
        }
        // A short or unavailable scroll range can read as fully open on this first frame.
        // The visible islands still begin at their folded pose and catch up over real frames.
        s.rawProgress = if (held != null && held.span > 0f) {
            followFinger(s, held)
            fingerProgress(held)
        } else spreadProgress(s, NumState.position() ?: s.islandsY)
        applySpread(s, if (s.stacked) 0f else s.rawProgress)
        spreadTrace("spread out after ${waited}ms ready=$ready measured=$measured: " + describeSpread())
    }

    /**
     * ColorOS: the rows are in, the list's places are read, and the capsule becomes its first
     * card (Enhanced's waitSpread). The opening runs on the capsule's own CapsuleToStack spring
     * ([Spread.letGo]: bounce 0.25, response 0.45 for 1-3 notifications else 0.54) or on the
     * stack's scroll when the capsule is only fading; under a finger it follows the finger.
     */
    private fun waitSpreadColorOs(s: Spread, waited: Long, ready: Boolean, measured: Boolean) {
        val held = s.finger
        s.islandsY = NumState.scrollTo("NUMBER") ?: NumState.position() ?: 0
        // Unclamped LIST place: listScroll() clamps to maxScroll (239 vs LIST's 240 here), and
        // landing 1px short left SystemUI reading STACK (the pile), hiding the ordinary cards.
        s.cardsY = NumState.scrollTo("LIST") ?: NumState.listScroll() ?: s.islandsY
        startSpreadMorphs(s, toCards = true)
        s.phase = SPREAD_OPENING
        s.since = android.os.SystemClock.uptimeMillis()
        s.visualAt = s.since
        s.still = 0
        s.lastY = Int.MIN_VALUE
        if (held == null && s.footerBottom != null && s.stackSeat == SEAT_BIG) {
            val smoothOpen = s.items.isEmpty() || s.lead != null
            s.letGo = Jelly(
                if (smoothOpen) ColorOsNotificationMotion.openingResponse(s.notificationCount) else SPREAD_ROW_RESPONSE,
                if (smoothOpen) ColorOsNotificationMotion.OPEN_DAMPING else SPREAD_FOLD_DAMPING)
                .apply { target = 1f }
        }
        s.letGoLast = 0L
        LockIslands.openStack("spread", scroll = held == null)
        if (held != null) held.base = held.pulled()
        val p0 = s.letGo?.value ?: spreadProgress(s, NumState.position() ?: s.islandsY)
        s.rawProgress = p0
        applySpread(s, p0)
        spreadTrace("spread out after ${waited}ms ready=$ready measured=$measured: " + describeSpread())
    }

    /**
     * Every island with a place in the row sets out for its card, held at [toCards]'s start and
     * posed by the progress from then on. One with no card, or no place, fades where it is.
     */
    private fun startSpreadMorphs(s: Spread, toCards: Boolean) {
        endLeadTail()
        s.notificationCount = NumState.normalCount() ?: 0
        val pill = views.player
        val claimedRows = HashSet<View>()
        // Closing, the row is drawn again: its places fade in as the cards come down.
        if (!toCards) pill?.visibility = View.VISIBLE
        for (item in s.items) {
            val native = rowState.nativeFor(item.key)
            // An app's several notification keys can resolve to one OEM group row. Only its
            // group island morphs that shared row; a second morph would fight its matrix.
            if (native != null && !claimedRows.add(native)) continue
            item.native = native
            if (native == null) continue
            // Out as its card already: it stays as it is while the list opens round it.
            if (toCards && item.wasOut) continue
            if (item.key == MUSIC_ISLAND) {
                // The media card is the spread's: the OEM may show it (hardSuppressionActive).
                rowHost.updateNativeSuppression(false)
                rowHost.ensureNativeHeaderVisible()
            }
            if (item.seat == SEAT_HIDDEN && (!s.stacked || item.wasOut)) {
                stackHost.hideRow(native)
                continue
            }
            // Out of sight while it waited: the morph saves the row's own alpha, not ours.
            stackHost.showRow(native)
            val small = if (s.stacked) item.seat != SEAT_BIG else item.seat == SEAT_SMALL
            val view = if (small) views.prepareSmallView(item.key, pooled = true) else pill
            if (view == null) {
                stackHost.hideRow(native)
                continue
            }
            view.visibility = View.VISIBLE
            // The morph measures the pill at rest; the finger's lift is in its progress
            // (waitSpread), so it is handed over rather than drawn twice.
            if (!small) view.clearNudge()
            view.alpha = if (s.stacked) when (item.seat) {
                SEAT_SMALL -> MiniPlayerGeometry.STACK_BACK_ALPHA
                SEAT_HIDDEN -> 0f
                else -> 1f
            } else 1f
            val m = MiniCardMorph(view, native, toCards, spreadListener, noteMorphMotion.landingFor(item.key, native),
                restBox = if (small) { { views.smallBoxOnScreen() } } else null,
                circle = small && !s.stacked,
                holdMaterial = item.lead && !s.stacked,
                style = MiniPlayerConfig.pillMorphStyle(view.context))
            if (!m.startDragging()) {
                if (small) views.recycleSmallView(view)
                if (item.lead) {
                    // No morph: the island fades in its place, as before, and the row is the
                    // stack's own to unfold - not faded by the item's own path as well.
                    stackHost.showRow(native)
                    item.native = null
                } else stackHost.hideRow(native)
                continue
            }
            item.view = view
            item.standIn = small
            item.morph = m
            if (item.lead) holdLeadThroughFold(native)
            // The stand-in is the small island's place from here, in its very shape.
            if (item.seat == SEAT_SMALL) views.smallIsland?.visibility = View.GONE
        }
        // ColorOS: the capsule itself turns into the list's first card (the stack island is not
        // one of [items] there).
        if (!s.stacked && s.stackSeat == SEAT_BIG) startSpreadLead(s, toCards)
    }

    /** 0 at the islands' end, 1 at the cards'. */
    private fun spreadProgress(s: Spread, y: Int): Float {
        val span = (s.cardsY - s.islandsY).toFloat()
        if (s.stacked && kotlin.math.abs(span) < views.dp(72f)) {
            s.finger?.takeIf { !it.ended && !it.base.isNaN() }?.let { finger ->
                return ((finger.pulled() - finger.base) / views.dp(220f)).coerceIn(0f, 1f)
            }
        }
        if (kotlin.math.abs(span) < 1f) return if (s.phase == SPREAD_CLOSING) 0f else 1f
        return ((y - s.islandsY) / span).coerceIn(0f, 1f)
    }

    /** Bound abrupt list-scroll updates while leaving a held finger directly in control. */
    private fun visibleSpreadProgress(s: Spread, target: Float): Float {
        if (!s.stacked) return target
        val now = android.os.SystemClock.uptimeMillis()
        val elapsed = (now - s.visualAt).coerceIn(0L, 50L).toFloat()
        s.visualAt = now
        if (s.finger?.ended == false || s.collapseFinger?.ended == false) return target
        if (elapsed <= 0f) return s.progress
        val eased = (target - s.progress) * (1f - kotlin.math.exp(-elapsed / 80f))
        val maxStep = elapsed / 220f
        return (s.progress + eased.coerceIn(-maxStep, maxStep)).coerceIn(0f, 1f)
    }

    // ---------------------------------------------------------------- ColorOS: Enhanced's spread

    /** The stack's rows the ColorOS spread has drawn on, to be given back. */
    private val spreadCards = java.util.WeakHashMap<View, Boolean>()
    /** The blur each of them has now, so an unchanged one is not set again. */
    private val spreadBlurOf = java.util.WeakHashMap<View, Float>()
    /** Their own elevation before the spread ordered them under the first card. */
    private val spreadZOf = java.util.WeakHashMap<View, Float>()
    /** Their own outline and clipToOutline before the blur clipped them to a rounded card. */
    private val spreadClipOf = java.util.WeakHashMap<View, Pair<android.view.ViewOutlineProvider?, Boolean>>()
    private val spreadMatrix = Matrix()
    private val spreadDrawn = android.graphics.RectF()
    private val spreadSrc = android.graphics.RectF()
    private val spreadDst = android.graphics.RectF()
    private var spreadLast = 0L
    /** The capsule going (1) as the list comes out of it, back (0) as it folds, with no lead. */
    private val spreadPillGone = Jelly(0.3f, 0.89f)
    private val spreadRear = java.util.WeakHashMap<View, ColorOsRearCardMotion>()
    private val spreadBackdrops = NotificationBackdropMorph()
    /** The list open and the stack's own places read: the rear cards go to those from ours. */
    private val spreadReal = Jelly(SPREAD_HANDOFF_RESPONSE, 0.999f)
    /** Toward our own pile (1) rather than the list (0); the pile is not offered in this fork. */
    private val spreadPile = Jelly(0.35f, 0.9f)
    /** The row the capsule becomes: never a rear card, whatever its morph is doing. */
    private var spreadFront: WeakReference<View>? = null
    private var spreadShownStack: WeakReference<View>? = null
    private var leadNumAlpha = 1f
    private var listGap = 0f
    private var listRowRadius = 0f
    private val listPlaceOf = java.util.WeakHashMap<View, Float>()
    private val spreadWindowOf = java.util.WeakHashMap<View, FloatArray>()
    private val spreadRadiusOf = java.util.WeakHashMap<View, Float>()
    private val spreadXy = IntArray(2)
    private val spreadHeights = java.util.WeakHashMap<View, FloatArray>()

    private class SpreadContent(val view: View) {
        val matrix = view.animationMatrix?.let(::Matrix)
    }
    private val spreadContent = java.util.WeakHashMap<View, List<SpreadContent>>()
    private val spreadContentMatrix = Matrix()
    private val spreadEffects = HashMap<Int, android.graphics.RenderEffect>()

    /**
     * Each draw: pose the fold last, so the stack's own writes for the frame never overwrite
     * the pose the fold's [Spread.fold] spring reached (Enhanced's spreadKeepShown).
     */
    private val spreadKeepShown = android.view.ViewTreeObserver.OnPreDrawListener {
        val s = spread
        if (s != null && s.phase == SPREAD_CLOSING && s.foldMorphEnd != null)
            applySpread(s, s.fold?.value?.coerceAtLeast(-0.05f) ?: s.progress)
        true
    }

    private fun keepSpreadShown(stack: View) {
        if (spreadShownStack?.get() === stack) return
        spreadShownStack?.get()?.let { Gen.unpreDraw(it, spreadKeepShown) }
        Gen.preDraw(stack, spreadKeepShown)
        spreadShownStack = WeakReference(stack)
    }

    /** A row's drawn height: HyperOS lays rows out far taller than it draws them. */
    private fun rowHeight(row: View): Float =
        runCatching { (Xp.callMethod(row, "getActualHeight") as Number).toFloat() }.getOrNull()
            ?.takeIf { it > 0f } ?: row.height.toFloat()

    private fun cardRadius(row: View): Float =
        if (listRowRadius > 0f) listRowRadius else minOf(Main.notificationRowRadius(row), views.dp(24f).toFloat())

    /** The stack's notification rows on screen, top first, but those morphing with an island. */
    private fun spreadRows(s: Spread): List<View> {
        val stack = stackHost.notificationStack() ?: return emptyList()
        val morphing = s.items.mapNotNull { it.native?.takeIf { _ -> it.morph != null } }.toHashSet()
        val xy = IntArray(2)
        val rows = ArrayList<Pair<View, Float>>()
        for (i in 0 until stack.childCount) {
            val row = stack.getChildAt(i)
            if (row.visibility != View.VISIBLE || row.height <= 0 || row in morphing) continue
            if (!row.javaClass.name.endsWith("ExpandableNotificationRow")) continue
            (row.parent as? View)?.getLocationOnScreen(xy)
            rows += row to (xy[1] + row.top + row.translationY)
        }
        return rows.sortedBy { it.second }.map { it.first }
    }

    /**
     * ColorOS: the pill turns into the list's first card - its shape, its place - and back
     * (Enhanced's startSpreadLead). The capsule becomes the stack's first visible row, its
     * width following the list's guide and its far end the list's own place, so every other
     * card comes out from under it and folds back up under it.
     */
    private fun startSpreadLead(s: Spread, toCards: Boolean) {
        s.lead?.cancel()
        s.lead = null
        val pill = views.player ?: return
        val stack = stackHost.notificationStack()
        val morphing = s.items.mapNotNull { it.native?.takeIf { _ -> it.morph != null } }.toHashSet()
        val row = stack?.let { st ->
            (0 until st.childCount).map(st::getChildAt).firstOrNull {
                it.javaClass.name.endsWith("ExpandableNotificationRow") && it.visibility == View.VISIBLE &&
                    it.height > 0 && it !in morphing
            }
        }
        if (row == null) {
            if (!s.leadWhyLogged) { s.leadWhyLogged = true; spreadTrace("spread lead: no row (stack children=${stack?.childCount})") }
            return
        }
        pill.visibility = View.VISIBLE
        pill.alpha = 1f
        stackHost.showRow(row)
        NativeNotificationMaterial.restore(row)
        val home = s.home
        if (toCards && s.footerBottom == null) s.footerBottom = NumState.bottomOnKeyguard()
            ?.takeIf { home != null && it < home.y + home.h }
        val leadXY = IntArray(2)
        val leadBounds = android.graphics.RectF()
        // shortcut: focus/media rows have separate slots; keep their live destination until calibrated.
        val fixedTop = toCards && s.items.isEmpty() && NumState.focusCount() == 0
        fun listTop(): Float? = if (!fixedTop) null
            else s.footerBottom?.minus((s.cardsY - s.islandsY).toFloat())?.takeIf { it > 0f }
        // This capsule summarizes the whole list, not this row: keep the container morph,
        // crossing the two complete faces without pairing (summary = true).
        val landing = MiniCardMorph.Landing(null, null, null, cardRadius(row), 0f, summary = true)
        val m = MiniCardMorph(pill, row, toCards, spreadListener, landing,
            restBox = home?.let { h -> { h } }, circle = false,
            style = MiniPlayerConfig.pillMorphStyle(pill.context),
            widthAtY = home?.let { h -> { top ->
                val from = s.closeFrom?.get(row)?.takeIf { !toCards && it.size >= 4 }
                val parent = row.parent as? View
                if (from != null) ColorOsSpreadGeometry.routeWidth(h.y, h.w, from[1], from[2], top, s.notificationCount)
                else if (parent != null) {
                    parent.getLocationOnScreen(leadXY)
                    leadBounds.set(0f, 0f, row.width.toFloat(), rowHeight(row))
                    row.matrix.mapRect(leadBounds)
                    val remaining = s.cardsY - (NumState.position() ?: s.islandsY)
                    ColorOsSpreadGeometry.routeWidth(h.y, h.w,
                        listTop() ?: (leadXY[1] - parent.scrollY + row.top + leadBounds.top - remaining),
                        leadBounds.width(), top + if (toCards) s.leadNudge * (1f - s.progress) else 0f,
                        s.notificationCount)
                } else row.width.toFloat()
            } },
            nativeBox = {
                val from = s.closeFrom?.get(row)
                val footer = s.footerBottom
                val parent = row.parent as? View
                if (toCards && footer != null && parent != null) {
                    parent.getLocationOnScreen(leadXY)
                    leadBounds.set(0f, 0f, row.width.toFloat(), rowHeight(row))
                    row.matrix.mapRect(leadBounds)
                    // Land at LIST's position, not at an endpoint riding HyperOS's other spring.
                    val remaining = s.cardsY - (NumState.position() ?: s.islandsY)
                    CoverMorphMotion.Box(leadXY[0] - parent.scrollX + row.left + leadBounds.left,
                        if (s.rearHandoff.scrolling) leadXY[1] - parent.scrollY + row.top + leadBounds.top
                        else listTop() ?: (leadXY[1] - parent.scrollY + row.top + leadBounds.top - remaining),
                        leadBounds.width(), leadBounds.height())
                } else if (toCards || s.foldMorphEnd == null || from == null || footer == null) null else
                    CoverMorphMotion.Box(from[0] - from[2] / 2f,
                        lerp(footer - from[3], from[1], s.footerFill), from[2], from[3])
            }, nativeDy = {
                val footer = s.footerBottom
                val parent = row.parent as? View
                if (footer == null || parent == null) 0f else {
                    parent.getLocationOnScreen(leadXY)
                    leadBounds.set(0f, 0f, row.width.toFloat(), rowHeight(row))
                    row.matrix.mapRect(leadBounds)
                    ColorOsSpreadGeometry.footerLeadOffset(
                        leadXY[1] - parent.scrollY + row.top + leadBounds.top,
                        leadBounds.height(), footer, s.footerFill)
                }
            })
        if (!m.startDragging()) {
            if (!s.leadWhyLogged) {
                s.leadWhyLogged = true
                spreadTrace("spread lead: morph refused ${m.lastCancel} pill=${pill.width}x${pill.height} " +
                    "row=${row.width}x${row.height} ta=${row.transitionAlpha} home=$home")
            }
            return
        }
        spreadTrace("spread lead started on ${stackHost.rowKey(row)?.substringAfter('|')?.substringBefore('|')} toCards=$toCards")
        pill.clearNudge()
        s.lead = m
        s.leadRow = row
        spreadFront = WeakReference(row)
        if (toCards && s.footerBottom != null && s.items.isEmpty()) stack?.let(::keepSpreadShown)
    }

    /** Folded, HyperOS drops the row's numStateAlpha to 0; kept up while the lead owns it. */
    private fun keepLeadDrawn(row: View) {
        runCatching {
            val injector = Xp.callMethod(row, "getInjector") ?: return
            val native = Xp.getObjectField(injector, "numStateAlpha") as Float
            if (native == 1f) return
            leadNumAlpha = native
            Xp.setObjectField(injector, "numStateAlpha", 1f)
            Xp.callMethod(row, "setSuperAlpha", row.alpha)
            Xp.callMethod(row, "scheduleUpdateProperties")
        }
    }

    private fun endSpreadLead(s: Spread) {
        val had = s.lead != null
        // Still up where the finger left it: the pill's own spring takes it home from there.
        val left = if (had && s.phase != SPREAD_CLOSING && s.progress < 0.5f) s.leadNudge * (1f - s.progress) else 0f
        s.lead?.cancel()
        if (left > 1f) views.player?.let {
            it.setNudge(0f, -left)
            it.springNudgeBack(0f, 0f)
        } else if (had) views.player?.clearNudge()
        s.lead = null
        // The morph leaves the first card's text in the capsule: its own back at once.
        if (had) views.handler.post { if (spread == null || spread?.phase == SPREAD_OPEN) rowHost.refresh() }
        val row = s.leadRow
        if (had && row != null && s.phase == SPREAD_CLOSING) {
            // Folded into the capsule: hidden till the stack has put the first card away.
            stackHost.hideRow(row)
            if (leadNumAlpha != 1f) runCatching {
                Xp.setObjectField(Xp.callMethod(row, "getInjector")!!, "numStateAlpha", leadNumAlpha)
                Xp.callMethod(row, "scheduleUpdateProperties")
            }
        } else row?.let { stackHost.showRow(it) }
        leadNumAlpha = 1f
        s.leadRow = null
    }

    /** ColorOS's capsule drag: the finger's pull, slowing toward dragMaxDistance. */
    private fun spreadRubber(pulled: Float): Float {
        val max = SPREAD_DRAG_MAX_PX * views.density() / COLOROS_DENSITY
        return max * (1f - kotlin.math.exp(-pulled.coerceAtLeast(0f) / max))
    }

    /** A short native scroll must not finish the entire morph before a flick's finger lifts. */
    private fun spreadOpeningSpan(s: Spread): Float =
        kotlin.math.abs(s.cardsY - s.islandsY).toFloat().coerceAtLeast(views.dp(NOTE_SPAN_MIN_DP * 2f).toFloat())

    /**
     * ColorOS's list out of its capsule (Enhanced's applySpread + colorOsSpread): the capsule is
     * the lead morph, every other card is a rear card on its own ColorOsRearCardMotion springs;
     * the stack island's seat only fades when there is no lead to become.
     */
    private fun applyColorOsSpread(s: Spread, p: Float) {
        s.progress = p
        val pv = p.coerceIn(0f, 1f)
        for (item in s.items) {
            val m = item.morph
            if (m != null) {
                // The card rides the ColorOS list's own guide and blur (colorOsSpread); on the
                // fold it goes with the fold's progress, slightly past the capsule (-0.05 allowed).
                m.led(p)
                continue
            }
            // Out as its card from before: whole while the list opens, fading only as it folds.
            if (item.wasOut && s.phase != SPREAD_CLOSING) continue
            // No morph: its card fades in with the list, its place fades out, and back.
            item.native?.takeIf { it.isAttachedToWindow }?.let {
                if (kotlin.math.abs(it.transitionAlpha - pv) > 0.002f) it.transitionAlpha = pv
            }
            fadeSeat(item.seat, 1f - pv)
        }
        // From the finger: the pull it set off with goes as the card comes out.
        val held = s.finger?.takeIf { !it.ended }
        val back = s.nudgeBack
        if (held != null) s.leadNudge = spreadRubber(if (held.base.isNaN()) held.pulled() else held.base)
        else if (back != null) {
            val now = android.os.SystemClock.uptimeMillis()
            back.step(if (s.nudgeLast == 0L) 1f / 120f else ((now - s.nudgeLast) / 1000f).coerceIn(0f, 0.05f))
            s.nudgeLast = now
            s.leadNudge = back.value
        }
        // The stack had no row laid out yet when the spread began: the capsule becomes the first
        // card as soon as there is one.
        if (s.lead == null && s.stackSeat == SEAT_BIG && s.phase != SPREAD_OPEN &&
            s.items.none { it.morph != null }) startSpreadLead(s, toCards = s.phase != SPREAD_CLOSING)
        val foldEnd = s.foldMorphEnd.takeIf { s.phase == SPREAD_CLOSING }
        s.footerFill = if (foldEnd != null) ColorOsSpreadGeometry.foldGather(p, foldEnd)
            else if (s.phase == SPREAD_OPENING && s.rearHandoff.scrolling) 1f else
            s.footerBottom?.let { footer ->
                ColorOsSpreadGeometry.footerFill(s.home?.y ?: footer, footer,
                    s.leadRow?.let { rowHeight(it) * it.scaleX } ?: 1f, pv,
                    s.lead?.nativeBoxY()?.takeIf { it >= 0 }?.toFloat()
                        ?: (footer - (s.leadRow?.let { rowHeight(it) * it.scaleX } ?: 1f)))
            } ?: pv
        // The let-go's bounce past the card (ColorOS 17) moves the lead on, never grows it.
        val over = s.letGo?.takeIf { s.phase == SPREAD_OPENING }?.let { (it.value - 1f).coerceAtLeast(0f) } ?: 0f
        val travel = s.home?.y?.let { h -> s.lead?.nativeBoxY()?.takeIf { it >= 0 }?.let { kotlin.math.abs(h - it) } } ?: 0f
        val nudge = if (s.phase == SPREAD_CLOSING) 0f else s.leadNudge * (1f - pv) + over * travel
        s.lead?.takeIf { it.active }?.led(
            if (foldEnd != null) ColorOsSpreadGeometry.foldLeadProgress(pv, foldEnd) else pv, nudge)
        colorOsSpread(s, pv)
    }

    /**
     * ColorOS's list out of its capsule (CapsuleCardControl handleStackViewForCapsule and the
     * ExtStateAnimParams springs): the capsule becomes the first card; the other cards wait
     * behind it, cut to the capsule's size times 0.85, 0.75, ... and blurred by 70, opening
     * out to their places on springs of their own. Without a lead the capsule fades.
     */
    private fun colorOsSpread(s: Spread, p: Float) {
        val now = android.os.SystemClock.uptimeMillis()
        val dt = if (spreadLast == 0L || now - spreadLast > 100) 1f / 120f else (now - spreadLast) / 1000f
        spreadLast = now
        val opening = s.phase != SPREAD_CLOSING
        val pill = s.home ?: views.player?.restBoxOnScreen()
        // On its own clock to its end, as ColorOS's capsule alpha (0.11, 0.3 out; 0.9 back).
        spreadPillGone.response = if (opening) 0.3f else 0.9f
        spreadPillGone.target = if (opening) 1f else 0f
        spreadPillGone.step(dt)
        val gone = spreadPillGone.value.coerceIn(0f, 1f)
        // The capsule morphing into the first card is that card; without a lead it fades.
        val led = s.lead?.active == true
        if (!led && s.phase != SPREAD_WAIT) {
            fadeSeat(s.stackSeat, 1f - gone)
            val blurMax = SPREAD_BLUR_PX * views.density() / COLOROS_DENSITY
            if (s.stackSeat == SEAT_BIG) views.player?.setContentBlur(gone * blurMax)
        }
        if (pill == null) return
        val skip = s.items.mapNotNull { it.native?.takeIf { _ -> it.morph != null } }.toHashSet()
        spreadFront?.get()?.let { skip += it }
        // Behind the first card wherever its morph has it: they come out from under it.
        val anchor = s.lead?.takeIf { led }?.containerBox() ?: pill
        // Keep following the lead's release spring too; jumping to its destination breaks rhythm.
        val target = if (s.footerBottom != null) s.footerFill else if (opening) p else 0f
        spreadReal.target = 0f
        spreadPile.target = 0f
        if (s.phase == SPREAD_CLOSING && led) s.leadRow?.let(::keepLeadDrawn)
        spreadCardsTo(target, anchor, s.leadRow?.takeIf { led }, skip, if (opening) null else s.closeFrom,
            pill, opening, dt, p)
    }

    /** A rear card's window while it has one; else the row as drawn, rounded (the blur's clip). */
    private val spreadOutlineProvider = object : android.view.ViewOutlineProvider() {
        override fun getOutline(v: View, o: android.graphics.Outline) {
            val win = spreadWindowOf[v]
            if (win != null) {
                o.setRoundRect(win[0].roundToInt(), win[1].roundToInt(), win[2].roundToInt(), win[3].roundToInt(), win[4])
                return
            }
            o.setRoundRect(0, 0, v.width, rowHeight(v).roundToInt().coerceIn(1, maxOf(1, v.height)), spreadRadiusOf[v] ?: 0f)
        }
    }

    /** Each row's drawn and list heights for this spread: read by reflection once, not a frame. */
    private fun spreadHeightOf(row: View, intrinsic: Boolean): Float {
        val hs = spreadHeights.getOrPut(row) {
            floatArrayOf(rowHeight(row), runCatching { (Xp.callMethod(row, "getIntrinsicHeight") as Number).toFloat() }
                .getOrNull()?.takeIf { it > 0f } ?: rowHeight(row))
        }
        return if (intrinsic) hs[1] else hs[0]
    }

    private fun clipSpreadRow(row: View) {
        if (row in spreadClipOf) return
        // Borrow the row's outline for the rounded card; its native material is re-applied at the
        // hand-back so a pill style never sticks to a notification.
        NativeNotificationMaterial.restore(row)
        spreadClipOf[row] = row.outlineProvider to row.clipToOutline
        spreadRadiusOf[row] = cardRadius(row)
        row.outlineProvider = spreadOutlineProvider
        row.clipToOutline = true
    }

    private fun restoreClip(row: View, saved: Pair<android.view.ViewOutlineProvider?, Boolean>) {
        row.outlineProvider = saved.first
        row.clipToOutline = saved.second
    }

    // One-pixel steps, shared across cards: four-pixel changes were visible on a slow pull.
    private fun spreadBlurRadius(blurred: Float) =
        kotlin.math.round(blurred * SPREAD_BLUR_PX * views.density() / COLOROS_DENSITY).coerceAtMost(views.dp(40f).toFloat())

    private fun blurSpreadRow(row: View, blur: Float, clip: Boolean = true) {
        if (spreadBlurOf[row] == blur) return
        spreadBlurOf[row] = blur
        if (!clip) Unit
        else if (blur >= 0.5f) clipSpreadRow(row)
        else if (row !in spreadWindowOf) spreadClipOf.remove(row)?.let { restoreClip(row, it) }
        // Content-only: the vendor backdrop on the row stays in the window, never sent through
        // an offscreen pass (which changes its colour and transparency).
        val effect = if (blur < 0.5f) null else spreadEffects.getOrPut(blur.roundToInt()) {
            android.graphics.RenderEffect.createBlurEffect(blur, blur, android.graphics.Shader.TileMode.DECAL)
        }
        for (saved in spreadContent[row].orEmpty()) saved.view.setRenderEffect(effect)
    }

    private fun scaleSpreadContent(row: View, scale: Float, height: Float, contentHeight: Float) {
        val contents = spreadContent.getOrPut(row) {
            val group = row as? ViewGroup
            if (group == null) emptyList() else (0 until group.childCount).map(group::getChildAt)
                .filter { child ->
                    child is ViewGroup && !child.javaClass.name.let { name ->
                        name.contains("Background") || name.contains("Blur") || name.contains("Shadow")
                    }
                }.map(::SpreadContent)
        }
        val top = ColorOsSpreadGeometry.contentTop(height, contentHeight, scale)
        for (saved in contents) {
            val child = saved.view
            spreadContentMatrix.setScale(scale, scale, row.width / 2f - child.left, 0f)
            spreadContentMatrix.postTranslate(0f, top - child.top * (1f - scale))
            saved.matrix?.let { spreadContentMatrix.preConcat(it) }
            if (child.animationMatrix != spreadContentMatrix) child.setAnimationMatrix(spreadContentMatrix)
        }
    }

    /**
     * The list open: the rear cards finish on their springs, onto the stack's own places, and
     * are given back once there. True on the frame they are (Enhanced's settleRearCards).
     */
    private fun settleRearCards(s: Spread): Boolean {
        if (spreadRear.isEmpty()) return false
        val now = android.os.SystemClock.uptimeMillis()
        val dt = if (spreadLast == 0L || now - spreadLast > 100) 1f / 120f else (now - spreadLast) / 1000f
        spreadLast = now
        val home = s.home ?: views.player?.restBoxOnScreen() ?: return false
        val grown = spreadRear.entries.all { (row, card) ->
            row.visibility != View.VISIBLE || row.transitionAlpha < 0.01f ||
                card.revealedSize >= SPREAD_HANDOFF_FROM
        }
        spreadReal.target = s.rearHandoff.target(piled = false, grown = grown)
        spreadPile.target = 0f
        val skip = HashSet<View>()
        val front = spreadFront?.get()?.takeIf { it.isAttachedToWindow }
        front?.let { skip += it }
        val anchor = front?.let { row ->
            val xy = IntArray(2)
            (row.parent as? View)?.getLocationOnScreen(xy)
            val r = android.graphics.RectF(0f, 0f, row.width.toFloat(), rowHeight(row))
            row.matrix.mapRect(r)
            CoverMorphMotion.Box(xy[0] + row.left + r.left, xy[1] + row.top + r.top, r.width(), r.height())
        } ?: home
        val rest = s.rearHandoff.canReturnToNative(
            cardsRest = spreadCardsTo(1f, anchor, front, skip, null, home, true, dt),
            mix = spreadReal.value, piled = false, busy = NumState.busy())
        if (rest) settleColorOsSpread(opened = true)
        return rest
    }

    /**
     * The cards behind the first one, each on its springs toward [target] (1 their places, 0 the
     * capsule). ColorOS's capsule state: each card cut - not scaled - to the capsule's size
     * times 0.85, 0.75, ... (getStackViewScaleInCapsuleState), cornered at the capsule's half
     * height, blurred by 70, centred on the capsule; its place in the list is under the first
     * card, off [anchor] by its offset from [lead] or as worked out from the rows' heights;
     * the list open, the stack's own places (spreadReal). Enhanced's spreadCardsTo, without the
     * vendor clip hooks this fork does not install: rows the stack hides stay hidden.
     */
    private fun spreadCardsTo(target: Float, anchor: CoverMorphMotion.Box, lead: View?, morphing: Set<View>,
                              closeFrom: Map<View, FloatArray>?, home: CoverMorphMotion.Box, opening: Boolean,
                              dt: Float, progress: Float = target): Boolean {
        val stack = stackHost.notificationStack() ?: return true
        // Every row's parent is the stack: its place read once a frame, not twice a row.
        val xy = spreadXy
        stack.getLocationOnScreen(xy)
        fun screenTop(row: View): Float = xy[1] + row.top + row.translationY
        val rows = ArrayList<View>()
        // Every row of the list in its order, the morphing ones too: their room counts in it.
        val all = ArrayList<View>()
        for (i in 0 until stack.childCount) {
            val row = stack.getChildAt(i)
            if (!row.javaClass.name.endsWith("ExpandableNotificationRow")) continue
            if (row.height > 0) all += row
            if (row in morphing) continue
            if (row.visibility != View.VISIBLE || row.height <= 0) {
                // Not laid out yet: kept unseen till a frame here places it.
                if (row.transitionAlpha != 0f) row.transitionAlpha = 0f
                spreadCards[row] = true
                continue
            }
            rows += row
        }
        val tops = rows.associateWith(::screenTop)
        val footerFold = !opening && spread?.foldMorphEnd != null
        val footer = spread?.footerBottom
        // Each row's place in the list: as the fold found it, else worked out from the rows'
        // own heights and the list's gap.
        val listY = HashMap<View, Float>()
        var y = 0f
        for (row in all) {
            val known = listPlaceOf[row]
            listY[row] = closeFrom?.get(row)?.get(1) ?: known ?: y
            // A group's intrinsic height is all of it expanded: the list shows it collapsed.
            y = (known ?: y) + spreadHeightOf(row, intrinsic = footer == null).coerceAtMost(views.dp(LIST_ROW_MAX_DP).toFloat()) + listGap
        }
        val listTop = { row: View -> listY[row] ?: tops[row] ?: screenTop(row) }
        val ordered = rows
        val ref = lead?.let(listTop) ?: ordered.firstOrNull()?.let(listTop) ?: return true
        val leadH = lead?.let { spreadHeightOf(it, intrinsic = opening && footer == null) * if (footer != null) it.scaleX else 1f } ?: anchor.h
        val nativeLeadCenter = lead?.let { row ->
            spreadSrc.set(0f, 0f, row.width.toFloat(), spreadHeightOf(row, intrinsic = false))
            row.matrix.mapRect(spreadSrc)
            xy[1] + row.top + spreadSrc.centerY()
        }
        spreadReal.step(dt)
        spreadPile.step(dt)
        // The captured list places own the fold; native layout is already piling underneath.
        val real = if (opening) ColorOsSpreadGeometry.handoffMix(spreadReal.value) else 0f
        val pile = spreadPile.value.coerceIn(0f, 1f)
        var rest = spreadReal.nearRest() && spreadPile.nearRest()
        // The foot of the card drawn before this one, the first card's to begin with.
        var coverFoot = anchor.y + anchor.h
        val screenH = stack.resources.displayMetrics.heightPixels.toFloat()
        // The folded pill fits between the shortcuts; an emerging wide card must clear their top.
        val footBottom = footer ?: if (opening) ColorOsSpreadGeometry.footBottom(
            home.y, home.h, views.dp(8f).toFloat(), progress) else home.y + home.h
        for ((i, row) in ordered.withIndex()) {
            // A second upward gesture belongs to native scrolling. Rows newly entering its
            // viewport must not wait hidden for the opening springs or the fling to stop.
            if (opening && row !in spreadRear && spread?.rearHandoff?.scrolling == true) {
                showScrolledRow(row)
                continue
            }
            val w = row.width.toFloat()
            // Its drawn height: HyperOS lays rows out far taller than it draws them.
            val h = spreadHeightOf(row, intrinsic = false)
            // The row as the stack draws it, through its own transform: at the list's foot
            // HyperOS scales and tucks its rows into a pile.
            spreadDrawn.set(0f, 0f, w, h)
            row.matrix.mapRect(spreadDrawn)
            spreadDrawn.offset(xy[0] + row.left.toFloat(), xy[1] + row.top.toFloat())
            val card = spreadRear.getOrPut(row) {
                // A fling may already request target=1 before the native row becomes visible.
                // Each new opening row starts small, even if the preceding row has finished.
                ColorOsRearCardMotion(startedOpen = (!opening && closeFrom?.containsKey(row) == true) ||
                    (opening && spread?.rearHandoff?.started == true))
            }
            val k = i.toFloat()
            // A small, bounded delay keeps the column together, even with many notifications.
            val response = if (opening) ColorOsSpreadGeometry.widthResponse(i) * (if (footer != null) 1.2f else 1f)
                else SPREAD_ROW_RESPONSE
            card.place.response = if (opening) ColorOsSpreadGeometry.positionResponse(i)
                else SPREAD_ROW_RESPONSE
            card.width.response = response; card.height.response = response
            card.blur.response = if (opening) 0.3f else 0.4f
            card.alpha.response = if (opening) 0.16f else 0.3f
            // Closing keeps the card legible; only the last part of the shared fold hides it.
            val rowProgress = if (footer != null) ColorOsSpreadGeometry.footerRowProgress(target, i) else target
            card.step(rowProgress, opening, dt)
            val realCard = card.nativeMix(real)
            val growth = if (opening && footer != null) card.footerGrowth(rowProgress) else rowProgress
            val shapeMix = card.nativeMix(realCard, growth.takeIf { footer != null && !footerFold })
            // Near enough is given back: waiting out the springs' last pixel held the cards ours
            // for most of a second after the list stood still.
            if (card.all.any { !it.nearRest(0.02f) }) rest = false
            val scale = (SPREAD_FIRST_SCALE - SPREAD_SCALE_STEP * k).coerceAtLeast(SPREAD_SCALE_MIN)
            val fold = (if (footer != null) rowProgress else progress).coerceIn(0f, 1f)
            // Let the small natural overshoot settle instead of abruptly stopping at 100%.
            val qp = if (footer != null) rowProgress else if (opening) card.place.value.coerceIn(0f, 1.02f)
                else minOf(card.place.value.coerceAtLeast(0f), fold)
            // In the pile, as HyperOS's own: the second card at 0.934 its foot 32dp under the
            // first's, the third at 0.85 another 12dp down, the rest hidden behind them.
            val pileScale = if (i == 0) PILE_SCALE_1 else PILE_SCALE_2
            val pileW = w * pileScale
            val pileH = h * pileScale
            val pileFoot = views.dp(PILE_HEIGHT_1_DP) + if (i == 0) 0 else views.dp(PILE_HEIGHT_2_DP)
            val pileOff = anchor.h / 2f + pileFoot - pileH / 2f
            val qw = if (footer != null) growth else if (opening) card.revealedSize else card.width.value.coerceIn(0f, fold)
            val qh = card.height.value.coerceIn(0f, if (opening) 1f else fold)
            val foldedW = (if (footer != null) w else home.w) * scale
            val foldedH = (if (footer != null) h else home.h) * scale
            var winW = lerp(foldedW, lerp(w, pileW, pile), qw)
            var winH = if (opening || footer != null) ColorOsSpreadGeometry.windowHeight(foldedW,
                foldedH, lerp(w, pileW, pile), lerp(h, pileH, pile), winW)
                else lerp(home.h * scale, lerp(h, pileH, pile), qh)
            val from = closeFrom?.get(row)?.takeIf { footerFold && it.size >= 4 }
            if (from != null) {
                winW = from[2] * lerp(scale, 1f, qw)
                winH = from[3] * (winW / from[2])
            }
            // Off the first card as drawn, by its offset in the list growing with the progress.
            val offset = lerp(listTop(row) - ref + h / 2f - leadH / 2f, pileOff, pile)
            val ours = if (footer != null) lerp(footer + winH / 2f, anchor.cy() + offset, qp)
                else anchor.cy() + qp * offset
            val cx = if (footer != null) spreadDrawn.centerX() else if (opening) lerp(home.cx(), spreadDrawn.centerX(), qp) else anchor.cx() +
                qp * ((closeFrom?.get(row)?.get(0) ?: spreadDrawn.centerX()) -
                    (lead?.let { closeFrom?.get(it)?.get(0) } ?: anchor.cx()))
            var cy = lerp(ours, spreadDrawn.centerY(), realCard)
            if (opening && footer != null && nativeLeadCenter != null)
                cy = anchor.cy() + spreadDrawn.centerY() - nativeLeadCenter
            if (from != null) {
                val front = lead?.let { closeFrom?.get(it) }
                if (front != null) cy = anchor.cy() + qp * (from[1] + from[3] / 2f - front[1] - front[3] / 2f)
            }
            // Never below the capsule: ColorOS's list grows up out of it, the cards that do not
            // fit yet gathered at its foot, each narrower and peeking a little lower.
            val span = views.dp(FOOT_SPAN_DP).toFloat()
            val over = cy + winH / 2f - (footBottom - span)
            var footHidden = 0f
            if (over > 0f && footer == null) {
                val t = 1f - kotlin.math.exp(-over / span)
                val narrow = 1f - FOOT_NARROW * ColorOsSpreadGeometry.footNarrowing(t)
                val footW = winW * narrow
                val footH = winH * narrow
                val footCy = footBottom - span + span * t - footH / 2f
                // Not the pile's: its second card stands whole under the first.
                val free = maxOf(realCard, pile)
                winW = lerp(footW, winW, free)
                winH = lerp(footH, winH, free)
                cy = lerp(footCy, cy, free)
                footHidden = MiniCardMorph.smooth(0.8f, 0.95f, t) * (1f - free)
            }
            // Never wider than the first card at its place in the pile.
            val capW = if (opening) ColorOsNotificationMotion.rearWidthLimit(anchor.w, scale, qp)
                else anchor.w * lerp(1f, pileScale, pile)
            if (!opening && winW > capW) {
                winH *= capW / winW
                winW = capW
            }
            if (opening) cy = maxOf(cy, anchor.y + winH / 2f)
            winW = lerp(winW, spreadDrawn.width(), shapeMix)
            winH = lerp(winH, spreadDrawn.height(), shapeMix)
            if (footer != null) {
                val top = cy - winH / 2f
                val routeW = ColorOsSpreadGeometry.routeWidth(home.y, home.w,
                    from?.get(1) ?: spreadDrawn.top, from?.get(2) ?: spreadDrawn.width(), top,
                    spread?.notificationCount ?: 0)
                if (winW > routeW) {
                    winH *= routeW / winW
                    winW = routeW
                    cy = top + winH / 2f
                }
            }
            // Native shape blending must not widen rear cards past the still-growing lead.
            if (opening && winW > capW) {
                val top = cy - winH / 2f
                winH *= capW / winW
                winW = capW
                cy = top + winH / 2f
            }
            // Each under the one before it: the stack draws its later rows over the earlier.
            if (row !in spreadZOf) spreadZOf[row] = row.elevation
            val z = -(i + 1).toFloat() - 100f - row.translationZ
            if (kotlin.math.abs(row.elevation - z) > 0.01f) row.elevation = z
            // The window: the row's top part, centred across, put on (cx, cy) through the row's
            // own transform - the stack scales its rows as it piles them.
            clipSpreadRow(row)
            val fit = lerp(1f, spreadDrawn.width() / w, shapeMix).coerceAtLeast(0.01f)
            val lw = winW / fit
            val lh = (winH / fit).coerceIn(1f, maxOf(1f, row.height.toFloat()))
            val l = (w - lw) / 2f
            scaleSpreadContent(row, (lw / w).coerceIn(0.01f, 1f), lh, h)
            // The corner shrinks with the card; a fixed radius turns a short row into a stadium.
            val cardR = (spreadRadiusOf[row] ?: 0f) * minOf(fit, winH / h.coerceAtLeast(1f))
            val r = lerp(home.h * scale / 2f, cardR, card.corner.value.coerceIn(0f, 1f))
                .coerceAtMost(winH / 2f) / fit
            // In the pile, cut where the card before it covers it.
            val cut = ((coverFoot - (cy - winH / 2f)) * pile).coerceIn(0f, maxOf(0f, winH - 1f))
            coverFoot = cy + winH / 2f
            val nativeHeight = lh
            // Native geometry can still cross the shortcuts while its own pile clipping catches up.
            val clippedHeight = if (opening || footer != null) ColorOsSpreadGeometry.clipHeightAtFoot(
                nativeHeight, cy - winH / 2f, fit, footBottom) else nativeHeight
            val win = spreadWindowOf.getOrPut(row) { FloatArray(5) }
            if (win[0] != l || win[3] != lh || win[4] != r) {
                win[0] = l; win[1] = 0f; win[2] = l + lw; win[3] = lh; win[4] = r
                row.invalidateOutline()
            }
            spreadSrc.set(l, 0f, l + lw, lh)
            row.matrix.mapRect(spreadSrc)
            val ox = xy[0] + row.left
            val oy = xy[1] + row.top
            spreadDst.set(cx - winW / 2f - ox, cy - winH / 2f - oy, cx + winW / 2f - ox, cy + winH / 2f - oy)
            spreadMatrix.setRectToRect(spreadSrc, spreadDst, Matrix.ScaleToFit.FILL)
            // Unchanged, not set again: the pile held still redrew the lock screen every frame.
            if (row.animationMatrix != spreadMatrix) row.setAnimationMatrix(spreadMatrix)
            // Behind the capsule's glass they showed through it: gone in the last of the way.
            val visible = if (opening) 1f else MiniCardMorph.smooth(SPREAD_FADE_END, SPREAD_FADE_FROM, fold)
            val a = MiniCardMorph.smooth(0f, 1f, card.alpha.value) * visible *
                (if (footerFold && target <= 0f) 0f else 1f) *
                (if (i < 2) 1f else 1f - pile) * (1f - footHidden)
            if (kotlin.math.abs(row.transitionAlpha - a) > 0.002f) row.transitionAlpha = a
            spreadBackdrops.apply(row, l, 0f, lw, clippedHeight, r,
                if (clippedHeight > 0f) row.transitionAlpha else 0f)
            // Unseen (faded out, or off the screen): no blur layer for it.
            val seen = row.transitionAlpha > 0.01f &&
                cy + winH / 2f > 0f && cy - winH / 2f < screenH
            // Blurred while small, behind the capsule, clear by the time it is full size.
            val small = if (opening) ColorOsNotificationMotion.blurRemaining(qw)
                else 1f - MiniCardMorph.smooth(0.25f, 0.95f, winW / w)
            val closingBlur = if (opening) 0f else
                (1f - MiniCardMorph.smooth(SPREAD_FADE_END, SPREAD_BLUR_FROM, fold)) * SPREAD_FOLD_BLUR
            val contentScale = (winW / w).coerceAtLeast(0.1f)
            blurSpreadRow(row, if (seen) spreadBlurRadius(
                (if (opening) small else maxOf(small * SPREAD_SMALL_BLUR, closingBlur * small)) / contentScale) else 0f)
            spreadCards[row] = true
        }
        return rest
    }

    /** A viewport entry during user scrolling keeps the native row's geometry. */
    private fun showScrolledRow(row: View) {
        if (row in spreadRear) return
        if (row.transitionAlpha != 1f) row.transitionAlpha = 1f
    }

    /** The list open: the gap between its first two cards, for the next opening's places. */
    private fun measureListGap() {
        val stack = stackHost.notificationStack() ?: return
        val xy = IntArray(2)
        val rows = (0 until stack.childCount).map(stack::getChildAt).filter {
            it.javaClass.name.endsWith("ExpandableNotificationRow") && it.visibility == View.VISIBLE && it.height > 0
        }.map { row ->
            (row.parent as? View)?.getLocationOnScreen(xy)
            row to (xy[1] + row.top + row.translationY)
        }.sortedBy { it.second }
        if (rows.size < 2) return
        val gap = rows[1].second - rows[0].second - rowHeight(rows[0].first)
        if (gap in 0f..views.dp(40f).toFloat()) listGap = gap
        Main.notificationRowRadius(rows[0].first).takeIf { it > 0f && it < rowHeight(rows[0].first) / 3f }
            ?.let { listRowRadius = it }
        // Every card's place below the first, for the next opening.
        listPlaceOf.clear()
        for ((row, top) in rows) listPlaceOf[row] = top - rows[0].second
    }

    /** At the spread's end the cards are where it left them: given back. */
    private fun settleColorOsSpread(opened: Boolean) {
        val rows = spreadCards.keys.toList()
        clearColorOsSpread(hideRows = !opened)
        if (opened) {
            rows.filter { it.visibility == View.VISIBLE }.forEach { NativeNotificationMaterial.restore(it) }
        }
    }

    private fun clearColorOsSpread(hideRows: Boolean = false) {
        spreadBackdrops.clear()
        for (contents in spreadContent.values) for (saved in contents) {
            saved.view.setRenderEffect(null)
            saved.view.setAnimationMatrix(saved.matrix)
        }
        spreadContent.clear()
        spreadEffects.clear()
        for (row in spreadCards.keys.toList()) {
            row.setAnimationMatrix(null)
            row.setRenderEffect(null)
            row.transitionAlpha = if (hideRows) 0f else 1f
        }
        // Native viewport entries can have only their order held, without a spread matrix.
        for ((row, z) in spreadZOf) row.elevation = z
        // The first card too, blurred with them but never one of spreadCards.
        for (row in spreadBlurOf.keys) row.setRenderEffect(null)
        for ((row, saved) in spreadClipOf) restoreClip(row, saved)
        spreadClipOf.clear()
        spreadHeights.clear()
        spreadWindowOf.clear()
        spreadRear.clear()
        spreadShownStack?.get()?.let { Gen.unpreDraw(it, spreadKeepShown) }
        spreadShownStack = null
        spreadReal.value = 0f
        spreadReal.velocity = 0f
        spreadPile.value = 0f
        spreadPile.velocity = 0f
        spreadRadiusOf.clear()
        spreadZOf.clear()
        spreadCards.clear()
        spreadBlurOf.clear()
        spreadLast = 0L
        spreadPillGone.value = 0f
        views.player?.setContentBlur(0f)
    }

    /**
     * ColorOS: the list into the capsule on [Spread.fold] (ColorOS 17 StackToCapsule: response
     * 0.45, damping 0.999), the stack's scroll tied to the fold frame by frame; the visual
     * allows a small undershoot past the capsule (-0.05) while the scroll stays within
     * [islandsY, cardsY]. A finger pulling the list is followed until let go (Enhanced's
     * foldColorOs). [Spread.fold] may also target 1: a collapse let go short springs back open.
     */
    private fun foldColorOs(s: Spread) {
        val now = android.os.SystemClock.uptimeMillis()
        val reopening = s.fold?.target?.let { it > 0.5f } == true
        val f = s.fold ?: Jelly(SPREAD_ROW_RESPONSE, SPREAD_ROW_DAMPING).also {
            it.value = s.progress.coerceIn(0f, 1f)
            it.target = 0f
            s.fold = it
            s.foldLast = now
            s.foldAskedAt = now
            if (NumState.inNumber != true) NumState.goTo("NUMBER", why = "colorOS fold")
        }
        f.step(((now - s.foldLast) / 1000f).coerceIn(1f / 240f, 0.05f))
        s.foldLast = now
        // The stack's scroll tied to the fold, frame by frame, as followFinger ties it to the
        // finger: set every frame, never while a finger has the stack.
        if (!stackDragged()) {
            val k = f.value.coerceIn(0f, 1f)
            NumState.setScroll(s.islandsY + ((s.cardsY - s.islandsY) * k).roundToInt())
        }
        // Landed with the stack not counted folded: its own scroll asked to finish the job.
        if (!reopening && f.atRest() && NumState.inNumber != true && now - s.foldAskedAt > FOLD_FINISH_MS) {
            s.foldAskedAt = now
            NumState.goTo("NUMBER", why = "colorOS fold finish")
        }
        if (s.foldMorphEnd == null) applySpread(s, f.value.coerceAtLeast(-0.05f)) else {
            s.progress = f.value.coerceAtLeast(-0.05f)
            stackHost.notificationStack()?.invalidate()
        }
        if (!f.atRest()) return
        if (reopening) {
            // A pull home let go short: back to the list, on the same lead and cards.
            if (NumState.state() == "LIST") finishOpen(s, NumState.position() ?: s.cardsY)
            else if (now - s.foldAskedAt > FOLD_FINISH_MS) {
                s.foldAskedAt = now
                NumState.goTo("LIST", anim = true, why = "colorOS collapse back")
            }
            return
        }
        // Landed, and the stack folded under it (or long enough waiting for it).
        if (NumState.inNumber == true || now - s.since > SPREAD_GIVE_UP_MS) {
            endSpread(folded = true, why = "colorOS folded")
        }
    }

    private fun applySpread(s: Spread, p: Float, raw: Float = p) {
        if (!s.stacked) {
            // ColorOS: Enhanced's capsule-lead and rear-card spread (applyColorOsSpread).
            applyColorOsSpread(s, p)
            return
        }
        s.progress = p
        // ColorOS rebound: the spring's overshoot is shown only as a small vertical nudge of
        // the morphs' containers, never as progress - the scroll, every alpha and the clock
        // read the clamped p. The row's travel is the nudge's unit and SPREAD_REBOUND_MAX_DP
        // caps it, so a fast spring cannot throw a card across the screen or stretch its frame.
        val reboundNudgePx = if (s.stacked) 0f else SpreadRebound.nudgePx(raw,
            kotlin.math.abs(s.cardsY - s.islandsY).toFloat(), views.dp(SPREAD_REBOUND_MAX_DP).toFloat())
        var hiddenTurn = 0
        for (item in s.items) {
            val itemProgress = if (s.stacked && item.seat == SEAT_HIDDEN && !item.wasOut) {
                hiddenTurn++
                val delay = (hiddenTurn * 0.075f).coerceAtMost(0.225f)
                ((p - delay) / (1f - delay)).coerceIn(0f, 1f)
            } else p
            val m = item.morph
            if (m != null) {
                // ColorOS: the progress the spread runs on (the media island's spring, moveSpread)
                // posed clamped; the morph's own style owns the content blur (setMorphContentBlur)
                // and its cleanup. A second blur channel here outlived the spread - after a fold
                // the capsule's content stayed blurred at up to 20dp and read as gone. The
                // overshoot reaches it as a nudge (past the card at the list, past the capsule
                // on the fold), so the whole container gives without being stretched.
                m.led(itemProgress, reboundNudgePx)
                continue
            }
            // Out as its card from before: whole while the list opens, fading only as it folds.
            if (item.wasOut && s.phase != SPREAD_CLOSING) continue
            // No morph: its card fades in with the list, its place fades out, and back.
            item.native?.takeIf { it.isAttachedToWindow }?.let {
                if (kotlin.math.abs(it.transitionAlpha - itemProgress) > 0.002f)
                    it.transitionAlpha = itemProgress
            }
            fadeSeat(item.seat, 1f - itemProgress)
        }
        // Morphing, the stack island's place is the morph's view: fading it too fought the morph.
        if (s.items.none { it.lead && it.morph != null }) fadeSeat(s.stackSeat, 1f - p)
    }

    /**
     * The stack island's row under its morph, whole. An ordinary row is multiplied by the fold's
     * numStateAlpha (ExpandableViewBase.onPropertiesUpdate: extAlpha = folmeAlpha x it), 0 while
     * the stack reads NUMBER and springing to 1 only once it reads LIST - most of the way out. The
     * morph handed over to a row not there yet: the pill's glass gone, the row's not come, the
     * icon alone in the air for a few frames (#73, filmed 2026-10-14). Focus rows and the media
     * card are not the fold's, which is why theirs never did this. Written in pre-draw, after the
     * fold's own write for the frame; given back to the fold's state when the morph is over.
     */
    private var leadHeld: Pair<View, ViewTreeObserver.OnPreDrawListener>? = null

    /** The pill still fading out on the lead row after an opening landed (MiniCardMorph.handOff). */
    private var leadTail: MiniCardMorph? = null

    /** Whatever of the landing's fade is left, over now: the pill is wanted for something else. */
    fun endLeadTail() {
        val m = leadTail ?: return
        leadTail = null
        m.cancel()
    }

    /**
     * When the open list asked for the hold to go ([letLeadGoWhenSettled]); 0 while the spread
     * still needs it. The stack's own fade of the row to 1 starts when it reads LIST, and a
     * quick pull can land before it is done: let go then, the fade would have the row part
     * see-through for its last frames. A guard (#122): measured on a slow pull the fade had
     * reached 1 before the landing, and the see-through frame filmed then was the glass, not
     * this - but nothing holds a quick one.
     */
    private var leadLetGoAt = 0L

    fun holdLeadThroughFold(row: View?) {
        val held = leadHeld
        if (held != null && held.first === row) {
            leadLetGoAt = 0L
            return
        }
        leadLetGoAt = 0L
        if (held != null) {
            Gen.unpreDraw(held.first, held.second)
            setFoldAlpha(held.first, if (NumState.inNumber == true) 0f else 1f)
        }
        leadHeld = null
        if (row == null) return
        val l = ViewTreeObserver.OnPreDrawListener {
            setFoldAlpha(row, 1f)
            val since = leadLetGoAt
            if (since != 0L) {
                val waited = android.os.SystemClock.uptimeMillis() - since
                if (waited > LEAD_LET_GO_MAX_MS || NumState.inNumber == false && !NumState.busy()) {
                    // Not from inside the observer's own dispatch.
                    Gen.post { if (leadHeld?.first === row && leadLetGoAt != 0L) holdLeadThroughFold(null) }
                }
            }
            true
        }
        Gen.preDraw(row, l)
        leadHeld = row to l
        setFoldAlpha(row, 1f)
    }

    /** The list is open: the row is the stack's again once its own fade has reached it. */
    private fun letLeadGoWhenSettled() {
        if (leadHeld == null) return
        if (leadLetGoAt == 0L) leadLetGoAt = android.os.SystemClock.uptimeMillis()
    }

    private fun setFoldAlpha(row: View, a: Float) {
        runCatching {
            val injector = Xp.callMethod(row, "getInjector")
            if (Xp.getObjectField(injector, "numStateAlpha") as Float == a) return
            Xp.setObjectField(injector, "numStateAlpha", a)
            val folme = Xp.getObjectField(Xp.getObjectField(Xp.callMethod(row, "getViewState"),
                "mInjector"), "folmeAlpha") as Float
            Xp.callMethod(row, "setExtAlpha", folme * a)
        }
    }

    // ---- ColorOS: keeping ordinary rows' content visible while the spread's list is out

    private var openGuardView: View? = null

    private val openGuardListener = ViewTreeObserver.OnPreDrawListener {
        spread?.let { s -> if (!s.stacked) ensureOpenRowsVisible(s) }
        true
    }

    private fun startOpenGuard() {
        val stack = stackHost.notificationStack() ?: return
        if (openGuardView === stack) return
        stopOpenGuard()
        Gen.preDraw(stack, openGuardListener)
        openGuardView = stack
    }

    /** Stopped on every exit from the spread (endSpread and controller destroy). */
    fun stopOpenGuard() {
        openGuardView?.let { Gen.unpreDraw(it, openGuardListener) }
        openGuardView = null
    }

    /**
     * Ordinary notifications stay in the stack under ColorOS's nativeStack, so they are not
     * SpreadItems with morphs. An interrupted setHideSensitive crossfade or an appear animation
     * cut short by our scroll leaves their showing NotificationContentView at alpha 0 (the row
     * itself is VISIBLE at alpha 1, numStateAlpha 1, so hideRow/showRow never saw it). Restore
     * those only while the list is open or opening and not folded into NUMBER; morphing rows
     * and media cards are left to their own owners.
     */
    private fun ensureOpenRowsVisible(s: Spread) {
        if (s.phase != SPREAD_OPENING && s.phase != SPREAD_OPEN) return
        if (NumState.inNumber == true || stackDragged() || s.finger?.ended == false) return
        val stack = stackHost.notificationStack() ?: return
        val morphing = HashSet<View>()
        for (item in s.items) if (item.morph != null) item.native?.let(morphing::add)
        for (i in 0 until stack.childCount) {
            val row = stack.getChildAt(i)
            if (!row.javaClass.name.contains("ExpandableNotificationRow")) continue
            if (row in morphing || isMediaRowView(row)) continue
            if (row.visibility != View.VISIBLE || row.alpha <= 0.05f || row.transitionAlpha <= 0.05f) continue
            restoreRowContentAlpha(row)
        }
    }

    private fun fadeSeat(seat: Int, a: Float) {
        val v: View = when (seat) {
            SEAT_BIG -> views.player
            SEAT_SMALL -> views.smallIsland
            else -> null
        } ?: return
        val alpha = if (seat == SEAT_SMALL && views.stackedStyle())
            a * MiniPlayerGeometry.STACK_BACK_ALPHA else a
        if (alpha > 0f && v.visibility != View.VISIBLE) v.visibility = View.VISIBLE
        if (kotlin.math.abs(v.alpha - alpha) > 0.002f) v.alpha = alpha
    }

    /**
     * ColorOS: the spread's own spring for this frame, stepped and returned raw - it may pass
     * the target end by a few percent (the bounce); the caller clamps before the scroll and the
     * alphas, and feeds the overshoot to the morphs only as a nudge. Response is the media
     * island's Settings.SPRING; the damping depends on which end it is going to.
     */
    private fun colorOsSpring(s: Spread): Float {
        val e = s.spring ?: Jelly(Settings.SPRING.get(), COLOROS_SPREAD_DAMPING).also {
            it.value = s.progress.coerceIn(0f, 1f)
            s.spring = it
            s.springAt = 0L
        }
        val now = android.os.SystemClock.uptimeMillis()
        val dt = if (s.springAt == 0L) 1f / 120f else ((now - s.springAt) / 1000f).coerceIn(0f, 0.05f)
        s.springAt = now
        e.response = Settings.SPRING.get()
        e.target = s.springTo
        e.damping = if (s.springTo < 0.5f) COLOROS_FOLD_DAMPING else COLOROS_SPREAD_DAMPING
        e.step(dt)
        return e.value
    }

    /**
     * ColorOS: the spring driving the row has finished - the release spring, or the pull-home
     * finger's own once it has been let go. A spread ends only then so its rebound is seen out
     * instead of being cut off the first time the raw value crosses an end. Stacked is its own
     * scroll's timing and always reads as rested here.
     */
    private fun springRest(s: Spread): Boolean {
        if (s.stacked) return true
        val f = s.collapseFinger
        return if (f != null) f.ended && !f.settling() else s.spring?.atRest() != false
    }

    /**
     * ColorOS: the spread moving, as Enhanced's moveSpread does it. Opening runs on the
     * capsule's CapsuleToStack spring ([Spread.letGo]) or the stack's scroll under a finger;
     * closing runs on ColorOS's fold spring ([foldColorOs]), which the collapse finger or the
     * stack's own pull hands over to. Never the stacked path's ease.
     */
    private fun moveColorOsSpread(s: Spread) {
        val cf = s.collapseFinger
        s.finger?.takeIf { !it.ended && s.phase == SPREAD_OPENING }?.let { followFinger(s, it) }
        val y = NumState.position() ?: return
        // Closing: the fold spring owns the row (foldColorOs), or the finger still pulling it.
        if (s.phase == SPREAD_CLOSING) {
            if (cf != null && !cf.ended) {
                val p = cf.progress()
                if (!stackDragged()) NumState.setScroll(s.islandsY + ((s.cardsY - s.islandsY) * p).roundToInt())
                applySpread(s, p)
                s.still = 0
                s.lastY = y
                return
            }
            foldColorOs(s)
            return
        }
        // Opening. A finger on the capsule has it; let go, the let-go spring (spreadFingerEnd).
        val held = s.finger?.takeIf { !it.ended && !it.base.isNaN() && s.phase == SPREAD_OPENING }
        val span = spreadOpeningSpan(s)
        val letGo = s.letGo?.takeIf { s.phase == SPREAD_OPENING }
        val p = if (held != null && span >= 1f) ((held.pulled() - held.base) / span).coerceIn(0f, 1f)
            else if (letGo != null) {
                val now = android.os.SystemClock.uptimeMillis()
                letGo.step(if (s.letGoLast == 0L) 1f / 120f else ((now - s.letGoLast) / 1000f).coerceIn(0f, 0.05f))
                s.letGoLast = now
                letGo.value.coerceIn(0f, 1f)
            } else spreadProgress(s, y)
        if (s.items.any { it.morph?.active == false }) {
            // The lock screen's guard ended a morph (asleep, say): straight to the nearer end.
            endSpread(folded = p < 0.5f, why = "a morph was ended")
            return
        }
        s.rawProgress = p
        applySpread(s, p)
        followClock(s)
        // ColorOS: the open list's ordinary rows can be left with content alpha 0 by an
        // interrupted crossfade; hold them whole while the spread is out as the list.
        if (p > 0.6f) ensureOpenRowsVisible(s)
        if (y != s.lastY) spreadFrameLog(s, y, p)
        // Held by the finger, it rests where the finger does; the let-go sends it to an end.
        if (s.finger?.ended == false) {
            s.lastY = y
            s.still = 0
            return
        }
        // Native idle is not morph idle: a quick flick can still have half its flight left.
        if (letGo?.atRest() == false) return
        // At an end and the stack already reading that state, no finger on it: done now. The
        // let-go's own rest comes first, so the capsule's bounce past the card is seen out.
        if (!stackDragged() || s.rearHandoff.scrolling) {
            if (s.phase == SPREAD_OPENING && p >= 0.995f && NumState.state() == "LIST") {
                finishOpen(s, y)
                return
            }
        }
        val dragged = stackDragged()
        s.wasDragged = dragged
        val moving = y != s.lastY || NumState.busy() || dragged || letGo?.atRest() == false
        s.still = if (moving) 0 else s.still + 1
        s.lastY = y
        if (s.still < SPREAD_STILL_FRAMES) return
        val late = android.os.SystemClock.uptimeMillis() - s.since > SPREAD_GIVE_UP_MS
        when {
            p >= 0.98f && NumState.state() == "LIST" -> finishOpen(s, y)
            p <= 0.02f -> endSpread(folded = true, why = "folded")
            // ColorOS: the spring landed near the list but the stack still reads STACK (the
            // pile) or NUMBER - hand it to SystemUI's own LIST scroll, throttled and only at
            // rest, rather than opening onto a pile (which hides the ordinary notifications).
            p >= 0.95f && NumState.state() != "LIST" -> {
                val nowAsk = android.os.SystemClock.uptimeMillis()
                if (late) {
                    spreadTrace("spread opened short at ${"%.2f".format(p)} ($y of ${s.cardsY})")
                    finishOpen(s, y)
                } else if (nowAsk - s.listAskedAt > FOLD_FINISH_MS) {
                    s.listAskedAt = nowAsk
                    s.still = 0
                    NumState.goTo("LIST", anim = true, why = "spread land list")
                }
            }
            // Opening and come to rest a good way out, the stack no longer folded: the list ends
            // here - it goes no further than this, whatever its place was worked out to be.
            p >= SPREAD_OPEN_AT && NumState.inNumber != true -> {
                spreadTrace("spread opened short at ${"%.2f".format(p)} ($y of ${s.cardsY})")
                finishOpen(s, y)
            }
            !s.nudged -> {
                // At rest near the fold - a scroll that never came.
                s.nudged = true
                s.still = 0
                NumState.goTo("LIST", why = "spread stuck at ${"%.2f".format(p)}")
            }
            late -> endSpread(folded = true, why = "gave up")
        }
    }

    /** Opening or closing: every island on the stack's scroll, until the stack rests at an end. */
    private fun moveSpread(s: Spread) {
        if (!s.stacked) {
            moveColorOsSpread(s)
            return
        }
        s.finger?.takeIf { !it.ended && s.phase == SPREAD_OPENING }?.let { followFinger(s, it) }
        val y = NumState.position() ?: return
        s.collapseFinger?.step()
        val collapseFinger = s.collapseFinger
        val fingerDown = s.finger?.ended == false || collapseFinger?.ended == false || stackDragged()
        // The spring's raw value: it may pass either end by a few percent on the rebound. Only
        // the clamped p (SpreadRebound.progress) goes to the scroll and the alphas; the morphs
        // also get the overshoot as a nudge (applySpread).
        var raw: Float
        var driveScroll = true
        if (s.stacked || fingerDown) {
            raw = collapseFinger?.progress() ?: spreadProgress(s, y)
            driveScroll = false
            // Under the finger the spring only follows where it is: no inertia of its own.
            if (!s.stacked) s.spring?.let { it.value = raw.coerceIn(0f, 1f); it.velocity = 0f }
        } else if (collapseFinger != null) {
            // ColorOS: let go, the collapse finger's own Jelly spring (COLOROS_FOLD_DAMPING for a
            // fold, COLOROS_SPREAD_DAMPING for a snap back) runs the row; the stack's scroll
            // tied to its clamped progress, frame by frame, so the cards and the capsule move
            // together and the rebound plays out at the end.
            raw = collapseFinger.progress()
            if (!s.stacked) s.spring?.let { it.value = raw.coerceIn(0f, 1f); it.velocity = 0f }
        } else if (s.stacked) {
            // Stacked (HyperOS): the row on MiniCardMorph's own CoverMorphMotion at Settings.SPRING.
            val e = s.ease ?: CoverMorphMotion().also { it.value = s.progress; s.ease = it; s.easeAt = 0L }
            val now = android.os.SystemClock.uptimeMillis()
            val dt = if (s.easeAt == 0L) 1f / 120f else ((now - s.easeAt) / 1000f).coerceIn(0f, 0.05f)
            s.easeAt = now
            e.target = if (s.phase == SPREAD_CLOSING) 0f else 1f
            e.step(dt, Settings.SPRING.get())
            raw = e.value.coerceIn(0f, 1f)
        } else {
            // ColorOS: the whole row on a Jelly spring at the media island's own response
            // (Settings.SPRING), damped (COLOROS_SPREAD_DAMPING / FOLD_DAMPING) so it overshoots
            // its end once and settles. The stack's scroll follows the clamped progress every
            // frame (as foldColorOs does): left to its own folme scroll the list opened and
            // folded in about 0.4s, faster than the capsule.
            raw = colorOsSpring(s)
        }
        val p = raw.coerceIn(0f, 1f)
        // Stacked has no rebound of its own: raw and clamped progress are the same value there.
        if (s.stacked) raw = p
        if (driveScroll) NumState.setScroll(s.islandsY + ((s.cardsY - s.islandsY) * p).roundToInt())
        s.rawProgress = raw
        if (s.items.any { it.morph?.active == false }) {
            // The lock screen's guard ended a morph (asleep, say): straight to the nearer end.
            endSpread(folded = p < 0.5f, why = "a morph was ended")
            return
        }
        applySpread(s, visibleSpreadProgress(s, p), raw)
        followClock(s)
        // ColorOS: the open list's ordinary rows can be left with content alpha 0 by an
        // interrupted crossfade; hold them whole while the spread is out as the list.
        if (!s.stacked && p > 0.6f) ensureOpenRowsVisible(s)
        if (y != s.lastY) spreadFrameLog(s, y, p)
        // Held by the finger, it rests where the finger does; the let-go sends it to an end.
        if (s.finger?.ended == false || s.collapseFinger?.ended == false) {
            s.lastY = y
            s.still = 0
            return
        }
        // At an end, the spring at rest and the stack already reading that state, no finger on
        // it: done now. The fold overshoots - the scroll ran to -275 and took 700ms coming back
        // to 0 - and waiting for it to stand still held the media card out for all of it after
        // the islands had landed (the user's "pause" on a pull down, 2026-09-30). The finger by
        // the stack's own drag alone: the overshoot is a pull past the scroll too (os= in the
        // frame log), not a finger. ColorOS adds its own spring: passing an end at speed long
        // precedes resting there, and ending on the first arrival cut the rebound off, so the
        // release spring has to be at rest (springRest) before the row is handed back.
        if (!stackDragged()) {
            if (s.phase == SPREAD_CLOSING && p <= 0.02f && s.progress <= 0.005f &&
                NumState.inNumber == true && springRest(s)) {
                endSpread(folded = true, why = "folded")
                return
            }
            if (s.phase == SPREAD_OPENING && p >= 0.995f && s.progress >= 0.995f &&
                NumState.state() == "LIST" && springRest(s)) {
                finishOpen(s, y)
                return
            }
        }
        // Let go on the way home: sent there now. A fling never reaches the hands-up (NumState),
        // and a fling let go at 0.67 came to rest as the pile (filmed and logged 2026-09-30).
        val dragged = stackDragged()
        if (s.phase == SPREAD_CLOSING && s.wasDragged && !dragged && p < SPREAD_FOLD_BELOW && !s.letGoSent) {
            s.letGoSent = true
            // ColorOS: the spring in moveSpread takes the row home; the scroll follows it.
            if (s.stacked) NumState.goTo("NUMBER", why = "spread let go folding at ${"%.2f".format(p)}")
        }
        // ColorOS: the spring has landed on the fold and rests there, but the stack has not
        // counted itself folded yet (its own scroll asked to finish the job, as foldColorOs
        // does). Only once the release spring is at rest: the raw value passes 0 during the
        // rebound while p reads 0, and kicking then cut the bounce off.
        val nowForKick = android.os.SystemClock.uptimeMillis()
        if (!s.stacked && s.phase == SPREAD_CLOSING && p <= 0.02f && NumState.inNumber != true &&
            springRest(s) && nowForKick - s.foldAskedAt > FOLD_KICK_MS) {
            s.foldAskedAt = nowForKick
            NumState.goTo("NUMBER", why = "colorOS fold finish")
        }
        s.wasDragged = dragged
        // Still by the stack's own drag, not its pull: a fling left the pull at 44 for good, and
        // counted as a finger the spread never came to rest and stood half folded for 10s.
        // A let-go still springing home is moving: counted still, it was sent to the fold as
        // "stuck" three frames in, wherever the spring was taking it.
        val moving = s.collapseFinger?.let { !it.ended || it.settling() }
            ?: (y != s.lastY || NumState.busy() || dragged ||
                (!s.stacked && s.phase != SPREAD_WAIT && s.spring?.atRest() == false))
        s.still = if (moving) 0 else s.still + 1
        s.lastY = y
        // The native scroll can finish in one frame. Keep drawing the morph until its visible
        // progress reaches that end instead of handing all cards to SystemUI at once.
        if (s.stacked && kotlin.math.abs(s.progress - p) > 0.005f) {
            s.still = 0
            return
        }
        if (s.still < SPREAD_STILL_FRAMES) return
        val late = android.os.SystemClock.uptimeMillis() - s.since > SPREAD_GIVE_UP_MS
        when {
            p >= 0.98f && (s.stacked || NumState.state() == "LIST") -> finishOpen(s, y)
            p <= 0.02f -> endSpread(folded = true, why = "folded")
            // ColorOS: the spring landed near the list, at rest, but the stack still reads
            // STACK (the pile) or NUMBER - hand it to SystemUI's own LIST scroll again rather
            // than opening onto a pile (which hides the ordinary notifications). Only at rest,
            // and throttled to FOLD_FINISH_MS instead of once: the old one-shot mark could be
            // spent on the first arrival while the bounce was still running. Past the give-up
            // window the open ends here as it did before rather than asking for ever.
            !s.stacked && p >= 0.95f && NumState.state() != "LIST" -> {
                val nowAsk = android.os.SystemClock.uptimeMillis()
                if (late) {
                    spreadTrace("spread opened short at ${"%.2f".format(p)} ($y of ${s.cardsY})")
                    finishOpen(s, y)
                } else if (springRest(s) && nowAsk - s.listAskedAt > FOLD_FINISH_MS) {
                    s.listAskedAt = nowAsk
                    s.still = 0
                    NumState.goTo("LIST", anim = true, why = "spread land list")
                }
            }
            // Pulled toward home and come to rest short of it: home, whichever end is nearer. Sent
            // to the nearer one, a pull let go at 0.57 was sent back out to the list (filmed
            // 2026-09-30).
            s.phase == SPREAD_CLOSING -> when {
                !s.nudged -> {
                    s.nudged = true
                    s.still = 0
                    NumState.goTo("NUMBER", why = "spread closing stuck at ${"%.2f".format(p)}")
                }
                late -> endSpread(folded = true, why = "gave up closing")
            }
            // Opening and come to rest a good way out, the stack no longer folded: the list ends
            // here - it goes no further than this, whatever its place was worked out to be.
            p >= SPREAD_OPEN_AT && NumState.inNumber != true -> {
                spreadTrace("spread opened short at ${"%.2f".format(p)} ($y of ${s.cardsY})")
                finishOpen(s, y)
            }
            !s.nudged -> {
                // At rest near the fold - a scroll that never came.
                s.nudged = true
                s.still = 0
                NumState.goTo("LIST", why = "spread stuck at ${"%.2f".format(p)}")
            }
            late -> endSpread(folded = true, why = "gave up")
        }
    }

    /** The spread's own events, in `op mini` and in `op numstate`'s frames with its frames. */
    private fun spreadTrace(what: String) {
        rowHost.trace(what)
        NumState.frame(what.take(160))
    }

    /** One frame of the spread moving, for `op numstate` (frames=). */
    private fun spreadFrameLog(s: Spread, y: Int, p: Float) {
        val phase = when (s.phase) { SPREAD_OPENING -> "o"; SPREAD_CLOSING -> "c"; SPREAD_OPEN -> "O"; else -> "w" }
        NumState.frame("$phase y=$y sy=${NumState.scrollY()} os=${NumState.overScrollParts()} " +
            "p=${"%.2f".format(p)}/${"%.2f".format(s.progress)} ${s.islandsY}->${s.cardsY} d=${if (stackDragged()) 1 else 0}" +
            "${if (NumState.busy()) "b" else ""} st=${NumState.state()?.take(1)}" +
            (s.finger?.let { f -> " f=${f.pulled().toInt()}${if (f.ended) "e" else ""}" } ?: ""))
    }

    /**
     * The clock asked again whenever the cards have moved: past the stack's fold threshold the
     * stack says there is nothing on the lock screen and stops telling the clock anything, so
     * its size would stand wherever that left it. ClockRoom.roomForRows answers with this
     * spread's progress (spreadClockProgress).
     */
    private fun followClock(s: Spread) {
        if (!s.clockP.isNaN() && kotlin.math.abs(s.progress - s.clockP) < CLOCK_FOLLOW_STEP) return
        s.clockP = s.progress
        com.os4.musiccover.clock.ClockRoom.reassertClockRoom()
    }

    /**
     * The visible progress of a spread on its way between the islands (0) and the list (1), for
     * the clock to follow: null when none is moving. Folding, the stack reads NUMBER 15% of the
     * way home and tells the clock its notifications are gone - the clock grew to full size in
     * four frames with the card still over the list, and shrank back if the finger did (#122).
     */
    fun spreadClockProgress(): Float? = spread
        ?.takeIf { it.phase == SPREAD_OPENING || it.phase == SPREAD_CLOSING }?.progress

    /** The spread is open as the list: what the stack tells the clock now is the list's place. */
    fun spreadListShown(): Boolean = spread?.phase == SPREAD_OPEN

    /** For NumState's hands-up: the row spread out is being pulled home. */
    fun spreadFolding(): Boolean {
        val s = spread ?: return false
        return s.phase == SPREAD_CLOSING && s.rawProgress < SPREAD_FOLD_BELOW
    }

    /** The stack scrolled out as far as the finger has pulled past where it started to follow. */
    private fun followFinger(s: Spread, f: SpreadFinger) {
        if (f.base.isNaN()) return
        val span = s.cardsY - s.islandsY
        if (!s.stacked) {
            // ColorOS: the capsule follows the finger over the opening span, the stack's scroll
            // tied to it (Enhanced's followFinger); a short native scroll does not finish it.
            val p = ((f.pulled() - f.base) / spreadOpeningSpan(s).coerceAtLeast(1f)).coerceIn(0f, 1f)
            NumState.setScroll(s.islandsY + (span * p).roundToInt())
            return
        }
        val range = kotlin.math.abs(span).toFloat()
        // Plain: the finger's share of the way on screen, as that share of the scroll.
        val d = if (f.span > 0f) fingerProgress(f) * range
            else (f.pulled() - f.base).coerceAtLeast(0f).coerceAtMost(range)
        NumState.setScroll(s.islandsY + (if (span >= 0) d else -d).toInt())
    }

    /** How far out the finger has pulled the lead card, by its distance on screen. */
    private fun fingerProgress(f: SpreadFinger): Float =
        ((f.pulled() - f.base) / f.span).coerceIn(0f, 1f)

    /** The finger on a pulled-open spread moved (the pill's route, as noteDragMove). */
    fun spreadFingerMove(y: Float): Boolean {
        val f = spread?.finger?.takeIf { !it.ended } ?: return false
        f.y = y
        return true
    }

    /**
     * The finger let go of a pulled-open spread: flung, the way it was flung; else open once it
     * is a third of the way out, or still waiting for the rows (the pull was past the threshold).
     * The stack is sent to that end on its own spring, and the spread follows it there.
     */
    fun spreadFingerEnd(velocityY: Float, cancelled: Boolean): Boolean {
        val s = spread ?: return false
        val f = s.finger?.takeIf { !it.ended } ?: return false
        f.ended = true
        val fling = SPREAD_FLING_DP * views.density()
        f.toList = !cancelled && when {
            velocityY < -fling -> true
            velocityY > fling -> false
            s.phase == SPREAD_WAIT -> true
            else -> s.progress >= SPREAD_OPEN_AT
        }
        spreadTrace("spread let go p=${"%.2f".format(s.progress)} v=${velocityY.toInt()} list=${f.toList}")
        // Let go: the finger's lift goes on a spring of its own, whichever way the list goes
        // (Enhanced's spreadFingerEnd).
        if (!s.stacked) s.nudgeBack = Jelly(SPREAD_NUDGE_BACK_RESPONSE, 0.8f).apply {
            value = s.leadNudge
            target = 0f
        }
        // Still waiting for the rows: waitSpread takes the decision when they are in.
        if (s.phase != SPREAD_OPENING) return true
        s.finger = null
        s.still = 0
        s.nudged = false
        if (!s.stacked) {
            // ColorOS: the progress goes on from the finger's on the capsule's own spring
            // (CapsuleToStack: bounce 0.25, opening response 0.45 for 1-3 notifications else
            // 0.54; the rear cards' 0.45 when the capsule only fades), or a fold home at
            // SPREAD_FOLD_DAMPING. The finger's velocity continues instead of braking to zero.
            val capsuleOpening = s.footerBottom != null && s.stackSeat == SEAT_BIG
            val smoothOpen = capsuleOpening && (s.items.isEmpty() || s.lead != null) && f.toList
            val response = when {
                smoothOpen -> ColorOsNotificationMotion.openingResponse(s.notificationCount)
                capsuleOpening -> SPREAD_ROW_RESPONSE
                else -> SPREAD_FOLD_RESPONSE
            }
            s.letGo = Jelly(response, if (smoothOpen) ColorOsNotificationMotion.OPEN_DAMPING else SPREAD_FOLD_DAMPING).apply {
                value = s.progress.coerceIn(0f, 1f)
                target = if (f.toList) 1f else 0f
                val span = spreadOpeningSpan(s)
                if (!cancelled && span >= 1f) velocity = (-velocityY / span).coerceIn(-4f, 4f)
                if (smoothOpen) velocity = ColorOsNotificationMotion.openingVelocity(value, velocity, response)
            }
            s.letGoLast = 0L
            if (!f.toList) {
                // Let go short of opening it folds home through ColorOS's fold spring, as a pull
                // down from the list does; the fold keeps the pose the pull let it reach.
                s.phase = SPREAD_CLOSING
                s.since = android.os.SystemClock.uptimeMillis()
                s.visualAt = s.since
                s.fold = null
                s.foldMorphEnd = null
            }
            NumState.goTo(if (f.toList) "LIST" else "NUMBER",
                anim = !(capsuleOpening && s.items.isEmpty() && f.toList), why = "spread let go")
            return true
        }
        NumState.goTo(if (f.toList) "LIST" else "NUMBER", why = "spread let go")
        return true
    }

    /** The list is open: the cards are the lock screen's own, the row's views put away. */
    private fun finishOpen(s: Spread, y: Int) {
        if (!s.stacked) {
            // ColorOS: the capsule lead gives the first card back; the rear cards finish on
            // their own springs in watchOpen (settleRearCards).
            endSpreadLead(s)
            s.letGo = null
        }
        s.collapseFinger = null
        letLeadGoWhenSettled()
        // Whether the hand-off tail about to be kept is one the pill draws itself.
        val leadPill = s.items.firstOrNull { it.lead }?.view === views.player
        for (item in s.items) {
            val m = item.morph
            if (m != null && item.lead && !s.stacked && m.active) {
                // The pill fades out on the row, which draws its own glass again from now
                // (MiniCardMorph.handOff); put away once it has gone.
                endLeadTail()
                leadTail = m
                m.handOff {
                    if (leadTail === m) leadTail = null
                    if (spread?.phase == SPREAD_OPEN) {
                        views.player?.visibility = View.INVISIBLE
                        views.player?.alpha = 1f
                    }
                }
            } else m?.cancel()
            item.morph = null
            item.view?.let { if (item.standIn) views.recycleSmallView(it) }
            item.view = null
            item.standIn = false
            item.native?.let(stackHost::showRow)
        }
        // The pill stays only while a hand-off tail drawn by it runs: the lead's tail is the
        // row's glass coming in under the pill's (#122). A tail of a stand-in - the stack island
        // out as the small place - is not the pill's, and the pill, its own morph cancelled back
        // to its rest place, stood at the bottom of the lock screen under the media card for the
        // tail's frames (#137, filmed 2026-11-11). Whatever the tail is doing, the pill itself is
        // the list's to put away now.
        if (leadTail == null || !leadPill) {
            views.player?.visibility = View.INVISIBLE
            views.player?.alpha = 1f
        }
        views.smallIsland?.visibility = View.GONE
        views.smallIsland?.alpha = if (views.stackedStyle()) MiniPlayerGeometry.STACK_BACK_ALPHA else 1f
        if (s.items.any { it.key == MUSIC_ISLAND }) rowHost.ensureNativeHeaderVisible()
        s.phase = SPREAD_OPEN
        if (!s.stacked) s.rearHandoff.listOpened(MiniPlayerRuntime.stackGesture)
        // ColorOS: never settle an open spread onto the pile's scroll. If the stack did not
        // reach LIST by itself, send it to SystemUI's own LIST scroll now.
        val listTarget = NumState.scrollTo("LIST")
        if (!s.stacked && NumState.state() != "LIST" && listTarget != null) {
            NumState.goTo("LIST", anim = true, why = "spread open settle to LIST")
            s.cardsY = listTarget
            startOpenGuard()
        } else {
            s.cardsY = y
            if (!s.stacked) startOpenGuard()
        }
        s.still = 0
        s.lastInNumber = NumState.inNumber
        // A wake while it is open wakes to the list, not to the folded stack (watchOpen).
        NumState.wakeAsList(true)
        // The list's place read again, from the stack as it is now: asked from a sample still
        // short of the rows that came in, it was short of the list (the stack's pile). The cards
        // are the stack's own from here, so the rest of the way is its scroll alone.
        val list = NumState.listScroll()
        val state = NumState.state()
        if (!s.reaimed && list != null && kotlin.math.abs(list - y) > views.dp(2f) && state != "LIST") {
            s.reaimed = true
            NumState.goTo("LIST", why = "spread re-aimed ($state at $y, list at $list)")
        }
        spreadTrace("spread open ($state): " + describeSpread())
    }

    /** The stack's own finger on it (NotificationStackScrollLayout.mIsBeingDragged). */
    private fun stackDragged(): Boolean = runCatching {
        Xp.getObjectField(stackHost.notificationStack() ?: return false, "mIsBeingDragged") == true
    }.getOrDefault(false)

    /**
     * The list open: a finger pulling it down toward the fold starts every card home, and the
     * stack folding by itself (a wake to its default state) brings them home at once. Anything
     * else moving it - a notification coming or going - is the list's own: its rest follows.
     */
    private fun watchOpen(s: Spread) {
        if (!s.stacked) {
            watchOpenColorOs(s)
            return
        }
        // The list is kept over the doze (the user, 2026-10-24): the full-screen AOD scrolls the
        // stack to its count and the wake sends it to its default, and either folded it read as
        // the stack folding by itself - every card went home whenever the screen had gone off.
        // Asleep it is left be; woken, the stack goes back to the list if it is not there.
        val now = android.os.SystemClock.uptimeMillis()
        if (MiniPlayerScene.aodActive || !Main.screenOnCached()) {
            s.slept = true
            s.wokeAt = 0L
            return
        }
        if (s.slept) {
            s.slept = false
            s.wokeAt = now
            if (s.stacked) {
                if (NumState.inNumber == true) NumState.goTo("LIST", why = "list kept over the doze")
            } else {
                // ColorOS: woken from the doze the stack can sit folded or piled with its rows
                // hidden at the pile pose (superScale 0.5, extAlpha 0) while the spread still reads
                // open - the ordinary cards then looked transparent. Fold it (set) and send it
                // back to its list on the screen-on scroll, as a wake does: the rows come out.
                s.lastInNumber = true
                NumState.goTo("NUMBER", anim = false, why = "wake re-aim")
                NumState.goTo("LIST", anim = true, why = "list kept over the doze")
            }
            spreadTrace("spread woke: " + describeSpread())
        }
        if (s.wokeAt != 0L) {
            if (now - s.wokeAt < SPREAD_WAKE_MS && !listPulled() &&
                (NumState.inNumber == true || NumState.busy())) return
            s.wokeAt = 0L
        }
        val y = NumState.position() ?: return
        val islandsY = NumState.scrollTo("NUMBER") ?: return
        s.lastY = y
        val toward = if (s.cardsY >= islandsY) s.cardsY - y else y - s.cardsY
        // The stack folding by itself is its change from the list to the fold (exitNumState then
        // enterNumState), not its being folded. With no ordinary row in it - the row all focus
        // islands and the music - it never leaves the fold for a list: read as a level, every
        // spread went home 10ms after it had opened (three super islands, the user, 2026-11-10).
        // Not read asleep or in the wake's window above, so the one before the doze stays the base.
        val inNumber = NumState.inNumber
        // ColorOS: level, not edge (Enhanced's watchOpen): a stack already in NUMBER while the
        // spread reads open folds the cards home instead of showing nothing.
        val folded = if (s.stacked) s.lastInNumber == false && inNumber == true else inNumber == true
        s.lastInNumber = inNumber
        if (folded || listPulled() && toward > views.dp(SPREAD_PULL_DP)) {
            s.islandsY = islandsY
            startSpreadMorphs(s, toCards = false)
            s.phase = SPREAD_CLOSING
            // ColorOS: the fold runs on the row's Jelly spring from where it stands, at
            // COLOROS_FOLD_DAMPING so it overshoots the capsule once before resting there.
            if (!s.stacked) {
                val e = s.spring ?: Jelly(Settings.SPRING.get(), COLOROS_FOLD_DAMPING).also { s.spring = it }
                e.response = Settings.SPRING.get()
                e.damping = COLOROS_FOLD_DAMPING
                e.value = s.progress.coerceIn(0f, 1f)
                e.velocity = 0f
                e.target = 0f
                s.springTo = 0f
                s.springAt = 0L
            }
            s.since = android.os.SystemClock.uptimeMillis()
            s.visualAt = s.since
            s.still = 0
            s.nudged = false
            s.wasDragged = stackDragged()
            s.letGoSent = false
            s.lastY = Int.MIN_VALUE
            s.rawProgress = if (s.stacked) 1f else s.progress
            applySpread(s, if (s.stacked) 1f else s.progress)
            spreadTrace("spread closing (${if (folded) "folded" else "pulled"}): " + describeSpread())
            return
        }
        if (!listPulled() && !NumState.busy()) s.cardsY = y
    }

    /**
     * ColorOS: the list open. Rear cards settle to the stack's own places; a finger pulling the
     * list down (its own drag or a pull at the top past dragMaxAction, 60dp) or the stack
     * folding by itself takes every card home through the fold spring (closeFromList ->
     * foldColorOs). Enhanced's watchOpen, without the "to the pile" half-open state.
     */
    private fun watchOpenColorOs(s: Spread) {
        if (settleRearCards(s)) measureListGap()
        val y = NumState.position() ?: return
        val islandsY = NumState.scrollTo("NUMBER") ?: return
        s.lastY = y
        // Measured from the list's top, not from where it was scrolled to: scrolled on down the
        // list and pulled back, the scroll coming back up it is no pull toward the fold.
        val listY = NumState.listScroll() ?: s.cardsY
        val toward = if (s.cardsY >= islandsY) minOf(s.cardsY, listY) - y else y - maxOf(s.cardsY, listY)
        val folded = NumState.inNumber == true
        // HyperOS's own pull (Enhanced's SPREAD_LIST_DRAG_ACTION_DP): past 60dp at the top the
        // list goes into the capsule on its own. Only a pull at the top (positive) heads for the
        // fold: a quick swipe up overscrolls the other way and must not fold it back.
        val pullAt = views.dp(SPREAD_LIST_DRAG_ACTION_DP).toFloat()
        val pulledFar = NumState.overScroll() >= pullAt
        val pulled = (listPulled() || NumState.busy()) && toward > pullAt && !MiniPlayerRuntime.stackSwipedUp
        if (folded || pulledFar || pulled) {
            closeFromList(s, islandsY, y)
            spreadTrace("spread closing (${if (folded) "folded" else "pulled"} over=${NumState.overScrollParts()} toward=$toward): " + describeSpread())
            return
        }
        if (!listPulled() && !NumState.busy()) s.cardsY = y
    }

    /** Every card home from where it is drawn in the list: the fold from an open list. */
    private fun closeFromList(s: Spread, islandsY: Int, y: Int) {
        s.islandsY = islandsY
        // The list's places now, before the stack piles them at its foot as it folds.
        s.closeFrom = spreadRows(s).associateWith { row ->
            val xy = IntArray(2)
            (row.parent as? View)?.getLocationOnScreen(xy)
            val bounds = android.graphics.RectF(0f, 0f, row.width.toFloat(), rowHeight(row))
            row.matrix.mapRect(bounds)
            floatArrayOf(xy[0] + row.left + bounds.centerX(), xy[1] + row.top + bounds.top,
                bounds.width(), bounds.height())
        }
        if (s.stackSeat == SEAT_BIG) {
            s.footerBottom = NumState.bottomOnKeyguard()
            val footer = s.footerBottom
            val home = s.home
            val front = s.closeFrom?.values?.firstOrNull()
            s.foldMorphEnd = if (footer != null && home != null && front != null && footer < home.y)
                ColorOsSpreadGeometry.foldMorphEnd(home.y, footer, front[1], front[3]) else null
            s.footerFill = 1f
            if (s.foldMorphEnd != null) stackHost.notificationStack()?.let(::keepSpreadShown)
        }
        startSpreadMorphs(s, toCards = false)
        s.phase = SPREAD_CLOSING
        s.since = android.os.SystemClock.uptimeMillis()
        s.still = 0
        s.nudged = false
        s.wasDragged = stackDragged()
        s.letGoSent = false
        s.fold = null
        s.lastY = Int.MIN_VALUE
        // The captured fold pose already includes the user's downward pull.
        applySpread(s, if (s.foldMorphEnd != null) 1f else spreadProgress(s, y))
    }

    /**
     * A finger on the list: the stack's own drag, or its pull past the scroll - the keyguard's
     * pull down toward the fold is the latter alone, the scroll not moving till the let-go.
     */
    private fun listPulled(): Boolean = stackDragged() || kotlin.math.abs(NumState.overScroll()) > 0.5f

    /**
     * Over: [folded] the islands are back in their places and the focus rows go back out of the
     * stack, out of sight while it takes them away; else the cards stay as they are.
     */
    fun endSpread(folded: Boolean, why: String) {
        val s = spread ?: return
        endLeadTail()
        stopOpenGuard()
        spread = null
        Gen.unframe(spreadFrame)
        holdLeadThroughFold(null)
        if (!s.stacked) {
            // ColorOS: the capsule lead and the rear cards are given back before the rows are
            // put away; the folded cards stay hidden while the stack lays them out above the pill.
            endSpreadLead(s)
            settleColorOsSpread(opened = !folded)
            s.letGo = null
            s.fold = null
            s.nudgeBack = null
            s.collapseFinger = null
        }
        for (item in s.items) {
            item.morph?.cancel()
            item.morph = null
            item.view?.let { if (item.standIn) views.recycleSmallView(it) }
            item.view = null
            val native = item.native
            if (folded && item.wasOut) {
                // Folded with the rest: an island again. The stack gives it back a pipeline run
                // later; till then it keeps its place in the row (returning).
                native?.let { stackHost.hideRowUntilGone(it, item.key); it.transitionAlpha = 0f }
                LockIslands.recapture(item.key)
                stackHost.markReturning(item.key)
                flightState.releasedFromPill -= item.key
                flightState.releasedFromSmall -= item.key
                continue
            }
            if (native == null) continue
            // Folded natively the stack island's row never leaves the stack: the fold hides it.
            val stays = item.key == MUSIC_ISLAND || item.lead && LockIslands.foldsNatively()
            if (folded && !stays) stackHost.hideRowUntilGone(native, item.key)
            else stackHost.showRow(native)
        }
        views.player?.alpha = 1f
        // The capsule given back whole: no blur, scale or alpha left from the spread's morphs.
        views.player?.setContentBlur(0f)
        views.player?.setMorphContentBlur(0f)
        views.player?.setContentScale(1f, 0f)
        if (folded) views.player?.visibility = View.VISIBLE
        // Let go before the rows were in: the pill was held where the finger lifted it.
        views.player?.springNudgeBack(0f, 0f)
        views.smallIsland?.alpha = if (views.stackedStyle()) MiniPlayerGeometry.STACK_BACK_ALPHA else 1f
        // The small island's place as the fold left it: whoever came down into it stays. Nobody
        // did, and a card out from before came home: that one comes up there, growing in (the
        // row's own appearing) - after the pill, next in the row, it would have been left out.
        val cameHome = if (folded) s.items.firstOrNull { it.wasOut }?.key else null
        val smallTaken = s.stackSeat == SEAT_SMALL || s.items.any { it.seat == SEAT_SMALL }
        if (cameHome != null) edits.preferredSmall = if (smallTaken) rowState.smallKey else cameHome
        edits.snapSmallOnce = smallTaken || cameHome == null
        spreadTrace("spread end ($why) folded=$folded")
        MiniPlayerRuntime.noteTouch("spread end ($why) folded=$folded")
        if (folded) listKept = false
        NumState.wakeAsList(false)
        LockIslands.setSpread(false, folded)
        // Folded home but the stack left at its pile (a let-go it read as the pile): folded too.
        if (folded) NumState.foldIfPiled("spread folded")
        // The row as it is now: the media card put away again, the small island in its place.
        rowHost.refresh()
        rowHost.schedulePosition()
    }
}

/**
 * ColorOS: how long the landed fold waits before asking the stack to count itself folded again.
 * Asked only once the release spring is at rest, so it never lands mid-bounce.
 */
private const val FOLD_KICK_MS = 150L

/** ColorOS: the same throttle for asking the stack for LIST when the list's spring has landed. */
private const val FOLD_FINISH_MS = 150L

// ---- ColorOS spread (Enhanced origin/main's MiniPlayerRuntime tuning, same values)
/** ColorOS's blur at the capsule end of the rear cards, dp at the 3.5x design density. */
private const val SPREAD_BLUR_PX = 70f
private const val COLOROS_DENSITY = 3.5f
private const val SPREAD_FIRST_SCALE = 0.85f
private const val SPREAD_SCALE_STEP = 0.1f
private const val SPREAD_SCALE_MIN = 0.1f
/** ColorOS 17 StackToCapsule / CapsuleToStack rear-card spring: transition 0.35s, clip 0.45s. */
private const val SPREAD_ROW_RESPONSE = 0.45f
private const val SPREAD_ROW_DAMPING = 0.999f
private const val SPREAD_FADE_FROM = 0.22f
private const val SPREAD_FADE_END = 0.03f
private const val SPREAD_BLUR_FROM = 0.12f
private const val SPREAD_FOLD_BLUR = 0.2f
private const val SPREAD_HANDOFF_FROM = 0f
private const val SPREAD_HANDOFF_RESPONSE = 0.18f
private const val SPREAD_SMALL_BLUR = 0.6f
private const val SPREAD_DRAG_MAX_PX = 200f
private const val SPREAD_NUDGE_BACK_RESPONSE = 0.35f
private const val SPREAD_LIST_DRAG_ACTION_DP = 60f
private const val SPREAD_FOLD_RESPONSE = 0.35f
private const val SPREAD_FOLD_DAMPING = 0.75f
private const val SPREAD_HOME_BELOW = 0.02f
private const val LIST_ROW_MAX_DP = 160f
private const val FOOT_SPAN_DP = 27f
private const val FOOT_NARROW = 0.18f
private const val PILE_SCALE_1 = 0.934f
private const val PILE_SCALE_2 = 0.85f
private const val PILE_HEIGHT_1_DP = 32f
private const val PILE_HEIGHT_2_DP = 12f
