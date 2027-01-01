package com.os4.musiccover.hyperlight;

import android.content.Context;
import android.view.View;

import com.os4.musiccover.BuildConfig;
import com.os4.musiccover.Settings;
import com.os4.musiccover.Xp;

/**
 * The module's link to HyperLight's SFG API (soft glass, read-only ContentProvider v1).
 *
 * <p>HyperLight publishes its current soft-glass state through a ContentProvider that runs in
 * its own {@code :api} process and reads an atomic snapshot file. The reference client keeps an
 * in-memory snapshot refreshed by a ContentObserver; everything here after {@link #start} is
 * plain memory, with no IPC on a drawing path and nothing at all when HyperLight is not
 * installed.
 *
 * <p>When the user's {@link Settings#HYPERLIGHT} switch is on and HyperLight's own soft glass is
 * enabled, this module hands its glass views over to HyperLight: it does NOT push a 42-slot
 * array or mark the views external-managed (that tag would tell HyperLight to stay away). The
 * module only provides the views and their outlines and replays the OEM material calls so
 * HyperLight's own hooks are the single writer of glass parameters. That avoids two glass
 * recipes stacked on the same view, which showed up as a dark-to-bright jump on AOD wake.
 *
 * <p>The clock's glass is deliberately not touched: ClockGlass keeps handing the OEM's own
 * glassData back for the clock glyphs, which is a separate fix.
 */
public final class HyperLightBridge {

    private static final String TAG = "[MCProbe] hyperlight: ";

    private static volatile HyperLightSoftGlassClient sClient;
    private static volatile Runnable sReapply;
    private static boolean sStarted;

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

    /**
     * Whether HyperLight's own hooks should be the sole writer of the module's glass views.
     * Both this module's switch and HyperLight's soft-glass master switch must be on.
     */
    public static boolean active() {
        HyperLightSoftGlassClient client = sClient;
        if (client == null || !Settings.HYPERLIGHT.on()) return false;
        HyperLightSoftGlassClient.Snapshot s = client.getSnapshot();
        return s.available && s.softGlassEnabled;
    }

    /**
     * Tells HyperLight's hooks to leave this view alone, so this module's own glass recipe is
     * the single writer when the link is OFF. The tag is read by HyperLight's hooks at entry
     * (Boolean.TRUE means early-out); clearing it hands the view back to HyperLight.
     */
    public static void markExternalManaged(View view) {
        if (view != null) HyperLightSoftGlassClient.markExternalManaged(view);
    }

    /** Lets HyperLight's hooks write this view's glass again (link ON). */
    public static void clearManaged(View view) {
        if (view != null) view.setTag(HyperLightSoftGlassClient.VIEW_TAG_EXTERNAL_MANAGED, null);
    }
}
