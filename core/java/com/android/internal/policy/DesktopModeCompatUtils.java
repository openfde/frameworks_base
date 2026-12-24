/*
 * Copyright (C) 2025 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.internal.policy;

import static android.app.WindowConfiguration.WINDOWING_MODE_FREEFORM;
import static android.content.pm.ActivityInfo.INSETS_DECOUPLED_CONFIGURATION_ENFORCED;
import static android.content.res.Configuration.ORIENTATION_LANDSCAPE;
import static android.content.res.Configuration.ORIENTATION_PORTRAIT;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.app.ActivityThread;
import android.app.Application;
import android.app.WindowConfiguration;
import android.app.compat.CompatChanges;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Rect;
import android.os.Process;
import android.os.SystemProperties;
import android.util.Log;
import android.util.Slog;
import android.view.Gravity;
import android.window.DesktopModeFlags;

import com.android.internal.R;

import java.util.ArrayList;

/**
 * Utility functions for app compat in desktop windowing used by both window manager and System UI.
 * @hide
 */
public final class DesktopModeCompatUtils {

    /**
     * Unified diagnostic log tag for desktop caption/status-bar inset tracing.
     *
     * <pre>
     * adb shell setprop log.tag.DesktopInsets DEBUG
     * adb logcat -s DesktopInsets
     * </pre>
     *
     * <p>Emits structured, deduplicated lines: {@code [SWITCH]}, {@code [VRI]}, {@code [DECOR]},
     * {@code [METRICS]}, {@code [SBH]}, and {@code [LAYOUT]}.
     */
    public static final String TAG_DESKTOP_INSETS = "DesktopInsets";

    /**
     * Debug aid: logs every lookup of the status bar height resources, to tell which apps read
     * them at runtime (covered by the zeroing below) from the ones that get the value through
     * another path (XML references, values cached at process start, ...).
     *
     * <pre>
     * adb shell setprop log.tag.ZeroSbh DEBUG
     * adb logcat -s ZeroSbh
     * </pre>
     */
    private static final String TAG_STATUS_BAR_HEIGHT = "ZeroSbh";
    /** Debug aid: prints the desktop inset switch values once per process. */
    private static final String TAG_SWITCHES = "DesktopInsetSwitch";
    private static boolean sLoggedSwitches;

    /** Keeps a chatty app from flooding logcat with lookups. */
    private static final int MAX_STATUS_BAR_HEIGHT_LOOKUP_LOGS = 40;
    /** Upper bound of distinct (resource, windowing mode, result) combinations being logged. */
    private static final int MAX_LOOKUP_SIGNATURES = 40;
    private static int sStatusBarHeightLookupLogCount;
    /** Already logged combinations, so each one is reported once instead of the first N lookups. */
    private static final ArrayList<String> sLoggedLookupSignatures = new ArrayList<>();
    /** Already logged WindowMetrics inset summaries, to avoid logcat spam. */
    private static final ArrayList<String> sLoggedMetricsSignatures = new ArrayList<>();
    /** Guards internal framework reads of {@code status_bar_height} from logging as app reads. */
    private static final ThreadLocal<Boolean> sSuppressSbhLog = new ThreadLocal<>();

    /**
     * Whether the caption insets should be excluded from configuration for system to handle.
     * The caller should ensure the activity is in or entering desktop view.
     *
     * <p> The treatment is enabled when one of the following is true:
     * <li> The per-app override
     * {@link ActivityInfo#OVERRIDE_EXCLUDE_CAPTION_INSETS_FROM_APP_BOUNDS} is enabled and
     * app has not opted out.
     * <li> The task is not resizable and the top activity has configuration coupled with insets.
     */
    public static boolean shouldExcludeCaptionFromAppBounds(@NonNull ActivityInfo info,
            boolean isResizeable, boolean optOutEdgeToEdge,
            boolean isExcludeCaptionInsetsOverrideEnabled) {
        if (isExcludeCaptionInsetsOverrideEnabled) {
            return true;
        }

        if (isConfigurationDecoupled(info, optOutEdgeToEdge)) {
            return false;
        }

        return !isResizeable;
    }

