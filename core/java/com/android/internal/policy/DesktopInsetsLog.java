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

import android.app.ActivityThread;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.WindowInsets;
import android.view.WindowManager;

/**
 * Diagnostic logging for the desktop (freeform) window insets.
 *
 * <p>It only reports what the framework and the apps do with the window decoration caption bar; it
 * does not change any behaviour. Enable with {@code adb shell setprop log.tag.DesktopInsets DEBUG}.
 *
 * <p>The lines it prints are meant to be collected per app, in order to classify how each app
 * reserves the space above its content:
 *
 * <ul>
 *   <li>{@code vri}: the insets the window is given, before and after the app can read them,
 *       together with the window type and flags;</li>
 *   <li>{@code decor}: the insets the decor view consumes and the margins it applies, plus the
 *       window's fit-system-windows state and a bounded summary of the top of the view tree - this
 *       shows whether the app reserves the space itself, and with margins, padding or a fixed
 *       height;</li>
 *   <li>{@code dimen}: a lookup of the {@code status_bar_height} resources, which shows which apps
 *       ask the framework for that height instead of using the insets.</li>
 * </ul>
 */
public final class DesktopInsetsLog {

    /** Log tag, enable with {@code adb shell setprop log.tag.DesktopInsets DEBUG}. */
    public static final String TAG = "DesktopInsets";

    /** How deep the view tree summary goes. */
    private static final int TREE_MAX_DEPTH = 4;

    /** How many children per level the view tree summary prints. */
    private static final int TREE_MAX_CHILDREN = 3;

    private static final int MAX_DIMEN_LOGS = 24;

    private static int sDimenLogCount;
    private static final java.util.Set<String> sDimenLogged = new java.util.HashSet<>();

    private DesktopInsetsLog() {
    }

    /** Whether the diagnostic logging is enabled. */
    public static boolean isEnabled() {
        return Log.isLoggable(TAG, Log.DEBUG);
    }

    /** Prints {@code msg} when the diagnostic logging is enabled. */
    public static void d(String msg) {
        if (isEnabled()) {
            Log.d(TAG, msg);
        }
    }

    /** Names the inset types of {@code types}, for the log lines. */
    public static String types(int types) {
        if (types == 0) {
            return "none";
        }
        final StringBuilder sb = new StringBuilder();
        if ((types & WindowInsets.Type.statusBars()) != 0) {
            sb.append("statusBars ");
        }
        if ((types & WindowInsets.Type.navigationBars()) != 0) {
            sb.append("navigationBars ");
        }
        if ((types & WindowInsets.Type.captionBar()) != 0) {
            sb.append("captionBar ");
        }
        if ((types & WindowInsets.Type.ime()) != 0) {
            sb.append("ime ");
        }
        if ((types & WindowInsets.Type.displayCutout()) != 0) {
            sb.append("displayCutout ");
        }
        if ((types & WindowInsets.Type.systemGestures()) != 0) {
            sb.append("systemGestures ");
        }
        if ((types & WindowInsets.Type.mandatorySystemGestures()) != 0) {
            sb.append("mandatorySystemGestures ");
        }
        if ((types & WindowInsets.Type.tappableElement()) != 0) {
            sb.append("tappableElement ");
        }
        return sb.toString().trim();
    }

    /** Names the window flags that matter for the insets of a desktop window. */
    public static String windowFlags(int flags) {
        final StringBuilder sb = new StringBuilder();
        if ((flags & WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN) != 0) {
            sb.append("LAYOUT_IN_SCREEN ");
        }
        if ((flags & WindowManager.LayoutParams.FLAG_LAYOUT_INSET_DECOR) != 0) {
            sb.append("LAYOUT_INSET_DECOR ");
        }
        if ((flags & WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS) != 0) {
            sb.append("LAYOUT_NO_LIMITS ");
        }
        if ((flags & WindowManager.LayoutParams.FLAG_FULLSCREEN) != 0) {
            sb.append("FULLSCREEN ");
        }
        if ((flags & WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS) != 0) {
            sb.append("DRAWS_SYSTEM_BAR_BACKGROUNDS ");
        }
        if ((flags & WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS) != 0) {
            sb.append("TRANSLUCENT_STATUS ");
        }
        return sb.length() == 0 ? "none" : sb.toString().trim();
    }

