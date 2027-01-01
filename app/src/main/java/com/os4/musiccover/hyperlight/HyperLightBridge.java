package com.os4.musiccover.hyperlight;

import android.content.Context;
import android.view.View;

import com.os4.musiccover.BuildConfig;
import com.os4.musiccover.Settings;
import com.os4.musiccover.Xp;

import java.lang.reflect.Method;

/**
 * The module's link to HyperLight's SFG API (soft glass, read-only ContentProvider v1).
 *
 * <p>HyperLight publishes its current soft-glass preset through a ContentProvider that runs in
 * its own {@code :api} process and reads an atomic snapshot file. The reference client keeps an
 * in-memory snapshot refreshed by a ContentObserver, so everything here after {@link #start} is
 * plain memory: no IPC on a drawing path, and nothing at all when HyperLight is not installed.
 *
 * <p>Only the music pill's glass is handed HyperLight's parameters. HyperLight's own hooks
 * classify views by their call stack, and the module's replayed OEM calls do not match that
 * classifier, so the module must be the single writer for its own glass views: when the link is
 * ON it tunes the 42 slots with HyperLight's snapshot and marks the view external-managed
 * ({@code 0x484C5347}) so HyperLight's hooks early-out instead of stacking a second recipe;
 * when the link is OFF the tag is cleared and the module's own OEM recipe stands.
 *
 * <p>The clock's glass is deliberately not touched: ClockGlass keeps handing the OEM's own
 * glassData back for the clock glyphs, which is a separate fix.
 *
 * <p>Both switches are needed: the user's {@link Settings#HYPERLIGHT} (off by default, like every
 * new feature) and HyperLight's own {@code soft_glass_enabled}.
 */
public final class HyperLightBridge {

    private static final String TAG = "[MCProbe] hyperlight: ";

    private static volatile HyperLightSoftGlassClient sClient;
    private static volatile Runnable sReapply;
    private static boolean sStarted;
    private static volatile Method sSetMiGlass;
    private static volatile boolean sMethodAsked;

    private HyperLightBridge() {
    }

    /**
     * Starts the read-only client once, from boot, with the module's identity so the user can see
     * who is reading the API in HyperLight's SFG API page. A missing HyperLight costs nothing:
     * the call returns null and the snapshot stays unavailable, and a failed start is retried on
     * the next call rather than latching off for the life of the process.
     */
    public static synchronized void start(Context context) {
        if (sStarted) return;
        try {
            Context app = context.getApplicationContext() != null
                    ? context.getApplicationContext() : context;
            HyperLightSoftGlassClient client = new HyperLightSoftGlassClient(app,
                    BuildConfig.APPLICATION_ID, "HyperMusicCover", BuildConfig.VERSION_NAME,
                    snapshot -> {
                        Xp.d(TAG + "snapshot rev=" + snapshot.revision
                                + " softGlass=" + snapshot.softGlassEnabled
                                + " liquid=" + snapshot.liquidGlassEnabled
                                + " unify=" + snapshot.unifyEnabled);
                        runReapply();
                    });
            sClient = client;
            client.start();
            sStarted = true;
            Xp.log(TAG + "SFG API client started (" + BuildConfig.VERSION_NAME + ")");
        } catch (Throwable t) {
            sStarted = false;
            Xp.w(TAG + "SFG API client unavailable: " + t);
        }
    }

    /**
     * Retirement of this generation (hot reload): the observer goes, the client's worker thread
     * ends, and the new generation starts a clean one from boot.
     */
    public static synchronized void stop() {
        HyperLightSoftGlassClient client = sClient;
        sClient = null;
        sStarted = false;
        if (client == null) return;
        try {
            client.stop();
        } catch (Throwable t) {
            Xp.w(TAG + "SFG API client stop failed: " + t);
        }
    }

    /** Who re-dresses the pill when the snapshot or the setting changes. Set by the runtime. */
    public static void setReapplier(Runnable reapplier) {
        sReapply = reapplier;
    }

    /**
     * The {@link Settings#HYPERLIGHT} switch moved: ask for a fresh snapshot (the setting may
     * have been turned on after HyperLight changed) and let the runtime re-dress what is on
     * screen. Main thread, like every settings After.
     */
    public static void onSettingChanged() {
        HyperLightSoftGlassClient client = sClient;
        if (client != null) client.refreshAsync();
        runReapply();
    }

    private static void runReapply() {
        try {
            Runnable r = sReapply;
            if (r != null) r.run();
        } catch (Throwable t) {
            Xp.w(TAG + "re-apply failed: " + t);
        }
    }