    /**
     * Applies a vertical and horizontal gravity on the inOutBounds in relation to the stableBounds.
     */
    public static void applyLayoutGravity(int verticalGravity, int horizontalGravity,
            @NonNull Rect inOutBounds, @NonNull Rect stableBounds) {
        final int width = inOutBounds.width();
        final int height = inOutBounds.height();

        final float fractionOfHorizontalOffset = switch (horizontalGravity) {
            case Gravity.LEFT -> 0f;
            case Gravity.RIGHT -> 1f;
            default -> 0.5f;
        };

        final float fractionOfVerticalOffset = switch (verticalGravity) {
            case Gravity.TOP -> 0f;
            case Gravity.BOTTOM -> 1f;
            default -> 0.5f;
        };

        inOutBounds.offsetTo(stableBounds.left, stableBounds.top);
        final int xOffset = (int) (fractionOfHorizontalOffset * (stableBounds.width() - width));
        final int yOffset = (int) (fractionOfVerticalOffset * (stableBounds.height() - height));
        inOutBounds.offset(xOffset, yOffset);
    }

    /**
     * Returns the orientation of the given {@code rect}.
     */
    public static @Configuration.Orientation int computeConfigOrientation(@NonNull Rect rect) {
        return rect.height() >= rect.width()
                ? ORIENTATION_PORTRAIT : ORIENTATION_LANDSCAPE;
    }

    /**
     * Switches for the desktop inset compatibility fixes.
     *
     * <p>They are read once per process, so a change requires the affected app to be restarted
     * (for the framework process itself, a reboot). This keeps the hot paths - window insets
     * dispatching and resource lookups - free of property reads:
     *
     * <pre>
     * adb shell setprop persist.wm.debug.desktop_caption_inset_target false
     * adb shell setprop persist.wm.debug.desktop_caption_inset_listener false
     * adb shell setprop persist.wm.debug.desktop_zero_status_bar_height false
     * adb shell setprop persist.wm.debug.desktop_caption_inset_framework_only false
     * </pre>
     */

    /** Apply the consumed insets to the view that actually hosts the content root. */
    public static final String PROP_CAPTION_INSET_TARGET =
            "persist.wm.debug.desktop_caption_inset_target";

    /** Keep the caption consumption working when the app sets a decor insets listener. */
    public static final String PROP_CAPTION_INSET_LISTENER =
            "persist.wm.debug.desktop_caption_inset_listener";

    /** Report a zero status bar height to apps in freeform windows. */
    public static final String PROP_ZERO_STATUS_BAR_HEIGHT =
            "persist.wm.debug.desktop_zero_status_bar_height";

    /**
     * Value, in px, that the status bar height resources resolve to in freeform windows when
     * {@link #PROP_ZERO_STATUS_BAR_HEIGHT} is enabled.
     *
     * <p>1px by default: the placeholder that apps written for the phone full screen model reserve
     * inside their own content is effectively gone, but a handful of apps treat a height of exactly
     * 0 as "there is no status bar at all" and switch to a completely different layout, so the
     * height is not reported as 0. Apps that need the plain zero can set the property to 0.
     */
    public static final String PROP_STATUS_BAR_HEIGHT_REPLACEMENT =
            "persist.wm.debug.desktop_status_bar_height_replacement";

    /** Default value of {@link #PROP_STATUS_BAR_HEIGHT_REPLACEMENT}. */
    private static final int DEFAULT_STATUS_BAR_HEIGHT_REPLACEMENT = 1;

    /**
     * Also replace the status bar height when the window configuration is not a desktop (freeform)
     * one, which is enabled by default.
     *
     * <p>An app can read the status bar height before its own window exists - while its process
     * starts during boot, or when the desktop restores the previous session - and cache the value.
     * At that point its configuration is still the display configuration, so the window based
     * checks below cannot be used and the app would keep the real status bar height, which then
     * shows up as a gap between the window decoration caption bar and the app's own header once the
     * window appears.
     *
     * <p>The replacement is skipped for windows that stay at the top of the display while being in
     * the desktop windowing mode, e.g. the desktop itself. Windows that are genuinely fullscreen
     * can be excluded by turning this off.
     */
    public static final String PROP_STATUS_BAR_HEIGHT_UNCONDITIONAL =
            "persist.wm.debug.desktop_status_bar_height_unconditional";

    /** Report the caption bar inset to the framework only, not to apps. */
    public static final String PROP_CAPTION_INSET_FRAMEWORK_ONLY =
            "persist.wm.debug.desktop_caption_inset_framework_only";

    /**
     * Split the desktop caption bar height into a top remainder consumed by the framework
     * ({@code max(0, captionTop - statusBarHeight)}) and a bottom status-bar portion
     * ({@code min(statusBarHeight, captionTop)}) reported to immersive apps via real
     * {@code status_bar_height} resources and {@code WindowInsets.Type.statusBars()}.
     *
     * <p>Non-immersive windows and windows that hide the status bar still receive the full caption
     * height margin from the framework. Enabled by default; set to {@code false} to fall back to
     * the previous full-caption + 1px status_bar_height model for A/B testing.
     */
    public static final String PROP_CAPTION_INSET_SPLIT =
            "persist.wm.debug.desktop_caption_inset_split";