    /**
     * Reports a call that changes how the app deals with the window insets, which is how an app
     * opts into laying its content out underneath the status bar or underneath the caption bar.
     */
    public static void logApi(String call, View view) {
        if (!isEnabled()) {
            return;
        }
        final StringBuilder sb = new StringBuilder(160);
        sb.append("api: ").append(call)
                .append(" process=").append(ActivityThread.currentProcessName());
        if (view != null) {
            sb.append(" view=").append(view.getClass().getName());
        }
        Log.d(TAG, sb.toString());
    }

    /** Names the private window flags that take part in the inset decision. */
    public static String privateFlags(int flags) {
        final StringBuilder sb = new StringBuilder();
        if ((flags & WindowManager.LayoutParams.PRIVATE_FLAG_FIT_INSETS_CONTROLLED) != 0) {
            sb.append("FIT_INSETS_CONTROLLED ");
        }
        if ((flags & WindowManager.LayoutParams.PRIVATE_FLAG_EDGE_TO_EDGE_ENFORCED) != 0) {
            sb.append("EDGE_TO_EDGE_ENFORCED ");
        }

        return sb.length() == 0 ? "none" : sb.toString().trim();
    }

    /** Reports the insets the view root hands to the window, and what the app can read. */
    public static void logWindowInsets(String tag, int windowType, int windowFlags,
            int privateFlagsValue, int cutoutMode, int sysUiVisibility,
            WindowInsets published, WindowInsets visible) {
        if (!isEnabled()) {
            return;
        }
        final StringBuilder sb = new StringBuilder(256);
        sb.append(tag).append(" vri: type=").append(windowType)
                .append(" flags=[").append(windowFlags(windowFlags)).append(']')
                .append(" privateFlags=[").append(privateFlags(privateFlagsValue)).append(']')
                .append(" cutoutMode=").append(cutoutMode)
                .append(" sysUiVis=0x").append(Integer.toHexString(sysUiVisibility));
        if (published != null) {
            sb.append(" caption=").append(published.getInsets(WindowInsets.Type.captionBar()))
                    .append('/').append(
                            published.getInsetsIgnoringVisibility(WindowInsets.Type.captionBar()))
                    .append(" statusBars=").append(published.getInsets(
                            WindowInsets.Type.statusBars()))
                    .append('/').append(published.getInsetsIgnoringVisibility(
                            WindowInsets.Type.statusBars()))
                    .append(" navBars=").append(published.getInsets(
                            WindowInsets.Type.navigationBars()))
                    .append(" stable=").append(published.getStableInsets())
                    .append(" forceConsuming=[").append(types(
                            published.getForceConsumingTypes())).append(']')
                    .append(" forceOpaqueCaption=")
                    .append(published.isForceConsumingOpaqueCaptionBar());
        }
        if (visible != null) {
            sb.append(" | appSees: caption=")
                    .append(visible.getInsets(WindowInsets.Type.captionBar()))
                    .append('/').append(
                            visible.getInsetsIgnoringVisibility(WindowInsets.Type.captionBar()))
                    .append(" statusBars=").append(visible.getInsets(
                            WindowInsets.Type.statusBars()))
                    .append('/').append(visible.getInsetsIgnoringVisibility(
                            WindowInsets.Type.statusBars()))
                    .append(" systemBars=").append(visible.getInsets(
                            WindowInsets.Type.systemBars()))
                    .append(" stable=").append(visible.getStableInsets())
                    .append(" systemWindowInsets=").append(visible.getSystemWindowInsets());
        }
        Log.d(TAG, sb.toString());
    }

