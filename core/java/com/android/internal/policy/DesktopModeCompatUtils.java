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
import android.app.WindowConfiguration;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.os.Process;
import android.os.SystemProperties;
import android.view.Gravity;
import android.window.DesktopModeFlags;

import com.android.internal.R;

/**
 * Utility functions for app compat in desktop windowing used by both window manager and System UI.
 * @hide
 */
public final class DesktopModeCompatUtils {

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

    private static boolean isConfigurationDecoupled(@NonNull ActivityInfo info,
            boolean optOutEdgeToEdge) {
        return info.isChangeEnabled(INSETS_DECOUPLED_CONFIGURATION_ENFORCED) && !optOutEdgeToEdge;
    }

    // ---------------------------------------------------------------------------------------------
    // Desktop (freeform) window decoration caption bar.
    //
    // The window decoration draws a caption bar above the app content and publishes it as a
    // force-consuming caption bar inset. Apps must not deal with that inset: they neither drop it nor
    // treat it as the status bar, because the space above their content is the framework's business
    // in a freeform window. The framework therefore reserves the caption bar itself and keeps it out
    // of the insets an app can read, and the status bar height an app can read is neutralized:
    //
    //  - the status_bar_height resources resolve to 1px, which removes the placeholder that apps
    //    written for the phone full screen model reserve in their own content;
    //  - the caption bar is not part of the insets an app can read, so an app that reads
    //    getInsetsIgnoringVisibility() cannot mistake the caption bar for the status bar;
    //  - an app that replaces the decoration inset handling with its own listener still gets the
    //    caption bar reserved, through the decoration handling that runs afterwards;
    //  - an app that re-parents the content root into a container which ignores layout margins still
    //    gets the caption bar reserved, on the view that hosts the content root.
    //
    // 1px rather than 0: some apps treat a zero status bar height as invalid and fall back to a
    // fixed height of their own (Tencent News, QQ, Toutiao), which leaves the gap they were supposed
    // to drop.
    // ---------------------------------------------------------------------------------------------

    /** Applies the consumed insets to the view that hosts the content root. */
    public static final String PROP_CAPTION_INSET_TARGET =
            "persist.wm.debug.desktop_caption_inset_target";

    /** Runs the decoration inset handling when an app listener replaced it. */
    public static final String PROP_CAPTION_INSET_LISTENER =
            "persist.wm.debug.desktop_caption_inset_listener";

    /** Keeps the caption bar inset out of the insets an app can read. */
    public static final String PROP_CAPTION_INSET_FRAMEWORK_ONLY =
            "persist.wm.debug.desktop_caption_inset_framework_only";

    /** Replaces the status_bar_height resources for apps in freeform windows. */
    public static final String PROP_ZERO_STATUS_BAR_HEIGHT =
            "persist.wm.debug.desktop_zero_status_bar_height";

    /** Value, in px, the status_bar_height resources resolve to, see the comment above. */
    public static final String PROP_STATUS_BAR_HEIGHT_REPLACEMENT =
            "persist.wm.debug.desktop_status_bar_height_replacement";

    /** Default value of {@link #PROP_STATUS_BAR_HEIGHT_REPLACEMENT}. */
    private static final int DEFAULT_STATUS_BAR_HEIGHT_REPLACEMENT = 1;

    /** Whether the consumed insets are applied to the view hosting the content root. */
    public static boolean isCaptionInsetTargetEnabled() {
        return SystemProperties.getBoolean(PROP_CAPTION_INSET_TARGET, true);
    }

    /** Whether the decoration handling runs when an app listener replaced it. */
    public static boolean isCaptionInsetListenerEnabled() {
        return SystemProperties.getBoolean(PROP_CAPTION_INSET_LISTENER, true);
    }

    /** Whether the caption bar inset is kept out of the insets an app can read. */
    public static boolean isCaptionInsetFrameworkOnly() {
        return Process.myUid() >= Process.FIRST_APPLICATION_UID
                && SystemProperties.getBoolean(PROP_CAPTION_INSET_FRAMEWORK_ONLY, true);
    }

    /** Value, in px, that the status_bar_height resources resolve to in freeform windows. */
    public static int getStatusBarHeightReplacement() {
        return SystemProperties.getInt(PROP_STATUS_BAR_HEIGHT_REPLACEMENT,
                DEFAULT_STATUS_BAR_HEIGHT_REPLACEMENT);
    }

    /**
     * Whether the given resource is a status bar height that has to be replaced for this window.
     *
     * <p>Replaced when the app runs in a desktop (freeform) window, which is the window type whose
     * content is laid out by the framework below the caption bar.
     */
    public static boolean shouldZeroStatusBarHeight(int resId, @NonNull Configuration config) {
        // Cheap id check first: this runs for every resource lookup that resolves a value.
        if (resId != R.dimen.status_bar_height
                && resId != R.dimen.status_bar_height_portrait
                && resId != R.dimen.status_bar_height_landscape
                && resId != R.dimen.status_bar_height_default) {
            return false;
        }
        // Only app processes: system components ask for the real height while laying out.
        if (Process.myUid() < Process.FIRST_APPLICATION_UID) {
            return false;
        }
        if (!SystemProperties.getBoolean(PROP_ZERO_STATUS_BAR_HEIGHT, true)) {
            return false;
        }
        final WindowConfiguration winConfig = config.windowConfiguration;
        if (winConfig.getWindowingMode() == WINDOWING_MODE_FREEFORM) {
            // Only when the window does not reach the top of the display, so the real status bar
            // cannot overlap it. The desktop itself reports a freeform window at the display bounds
            // and keeps the real value.
            return winConfig.getBounds().top > 0;
        }
        // The app can read the value before its window exists, with the display configuration, and
        // cache it, so replace it there as well.
        return SystemProperties.getBoolean(PROP_ZERO_STATUS_BAR_HEIGHT_UNCONDITIONAL, true);
    }

    /** See {@link #shouldZeroStatusBarHeight(int, Configuration)}: also replace for a starting app. */
    public static final String PROP_ZERO_STATUS_BAR_HEIGHT_UNCONDITIONAL =
            "persist.wm.debug.desktop_zero_status_bar_height_unconditional";
}
