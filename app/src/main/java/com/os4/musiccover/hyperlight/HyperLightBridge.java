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
 * <p>Only the music pill (MiniPlayerRuntime.material) is handed HyperLight's parameters. Those
 * views are ones this module dresses itself; marking them external-managed is what tells
 * HyperLight to leave them alone, so the preset is applied once here instead of being rewritten
 * twice. The clock's glass is deliberately not touched: ClockGlass keeps handing the OEM's own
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
     * who is consuming the API in HyperLight's SFG API page. A missing HyperLight costs nothing:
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

    /** Whether the pill should now wear HyperLight's preset. */
    public static boolean active() {
        HyperLightSoftGlassClient client = sClient;
        if (client == null || !Settings.HYPERLIGHT.on()) return false;
        HyperLightSoftGlassClient.Snapshot s = client.getSnapshot();
        return s.available && s.softGlassEnabled;
    }

    /**
     * The 42-slot array for the lock screen, notification tint, at the given doze amount (0 the
     * keyguard's look, 1 the full AOD's - the same interpolation HyperLight's editor uses).
     * {@code null} when the client never started; the caller checks {@link #active()} first, so
     * a stale snapshot is never applied.
     *
     * <p>{@code isLightBackground} is passed false: the LOCKSCREEN scene does not use the
     * light-wallpaper darkening, and reading HyperOS's private isLightWallPaper field just for
     * that would put an unrelated symbol on the material path (they rename those fields).
     */
    public static float[] tuned(float dozeAmount) {
        HyperLightSoftGlassClient client = sClient;
        if (client == null) return null;
        float[] out = new float[HyperLightSoftGlassClient.GLASS_PARAMS_SIZE];
        client.tuneInto(null, out, HyperLightSoftGlassClient.Scene.LOCKSCREEN,
                HyperLightSoftGlassClient.Tint.NOTIFICATION, dozeAmount, false, true);
        return out;
    }

    /**
     * Marks {@code view} external-managed and hands it the tuned 42 slots. False when the link
     * is off (nothing is touched) or the framework method is not on this build.
     */
    public static boolean applyGlass(View view, float dozeAmount) {
        if (view == null || !active()) return false;
        float[] params = tuned(dozeAmount);
        if (params == null) return false;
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