    /**
     * Phase 2 auto-push safeguard for the split-caption model: when an immersive window still
     * places real header content (non-empty text or clickable leaf icons) deep inside the caption
     * band after layout settles, automatically promote that window to consume the full caption
     * height so the header is pushed below the caption bar.
     */
    public static final String PROP_CAPTION_INSET_AUTO_PUSH =
            "persist.wm.debug.desktop_caption_inset_auto_push";

    // The switches are read on every use instead of being cached in a static field: framework
    // classes like this one can be initialized before an app process even starts, in which case a
    // cached value would be baked in for the lifetime of the system. All call sites are low
    // frequency (an insets dispatch, a window metrics request, or a lookup of one of the status
    // bar height resources), so the property read is cheap.

    /** Whether unified {@link #TAG_DESKTOP_INSETS} debug logging is enabled. */
    public static boolean isDesktopInsetsLogEnabled() {
        return Log.isLoggable(TAG_DESKTOP_INSETS, Log.DEBUG);
    }

    /**
     * Whether the Phase 1 split-caption model is enabled for this app process.
     *
     * <p>Automatically disabled when WMS already excludes the desktop caption bar from the app's
     * bounds ({@link ActivityInfo#OVERRIDE_EXCLUDE_CAPTION_INSETS_FROM_APP_BOUNDS}), because the
     * window starts below the caption bar and {@code status_bar_height} must fall back to the
     * replacement value to avoid a top gap.
     */
    public static boolean isCaptionInsetSplitEnabled() {
        final boolean appProcess = Process.myUid() >= Process.FIRST_APPLICATION_UID;
        if (appProcess) {
            logSwitches();
        }
        return appProcess
                && SystemProperties.getBoolean(PROP_CAPTION_INSET_SPLIT, true)
                && !CompatChanges.isChangeEnabled(
                        ActivityInfo.OVERRIDE_EXCLUDE_CAPTION_INSETS_FROM_APP_BOUNDS);
    }

    /**
     * Whether Phase 2 header-intrusion detection and auto-push is enabled for this app process.
     */
    public static boolean isCaptionInsetAutoPushEnabled() {
        return Process.myUid() >= Process.FIRST_APPLICATION_UID
                && SystemProperties.getBoolean(PROP_CAPTION_INSET_AUTO_PUSH, true);
    }

    /**
     * Reads the real {@code status_bar_height} dimension in pixels without triggering app-lookup
     * logging or legacy zero/1px replacement.
     */
    public static int getRealStatusBarHeight(@Nullable Resources resources) {
        if (resources == null) {
            return 0;
        }
        final Boolean prev = sSuppressSbhLog.get();
        sSuppressSbhLog.set(Boolean.TRUE);
        try {
            return resources.getDimensionPixelSize(R.dimen.status_bar_height);
        } catch (Resources.NotFoundException e) {
            return 0;
        } finally {
            if (prev == null) {
                sSuppressSbhLog.remove();
            } else {
                sSuppressSbhLog.set(prev);
            }
        }
    }

    /**
     * Whether the consumed insets should be applied to the outermost view hosting the content root
     * instead of the content root itself. Needed for apps that re-parent the content root into a
     * container which ignores {@link android.view.ViewGroup.MarginLayoutParams} on layout.
     */
    public static boolean isCaptionInsetTargetEnabled() {
        return SystemProperties.getBoolean(PROP_CAPTION_INSET_TARGET, true);
    }

    /**
     * Whether the caption bar inset should still be consumed when the app installed an
     * {@code OnApplyWindowInsetsListener} on its decor view, which would otherwise bypass
     * {@code DecorView#onApplyWindowInsets} completely.
     */
    public static boolean isCaptionInsetListenerEnabled() {
        return SystemProperties.getBoolean(PROP_CAPTION_INSET_LISTENER, true);
    }

    /**
     * Whether the caption bar inset of a desktop window is for the framework only: the framework
     * turns it into padding of the window content, so apps get an empty caption inset and cannot
     * reserve the same space a second time.
     */
    public static boolean isCaptionInsetFrameworkOnly() {
        final boolean appProcess = Process.myUid() >= Process.FIRST_APPLICATION_UID;
        if (appProcess) {
            logSwitches();
        }
        return appProcess
                && SystemProperties.getBoolean(PROP_CAPTION_INSET_FRAMEWORK_ONLY, true);
    }