    /** Whether the module's glass should now wear HyperLight's preset. */
    public static boolean active() {
        HyperLightSoftGlassClient client = sClient;
        if (client == null || !Settings.HYPERLIGHT.on()) return false;
        HyperLightSoftGlassClient.Snapshot s = client.getSnapshot();
        return s.available && s.softGlassEnabled;
    }

    /**
     * The 42-slot array for the lock screen, notification tint. {@code null} when the client
     * never started; the caller checks {@link #active()} first, so a stale snapshot is never
     * applied.
     *
     * <p>{@code isLightBackground} is passed false: the LOCKSCREEN scene does not use the
     * light-wallpaper darkening, and reading HyperOS's private isLightWallPaper field just for
     * that would put an unrelated symbol on the material path (they rename those fields).
     */
    public static float[] tuned() {
        HyperLightSoftGlassClient client = sClient;
        if (client == null) return null;
        float[] out = new float[HyperLightSoftGlassClient.GLASS_PARAMS_SIZE];
        client.tuneInto(null, out, HyperLightSoftGlassClient.Scene.LOCKSCREEN,
                HyperLightSoftGlassClient.Tint.NOTIFICATION, 0f, false, true);
        return out;
    }

    /**
     * Pushes the tuned array onto {@code view} while marking it external-managed. False when the
     * link is off (nothing is touched) or the framework method is not on this build.
     */
    public static boolean applyGlass(View view, float[] params) {
        if (view == null || params == null || !active()) return false;
        // Resolve the method first: marking the view external-managed without being able to
        // push the array would take it out of HyperLight's hands for nothing.
        Method m = setMiGlass();
        if (m == null) return false;
        HyperLightSoftGlassClient.markExternalManaged(view);
        try {
            m.invoke(view, (Object) params);
            return true;
        } catch (Throwable t) {
            Xp.w(TAG + "setMiGlass on pill failed: " + t);
            return false;
        }
    }

    /** Same as {@link #applyGlass(View, float[])} with the current snapshot's tuned array. */
    public static boolean applyGlass(View view) {
        return applyGlass(view, tuned());
    }

    /**
     * Applies HyperLight's complete glass sequence to {@code view} using the reference client's
     * {@code applySystemGlass}, so when the link is ON this module's own recorded glass recipe is
     * not drawn at all - HyperLight's parameters are the single glass on this view. The view is
     * marked external-managed by applySystemGlass, keeping HyperLight's own hooks from rewriting
     * it a second time.
     */
    public static boolean applyCompleteGlass(View view, int smallRaw, int bigRaw, int bgRaw) {
        if (view == null || !active()) return false;
        HyperLightSoftGlassClient client = sClient;
        if (client == null) return false;
        float[] params = tuned();
        if (params == null) return false;
        int[] ring = client.tuneGlassBlurRadius(smallRaw, bigRaw);
        int bg = client.tuneBackgroundBlurRadius(bgRaw);
        HyperLightSoftGlassClient.applySystemGlass(view, params, ring[0], ring[1], bg);
        try {
            // The tint belongs to the background blend colours, which applySystemGlass does not
            // send (documented as the caller's responsibility).
            int[] blend = client.tuneBlendColors(
                    new int[]{client.getSnapshot().shadeBlendBionicsColor},
                    HyperLightSoftGlassClient.Tint.NOTIFICATION);
            Method m = View.class.getMethod("setMiBackgroundBlendColors", int[].class, float.class);
            m.invoke(view, (Object) blend, 1.0f);
        } catch (Throwable ignored) {
        }
        return true;
    }

    /** The glass blur radii through HyperLight's percentage, unchanged while the link is off. */
    public static int[] tuneGlassBlur(int small, int big) {
        HyperLightSoftGlassClient client = sClient;
        if (client == null || !active()) return new int[]{small, big};
        return client.tuneGlassBlurRadius(small, big);
    }

    /** Hands the view back to HyperLight: it may rewrite the view again from its own hooks. */
    public static void clearManaged(View view) {
        if (view != null) view.setTag(HyperLightSoftGlassClient.VIEW_TAG_EXTERNAL_MANAGED, null);
    }

    /** Marks the view external-managed so HyperLight's hooks early-out on it. */
    public static void markExternalManaged(View view) {
        if (view != null) HyperLightSoftGlassClient.markExternalManaged(view);
    }

    private static Method setMiGlass() {
        Method m = sSetMiGlass;
        if (m != null || sMethodAsked) return m;
        sMethodAsked = true;
        try {
            m = View.class.getMethod("setMiGlass", float[].class);
            sSetMiGlass = m;
        } catch (Throwable t) {
            Xp.w(TAG + "View.setMiGlass not found: " + t);
        }
        return m;
    }
}