    /** Reports the insets the decor view consumes and the margins it applies. */
    public static void logDecorConsumption(CharSequence title, int windowFlags,
            boolean decorFitsSystemWindows, boolean fullscreen, int sysUiVisibility,
            int consumingTypes, Insets consumedInsets, WindowInsets insets,
            View contentRoot, int lastTopInset) {
        if (!isEnabled()) {
            return;
        }
        final StringBuilder sb = new StringBuilder(512);
        sb.append(title).append(" decor: decorFits=").append(decorFitsSystemWindows)
                .append(" fullscreen=").append(fullscreen)
                .append(" sysUiVis=0x").append(Integer.toHexString(sysUiVisibility))
                .append(" flags=[").append(windowFlags(windowFlags)).append(']')
                .append(" consuming=[").append(types(consumingTypes)).append(']')
                .append(" consumed=").append(consumedInsets)
                .append(" lastTopInset=").append(lastTopInset);
        if (insets != null) {
            sb.append(" captionInset=").append(insets.getInsets(WindowInsets.Type.captionBar()))
                    .append('/').append(
                            insets.getInsetsIgnoringVisibility(WindowInsets.Type.captionBar()))
                    .append(" statusBarInset=").append(insets.getInsets(
                            WindowInsets.Type.statusBars()));
        }
        if (contentRoot != null) {
            sb.append(" contentRoot=").append(describeView(contentRoot));
        }
        Log.d(TAG, sb.toString());
        if (contentRoot != null) {
            Log.d(TAG, title + " tree:\n" + dumpTop(contentRoot, TREE_MAX_DEPTH));
        }
    }

    /** Reports a lookup of the status bar height resources. */
    public static void logDimenLookup(int resId, Configuration config, int type, int data) {
        if (!isEnabled() || sDimenLogCount >= MAX_DIMEN_LOGS) {
            return;
        }
        final String key = ActivityThread.currentProcessName() + "/" + resId + "/" + type + "/"
                + data;
        if (!sDimenLogged.add(key)) {
            return;
        }
        sDimenLogCount++;
        final StringBuilder sb = new StringBuilder(192);
        sb.append("dimen: process=").append(ActivityThread.currentProcessName())
                .append(" id=0x").append(Integer.toHexString(resId))
                .append(" type=").append(type)
                .append(" data=").append(data);
        if (config != null) {
            sb.append(" mode=")
                    .append(config.windowConfiguration.getWindowingMode())
                    .append(" bounds=").append(config.windowConfiguration.getBounds())
                    .append(" densityDpi=").append(config.densityDpi);
        }
        Log.d(TAG, sb.toString());
    }

    /**
     * Returns a bounded, one line per view summary of the top of {@code root}, so that it can be
     * told whether an app reserves the space above its content with a margin, a padding or a fixed
     * height.
     */
    public static String dumpTop(View root, int maxDepth) {
        final StringBuilder sb = new StringBuilder(512);
        appendView(sb, root, 0, false, maxDepth);
        return sb.toString();
    }

    private static void appendView(StringBuilder sb, View view, int depth, boolean lastChild,
            int maxDepth) {
        if (view == null) {
            return;
        }
        if (depth > 0) {
            sb.append('\n');
            for (int i = 0; i < depth; i++) {
                sb.append("  ");
            }
        }
        sb.append(describeView(view));
        if (view.getVisibility() != View.VISIBLE) {
            sb.append(" GONE");
        }
        if (depth >= maxDepth || !(view instanceof ViewGroup)) {
            return;
        }
        final ViewGroup group = (ViewGroup) view;
        final int childCount = Math.min(group.getChildCount(), TREE_MAX_CHILDREN);
        for (int i = 0; i < childCount; i++) {
            appendView(sb, group.getChildAt(i), depth + 1, i == childCount - 1, maxDepth);
        }
        if (group.getChildCount() > TREE_MAX_CHILDREN) {
            sb.append('\n');
            for (int i = 0; i <= depth; i++) {
                sb.append("  ");
            }
            sb.append("... ").append(group.getChildCount() - TREE_MAX_CHILDREN).append(" more");
        }
    }

    private static String describeView(View view) {
        final StringBuilder sb = new StringBuilder(96);
        sb.append(view.getClass().getSimpleName())
                .append('[').append(view.getTop()).append("..").append(view.getBottom())
                .append(" fits=").append(view.getFitsSystemWindows())
                .append(" pad=").append(view.getPaddingTop()).append('/')
                .append(view.getPaddingBottom());
        final ViewGroup.LayoutParams lp = view.getLayoutParams();
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            final ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
            sb.append(" marg=").append(mlp.topMargin).append('/').append(mlp.bottomMargin);
        }
        if (lp != null) {
            sb.append(" lp=").append(lp.width).append('x').append(lp.height);
        }
        sb.append(']');
        return sb.toString();
    }


    /** True when the given view is the direct child of a view root. */
    public static boolean isRootedInViewRoot(View view) {
        final ViewParent parent = view.getParent();
        return parent != null && parent.getClass().getName().startsWith("android.view.ViewRootImpl");
    }
}