    /**
     * Logs the desktop inset switches once per process, to tell whether an app process really sees
     * the property values the device was configured with.
     */
    private static void logSwitches() {
        final boolean logLegacy = Log.isLoggable(TAG_SWITCHES, Log.DEBUG);
        final boolean logUnified = isDesktopInsetsLogEnabled();
        if (sLoggedSwitches || (!logLegacy && !logUnified)) {
            return;
        }
        sLoggedSwitches = true;
        final Application app = ActivityThread.currentApplication();
        final int targetSdk = (app != null && app.getApplicationInfo() != null)
                ? app.getApplicationInfo().targetSdkVersion : -1;
        final boolean splitProp = SystemProperties.getBoolean(PROP_CAPTION_INSET_SPLIT, true);
        final boolean exclCap = CompatChanges.isChangeEnabled(
                ActivityInfo.OVERRIDE_EXCLUDE_CAPTION_INSETS_FROM_APP_BOUNDS);
        final String msg = "[SWITCH] proc=" + ActivityThread.currentProcessName()
                + " uid=" + Process.myUid()
                + " targetSdk=" + targetSdk
                + " split=" + (splitProp && !exclCap)
                + " exclCap=" + exclCap
                + " autoPush=" + SystemProperties.getBoolean(PROP_CAPTION_INSET_AUTO_PUSH, true)
                + " target=" + isCaptionInsetTargetEnabled()
                + " listener=" + isCaptionInsetListenerEnabled()
                + " fwOnly=" + SystemProperties.getBoolean(PROP_CAPTION_INSET_FRAMEWORK_ONLY, true)
                + " zeroSbh=" + SystemProperties.getBoolean(PROP_ZERO_STATUS_BAR_HEIGHT, true)
                + " sbhRepl=" + getStatusBarHeightReplacement()
                + " sbhUncond=" + SystemProperties.getBoolean(
                        PROP_STATUS_BAR_HEIGHT_UNCONDITIONAL, true);
        if (logLegacy) {
            Slog.d(TAG_SWITCHES, msg);
        }
        if (logUnified) {
            Slog.d(TAG_DESKTOP_INSETS, msg);
        }
    }

    /**
     * Logs a deduplicated {@code WindowMetricsController} inset adjustment summary under
     * {@link #TAG_DESKTOP_INSETS}.
     */
    public static void logWindowMetricsInsets(@NonNull Rect bounds, int rawCap, int rawSb,
            int rawSbMax, boolean splitEnabled, int effSb, int outCap, int outSb, int outSbMax) {
        if (!isDesktopInsetsLogEnabled()) {
            return;
        }
        final String sig = bounds.toShortString() + "/" + rawCap + "/" + rawSb + "/" + rawSbMax
                + "/" + splitEnabled + "/" + effSb + "/" + outCap + "/" + outSb + "/" + outSbMax;
        synchronized (sLoggedMetricsSignatures) {
            if (sLoggedMetricsSignatures.contains(sig)
                    || sLoggedMetricsSignatures.size() >= MAX_LOOKUP_SIGNATURES) {
                return;
            }
            sLoggedMetricsSignatures.add(sig);
        }
        Slog.d(TAG_DESKTOP_INSETS, "[METRICS] proc=" + ActivityThread.currentProcessName()
                + " bounds=" + bounds.toShortString()
                + " rawCap=" + rawCap
                + " rawSb=" + rawSb + "/" + rawSbMax
                + " split=" + splitEnabled
                + " effSb=" + effSb
                + " -> outCap=" + outCap
                + " outSb=" + outSb + "/" + outSbMax);
    }

    /**
     * Value, in px, that the status bar height resources should resolve to for the given window
     * when the legacy zero/1px model is active ({@link #PROP_CAPTION_INSET_SPLIT} disabled).
     */
    public static int getStatusBarHeightReplacement() {
        return SystemProperties.getInt(PROP_STATUS_BAR_HEIGHT_REPLACEMENT,
                DEFAULT_STATUS_BAR_HEIGHT_REPLACEMENT);
    }

    public static boolean shouldZeroStatusBarHeight(int resId, @NonNull Configuration config) {
        // Cheap id check first: this runs for every resource lookup that resolves a value.
        if (resId != R.dimen.status_bar_height
                && resId != R.dimen.status_bar_height_portrait
                && resId != R.dimen.status_bar_height_landscape
                && resId != R.dimen.status_bar_height_default) {
            return false;
        }
        if (Boolean.TRUE.equals(sSuppressSbhLog.get())) {
            return false;
        }
        final boolean result = shouldZeroStatusBarHeightForConfig(config);
        if (Log.isLoggable(TAG_STATUS_BAR_HEIGHT, Log.DEBUG) || isDesktopInsetsLogEnabled()) {
            logStatusBarHeightLookup(resId, config, result);
        }
        return result;
    }

    private static boolean shouldZeroStatusBarHeightForConfig(@NonNull Configuration config) {
        // Only app processes: system components (SystemUI, WMS) legitimately ask for the real
        // status bar height while laying out a per-window context.
        if (Process.myUid() < Process.FIRST_APPLICATION_UID) {
            return false;
        }
        // In the split-caption model, apps keep the real status_bar_height* resources so the bottom
        // portion of the caption bar behaves like the phone status bar.
        if (isCaptionInsetSplitEnabled()) {
            return false;
        }
        if (!SystemProperties.getBoolean(PROP_ZERO_STATUS_BAR_HEIGHT, true)) {
            return false;
        }
        final WindowConfiguration winConfig = config.windowConfiguration;
        if (winConfig.getWindowingMode() == WINDOWING_MODE_FREEFORM) {
            // Desktop window: only when it does not reach the top of the display, so the real status
            // bar cannot overlap it. Desktop windows are laid out below the status bar, while the
            // desktop itself reports a freeform window at the display bounds and keeps the real
            // value.
            return winConfig.getBounds().top > 0;
        }
        // Not a desktop window: either the app is still starting - it reads the status bar height
        // before its window exists and caches it, with the display configuration - or the window is
        // genuinely fullscreen. Replace the value in both cases unless that is turned off.
        return SystemProperties.getBoolean(PROP_STATUS_BAR_HEIGHT_UNCONDITIONAL, true);
    }

    private static String statusBarHeightResName(int resId) {
        if (resId == R.dimen.status_bar_height) return "status_bar_height";
        if (resId == R.dimen.status_bar_height_portrait) return "status_bar_height_portrait";
        if (resId == R.dimen.status_bar_height_landscape) return "status_bar_height_landscape";
        if (resId == R.dimen.status_bar_height_default) return "status_bar_height_default";
        return "0x" + Integer.toHexString(resId);
    }

    /**
     * Logs a lookup of the status bar height resources, so it can be told apart which apps read
     * them at runtime from the ones that get the value through another path (hardcoded values,
     * XML references, ...).
     */
    private static void logStatusBarHeightLookup(int resId, @NonNull Configuration config,
            boolean result) {
        final WindowConfiguration winConfig = config.windowConfiguration;
        final int windowingMode = winConfig.getWindowingMode();
        final boolean splitEnabled = isCaptionInsetSplitEnabled();
        // Log the first lookup of every distinct (res, windowing mode, split, result) combination.
        final String signature = resId + "/" + windowingMode + "/" + splitEnabled + "/" + result;
        final boolean reachedCap;
        synchronized (sLoggedLookupSignatures) {
            if (sStatusBarHeightLookupLogCount >= MAX_STATUS_BAR_HEIGHT_LOOKUP_LOGS
                    || sLoggedLookupSignatures.contains(signature)
                    || sLoggedLookupSignatures.size() >= MAX_LOOKUP_SIGNATURES) {
                return;
            }
            sLoggedLookupSignatures.add(signature);
            sStatusBarHeightLookupLogCount++;
            reachedCap = sStatusBarHeightLookupLogCount >= MAX_STATUS_BAR_HEIGHT_LOOKUP_LOGS;
        }
        final String msg = "[SBH] proc=" + ActivityThread.currentProcessName()
                + " uid=" + Process.myUid()
                + " res=" + statusBarHeightResName(resId)
                + " mode=" + windowingMode
                + " bounds=" + winConfig.getBounds().toShortString()
                + " split=" + splitEnabled
                + " replaced=" + result
                + " val=" + (result ? (getStatusBarHeightReplacement() + "px") : "real")
                + (reachedCap ? " (no further lookups will be logged)" : "");
        if (Log.isLoggable(TAG_STATUS_BAR_HEIGHT, Log.DEBUG)) {
            Slog.d(TAG_STATUS_BAR_HEIGHT, msg);
        }
        if (isDesktopInsetsLogEnabled()) {
            Slog.d(TAG_DESKTOP_INSETS, msg);
        }
    }

    private static boolean isConfigurationDecoupled(@NonNull ActivityInfo info,
            boolean optOutEdgeToEdge) {
        return info.isChangeEnabled(INSETS_DECOUPLED_CONFIGURATION_ENFORCED) && !optOutEdgeToEdge;
    }
}
