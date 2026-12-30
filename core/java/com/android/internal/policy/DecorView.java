/*
 * Copyright (C) 2015 The Android Open Source Project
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
 * limitations under the License
 */

package com.android.internal.policy;

import static android.app.WindowConfiguration.WINDOWING_MODE_FREEFORM;
import static android.content.res.Configuration.ORIENTATION_PORTRAIT;
import static android.os.Build.VERSION_CODES.M;
import static android.os.Build.VERSION_CODES.N;
import static android.view.InsetsState.clearsCompatInsets;
import static android.view.View.MeasureSpec.AT_MOST;
import static android.view.View.MeasureSpec.EXACTLY;
import static android.view.View.MeasureSpec.getMode;
import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
import static android.view.WindowInsetsController.APPEARANCE_FORCE_LIGHT_NAVIGATION_BARS;
import static android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
import static android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS;
import static android.view.WindowInsetsController.APPEARANCE_TRANSPARENT_CAPTION_BAR_BACKGROUND;
import static android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS;
import static android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN;
import static android.view.WindowManager.LayoutParams.FLAG_LAYOUT_INSET_DECOR;
import static android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
import static android.view.WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION;
import static android.view.WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS;
import static android.view.WindowManager.LayoutParams.TYPE_INPUT_METHOD;
import static android.view.flags.Flags.customizableWindowHeaders;

import static com.android.internal.policy.PhoneWindow.FEATURE_OPTIONS_PANEL;

import com.android.internal.policy.ActionModeController;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ObjectAnimator;
import android.annotation.FlaggedApi;
import android.annotation.NonNull;
import android.annotation.Nullable;
import android.annotation.TestApi;
import android.app.ActivityThread;
import android.app.WindowConfiguration;
import android.app.jank.AppJankStats;
import android.app.jank.JankTracker;
import android.compat.annotation.UnsupportedAppUsage;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RecordingCanvas;
import android.graphics.Rect;
import android.graphics.RenderNode;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Handler;
import android.os.HandlerExecutor;
import android.os.Looper;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.Pair;
import android.util.Slog;
import android.util.TypedValue;
import android.view.ActionMode;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.InputQueue;
import android.view.KeyEvent;
import android.view.KeyboardShortcutGroup;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.PendingInsetsController;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewParent;
import android.view.ViewRootImpl;
import android.view.ViewStub;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowCallbacks;
import android.view.WindowInsets;
import android.view.WindowInsets.Type.InsetsType;
import android.view.WindowInsetsController;
import android.view.WindowInsetsController.Appearance;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.AnimationUtils;
import android.view.animation.Interpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.PopupWindow;
import android.widget.TextView;

import com.android.internal.R;
import com.android.internal.graphics.drawable.BackgroundBlurDrawable;
import com.android.internal.policy.PhoneWindow.PanelFeatureState;
import com.android.internal.policy.PhoneWindow.PhoneWindowMenuCallback;
import com.android.internal.view.FloatingActionMode;
import com.android.internal.view.RootViewSurfaceTaker;
import com.android.internal.view.StandaloneActionMode;
import com.android.internal.view.menu.ContextMenuBuilder;
import com.android.internal.view.menu.MenuHelper;
import com.android.internal.widget.ActionBarContextView;
import com.android.internal.widget.BackgroundFallback;
import com.android.internal.widget.floatingtoolbar.FloatingToolbar;

import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import vendor.openfde.window.V1_1.IOpenfdeWindow;
import android.os.RemoteException;
import java.util.NoSuchElementException;

/** @hide */
public class DecorView extends FrameLayout implements RootViewSurfaceTaker, WindowCallbacks {
    private static final String TAG = "DecorView";

    /**
     * Log tag for the insets/caption consumption decision in {@link #updateColorViews}.
     *
     * <p>Debug aid for windows whose content ends up under the window decoration caption bar:
     * enable with {@code adb shell setprop log.tag.DecorInsets DEBUG} and restart the app, then
     * {@code adb logcat -s DecorInsets}. It prints why the captionBar inset was (not) consumed.
     */
    private static final String TAG_INSETS = "DecorInsets";

    private static final boolean DEBUG_MEASURE = false;

    private static final boolean SWEEP_OPEN_MENU = false;

    // The height of a window which has focus in DIP.
    public static final int DECOR_SHADOW_FOCUSED_HEIGHT_IN_DIP = 20;
    // The height of a window which has not in DIP.
    public static final int DECOR_SHADOW_UNFOCUSED_HEIGHT_IN_DIP = 5;

    private static final int SCRIM_LIGHT = 0xe6ffffff; // 90% white

    private static final int SCRIM_ALPHA = 0xcc000000; // 80% alpha

    public static final ColorViewAttributes STATUS_BAR_COLOR_VIEW_ATTRIBUTES =
            new ColorViewAttributes(FLAG_TRANSLUCENT_STATUS,
                    Gravity.TOP, Gravity.LEFT, Gravity.RIGHT,
                    Window.STATUS_BAR_BACKGROUND_TRANSITION_NAME,
                    com.android.internal.R.id.statusBarBackground,
                    WindowInsets.Type.statusBars());

    public static final ColorViewAttributes NAVIGATION_BAR_COLOR_VIEW_ATTRIBUTES =
            new ColorViewAttributes(FLAG_TRANSLUCENT_NAVIGATION,
                    Gravity.BOTTOM, Gravity.RIGHT, Gravity.LEFT,
                    Window.NAVIGATION_BAR_BACKGROUND_TRANSITION_NAME,
                    com.android.internal.R.id.navigationBarBackground,
                    WindowInsets.Type.navigationBars());

    // This is used to workaround an issue where the PiP shadow can be transparent if the window
    // background is transparent
    private static final ViewOutlineProvider PIP_OUTLINE_PROVIDER = new ViewOutlineProvider() {
        @Override
        public void getOutline(View view, Outline outline) {
            outline.setRect(0, 0, view.getWidth(), view.getHeight());
            outline.setAlpha(1f);
        }
    };

    // Cludge to address b/22668382: Set the shadow size to the maximum so that the layer
    // size calculation takes the shadow size into account. We set the elevation currently
    // to max until the first layout command has been executed.
    private boolean mAllowUpdateElevation = false;

    private boolean mElevationAdjustedForStack = false;

    // Keeps track of the picture-in-picture mode for the view shadow
    private boolean mIsInPictureInPictureMode;

    // Stores the previous outline provider prior to applying PIP_OUTLINE_PROVIDER
    private ViewOutlineProvider mLastOutlineProvider;

    int mDefaultOpacity = PixelFormat.OPAQUE;

    /** The feature ID of the panel, or -1 if this is the application's DecorView */
    private final int mFeatureId;

    private final Rect mDrawingBounds = new Rect();

    private final Rect mBackgroundPadding = new Rect();

    private final Rect mFramePadding = new Rect();

    private final Rect mFrameOffsets = new Rect();

    private boolean mChanging;

    private Drawable mMenuBackground;
    private boolean mWatchingForMenu;
    private int mDownY;

    private final ActionModeController mActionModeController;

    private final ColorViewState mStatusColorViewState =
            new ColorViewState(STATUS_BAR_COLOR_VIEW_ATTRIBUTES);
    private final ColorViewState mNavigationColorViewState =
            new ColorViewState(NAVIGATION_BAR_COLOR_VIEW_ATTRIBUTES);

    private final Interpolator mShowInterpolator;
    private final Interpolator mHideInterpolator;
    private final int mBarEnterExitDuration;
    final boolean mForceWindowDrawsBarBackgrounds;
    private final int mSemiTransparentBarColor;

    private final BackgroundFallback mBackgroundFallback = new BackgroundFallback();

    private int mLastTopInset = 0;
    @UnsupportedAppUsage
    private int mLastBottomInset = 0;
    @UnsupportedAppUsage
    private int mLastRightInset = 0;
    @UnsupportedAppUsage
    private int mLastLeftInset = 0;
    private WindowInsets mLastInsets = null;
    /**
     * Whether {@link #onApplyWindowInsets} ran for the current
     * {@link View#dispatchApplyWindowInsets} call. When an app installs an
     * {@code OnApplyWindowInsetsListener} on the decor view, {@link View#dispatchApplyWindowInsets}
     * invokes the listener instead of {@link #onApplyWindowInsets}, which would silently skip the
     * system bar color handling and the consumption of the window decoration caption bar inset.
     */
    private boolean mOnApplyWindowInsetsDispatched;
    /** Tracks whether {@link #updateColorViews} is running from the listener-bypass fallback. */
    private boolean mListenerBypassedThisDispatch;
    /** Last top margin applied by {@link #updateColorViews} for {@code DesktopInsets} logging. */
    private int mLastAppliedCaptionTopMargin;
    /** Deduplication caches for {@code DesktopInsets} debug logs on this DecorView. */
    private String mLastDesktopDecorLog;
    private String mLastDesktopLayoutLog;
    /** Delay before confirming a stationary header intrusion into the desktop caption band. */
    private static final long PHASE2_CONFIRM_DELAY_MS = 120L;
    /** Whether the last {@link #updateColorViews} was eligible for split-caption mode. */
    private boolean mLastBaseSplitEligible;
    /** Phase 2: promoted to full caption height after detecting header content under the caption. */
    private boolean mPhase2ForceFullCaption;
    /** Split-mode geometry snapshot; resets Phase 2 promotion if caption/split geometry changes. */
    private int mPhase2LastCaptionTop;
    private int mPhase2LastSyntheticSbTop;
    /** Pending stability check for Phase 2 promote/demote transitions. */
    private boolean mPhase2CheckPending;
    private boolean mPhase2PendingPromote;
    private int mPhase2CandidateY = -1;
    private String mPhase2CandidateDesc;
    private final Runnable mPhase2ConfirmRunnable = this::confirmPhase2Transition;
    private boolean mLastHasTopStableInset = false;
    private boolean mLastHasBottomStableInset = false;
    private boolean mLastHasRightStableInset = false;
    private boolean mLastHasLeftStableInset = false;
    private int mLastWindowFlags = 0;
    private @InsetsType int mLastForceConsumingTypes = 0;
    private boolean mLastForceConsumingOpaqueCaptionBar = false;
    private @InsetsType int mLastSuppressScrimTypes = 0;

    private int mRootScrollY = 0;

    @UnsupportedAppUsage
    private PhoneWindow mWindow;

    private IOpenfdeWindow mOpenfdeWindow;

    ViewGroup mContentRoot;

    private Rect mTempRect;

    private boolean mWindowResizeCallbacksAdded = false;
    private Drawable mOriginalBackgroundDrawable;
    private Drawable mLastOriginalBackgroundDrawable;
    private BackgroundBlurDrawable mBackgroundBlurDrawable;
    private BackgroundBlurDrawable mLastBackgroundBlurDrawable;

    /**
     * Temporary holder for a window background when it is set before {@link #mWindow} is
     * initialized. It will be set as the actual background once {@link #setWindow(PhoneWindow)} is
     * called.
     */
    @Nullable
    private Drawable mPendingWindowBackground;

    String mLogTag = TAG;
    private final Rect mFloatingInsets = new Rect();
    private boolean mApplyFloatingVerticalInsets = false;
    private boolean mApplyFloatingHorizontalInsets = false;

    private final Paint mLegacyNavigationBarBackgroundPaint = new Paint();
    private Insets mBackgroundInsets = Insets.NONE;
    private Insets mLastBackgroundInsets = Insets.NONE;
    private boolean mDrawLegacyNavigationBarBackground;
    private boolean mDrawLegacyNavigationBarBackgroundHandled;

    private PendingInsetsController mPendingInsetsController = new PendingInsetsController();

    private int mOriginalBackgroundBlurRadius = 0;
    private int mBackgroundBlurRadius = 0;
    private boolean mCrossWindowBlurEnabled;
    private final ViewTreeObserver.OnPreDrawListener mBackgroundBlurOnPreDrawListener = () -> {
        updateBackgroundBlurCorners();
        return true;
    };
    private Consumer<Boolean> mCrossWindowBlurEnabledListener;

    private final WearGestureInterceptionDetector mWearGestureInterceptionDetector;

    @Nullable
    private AppJankStatsCallback mAppJankStatsCallback;

    DecorView(Context context, int featureId, PhoneWindow window,
            WindowManager.LayoutParams params) {
        super(context);
        mActionModeController = new ActionModeController(this, context, R.id.action_mode_bar_stub);

        mFeatureId = featureId;
        mShowInterpolator = AnimationUtils.loadInterpolator(context,
                android.R.interpolator.linear_out_slow_in);
        mHideInterpolator = AnimationUtils.loadInterpolator(context,
                android.R.interpolator.fast_out_linear_in);

        mBarEnterExitDuration = context.getResources().getInteger(
                R.integer.dock_enter_exit_duration);
        mForceWindowDrawsBarBackgrounds = context.getResources().getBoolean(
                R.bool.config_forceWindowDrawsStatusBarBackground)
                && params.type != TYPE_INPUT_METHOD
                && context.getApplicationInfo().targetSdkVersion >= N;
        mSemiTransparentBarColor = context.getResources().getColor(
                R.color.system_bar_background_semi_transparent, null /* theme */);

        setWindow(window);

        updateLogTag(params);

        mLegacyNavigationBarBackgroundPaint.setColor(Color.BLACK);

        mWearGestureInterceptionDetector =
                WearGestureInterceptionDetector.isEnabled(context)
                        ? new WearGestureInterceptionDetector(context, this)
                        : null;
        try {
            mOpenfdeWindow = IOpenfdeWindow.getService(false /* retry */);
        } catch (NoSuchElementException | RemoteException ignored) {}
    }

    void setBackgroundFallback(@Nullable Drawable fallbackDrawable) {
        mBackgroundFallback.setDrawable(fallbackDrawable);
        setWillNotDraw(getBackground() == null && !mBackgroundFallback.hasFallback());
    }

    @TestApi
    public @Nullable Drawable getBackgroundFallback() {
        return mBackgroundFallback.getDrawable();
    }

    @Nullable View getStatusBarBackgroundView() {
        return mStatusColorViewState.view;
    }

    @Nullable View getNavigationBarBackgroundView() {
        return mNavigationColorViewState.view;
    }

    @Override
    public void onDraw(Canvas c) {
        super.onDraw(c);

        mBackgroundFallback.draw(this, mContentRoot, c, mWindow.mContentParent,
                mStatusColorViewState.view, mNavigationColorViewState.view);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        final int keyCode = event.getKeyCode();
        final int action = event.getAction();
        final boolean isDown = action == KeyEvent.ACTION_DOWN;

        if (isDown && (event.getRepeatCount() == 0)) {
            // First handle chording of panel key: if a panel key is held
            // but not released, try to execute a shortcut in it.
            if ((mWindow.mPanelChordingKey > 0) && (mWindow.mPanelChordingKey != keyCode)) {
                boolean handled = dispatchKeyShortcutEvent(event);
                if (handled) {
                    return true;
                }
            }

            // If a panel is open, perform a shortcut on it without the
            // chorded panel key
            if ((mWindow.mPreparedPanel != null) && mWindow.mPreparedPanel.isOpen) {
                if (mWindow.performPanelShortcut(mWindow.mPreparedPanel, keyCode, event, 0)) {
                    return true;
                }
            }
        }

        if (!mWindow.isDestroyed()) {
            final Window.Callback cb = mWindow.getCallback();
            final boolean handled = cb != null && mFeatureId < 0 ? cb.dispatchKeyEvent(event)
                    : super.dispatchKeyEvent(event);
            if (handled) {
                return true;
            }
        }

        return isDown ? mWindow.onKeyDown(mFeatureId, event.getKeyCode(), event)
                : mWindow.onKeyUp(mFeatureId, event.getKeyCode(), event);
    }

    @Override
    public boolean dispatchKeyShortcutEvent(KeyEvent ev) {
        // If the panel is already prepared, then perform the shortcut using it.
        boolean handled;
        if (mWindow.mPreparedPanel != null) {
            handled = mWindow.performPanelShortcut(mWindow.mPreparedPanel, ev.getKeyCode(), ev,
                    Menu.FLAG_PERFORM_NO_CLOSE);
            if (handled) {
                if (mWindow.mPreparedPanel != null) {
                    mWindow.mPreparedPanel.isHandled = true;
                }
                return true;
            }
        }

        // Shortcut not handled by the panel.  Dispatch to the view hierarchy.
        final Window.Callback cb = mWindow.getCallback();
        handled = cb != null && !mWindow.isDestroyed() && mFeatureId < 0
                ? cb.dispatchKeyShortcutEvent(ev) : super.dispatchKeyShortcutEvent(ev);
        if (handled) {
            return true;
        }

        // If the panel is not prepared, then we may be trying to handle a shortcut key
        // combination such as Control+C.  Temporarily prepare the panel then mark it
        // unprepared again when finished to ensure that the panel will again be prepared
        // the next time it is shown for real.
        PhoneWindow.PanelFeatureState st =
                mWindow.getPanelState(Window.FEATURE_OPTIONS_PANEL, false);
        if (st != null && mWindow.mPreparedPanel == null) {
            mWindow.preparePanel(st, ev);
            handled = mWindow.performPanelShortcut(st, ev.getKeyCode(), ev,
                    Menu.FLAG_PERFORM_NO_CLOSE);
            st.isPrepared = false;
            if (handled) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (interceptBackProgress(ev)) {
            return true;
        }
        final Window.Callback cb = mWindow.getCallback();
        return cb != null && !mWindow.isDestroyed() && mFeatureId < 0
                ? cb.dispatchTouchEvent(ev) : super.dispatchTouchEvent(ev);
    }

    private boolean interceptBackProgress(MotionEvent ev) {
        final ViewRootImpl viewRootImpl = getViewRootImpl();
        if (viewRootImpl == null) {
            return false;
        }
        viewRootImpl.getOnBackInvokedDispatcher().onMotionEvent(ev);
        // Intercept touch if back gesture is in progress.
        if (!viewRootImpl.getOnBackInvokedDispatcher().isBackGestureInProgress()) {
            return false;
        }
        // Intercept touch if back gesture is in progress.
        if (!viewRootImpl.getOnBackInvokedDispatcher().isInterceptedMotionEvent()) {
            viewRootImpl.getOnBackInvokedDispatcher().setMotionEventIntercepted();
            ev.setAction(MotionEvent.ACTION_CANCEL);
            // Return false to deliver the first CANCEL.
            return false;
        }
        return true;
    }

    @Override
    public boolean dispatchTrackballEvent(MotionEvent ev) {
        final Window.Callback cb = mWindow.getCallback();
        return cb != null && !mWindow.isDestroyed() && mFeatureId < 0
                ? cb.dispatchTrackballEvent(ev) : super.dispatchTrackballEvent(ev);
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent ev) {
        final Window.Callback cb = mWindow.getCallback();
        return cb != null && !mWindow.isDestroyed() && mFeatureId < 0
                ? cb.dispatchGenericMotionEvent(ev) : super.dispatchGenericMotionEvent(ev);
    }

    public boolean superDispatchKeyEvent(KeyEvent event) {
        if (mActionModeController.dispatchKeyEvent(event)) {
            return true;
        }

        if (super.dispatchKeyEvent(event)) {
            return true;
        }

        return (getViewRootImpl() != null) && getViewRootImpl().dispatchUnhandledKeyEvent(event);
    }

    public boolean superDispatchKeyShortcutEvent(KeyEvent event) {
        return super.dispatchKeyShortcutEvent(event);
    }

    public boolean superDispatchTouchEvent(MotionEvent event) {
        return super.dispatchTouchEvent(event);
    }

    public boolean superDispatchTrackballEvent(MotionEvent event) {
        return super.dispatchTrackballEvent(event);
    }

    public boolean superDispatchGenericMotionEvent(MotionEvent event) {
        return super.dispatchGenericMotionEvent(event);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        return onInterceptTouchEvent(event);
    }

    private boolean isOutOfInnerBounds(int x, int y) {
        return x < 0 || y < 0 || x > getWidth() || y > getHeight();
    }

    private boolean isOutOfBounds(int x, int y) {
        return x < -5 || y < -5 || x > (getWidth() + 5)
                || y > (getHeight() + 5);
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent event) {
        int action = event.getAction();
        if (mFeatureId >= 0) {
            if (action == MotionEvent.ACTION_DOWN) {
                int x = (int)event.getX();
                int y = (int)event.getY();
                if (isOutOfBounds(x, y)) {
                    mWindow.closePanel(mFeatureId);
                    return true;
                }
            }
        }

        ViewRootImpl viewRootImpl = getViewRootImpl();
        if (viewRootImpl != null && mWearGestureInterceptionDetector != null) {
            boolean wasIntercepting = mWearGestureInterceptionDetector.isIntercepting();
            boolean intercepting = mWearGestureInterceptionDetector
                    .onInterceptTouchEvent(event);
            if (wasIntercepting != intercepting) {
                viewRootImpl.updateDecorViewGestureInterception(intercepting);
            }
            if (intercepting) {
                return true;
            }
        }

        if (!SWEEP_OPEN_MENU) {
            return false;
        }

        if (mFeatureId >= 0) {
            if (action == MotionEvent.ACTION_DOWN) {
                Log.i(mLogTag, "Watchiing!");
                mWatchingForMenu = true;
                mDownY = (int) event.getY();
                return false;
            }

            if (!mWatchingForMenu) {
                return false;
            }

            int y = (int)event.getY();
            if (action == MotionEvent.ACTION_MOVE) {
                if (y > (mDownY+30)) {
                    Log.i(mLogTag, "Closing!");
                    mWindow.closePanel(mFeatureId);
                    mWatchingForMenu = false;
                    return true;
                }
            } else if (action == MotionEvent.ACTION_UP) {
                mWatchingForMenu = false;
            }

            return false;
        }

        //Log.i(mLogTag, "Intercept: action=" + action + " y=" + event.getY()
        //        + " (in " + getHeight() + ")");

        if (action == MotionEvent.ACTION_DOWN) {
            int y = (int)event.getY();
            if (y >= (getHeight()-5) && !mWindow.hasChildren()) {
                Log.i(mLogTag, "Watching!");
                mWatchingForMenu = true;
            }
            return false;
        }

        if (!mWatchingForMenu) {
            return false;
        }

        int y = (int)event.getY();
        if (action == MotionEvent.ACTION_MOVE) {
            if (y < (getHeight()-30)) {
                Log.i(mLogTag, "Opening!");
                mWindow.openPanel(Window.FEATURE_OPTIONS_PANEL, new KeyEvent(
                        KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MENU));
                mWatchingForMenu = false;
                return true;
            }
        } else if (action == MotionEvent.ACTION_UP) {
            mWatchingForMenu = false;
        }

        return false;
    }

    @Override
    public void sendAccessibilityEvent(int eventType) {
        if (!AccessibilityManager.getInstance(mContext).isEnabled()) {
            return;
        }

        // if we are showing a feature that should be announced and one child
        // make this child the event source since this is the feature itself
        // otherwise the callback will take over and announce its client
        if ((mFeatureId == Window.FEATURE_OPTIONS_PANEL ||
                mFeatureId == Window.FEATURE_CONTEXT_MENU ||
                mFeatureId == Window.FEATURE_PROGRESS ||
                mFeatureId == Window.FEATURE_INDETERMINATE_PROGRESS)
                && getChildCount() == 1) {
            getChildAt(0).sendAccessibilityEvent(eventType);
        } else {
            super.sendAccessibilityEvent(eventType);
        }
    }

    @Override
    public boolean dispatchPopulateAccessibilityEventInternal(AccessibilityEvent event) {
        final Window.Callback cb = mWindow.getCallback();
        if (cb != null && !mWindow.isDestroyed()) {
            if (cb.dispatchPopulateAccessibilityEvent(event)) {
                return true;
            }
        }
        return super.dispatchPopulateAccessibilityEventInternal(event);
    }

    @Override
    protected boolean setFrame(int l, int t, int r, int b) {
        boolean changed = super.setFrame(l, t, r, b);
        if (changed) {
            final Rect drawingBounds = mDrawingBounds;
            getDrawingRect(drawingBounds);

            Drawable fg = getForeground();
            if (fg != null) {
                final Rect frameOffsets = mFrameOffsets;
                drawingBounds.left += frameOffsets.left;
                drawingBounds.top += frameOffsets.top;
                drawingBounds.right -= frameOffsets.right;
                drawingBounds.bottom -= frameOffsets.bottom;
                fg.setBounds(drawingBounds);
                final Rect framePadding = mFramePadding;
                drawingBounds.left += framePadding.left - frameOffsets.left;
                drawingBounds.top += framePadding.top - frameOffsets.top;
                drawingBounds.right -= framePadding.right - frameOffsets.right;
                drawingBounds.bottom -= framePadding.bottom - frameOffsets.bottom;
            }

            // Need to call super here as we pretend to be having the original background.
            Drawable bg = super.getBackground();
            if (bg != null) {
                bg.setBounds(drawingBounds);
            }

            if (SWEEP_OPEN_MENU) {
                if (mMenuBackground == null && mFeatureId < 0
                        && mWindow.getAttributes().height
                        == WindowManager.LayoutParams.MATCH_PARENT) {
                    mMenuBackground = getContext().getDrawable(
                            R.drawable.menu_background);
                }
                if (mMenuBackground != null) {
                    mMenuBackground.setBounds(drawingBounds.left,
                            drawingBounds.bottom-6, drawingBounds.right,
                            drawingBounds.bottom+20);
                }
            }
        }
        return changed;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        final Resources res = getContext().getResources();
        final DisplayMetrics metrics = res.getDisplayMetrics();
        final boolean isPortrait =
                getResources().getConfiguration().orientation == ORIENTATION_PORTRAIT;

        final int widthMode = getMode(widthMeasureSpec);
        final int heightMode = getMode(heightMeasureSpec);

        boolean fixedWidth = false;
        mApplyFloatingHorizontalInsets = false;
        if (widthMode == AT_MOST) {
            final TypedValue tvw = isPortrait ? mWindow.mFixedWidthMinor : mWindow.mFixedWidthMajor;
            if (tvw != null && tvw.type != TypedValue.TYPE_NULL) {
                final int w;
                if (tvw.type == TypedValue.TYPE_DIMENSION) {
                    w = (int) tvw.getDimension(metrics);
                } else if (tvw.type == TypedValue.TYPE_FRACTION) {
                    w = (int) tvw.getFraction(metrics.widthPixels, metrics.widthPixels);
                } else {
                    w = 0;
                }
                if (DEBUG_MEASURE) Log.d(mLogTag, "Fixed width: " + w);
                final int widthSize = MeasureSpec.getSize(widthMeasureSpec);
                if (w > 0) {
                    widthMeasureSpec = MeasureSpec.makeMeasureSpec(
                            Math.min(w, widthSize), EXACTLY);
                    fixedWidth = true;
                } else {
                    widthMeasureSpec = MeasureSpec.makeMeasureSpec(
                            widthSize - mFloatingInsets.left - mFloatingInsets.right,
                            AT_MOST);
                    mApplyFloatingHorizontalInsets = true;
                }
            }
        }

        mApplyFloatingVerticalInsets = false;
        if (heightMode == AT_MOST) {
            final TypedValue tvh = isPortrait ? mWindow.mFixedHeightMajor
                    : mWindow.mFixedHeightMinor;
            if (tvh != null && tvh.type != TypedValue.TYPE_NULL) {
                final int h;
                if (tvh.type == TypedValue.TYPE_DIMENSION) {
                    h = (int) tvh.getDimension(metrics);
                } else if (tvh.type == TypedValue.TYPE_FRACTION) {
                    h = (int) tvh.getFraction(metrics.heightPixels, metrics.heightPixels);
                } else {
                    h = 0;
                }
                if (DEBUG_MEASURE) Log.d(mLogTag, "Fixed height: " + h);
                final int heightSize = MeasureSpec.getSize(heightMeasureSpec);
                if (h > 0) {
                    heightMeasureSpec = MeasureSpec.makeMeasureSpec(
                            Math.min(h, heightSize), EXACTLY);
                } else if ((mWindow.getAttributes().flags & FLAG_LAYOUT_IN_SCREEN) == 0) {
                    heightMeasureSpec = MeasureSpec.makeMeasureSpec(
                            heightSize - mFloatingInsets.top - mFloatingInsets.bottom, AT_MOST);
                    mApplyFloatingVerticalInsets = true;
                }
            }
        }

        super.onMeasure(widthMeasureSpec, heightMeasureSpec);

        int width = getMeasuredWidth();
        boolean measure = false;

        widthMeasureSpec = MeasureSpec.makeMeasureSpec(width, EXACTLY);

        if (!fixedWidth && widthMode == AT_MOST) {
            final TypedValue tv = isPortrait ? mWindow.mMinWidthMinor : mWindow.mMinWidthMajor;
            final float availableWidth = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP,
                    res.getConfiguration().screenWidthDp, metrics);
            if (tv.type != TypedValue.TYPE_NULL) {
                final int min;
                if (tv.type == TypedValue.TYPE_DIMENSION) {
                    min = (int) tv.getDimension(metrics);
                } else if (tv.type == TypedValue.TYPE_FRACTION) {
                    min = (int) tv.getFraction(availableWidth, availableWidth);
                } else {
                    min = 0;
                }
                if (DEBUG_MEASURE) Log.d(mLogTag, "Adjust for min width: " + min + ", value::"
                        + tv.coerceToString() + ", mAvailableWidth=" + availableWidth);

                if (width < min) {
                    widthMeasureSpec = MeasureSpec.makeMeasureSpec(min, EXACTLY);
                    measure = true;
                }
            }
        }

        // TODO: Support height?

        if (measure) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        }
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        if (mApplyFloatingVerticalInsets) {
            offsetTopAndBottom(mFloatingInsets.top);
        }
        if (mApplyFloatingHorizontalInsets) {
            offsetLeftAndRight(mFloatingInsets.left);
        }

        // If the application changed its SystemUI metrics, we might also have to adapt
        // our shadow elevation.
        updateElevation();
        mAllowUpdateElevation = true;

        if (changed && mDrawLegacyNavigationBarBackground) {
            getViewRootImpl().requestInvalidateRootRenderNode();
        }
        if (mLastBaseSplitEligible && DesktopModeCompatUtils.isCaptionInsetAutoPushEnabled()) {
            evaluatePhase2State();
        }
        if (DesktopModeCompatUtils.isDesktopInsetsLogEnabled()) {
            logDesktopLayoutSnapshot();
        }
    }

    @Override
    public void draw(Canvas canvas) {
        super.draw(canvas);

        if (mMenuBackground != null) {
            mMenuBackground.draw(canvas);
        }
    }

    @Override
    public boolean showContextMenuForChild(View originalView) {
        return showContextMenuForChildInternal(originalView, Float.NaN, Float.NaN);
    }

    @Override
    public boolean showContextMenuForChild(View originalView, float x, float y) {
        return showContextMenuForChildInternal(originalView, x, y);
    }

    private boolean showContextMenuForChildInternal(View originalView,
            float x, float y) {
        // Only allow one context menu at a time.
        if (mWindow.mContextMenuHelper != null) {
            mWindow.mContextMenuHelper.dismiss();
            mWindow.mContextMenuHelper = null;
        }

        // Reuse the context menu builder.
        final PhoneWindowMenuCallback callback = mWindow.mContextMenuCallback;
        if (mWindow.mContextMenu == null) {
            mWindow.mContextMenu = new ContextMenuBuilder(getContext());
            mWindow.mContextMenu.setCallback(callback);
        } else {
            mWindow.mContextMenu.clearAll();
        }

        final MenuHelper helper;
        final boolean isPopup = !Float.isNaN(x) && !Float.isNaN(y);
        if (isPopup) {
            helper = mWindow.mContextMenu.showPopup(originalView.getContext(), originalView, x, y);
        } else {
            helper = mWindow.mContextMenu.showDialog(originalView, originalView.getWindowToken());
        }

        if (helper != null) {
            // If it's a dialog, the callback needs to handle showing
            // sub-menus. Either way, the callback is required for propagating
            // selection to Context.onContextMenuItemSelected().
            callback.setShowDialogForSubmenu(!isPopup);
            helper.setPresenterCallback(callback);
        }

        mWindow.mContextMenuHelper = helper;
        return helper != null;
    }

    @Override
    public ActionMode startActionModeForChild(View originalView,
            ActionMode.Callback callback) {
        return startActionModeForChild(originalView, callback, ActionMode.TYPE_PRIMARY);
    }

    @Override
    public ActionMode startActionModeForChild(
            View child, ActionMode.Callback callback, int type) {
        return mActionModeController.startActionMode(child, callback, type);
    }

    @Override
    public ActionMode startActionMode(ActionMode.Callback callback) {
        return startActionMode(callback, ActionMode.TYPE_PRIMARY);
    }

    @Override
    public ActionMode startActionMode(ActionMode.Callback callback, int type) {
        return mActionModeController.startActionMode(this, callback, type);
    }

    protected boolean hasPrimaryActionMode() {
        return mActionModeController.hasPrimaryActionMode();
    }

    void startChanging() {
        mChanging = true;
    }

    void finishChanging() {
        mChanging = false;
        drawableChanged();
    }

    public void setWindowBackground(Drawable drawable) {
        if (mWindow == null) {
            mPendingWindowBackground = drawable;
            return;
        }
        if (mOriginalBackgroundDrawable != drawable) {
            mOriginalBackgroundDrawable = drawable;
            updateBackgroundDrawable();
            if (mWindow.mEdgeToEdgeEnforced && !mWindow.mNavigationBarColorSpecified
                    && drawable instanceof ColorDrawable) {
                final int color = ((ColorDrawable) drawable).getColor();
                final boolean lightBar = Color.valueOf(color).luminance() > 0.5f;
                getWindowInsetsController().setSystemBarsAppearance(
                        lightBar ? APPEARANCE_FORCE_LIGHT_NAVIGATION_BARS : 0,
                        APPEARANCE_FORCE_LIGHT_NAVIGATION_BARS);
                mWindow.mNavigationBarColor = color;
                updateColorViews(null /* insets */, false /* animate */);
            }
            if (drawable != null) {
                drawable.getPadding(mBackgroundPadding);
            } else if (mWindow.mBackgroundDrawable != null) {
                mWindow.mBackgroundDrawable.getPadding(mBackgroundPadding);
            } else if (mWindow.mBackgroundFallbackDrawable != null) {
                mWindow.mBackgroundFallbackDrawable.getPadding(mBackgroundPadding);
            } else {
                mBackgroundPadding.setEmpty();
            }
            if (!View.sBrokenWindowBackground) {
                drawableChanged();
            }
        }
    }

    @Override
    public void setBackgroundDrawable(Drawable background) {
        setWindowBackground(background);
    }

    public void setWindowFrame(Drawable drawable) {
        if (getForeground() != drawable) {
            setForeground(drawable);
            if (drawable != null) {
                drawable.getPadding(mFramePadding);
            } else {
                mFramePadding.setEmpty();
            }
            drawableChanged();
        }
    }

    @Override
    public void onWindowSystemUiVisibilityChanged(int visible) {
        updateColorViews(null /* insets */, true /* animate */);
    }

    @Override
    public void onSystemBarAppearanceChanged(@WindowInsetsController.Appearance int appearance) {
        updateColorViews(null /* insets */, true /* animate */);
        if (mWindow != null) {
            mWindow.dispatchOnSystemBarAppearanceChanged(appearance);
        }
    }

    @Override
    public WindowInsets dispatchApplyWindowInsets(WindowInsets insets) {
        mOnApplyWindowInsetsDispatched = false;
        final WindowInsets result = super.dispatchApplyWindowInsets(insets);
        if (mOnApplyWindowInsetsDispatched) {
            return result;
        }
        // The app installed an OnApplyWindowInsetsListener on the decor view, so
        // View#dispatchApplyWindowInsets called the listener instead of
        // DecorView#onApplyWindowInsets: neither the system bar color handling nor the
        // consumption of the window decoration caption bar inset ran. Apps doing this usually
        // handle statusBars()/navigationBars() themselves but know nothing about the caption bar,
        // which only exists for desktop (freeform) windows, so their content ends up underneath
        // the caption. Run the regular handling here for those windows; it is limited to the case
        // where the caption bar is force-consuming, i.e. where the shell explicitly asks for the
        // inset to be consumed.
        if (DesktopModeCompatUtils.isCaptionInsetListenerEnabled()
                && insets != null
                && (((insets.getForceConsumingTypes() & WindowInsets.Type.captionBar()) != 0)
                        || insets.isForceConsumingOpaqueCaptionBar())) {
            if (Log.isLoggable(TAG_INSETS, Log.DEBUG)) {
                Slog.d(TAG_INSETS, "caption inset dispatch bypassed by an app listener, applying it"
                        + " through updateColorViews");
            }
            mListenerBypassedThisDispatch = true;
            try {
                updateColorViews(insets, false);
            } finally {
                mListenerBypassedThisDispatch = false;
            }
        }
        return result;
    }

    @Override
    public WindowInsets onApplyWindowInsets(WindowInsets insets) {
        mOnApplyWindowInsetsDispatched = true;
        final WindowManager.LayoutParams attrs = mWindow.getAttributes();
        mFloatingInsets.setEmpty();
        if ((attrs.flags & FLAG_LAYOUT_IN_SCREEN) == 0) {
            // For dialog windows we want to make sure they don't go over the status bar or nav bar.
            // We consume the system insets and we will reuse them later during the measure phase.
            // We allow the app to ignore this and handle insets itself by using
            // FLAG_LAYOUT_IN_SCREEN.
            if (attrs.height == WindowManager.LayoutParams.WRAP_CONTENT) {
                mFloatingInsets.top = insets.getSystemWindowInsetTop();
                mFloatingInsets.bottom = insets.getSystemWindowInsetBottom();
                insets = insets.inset(0, insets.getSystemWindowInsetTop(),
                        0, insets.getSystemWindowInsetBottom());
            }
            if (mWindow.getAttributes().width == WindowManager.LayoutParams.WRAP_CONTENT) {
                mFloatingInsets.left = insets.getSystemWindowInsetTop();
                mFloatingInsets.right = insets.getSystemWindowInsetBottom();
                insets = insets.inset(insets.getSystemWindowInsetLeft(), 0,
                        insets.getSystemWindowInsetRight(), 0);
            }
        }
        mFrameOffsets.set(insets.getSystemWindowInsetsAsRect());
        insets = updateColorViews(insets, true /* animate */);
        insets = mActionModeController.updateActionModeInsets(insets);
        if (getForeground() != null) {
            drawableChanged();
        }
        return insets;
    }

    @Override
    public boolean isTransitionGroup() {
        return false;
    }

    public static boolean isNavBarToRightEdge(int bottomInset, int rightInset) {
        return bottomInset == 0 && rightInset > 0;
    }

    public static boolean isNavBarToLeftEdge(int bottomInset, int leftInset) {
        return bottomInset == 0 && leftInset > 0;
    }

    public static int getNavBarSize(int bottomInset, int rightInset, int leftInset) {
        return isNavBarToRightEdge(bottomInset, rightInset) ? rightInset
                : isNavBarToLeftEdge(bottomInset, leftInset) ? leftInset : bottomInset;
    }

    public static void getNavigationBarRect(int canvasWidth, int canvasHeight, Rect systemBarInsets,
            Rect outRect, float scale) {
        final int bottomInset = (int) (systemBarInsets.bottom * scale);
        final int leftInset = (int) (systemBarInsets.left * scale);
        final int rightInset = (int) (systemBarInsets.right * scale);
        final int size = getNavBarSize(bottomInset, rightInset, leftInset);
        if (isNavBarToRightEdge(bottomInset, rightInset)) {
            outRect.set(canvasWidth - size, 0, canvasWidth, canvasHeight);
        } else if (isNavBarToLeftEdge(bottomInset, leftInset)) {
            outRect.set(0, 0, size, canvasHeight);
        } else {
            outRect.set(0, canvasHeight - size, canvasWidth, canvasHeight);
        }
    }

    WindowInsets updateColorViews(WindowInsets insets, boolean animate) {
        WindowManager.LayoutParams attrs = mWindow.getAttributes();
        int sysUiVisibility = attrs.systemUiVisibility | getWindowSystemUiVisibility();

        final ViewRootImpl viewRoot = getViewRootImpl();
        final WindowInsetsController controller = getWindowInsetsController();
        final @InsetsType int requestedVisibleTypes = controller.getRequestedVisibleTypes();
        final @Appearance int appearance = viewRoot != null
                ? viewRoot.mWindowAttributes.insetsFlags.appearance
                : controller.getSystemBarsAppearance();

        // IME is an exceptional floating window that requires color view.
        final boolean isImeWindow =
                mWindow.getAttributes().type == WindowManager.LayoutParams.TYPE_INPUT_METHOD;
        if (!mWindow.mIsFloating || isImeWindow) {
            boolean disallowAnimate = !isLaidOut();
            disallowAnimate |= ((mLastWindowFlags ^ attrs.flags)
                    & FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS) != 0;
            mLastWindowFlags = attrs.flags;

            if (insets != null) {
                mLastInsets = insets;
                mLastForceConsumingTypes = insets.getForceConsumingTypes();
                mLastForceConsumingOpaqueCaptionBar = insets.isForceConsumingOpaqueCaptionBar();

                final boolean clearsCompatInsets = clearsCompatInsets(attrs.type, attrs.flags,
                        getResources().getConfiguration().windowConfiguration.getActivityType(),
                        mLastForceConsumingTypes);
                final @InsetsType int compatInsetsTypes =
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout();
                final Insets stableBarInsets = insets.getInsetsIgnoringVisibility(
                        WindowInsets.Type.systemBars());
                final Insets systemInsets = clearsCompatInsets
                        ? Insets.NONE
                        : Insets.min(insets.getInsets(compatInsetsTypes), stableBarInsets);
                mLastTopInset = systemInsets.top;
                mLastBottomInset = systemInsets.bottom;
                mLastRightInset = systemInsets.right;
                mLastLeftInset = systemInsets.left;

                // Don't animate if the presence of stable insets has changed, because that
                // indicates that the window was either just added and received them for the
                // first time, or the window size or position has changed.
                boolean hasTopStableInset = stableBarInsets.top != 0;
                disallowAnimate |= (hasTopStableInset != mLastHasTopStableInset);
                mLastHasTopStableInset = hasTopStableInset;

                boolean hasBottomStableInset = stableBarInsets.bottom != 0;
                disallowAnimate |= (hasBottomStableInset != mLastHasBottomStableInset);
                mLastHasBottomStableInset = hasBottomStableInset;

                boolean hasRightStableInset = stableBarInsets.right != 0;
                disallowAnimate |= (hasRightStableInset != mLastHasRightStableInset);
                mLastHasRightStableInset = hasRightStableInset;

                boolean hasLeftStableInset = stableBarInsets.left != 0;
                disallowAnimate |= (hasLeftStableInset != mLastHasLeftStableInset);
                mLastHasLeftStableInset = hasLeftStableInset;

                mLastSuppressScrimTypes = insets.getSuppressScrimTypes();
            }

            boolean navBarToRightEdge = isNavBarToRightEdge(mLastBottomInset, mLastRightInset);
            boolean navBarToLeftEdge = isNavBarToLeftEdge(mLastBottomInset, mLastLeftInset);
            int navBarSize = getNavBarSize(mLastBottomInset, mLastRightInset, mLastLeftInset);
            updateColorViewInt(mNavigationColorViewState, calculateNavigationBarColor(appearance),
                    mWindow.mNavigationBarDividerColor, navBarSize,
                    navBarToRightEdge || navBarToLeftEdge, navBarToLeftEdge,
                    0 /* sideInset */, animate && !disallowAnimate,
                    mForceWindowDrawsBarBackgrounds, requestedVisibleTypes);
            boolean oldDrawLegacy = mDrawLegacyNavigationBarBackground;
            mDrawLegacyNavigationBarBackground =
                    ((requestedVisibleTypes | mLastForceConsumingTypes)
                            & WindowInsets.Type.navigationBars()) != 0
                    && (mWindow.getAttributes().flags & FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS) == 0
                    && navBarSize > 0;
            if (oldDrawLegacy != mDrawLegacyNavigationBarBackground) {
                mDrawLegacyNavigationBarBackgroundHandled =
                        mWindow.onDrawLegacyNavigationBarBackgroundChanged(
                                mDrawLegacyNavigationBarBackground);
                if (viewRoot != null) {
                    viewRoot.requestInvalidateRootRenderNode();
                }
            }
            if (android.view.accessibility.Flags.forceInvertColor()
                    && mNavigationColorViewState.view != null) {
                mNavigationColorViewState.view.setUsageHint(
                        RenderNode.USAGE_NAVIGATION_BAR_BACKGROUND);
            }

            boolean statusBarNeedsRightInset = navBarToRightEdge
                    && mNavigationColorViewState.present;
            boolean statusBarNeedsLeftInset = navBarToLeftEdge
                    && mNavigationColorViewState.present;
            int statusBarSideInset = statusBarNeedsRightInset ? mLastRightInset
                    : statusBarNeedsLeftInset ? mLastLeftInset : 0;
            int statusBarColor = calculateStatusBarColor(appearance);
            // Do not draw a statusBarBackground scrim when the top statusBars inset was synthesized
            // from the desktop caption bar (the caption bar itself already covers the top area).
            final boolean isSyntheticDesktopSb = viewRoot != null && getParent() == viewRoot
                    && viewRoot.isDesktopSyntheticStatusBarInset();
            updateColorViewInt(mStatusColorViewState, statusBarColor, 0,
                    isSyntheticDesktopSb ? 0 : mLastTopInset, false /* matchVertical */,
                    statusBarNeedsLeftInset, statusBarSideInset, animate && !disallowAnimate,
                    mForceWindowDrawsBarBackgrounds, requestedVisibleTypes);
        }

        int consumingTypes = 0;
        // When we expand the window with FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS or
        // mForceWindowDrawsBarBackgrounds, we still need to ensure that the rest of the view
        // hierarchy doesn't notice it, unless they've explicitly asked for it.
        //
        // Note: We don't need to check for IN_SCREEN or INSET_DECOR because unlike the status bar,
        // these flags wouldn't make the window draw behind the navigation bar, unless
        // LAYOUT_HIDE_NAVIGATION was set.
        //
        // Note: Once the app uses the R+ Window.setDecorFitsSystemWindows(false) API we no longer
        // consume insets because they might no longer set SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION.
        final boolean hideNavigation = (sysUiVisibility & SYSTEM_UI_FLAG_HIDE_NAVIGATION) != 0
                || (requestedVisibleTypes & WindowInsets.Type.navigationBars()) == 0;
        final boolean decorFitsSystemWindows = mWindow.mDecorFitsSystemWindows;

        final boolean fitsNavBar =
                (sysUiVisibility & SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION) == 0
                        && decorFitsSystemWindows
                        && !hideNavigation;
        final boolean forceConsumingNavBar =
                ((mForceWindowDrawsBarBackgrounds || mDrawLegacyNavigationBarBackgroundHandled)
                        && (attrs.flags & FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS) == 0
                        && fitsNavBar)
                || ((mLastForceConsumingTypes & WindowInsets.Type.navigationBars()) != 0
                        && hideNavigation);
        final boolean consumingNavBar =
                ((attrs.flags & FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS) != 0 && fitsNavBar)
                || forceConsumingNavBar;
        if (consumingNavBar) {
            consumingTypes |= WindowInsets.Type.navigationBars();
        }

        // If the fullscreen layout was not requested, but still received because of the
        // mForceWindowDrawsBarBackgrounds flag, also consume status bar.
        // If we should always consume system bars, only consume that if the app wanted to go to
        // fullscreen, as otherwise we can expect the app to handle it.
        final boolean fullscreen = (sysUiVisibility & SYSTEM_UI_FLAG_FULLSCREEN) != 0
                || (attrs.flags & FLAG_FULLSCREEN) != 0;
        final boolean hideStatusBar = fullscreen
                || (requestedVisibleTypes & WindowInsets.Type.statusBars()) == 0;
        if (((sysUiVisibility & SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN) == 0
                && decorFitsSystemWindows
                && (attrs.flags & FLAG_LAYOUT_IN_SCREEN) == 0
                && (attrs.flags & FLAG_LAYOUT_INSET_DECOR) == 0
                && mForceWindowDrawsBarBackgrounds
                && mLastTopInset != 0)
                || ((mLastForceConsumingTypes & WindowInsets.Type.statusBars()) != 0
                        && hideStatusBar)) {
            consumingTypes |= WindowInsets.Type.statusBars();
        }

        // Decide if caption bar need to be consumed
        final boolean hideCaptionBar = fullscreen
                || (requestedVisibleTypes & WindowInsets.Type.captionBar()) == 0;
        final boolean consumingCaptionBar =
                ((mLastForceConsumingTypes & WindowInsets.Type.captionBar()) != 0
                        && hideCaptionBar);

        final boolean isOpaqueCaptionBar = customizableWindowHeaders()
                && (appearance & APPEARANCE_TRANSPARENT_CAPTION_BAR_BACKGROUND) == 0;
        final boolean consumingOpaqueCaptionBar = mLastForceConsumingOpaqueCaptionBar
                && isOpaqueCaptionBar;

        final boolean consumingCaption = consumingCaptionBar || consumingOpaqueCaptionBar;
        if (consumingCaption) {
            consumingTypes |= WindowInsets.Type.captionBar();
        }

        // Only the outer DecorView of the window consumes the desktop caption height from
        // ViewRootImpl. A DecorView nested inside the app's own hierarchy (e.g. TabHost) receives
        // insets that the outer decor already consumed and must not reserve the caption twice.
        final boolean isOuterDecor = (viewRoot != null && getParent() == viewRoot);
        final int desktopCaptionTop = isOuterDecor ? viewRoot.getDesktopCaptionInsetTop() : 0;
        final int syntheticSbTop = isOuterDecor ? viewRoot.getDesktopStatusBarInsetTop() : 0;
        final boolean splitEnabled = DesktopModeCompatUtils.isCaptionInsetSplitEnabled();
        final boolean layoutBehindStatusBar = !decorFitsSystemWindows
                || (sysUiVisibility & SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN) != 0
                || (attrs.flags & FLAG_TRANSLUCENT_STATUS) != 0;
        final boolean baseSplitCaption = consumingCaption
                && splitEnabled
                && desktopCaptionTop > 0
                && syntheticSbTop > 0
                && layoutBehindStatusBar
                && !hideStatusBar;
        if (!baseSplitCaption
                || desktopCaptionTop != mPhase2LastCaptionTop
                || syntheticSbTop != mPhase2LastSyntheticSbTop
                || !DesktopModeCompatUtils.isCaptionInsetAutoPushEnabled()) {
            mPhase2ForceFullCaption = false;
            cancelPhase2Check();
        }
        mPhase2LastCaptionTop = desktopCaptionTop;
        mPhase2LastSyntheticSbTop = syntheticSbTop;
        final boolean splitCaption = baseSplitCaption && !mPhase2ForceFullCaption;
        if (isOuterDecor) {
            mLastBaseSplitEligible = baseSplitCaption;
        }

        final String desktopReason;
        if (!consumingCaption || desktopCaptionTop <= 0) {
            desktopReason = "no_caption";
        } else if (!splitEnabled) {
            desktopReason = "legacy_full";
        } else if (hideStatusBar) {
            desktopReason = "full_hide_status";
        } else if (!layoutBehindStatusBar) {
            desktopReason = "full_non_immersive";
        } else if (syntheticSbTop <= 0) {
            desktopReason = "full_no_sb";
        } else if (mPhase2ForceFullCaption) {
            desktopReason = "full_phase2_auto_push";
        } else {
            desktopReason = "split_immersive";
        }

        Insets consumedInsets;
        if (splitCaption) {
            // Split-caption Phase 1: consume only the top remainder (captionTop - statusBarHeight)
            // here and let the app handle the bottom statusBarHeight via real status_bar_height
            // resources or the synthesized WindowInsets.Type.statusBars().
            consumedInsets = mLastInsets != null
                    ? mLastInsets.getInsets(consumingTypes & ~WindowInsets.Type.captionBar())
                    : Insets.NONE;
            final int remainderTop = Math.max(0, desktopCaptionTop - syntheticSbTop);
            if (remainderTop > 0) {
                consumedInsets = Insets.max(consumedInsets, Insets.of(0, remainderTop, 0, 0));
            }
        } else if (consumingCaption && DesktopModeCompatUtils.isCaptionInsetFrameworkOnly()) {
            // The caption inset is reported to the framework only (see
            // ViewRootImpl#getWindowInsets), so it cannot be read back from the insets the app sees.
            // The view root keeps its height for the window decoration itself.
            consumedInsets = mLastInsets != null
                    ? mLastInsets.getInsets(consumingTypes & ~WindowInsets.Type.captionBar())
                    : Insets.NONE;
            if (desktopCaptionTop > 0) {
                consumedInsets = Insets.max(consumedInsets, Insets.of(0, desktopCaptionTop, 0, 0));
            }
        } else {
            consumedInsets = mLastInsets != null
                    ? mLastInsets.getInsets(consumingTypes)
                    : Insets.NONE;
        }

        if (Log.isLoggable(TAG_INSETS, Log.DEBUG)) {
            Slog.d(TAG_INSETS, attrs.getTitle() + ": fullscreen=" + fullscreen
                    + " hideCaptionBar=" + hideCaptionBar
                    + " requested=[" + insetsTypesToString(requestedVisibleTypes) + "]"
                    + " forceConsuming=[" + insetsTypesToString(mLastForceConsumingTypes) + "]"
                    + " forceOpaqueCaption=" + mLastForceConsumingOpaqueCaptionBar
                    + " opaqueCaption=" + isOpaqueCaptionBar
                    + " appearance=0x" + Integer.toHexString(appearance)
                    + " consuming=[" + insetsTypesToString(consumingTypes) + "]"
                    + " consumed=" + consumedInsets
                    + " reason=" + desktopReason
                    + " dispatch=" + (insets != null)
                    + " captionInset=" + (mLastInsets == null ? "null"
                            : mLastInsets.getInsets(WindowInsets.Type.captionBar())));
        }

        View insetTarget = null;
        if (mContentRoot != null) {
            // Some apps (e.g. those using a swipe-back wrapper) re-parent the content root into a
            // container of their own. Such containers frequently lay their children out without
            // honoring LayoutParams margins, which would silently drop the insets consumed here
            // and let the content slide under the system bars / the window decoration caption bar.
            // In that case the consumed insets are applied to the outermost view hosting the
            // content root instead.
            insetTarget = DesktopModeCompatUtils.isCaptionInsetTargetEnabled()
                    ? findInsetTargetView() : mContentRoot;
            applyConsumedInsets(insetTarget, consumedInsets, insets);
            if (insetTarget != null && insetTarget != mContentRoot) {
                // The content root is now laid out by its new parent; don't apply the margins twice.
                applyConsumedInsets(mContentRoot, Insets.NONE, insets);
            }
            mLastAppliedCaptionTopMargin = consumedInsets.top;
            if (insets != null && !Insets.NONE.equals(consumedInsets)) {
                insets = insets.inset(consumedInsets);
                if (splitCaption && syntheticSbTop > 0) {
                    // Consuming the top remainder shifts the content root down to y = remainderTop,
                    // leaving syntheticSbTop of the caption bar overlapping the top of the content
                    // root. Restore statusBars to syntheticSbTop so child views consuming
                    // WindowInsets.Type.statusBars() align with the caption bar bottom rather than
                    // being under-padded by remainderTop.
                    final Insets curSb = insets.getInsets(WindowInsets.Type.statusBars());
                    final Insets curSbMax = insets.getInsetsIgnoringVisibility(
                            WindowInsets.Type.statusBars());
                    if (curSb.top < syntheticSbTop || curSbMax.top < syntheticSbTop) {
                        insets = new WindowInsets.Builder(insets)
                                .setInsets(WindowInsets.Type.statusBars(),
                                        Insets.of(curSb.left, Math.max(curSb.top, syntheticSbTop),
                                                curSb.right, curSb.bottom))
                                .setInsetsIgnoringVisibility(WindowInsets.Type.statusBars(),
                                        Insets.of(curSbMax.left,
                                                Math.max(curSbMax.top, syntheticSbTop),
                                                curSbMax.right, curSbMax.bottom))
                                .setVisible(WindowInsets.Type.statusBars(), true)
                                .build();
                    }
                }
            }
        }

        if (isOuterDecor && (desktopCaptionTop > 0 || consumingCaption)
                && DesktopModeCompatUtils.isDesktopInsetsLogEnabled()) {
            final String targetName = insetTarget != null
                    ? insetTarget.getClass().getSimpleName() : "null";
            final int childSb = insets != null
                    ? insets.getInsets(WindowInsets.Type.statusBars()).top : -1;
            final int childSbMax = insets != null
                    ? insets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top : -1;
            final int childCap = insets != null
                    ? insets.getInsets(WindowInsets.Type.captionBar()).top : -1;
            final String decorLog = "[DECOR] win=" + attrs.getTitle()
                    + " proc=" + ActivityThread.currentProcessName()
                    + " reason=" + desktopReason
                    + " decorFits=" + decorFitsSystemWindows
                    + " e2e=" + mWindow.mEdgeToEdgeEnforced
                    + " layoutFull=" + ((sysUiVisibility & SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN) != 0)
                    + " transSb=" + ((attrs.flags & FLAG_TRANSLUCENT_STATUS) != 0)
                    + " full=" + fullscreen
                    + " hideSb=" + hideStatusBar
                    + " hideCap=" + hideCaptionBar
                    + " opaqueCap=" + isOpaqueCaptionBar
                    + " capTop=" + desktopCaptionTop
                    + " synthSb=" + syntheticSbTop
                    + " consumed=" + consumedInsets.top
                    + " target=" + targetName
                    + " reparent=" + (insetTarget != null && insetTarget != mContentRoot)
                    + " bypass=" + mListenerBypassedThisDispatch
                    + " dispatch=" + (insets != null)
                    + " -> childSb=" + childSb + "/" + childSbMax
                    + " childCap=" + childCap;
            if (!decorLog.equals(mLastDesktopDecorLog)) {
                mLastDesktopDecorLog = decorLog;
                Slog.d(DesktopModeCompatUtils.TAG_DESKTOP_INSETS, decorLog);
            }
        }

        if (forceConsumingNavBar && !hideNavigation && !mDrawLegacyNavigationBarBackgroundHandled) {
            mBackgroundInsets = Insets.of(mLastLeftInset, 0, mLastRightInset, mLastBottomInset);
        } else {
            mBackgroundInsets = Insets.NONE;
        }
        updateBackgroundDrawable();

        return insets;
    }

    /**
     * Returns the view that the consumed insets should be applied to as margins.
     *
     * <p>Normally that is {@link #mContentRoot}. However, an app is free to move the content root
     * into a container of its own (a common pattern for swipe-back wrappers); when that happens the
     * outermost view of that container that is a direct child of this DecorView is used instead, so
     * that containers which ignore {@link MarginLayoutParams} on layout cannot swallow the insets.
     */
    @Nullable
    private View findInsetTargetView() {
        View target = mContentRoot;
        while (target != null) {
            final ViewParent parent = target.getParent();
            if (parent == this) {
                return target;
            }
            if (!(parent instanceof View)) {
                // The content root is not part of this DecorView (yet/anymore); keep legacy behavior.
                return mContentRoot;
            }
            target = (View) parent;
        }
        return mContentRoot;
    }

    /**
     * Applies {@code consumedInsets} as margins of {@code view}, when it supports margins.
     */
    private void applyConsumedInsets(@Nullable View view, @NonNull Insets consumedInsets,
            @Nullable WindowInsets insets) {
        if (view == null || !(view.getLayoutParams() instanceof MarginLayoutParams)) {
            return;
        }
        final MarginLayoutParams lp = (MarginLayoutParams) view.getLayoutParams();
        if (lp.topMargin != consumedInsets.top || lp.rightMargin != consumedInsets.right
                || lp.bottomMargin != consumedInsets.bottom
                || lp.leftMargin != consumedInsets.left) {
            lp.topMargin = consumedInsets.top;
            lp.rightMargin = consumedInsets.right;
            lp.bottomMargin = consumedInsets.bottom;
            lp.leftMargin = consumedInsets.left;
            view.setLayoutParams(lp);

            if (insets == null) {
                // The insets have changed, but we're not currently in the process
                // of dispatching them.
                requestApplyInsets();
            }
        }
    }

    /** Debug helper for {@link #TAG_INSETS}: names the inset types we care about. */
    private static String insetsTypesToString(int types) {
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

    /**
     * Emits a compact, deduplicated post-layout snapshot under {@code DesktopInsets} showing
     * where the content container and topmost visible text/clickable views landed relative to the
     * desktop caption bar. Only runs when {@code log.tag.DesktopInsets DEBUG} is set.
     */
    private void logDesktopLayoutSnapshot() {
        final ViewRootImpl viewRoot = getViewRootImpl();
        if (viewRoot == null || getParent() != viewRoot) {
            return;
        }
        final int capTop = viewRoot.getDesktopCaptionInsetTop();
        if (capTop <= 0 || mContentRoot == null || mWindow == null) {
            return;
        }
        final View insetTarget = DesktopModeCompatUtils.isCaptionInsetTargetEnabled()
                ? findInsetTargetView() : mContentRoot;
        final View contentView = findViewById(Window.ID_ANDROID_CONTENT);
        final View scanRoot = contentView != null ? contentView : mContentRoot;

        final int targetTop = insetTarget != null ? insetTarget.getTop() : -1;
        final int targetPadTop = insetTarget != null ? insetTarget.getPaddingTop() : -1;
        final int contentY = computeYInDecor(contentView);
        final int contentPadTop = contentView != null ? contentView.getPaddingTop() : -1;
        String child0Info = "none";
        if (contentView instanceof ViewGroup && ((ViewGroup) contentView).getChildCount() > 0) {
            final View c0 = ((ViewGroup) contentView).getChildAt(0);
            child0Info = c0.getClass().getSimpleName()
                    + "(y=" + (contentY + c0.getTop())
                    + ",padT=" + c0.getPaddingTop() + ")";
        }

        // Bounded DFS to find the topmost visible text/clickable views and any views overlapping
        // the caption band [mLastAppliedCaptionTopMargin, capTop).
        final int[] stats = new int[] {
                Integer.MAX_VALUE, // [0] minTextY
                Integer.MAX_VALUE, // [1] minClickY
                0,                 // [2] visited count
                0                  // [3] topBand entry count
        };
        final StringBuilder topBand = new StringBuilder();
        final int scanRootY = computeYInDecor(scanRoot);
        scanTopBandViews(scanRoot, scanRootY, 0, capTop, stats, topBand);

        final String minTextStr = stats[0] == Integer.MAX_VALUE ? "none" : String.valueOf(stats[0]);
        final String minClickStr =
                stats[1] == Integer.MAX_VALUE ? "none" : String.valueOf(stats[1]);
        final String layoutLog = "[LAYOUT] win=" + mWindow.getAttributes().getTitle()
                + " proc=" + ActivityThread.currentProcessName()
                + " decorH=" + getHeight()
                + " capTop=" + capTop
                + " synthSb=" + viewRoot.getDesktopStatusBarInsetTop()
                + " appliedMTop=" + mLastAppliedCaptionTopMargin
                + " target=" + (insetTarget != null ? insetTarget.getClass().getSimpleName() : "null")
                + "(top=" + targetTop + ",padT=" + targetPadTop + ")"
                + " content=(y=" + contentY + ",padT=" + contentPadTop + ")"
                + " c0=" + child0Info
                + " minTextY=" + minTextStr
                + " minClickY=" + minClickStr
                + " topBand=[" + topBand + "]";
        if (!layoutLog.equals(mLastDesktopLayoutLog)) {
            mLastDesktopLayoutLog = layoutLog;
            Slog.d(DesktopModeCompatUtils.TAG_DESKTOP_INSETS, layoutLog);
        }
    }

    private int computeYInDecor(@Nullable View view) {
        if (view == null) {
            return -1;
        }
        int y = 0;
        View cur = view;
        int guard = 0;
        while (cur != null && cur != this && guard++ < 32) {
            y += cur.getTop();
            final ViewParent parent = cur.getParent();
            if (!(parent instanceof View)) {
                break;
            }
            cur = (View) parent;
            y -= cur.getScrollY();
        }
        return y;
    }

    private void scanTopBandViews(@NonNull View view, int yInDecor, int depth, int capTop,
            int[] stats, StringBuilder topBand) {
        if (stats[2] >= 200 || depth > 20 || view.getVisibility() != VISIBLE) {
            return;
        }
        final int w = view.getWidth();
        final int h = view.getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        stats[2]++;
        final int bottomInDecor = yInDecor + h;
        final boolean hasText = (view instanceof TextView)
                && !TextUtils.isEmpty(((TextView) view).getText());
        final boolean isHeaderClickable = view.isClickable() && h < Math.max(capTop * 4, 240);

        if (bottomInDecor > mLastAppliedCaptionTopMargin) {
            if (hasText && yInDecor < stats[0]) {
                stats[0] = yInDecor;
            }
            if (isHeaderClickable && yInDecor < stats[1]) {
                stats[1] = yInDecor;
            }
            if (yInDecor < capTop && stats[3] < 5) {
                final boolean isImg = view instanceof ImageView;
                final boolean isLeaf = !(view instanceof ViewGroup)
                        || ((ViewGroup) view).getChildCount() == 0;
                if (hasText || isHeaderClickable || isImg || (isLeaf && view.getBackground() != null)) {
                    if (stats[3] > 0) {
                        topBand.append(',');
                    }
                    topBand.append(view.getClass().getSimpleName())
                            .append('(').append(yInDecor).append("..").append(bottomInDecor);
                    if (hasText) topBand.append(",txt");
                    if (isImg) topBand.append(",img");
                    if (isHeaderClickable) topBand.append(",clk");
                    if (view.getBackground() != null) topBand.append(",bg");
                    topBand.append(')');
                    stats[3]++;
                }
            }
        }

        if (view instanceof ViewGroup) {
            final ViewGroup vg = (ViewGroup) view;
            final int scrollY = vg.getScrollY();
            final int count = vg.getChildCount();
            for (int i = 0; i < count && stats[2] < 200; i++) {
                final View child = vg.getChildAt(i);
                final int childY = yInDecor + child.getTop() - scrollY;
                // Prune subtrees that start well below the header area when we only need top info.
                if (childY > capTop + 300) {
                    continue;
                }
                scanTopBandViews(child, childY, depth + 1, capTop, stats, topBand);
            }
        }
    }

    private void cancelPhase2Check() {
        if (mPhase2CheckPending) {
            removeCallbacks(mPhase2ConfirmRunnable);
            mPhase2CheckPending = false;
            mPhase2PendingPromote = false;
            mPhase2CandidateY = -1;
            mPhase2CandidateDesc = null;
        }
    }

    /**
     * Phase 2 post-layout state check for split-eligible windows:
     * <ul>
     *   <li>When currently in split mode ({@code !mPhase2ForceFullCaption}), detects stationary
     *       leaf header content intruding deeply into the caption band and promotes to full
     *       caption height.</li>
     *   <li>When currently promoted ({@code mPhase2ForceFullCaption}), detects a tab/page switch
     *       within the same Activity where the new page already reserves its own status-bar space
     *       ({@code lowestY >= getPhase2DemoteMinY(capTop, synthSb)}) and demotes back to split
     *       mode. The hysteresis gap between promote ({@code <= capTop - max(4, synthSb/6)} in
     *       split, i.e. {@code <= capTop + synthSb - max(4, synthSb/6)} in full) and demote
     *       ({@code >= capTop + synthSb - max(2, synthSb/12)} in full) prevents oscillation.</li>
     * </ul>
     */
    private static int getPhase2PromoteMaxY(int capTop, int synthSb) {
        // Trigger promotion whenever stationary header content intrudes into the opaque caption
        // band by at least ~1/6 of statusBarHeight (min 4px), so standard 56dp toolbars whose
        // vertically centered text/icons sit ~16-20dp below the toolbar top are still caught.
        return capTop - Math.max(4, synthSb / 6);
    }

    private static int getPhase2DemoteMinY(int capTop, int synthSb) {
        // Keep a strict hysteresis gap above (getPhase2PromoteMaxY + synthSb) so a promoted view
        // cannot bounce back to split mode.
        return capTop + synthSb - Math.max(2, synthSb / 12);
    }

    private void evaluatePhase2State() {
        final ViewRootImpl viewRoot = getViewRootImpl();
        if (viewRoot == null || getParent() != viewRoot || mContentRoot == null || mWindow == null) {
            return;
        }
        final int capTop = viewRoot.getDesktopCaptionInsetTop();
        final int synthSb = viewRoot.getDesktopStatusBarInsetTop();
        if (capTop <= 0 || synthSb <= 0) {
            return;
        }

        final boolean wantPromote = !mPhase2ForceFullCaption;
        final int minY;
        final int scanMaxY;
        final boolean conditionMet;
        final int[] foundY = new int[] { Integer.MAX_VALUE };
        final String[] foundDesc = new String[1];

        if (wantPromote) {
            minY = Math.max(0, capTop - synthSb);
            scanMaxY = getPhase2PromoteMaxY(capTop, synthSb);
            conditionMet = scanMaxY >= minY && findPhase2LowestHeaderContent(
                    minY, capTop, capTop, scanMaxY, foundY, foundDesc);
        } else {
            minY = capTop;
            final int demoteThresholdY = getPhase2DemoteMinY(capTop, synthSb);
            final int coverBottom = capTop + Math.max(1, synthSb / 2);
            scanMaxY = Math.max(capTop + synthSb * 6, 300);
            final boolean hasContent = findPhase2LowestHeaderContent(
                    minY, capTop, coverBottom, scanMaxY, foundY, foundDesc);
            conditionMet = hasContent && foundY[0] >= demoteThresholdY;
        }

        if (conditionMet) {
            if (!mPhase2CheckPending || mPhase2PendingPromote != wantPromote) {
                cancelPhase2Check();
                mPhase2PendingPromote = wantPromote;
                mPhase2CandidateY = foundY[0];
                mPhase2CandidateDesc = foundDesc[0];
                mPhase2CheckPending = true;
                postDelayed(mPhase2ConfirmRunnable, PHASE2_CONFIRM_DELAY_MS);
            } else if (Math.abs(foundY[0] - mPhase2CandidateY) > 2) {
                // View is moving (e.g. marquee/refresh animation): reset the stability timer so
                // transient animations cannot trigger a false transition.
                mPhase2CandidateY = foundY[0];
                mPhase2CandidateDesc = foundDesc[0];
                removeCallbacks(mPhase2ConfirmRunnable);
                postDelayed(mPhase2ConfirmRunnable, PHASE2_CONFIRM_DELAY_MS);
            }
        } else if (mPhase2CheckPending && mPhase2PendingPromote == wantPromote) {
            if (DesktopModeCompatUtils.isDesktopInsetsLogEnabled()) {
                Slog.d(DesktopModeCompatUtils.TAG_DESKTOP_INSETS,
                        "[PHASE2] win=" + mWindow.getAttributes().getTitle()
                                + " proc=" + ActivityThread.currentProcessName()
                                + " CANCEL " + (wantPromote ? "promote" : "demote")
                                + " candidate=" + mPhase2CandidateDesc
                                + " y=" + mPhase2CandidateY);
            }
            cancelPhase2Check();
        }
    }

    private void confirmPhase2Transition() {
        final boolean wantPromote = mPhase2PendingPromote;
        mPhase2CheckPending = false;
        if (!isAttachedToWindow() || !mLastBaseSplitEligible
                || (wantPromote == mPhase2ForceFullCaption)
                || !DesktopModeCompatUtils.isCaptionInsetAutoPushEnabled()
                || mContentRoot == null || mWindow == null) {
            return;
        }
        final ViewRootImpl viewRoot = getViewRootImpl();
        if (viewRoot == null || getParent() != viewRoot) {
            return;
        }
        final int capTop = viewRoot.getDesktopCaptionInsetTop();
        final int synthSb = viewRoot.getDesktopStatusBarInsetTop();
        if (capTop <= 0 || synthSb <= 0) {
            return;
        }

        final int[] foundY = new int[] { Integer.MAX_VALUE };
        final String[] foundDesc = new String[1];
        final boolean confirmed;
        if (wantPromote) {
            final int remainderTop = Math.max(0, capTop - synthSb);
            final int maxIntrusionY = getPhase2PromoteMaxY(capTop, synthSb);
            confirmed = maxIntrusionY >= remainderTop
                    && findPhase2LowestHeaderContent(
                            remainderTop, capTop, capTop, maxIntrusionY, foundY, foundDesc)
                    && Math.abs(foundY[0] - mPhase2CandidateY) <= 2;
        } else {
            final int demoteThresholdY = getPhase2DemoteMinY(capTop, synthSb);
            final int coverBottom = capTop + Math.max(1, synthSb / 2);
            final int scanMaxY = Math.max(capTop + synthSb * 6, 300);
            confirmed = findPhase2LowestHeaderContent(
                    capTop, capTop, coverBottom, scanMaxY, foundY, foundDesc)
                    && foundY[0] >= demoteThresholdY
                    && Math.abs(foundY[0] - mPhase2CandidateY) <= 2;
        }

        if (confirmed) {
            mPhase2ForceFullCaption = wantPromote;
            if (DesktopModeCompatUtils.isDesktopInsetsLogEnabled()) {
                Slog.d(DesktopModeCompatUtils.TAG_DESKTOP_INSETS,
                        "[PHASE2] win=" + mWindow.getAttributes().getTitle()
                                + " proc=" + ActivityThread.currentProcessName()
                                + (wantPromote ? " PROMOTE split->full" : " DEMOTE full->split")
                                + " capTop=" + capTop
                                + " synthSb=" + synthSb
                                + " trigger=" + foundDesc[0]
                                + " y=" + foundY[0]);
            }
            updateColorViews(null /* insets */, false /* animate */);
        } else if (DesktopModeCompatUtils.isDesktopInsetsLogEnabled()) {
            Slog.d(DesktopModeCompatUtils.TAG_DESKTOP_INSETS,
                    "[PHASE2] win=" + mWindow.getAttributes().getTitle()
                            + " proc=" + ActivityThread.currentProcessName()
                            + " IGNORE unstable " + (wantPromote ? "promote" : "demote")
                            + " candidate=" + mPhase2CandidateDesc
                            + " prevY=" + mPhase2CandidateY
                            + " nowY=" + (foundY[0] == Integer.MAX_VALUE ? "none" : foundY[0]));
        }
    }

    private boolean findPhase2LowestHeaderContent(int minY, int capTop, int coverBottom,
            int maxScanY, int[] outY, String[] outDesc) {
        final View contentView = findViewById(Window.ID_ANDROID_CONTENT);
        final View scanRoot = contentView != null ? contentView : mContentRoot;
        if (scanRoot == null) {
            return false;
        }
        final int scanRootY = computeYInDecor(scanRoot);
        final int initialClipTop = Math.max(0, scanRootY);
        final int decorWidth = getWidth();
        final int[] visited = new int[] { 0 };
        scanPhase2HeaderContent(scanRoot, 0, scanRootY, initialClipTop, decorWidth, 0,
                minY, capTop, coverBottom, maxScanY, visited, outY, outDesc);
        return outY[0] != Integer.MAX_VALUE;
    }

    /**
     * Scans visible header content in top-to-bottom Z-order. Returns {@code true} if this view or
     * any visible descendant opaquely covers the full-width top band
     * {@code [0, decorWidth] x [minY, coverBottom]}, allowing callers to skip occluded lower-Z
     * siblings (such as preloaded tabs or stacked fragments hidden behind the foreground page).
     */
    private boolean scanPhase2HeaderContent(@NonNull View view, int xInDecor, int yInDecor,
            int clipTop, int decorWidth, int depth,
            int minY, int capTop, int coverBottom, int maxScanY, int[] visited,
            int[] outY, String[] outDesc) {
        if (visited[0] >= 160 || depth > 18 || view.getVisibility() != VISIBLE
                || view.getAlpha() < 0.1f) {
            return false;
        }
        final int w = view.getWidth();
        final int h = view.getHeight();
        if (w <= 0 || h <= 0) {
            return false;
        }
        if (decorWidth > 0 && (xInDecor + w <= 0 || xInDecor >= decorWidth)) {
            // Skip off-screen pages in horizontal ViewPagers / HorizontalScrollViews.
            return false;
        }
        if (Math.abs(view.getTranslationY()) > 1f) {
            // Skip views currently translated by an animation (e.g. pull-to-refresh or marquee).
            return false;
        }
        final int bottomInDecor = yInDecor + h;
        if (bottomInDecor <= clipTop || bottomInDecor <= minY) {
            return false;
        }
        visited[0]++;

        boolean coversTopBand = isOpaqueTopBandCover(
                view, xInDecor, yInDecor, w, bottomInDecor, clipTop, decorWidth, minY, coverBottom);

        boolean matchedLeafContent = false;
        if (view instanceof TextView) {
            final TextView tv = (TextView) view;
            if (hasVisibleText(tv.getText()) && h < Math.max(capTop * 4, 200)) {
                final int drawnTop = Math.max(clipTop, yInDecor + tv.getTotalPaddingTop());
                if (drawnTop >= minY && drawnTop <= maxScanY && drawnTop < outY[0]) {
                    outY[0] = drawnTop;
                    outDesc[0] = view.getClass().getSimpleName()
                            + "(" + drawnTop + ".." + bottomInDecor + ",txt)";
                }
                matchedLeafContent = true;
            }
        }
        if (!matchedLeafContent && !(view instanceof ViewGroup)) {
            if (view instanceof ImageView && view.isClickable()
                    && w <= Math.max(capTop * 4, 160)
                    && h <= Math.max(capTop * 3, 120)) {
                final int drawnTop = Math.max(clipTop, yInDecor + view.getPaddingTop());
                if (drawnTop >= minY && drawnTop <= maxScanY && drawnTop < outY[0]) {
                    outY[0] = drawnTop;
                    outDesc[0] = view.getClass().getSimpleName()
                            + "(" + drawnTop + ".." + bottomInDecor + ",img_clk)";
                }
            } else if (view.onCheckIsTextEditor() && h < Math.max(capTop * 4, 200)) {
                final int drawnTop = Math.max(clipTop, yInDecor + view.getPaddingTop());
                if (drawnTop >= minY && drawnTop <= maxScanY && drawnTop < outY[0]) {
                    outY[0] = drawnTop;
                    outDesc[0] = view.getClass().getSimpleName()
                            + "(" + drawnTop + ".." + bottomInDecor + ",editor)";
                }
            } else if (view.isFocusable() && view.isClickable()
                    && h <= Math.max(capTop * 2, 80)
                    && (decorWidth <= 0 || w < decorWidth - 4)) {
                final int drawnTop = Math.max(clipTop, yInDecor + view.getPaddingTop());
                if (drawnTop >= minY && drawnTop <= maxScanY && drawnTop < outY[0]) {
                    outY[0] = drawnTop;
                    outDesc[0] = view.getClass().getSimpleName()
                            + "(" + drawnTop + ".." + bottomInDecor + ",leaf_clk)";
                }
            }
        }

        if (view instanceof ViewGroup) {
            final ViewGroup vg = (ViewGroup) view;
            // Never inspect inside a container that has been scrolled down (list items scrolling
            // past the top header must not trigger promote/demote transitions).
            if (vg.getScrollY() != 0 || vg.canScrollVertically(-1)) {
                return coversTopBand;
            }
            int childClipTop = clipTop;
            if (vg.getClipChildren()) {
                childClipTop = Math.max(childClipTop, yInDecor);
            }
            if (vg.getClipToPadding()) {
                childClipTop = Math.max(childClipTop, yInDecor + vg.getPaddingTop());
            }
            if (childClipTop > maxScanY) {
                return coversTopBand;
            }
            final int scrollX = vg.getScrollX();
            // Traverse children in reverse Z-order (topmost drawn child first) and stop once an
            // upper sibling opaquely covers the entire top band.
            for (int i = vg.getChildCount() - 1; i >= 0 && visited[0] < 160; i--) {
                final View child = vg.getChildAt(i);
                final int childY = yInDecor + child.getTop();
                if (childY > maxScanY) {
                    continue;
                }
                final int childX = xInDecor + child.getLeft() - scrollX;
                if (scanPhase2HeaderContent(child, childX, childY, childClipTop, decorWidth,
                        depth + 1, minY, capTop, coverBottom, maxScanY, visited, outY, outDesc)) {
                    coversTopBand = true;
                    break;
                }
            }
        }
        return coversTopBand;
    }

    private static boolean isOpaqueTopBandCover(@NonNull View view, int xInDecor, int yInDecor,
            int w, int bottomInDecor, int clipTop, int decorWidth, int minY, int coverBottom) {
        if (view.getAlpha() < 0.99f || decorWidth <= 0) {
            return false;
        }
        if (xInDecor > 2 || (xInDecor + w) < (decorWidth - 2)) {
            return false;
        }
        if (clipTop > minY + 2 || yInDecor > minY + 2 || bottomInDecor < coverBottom - 2) {
            return false;
        }
        // Only trust concrete opaque drawables rather than View.isOpaque() /
        // Drawable.getOpacity(), which is deprecated and commonly misreported as OPAQUE by
        // transparent custom overlays (e.g. full-window watermark views drawn over content).
        if (isSolidOpaqueDrawable(view.getBackground(), 0)) {
            return true;
        }
        if (view instanceof ImageView
                && isSolidOpaqueDrawable(((ImageView) view).getDrawable(), 0)) {
            return true;
        }
        return false;
    }

    private static boolean isSolidOpaqueDrawable(@Nullable Drawable drawable, int depth) {
        if (drawable == null || depth > 4) {
            return false;
        }
        final Drawable current = drawable.getCurrent();
        if (current != null && current != drawable) {
            return isSolidOpaqueDrawable(current, depth + 1);
        }
        if (drawable instanceof ColorDrawable) {
            return Color.alpha(((ColorDrawable) drawable).getColor()) >= 250;
        }
        if (drawable instanceof GradientDrawable) {
            final GradientDrawable gd = (GradientDrawable) drawable;
            if (gd.getShape() == GradientDrawable.RECTANGLE && gd.getAlpha() >= 250) {
                final ColorStateList color = gd.getColor();
                if (color != null && Color.alpha(color.getDefaultColor()) >= 250) {
                    return true;
                }
                final int[] colors = gd.getColors();
                if (colors != null && colors.length > 0) {
                    for (int i = 0; i < colors.length; i++) {
                        if (Color.alpha(colors[i]) < 250) {
                            return false;
                        }
                    }
                    return true;
                }
            }
            return false;
        }
        if (drawable instanceof BitmapDrawable) {
            final BitmapDrawable bd = (BitmapDrawable) drawable;
            final Bitmap bm = bd.getBitmap();
            return bm != null && !bm.hasAlpha() && bd.getAlpha() >= 250;
        }
        if (drawable instanceof LayerDrawable) {
            final LayerDrawable ld = (LayerDrawable) drawable;
            for (int i = 0; i < ld.getNumberOfLayers(); i++) {
                if (isSolidOpaqueDrawable(ld.getDrawable(i), depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasVisibleText(@Nullable CharSequence text) {
        if (text == null) {
            return false;
        }
        final int len = text.length();
        for (int i = 0; i < len; i++) {
            if (!Character.isWhitespace(text.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Updates the background drawable, applying padding to it in case we {@link #mBackgroundInsets}
     * are set.
     */
    private void updateBackgroundDrawable() {
        // Background insets can be null if super constructor calls setBackgroundDrawable.
        if (mBackgroundInsets == null) {
            mBackgroundInsets = Insets.NONE;
        }

        if (mBackgroundInsets.equals(mLastBackgroundInsets)
                && mBackgroundBlurDrawable == mLastBackgroundBlurDrawable
                && mLastOriginalBackgroundDrawable == mOriginalBackgroundDrawable) {
            return;
        }

        Drawable destDrawable = mOriginalBackgroundDrawable;
        if (mBackgroundBlurDrawable != null) {
            destDrawable = new LayerDrawable(new Drawable[] {mBackgroundBlurDrawable,
                                                             mOriginalBackgroundDrawable});
        }

        if (destDrawable != null && !mBackgroundInsets.equals(Insets.NONE)) {
            destDrawable = new InsetDrawable(destDrawable,
                    mBackgroundInsets.left, mBackgroundInsets.top,
                    mBackgroundInsets.right, mBackgroundInsets.bottom) {

                /**
                 * Return inner padding so we don't apply the padding again in
                 * {@link DecorView#drawableChanged()}
                 */
                @Override
                public boolean getPadding(Rect padding) {
                    return getDrawable().getPadding(padding);
                }
            };
        }

        // Call super since we are intercepting setBackground on this class.
        super.setBackgroundDrawable(destDrawable);

        mLastBackgroundInsets = mBackgroundInsets;
        mLastBackgroundBlurDrawable = mBackgroundBlurDrawable;
        mLastOriginalBackgroundDrawable = mOriginalBackgroundDrawable;
    }

    private void updateBackgroundBlurCorners() {
        if (mBackgroundBlurDrawable == null) return;

        float cornerRadius = 0;
        // If the blur radius is 0, the blur region won't be sent to surface flinger, so we don't
        // need to calculate the corner radius.
        if (mBackgroundBlurRadius != 0 && mOriginalBackgroundDrawable != null) {
            final Outline outline = new Outline();
            mOriginalBackgroundDrawable.getOutline(outline);
            cornerRadius = outline.mMode == Outline.MODE_ROUND_RECT ? outline.getRadius() : 0;
        }
        mBackgroundBlurDrawable.setCornerRadius(cornerRadius);
    }

    private void updateBackgroundBlurRadius() {
        if (getViewRootImpl() == null) return;

        mBackgroundBlurRadius = mCrossWindowBlurEnabled && mWindow.isTranslucent()
                ? mOriginalBackgroundBlurRadius : 0;
        if (mBackgroundBlurDrawable == null && mBackgroundBlurRadius > 0) {
            mBackgroundBlurDrawable = getViewRootImpl().createBackgroundBlurDrawable();
            updateBackgroundDrawable();
        }

        if (mBackgroundBlurDrawable != null) {
            mBackgroundBlurDrawable.setBlurRadius(mBackgroundBlurRadius);
        }
    }

    void setBackgroundBlurRadius(int blurRadius) {
        mOriginalBackgroundBlurRadius = blurRadius;
        if (blurRadius > 0) {
            if (mCrossWindowBlurEnabledListener == null) {
                mCrossWindowBlurEnabledListener = enabled -> {
                    mCrossWindowBlurEnabled = enabled;
                    updateBackgroundBlurRadius();
                };
                // The executor to receive callback {@link mCrossWindowBlurEnabledListener}. It
                // should be the executor for this {@link DecorView}'s ui thread (not necessarily
                // the main thread).
                final Executor executor = Looper.myLooper() == Looper.getMainLooper()
                        ? getContext().getMainExecutor()
                        : new HandlerExecutor(new Handler(Looper.myLooper()));
                getContext().getSystemService(WindowManager.class)
                        .addCrossWindowBlurEnabledListener(
                                executor, mCrossWindowBlurEnabledListener);
                getViewTreeObserver().addOnPreDrawListener(mBackgroundBlurOnPreDrawListener);
            } else {
                updateBackgroundBlurRadius();
            }
        } else if (mCrossWindowBlurEnabledListener != null) {
            updateBackgroundBlurRadius();
            removeBackgroundBlurDrawable();
        }
    }

    void removeBackgroundBlurDrawable() {
        if (mCrossWindowBlurEnabledListener != null) {
            getContext().getSystemService(WindowManager.class)
                    .removeCrossWindowBlurEnabledListener(mCrossWindowBlurEnabledListener);
            mCrossWindowBlurEnabledListener = null;
        }
        getViewTreeObserver().removeOnPreDrawListener(mBackgroundBlurOnPreDrawListener);
        mBackgroundBlurDrawable = null;
        updateBackgroundDrawable();
    }

    @Override
    public Drawable getBackground() {
        return mOriginalBackgroundDrawable;
    }

    private int calculateStatusBarColor(@Appearance int appearance) {
        return calculateBarColor(mWindow.getAttributes().flags, FLAG_TRANSLUCENT_STATUS,
                mSemiTransparentBarColor, mWindow.mStatusBarColor,
                appearance, APPEARANCE_LIGHT_STATUS_BARS,
                mWindow.mEnsureStatusBarContrastWhenTransparent
                        && (mLastSuppressScrimTypes & WindowInsets.Type.statusBars()) == 0,
                false /* movesBarColorToScrim */);
    }

    private int calculateNavigationBarColor(@Appearance int appearance) {
        return calculateBarColor(mWindow.getAttributes().flags, FLAG_TRANSLUCENT_NAVIGATION,
                mSemiTransparentBarColor, mWindow.mNavigationBarColor,
                appearance, APPEARANCE_LIGHT_NAVIGATION_BARS,
                mWindow.mEnsureNavigationBarContrastWhenTransparent
                        && (mLastSuppressScrimTypes & WindowInsets.Type.navigationBars()) == 0,
                mWindow.mEdgeToEdgeEnforced);
    }

    public static int calculateBarColor(int flags, int translucentFlag, int semiTransparentBarColor,
            int barColor, @Appearance int appearance, @Appearance int lightAppearanceFlag,
            boolean ensuresContrast, boolean movesBarColorToScrim) {
        if ((flags & translucentFlag) != 0) {
            return semiTransparentBarColor;
        } else if ((flags & FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS) == 0) {
            return Color.BLACK;
        } else if (ensuresContrast) {
            final int alpha = Color.alpha(barColor);
            if (alpha == 0) {
                boolean light = (appearance & lightAppearanceFlag) != 0;
                return light ? SCRIM_LIGHT : semiTransparentBarColor;
            } else if (movesBarColorToScrim) {
                return (barColor & 0xffffff) | SCRIM_ALPHA;
            }
        } else if (movesBarColorToScrim) {
            return Color.TRANSPARENT;
        }
        return barColor;
    }

    private int getCurrentColor(ColorViewState state) {
        if (state.visible) {
            return state.color;
        } else {
            return 0;
        }
    }

    /**
     * Update a color view
     *
     * @param state the color view to update.
     * @param color the current color to apply.
     * @param dividerColor the current divider color to apply.
     * @param size the current size in the non-parent-matching dimension.
     * @param verticalBar if true the view is attached to a vertical edge, otherwise to a
     *                    horizontal edge,
     * @param sideMargin sideMargin for the color view.
     * @param animate if true, the change will be animated.
     */
    private void updateColorViewInt(final ColorViewState state, int color, int dividerColor,
            int size, boolean verticalBar, boolean seascape, int sideMargin, boolean animate,
            boolean force, @InsetsType int requestedVisibleTypes) {
        final @InsetsType int type = state.attributes.insetsType;
        state.present = state.attributes.isPresent(
                (requestedVisibleTypes & type) != 0 || (mLastForceConsumingTypes & type) != 0,
                mWindow.getAttributes().flags, force);
        boolean show = state.attributes.isVisible(state.present, color,
                mWindow.getAttributes().flags, force);
        boolean showView = show && size > 0;

        boolean visibilityChanged = false;
        View view = state.view;

        int resolvedHeight = verticalBar ? LayoutParams.MATCH_PARENT : size;
        int resolvedWidth = verticalBar ? size : LayoutParams.MATCH_PARENT;
        int resolvedGravity = verticalBar
                ? (seascape ? state.attributes.seascapeGravity : state.attributes.horizontalGravity)
                : state.attributes.verticalGravity;

        if (view == null) {
            if (showView) {
                state.view = view = new View(mContext);
                setColor(view, color, dividerColor, verticalBar, seascape);
                view.setTransitionName(state.attributes.transitionName);
                view.setId(state.attributes.id);
                visibilityChanged = true;
                view.setVisibility(INVISIBLE);
                state.targetVisibility = VISIBLE;

                LayoutParams lp = new LayoutParams(resolvedWidth, resolvedHeight,
                        resolvedGravity);
                if (seascape) {
                    lp.leftMargin = sideMargin;
                } else {
                    lp.rightMargin = sideMargin;
                }
                addView(view, lp);
                updateColorViewTranslations();
            }
        } else {
            int vis = showView ? VISIBLE : INVISIBLE;
            visibilityChanged = state.targetVisibility != vis;
            state.targetVisibility = vis;
            LayoutParams lp = (LayoutParams) view.getLayoutParams();
            int rightMargin = seascape ? 0 : sideMargin;
            int leftMargin = seascape ? sideMargin : 0;
            if (lp.height != resolvedHeight || lp.width != resolvedWidth
                    || lp.gravity != resolvedGravity || lp.rightMargin != rightMargin
                    || lp.leftMargin != leftMargin) {
                lp.height = resolvedHeight;
                lp.width = resolvedWidth;
                lp.gravity = resolvedGravity;
                lp.rightMargin = rightMargin;
                lp.leftMargin = leftMargin;
                view.setLayoutParams(lp);
            }
            if (showView) {
                setColor(view, color, dividerColor, verticalBar, seascape);
            }
        }
        if (visibilityChanged) {
            view.animate().cancel();
            if (animate) {
                if (showView) {
                    if (view.getVisibility() != VISIBLE) {
                        view.setVisibility(VISIBLE);
                        view.setAlpha(0.0f);
                    }
                    view.animate().alpha(1.0f).setInterpolator(mShowInterpolator).
                            setDuration(mBarEnterExitDuration);
                } else {
                    view.animate().alpha(0.0f).setInterpolator(mHideInterpolator)
                            .setDuration(mBarEnterExitDuration)
                            .withEndAction(new Runnable() {
                                @Override
                                public void run() {
                                    state.view.setAlpha(1.0f);
                                    state.view.setVisibility(INVISIBLE);
                                }
                            });
                }
            } else {
                view.setAlpha(1.0f);
                view.setVisibility(showView ? VISIBLE : INVISIBLE);
            }
        }
        state.visible = show;
        state.color = color;
    }

    private static void setColor(View v, int color, int dividerColor, boolean verticalBar,
            boolean seascape) {
        if (dividerColor != 0) {
            final Pair<Boolean, Boolean> dir = (Pair<Boolean, Boolean>) v.getTag();
            if (dir == null || dir.first != verticalBar || dir.second != seascape) {
                final int size = Math.round(
                        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 1,
                                v.getContext().getResources().getDisplayMetrics()));
                // Use an inset to make the divider line on the side that faces the app.
                final InsetDrawable d = new InsetDrawable(new ColorDrawable(color),
                        verticalBar && !seascape ? size : 0,
                        !verticalBar ? size : 0,
                        verticalBar && seascape ? size : 0, 0);
                v.setBackground(new LayerDrawable(new Drawable[] {
                        new ColorDrawable(dividerColor), d }));
                v.setTag(new Pair<>(verticalBar, seascape));
            } else {
                final LayerDrawable d = (LayerDrawable) v.getBackground();
                final InsetDrawable inset = ((InsetDrawable) d.getDrawable(1));
                ((ColorDrawable) inset.getDrawable()).setColor(color);
                ((ColorDrawable) d.getDrawable(0)).setColor(dividerColor);
            }
        } else {
            v.setTag(null);
            v.setBackgroundColor(color);
        }
    }

    private void updateColorViewTranslations() {
        // Put the color views back in place when they get moved off the screen
        // due to the the ViewRootImpl panning.
        int rootScrollY = mRootScrollY;
        if (mStatusColorViewState.view != null) {
            mStatusColorViewState.view.setTranslationY(rootScrollY > 0 ? rootScrollY : 0);
        }
        if (mNavigationColorViewState.view != null) {
            mNavigationColorViewState.view.setTranslationY(rootScrollY < 0 ? rootScrollY : 0);
        }
    }



    /**
     * Overrides the view outline when the activity enters picture-in-picture to ensure that it has
     * an opaque shadow even if the window background is completely transparent. This only applies
     * to activities that are currently the task root.
     */
    public void updatePictureInPictureOutlineProvider(boolean isInPictureInPictureMode) {
        if (mIsInPictureInPictureMode == isInPictureInPictureMode) {
            return;
        }

        if (isInPictureInPictureMode) {
            final Window.WindowControllerCallback callback =
                    mWindow.getWindowControllerCallback();
            if (callback != null && callback.isTaskRoot()) {
                // Call super implementation directly as we don't want to save the PIP outline
                // provider to be restored
                super.setOutlineProvider(PIP_OUTLINE_PROVIDER);
            }
        } else {
            // Restore the previous outline provider
            if (getOutlineProvider() != mLastOutlineProvider) {
                setOutlineProvider(mLastOutlineProvider);
            }
        }
        mIsInPictureInPictureMode = isInPictureInPictureMode;
    }

    @Override
    public void setOutlineProvider(ViewOutlineProvider provider) {
        super.setOutlineProvider(provider);

        // Save the outline provider set to ensure that we can restore when the activity leaves PiP
        mLastOutlineProvider = provider;
    }

    private void drawableChanged() {
        if (mChanging) {
            return;
        }

        // Fields can be null if super constructor calls setBackgroundDrawable.
        Rect framePadding = mFramePadding != null ? mFramePadding : new Rect();
        Rect backgroundPadding = mBackgroundPadding != null ? mBackgroundPadding : new Rect();

        setPadding(framePadding.left + backgroundPadding.left,
                framePadding.top + backgroundPadding.top,
                framePadding.right + backgroundPadding.right,
                framePadding.bottom + backgroundPadding.bottom);
        requestLayout();
        invalidate();

        int opacity = PixelFormat.OPAQUE;
        final WindowConfiguration winConfig = getResources().getConfiguration().windowConfiguration;
        final boolean renderShadowsInCompositor = mWindow.mRenderShadowsInCompositor;
        // If we draw shadows in the compositor we don't need to force the surface to be
        // translucent.
        if (winConfig.hasWindowShadow() && !renderShadowsInCompositor) {
            // If the window has a shadow, it must be translucent.
            opacity = PixelFormat.TRANSLUCENT;
        } else{
            // Note: If there is no background, we will assume opaque. The
            // common case seems to be that an application sets there to be
            // no background so it can draw everything itself. For that,
            // we would like to assume OPAQUE and let the app force it to
            // the slower TRANSLUCENT mode if that is really what it wants.
            Drawable bg = getBackground();
            Drawable fg = getForeground();
            if (bg != null) {
                if (fg == null) {
                    opacity = bg.getOpacity();
                } else if (framePadding.left <= 0 && framePadding.top <= 0
                        && framePadding.right <= 0 && framePadding.bottom <= 0) {
                    // If the frame padding is zero, then we can be opaque
                    // if either the frame -or- the background is opaque.
                    int fop = fg.getOpacity();
                    int bop = bg.getOpacity();
                    if (false)
                        Log.v(mLogTag, "Background opacity: " + bop + ", Frame opacity: " + fop);
                    if (fop == PixelFormat.OPAQUE || bop == PixelFormat.OPAQUE) {
                        opacity = PixelFormat.OPAQUE;
                    } else if (fop == PixelFormat.UNKNOWN) {
                        opacity = bop;
                    } else if (bop == PixelFormat.UNKNOWN) {
                        opacity = fop;
                    } else {
                        opacity = Drawable.resolveOpacity(fop, bop);
                    }
                } else {
                    // For now we have to assume translucent if there is a
                    // frame with padding... there is no way to tell if the
                    // frame and background together will draw all pixels.
                    if (false)
                        Log.v(mLogTag, "Padding: " + mFramePadding);
                    opacity = PixelFormat.TRANSLUCENT;
                }
            }
            if (false)
                Log.v(mLogTag, "Background: " + bg + ", Frame: " + fg);
        }

        if (false)
            Log.v(mLogTag, "Selected default opacity: " + opacity);

        mDefaultOpacity = opacity;
        if (mFeatureId < 0) {
            mWindow.setDefaultWindowFormat(opacity);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);

        // If the user is chording a menu shortcut, release the chord since
        // this window lost focus
        if (mWindow.hasFeature(Window.FEATURE_OPTIONS_PANEL) && !hasWindowFocus
                && mWindow.mPanelChordingKey != 0) {
            mWindow.closePanel(Window.FEATURE_OPTIONS_PANEL);
        }

        final Window.Callback cb = mWindow.getCallback();
        if (cb != null && !mWindow.isDestroyed() && mFeatureId < 0) {
            cb.onWindowFocusChanged(hasWindowFocus);
        }

        mActionModeController.onWindowFocusChanged(hasWindowFocus);

        updateElevation();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();

        final Window.Callback cb = mWindow.getCallback();
        if (cb != null && !mWindow.isDestroyed() && mFeatureId < 0) {
            cb.onAttachedToWindow();
        }

        if (mFeatureId == -1) {
            /*
             * The main window has been attached, try to restore any panels
             * that may have been open before. This is called in cases where
             * an activity is being killed for configuration change and the
             * menu was open. When the activity is recreated, the menu
             * should be shown again.
             */
            mWindow.openPanelsAfterRestore();
        }

        if (!mWindowResizeCallbacksAdded) {
            // If there is no window callback installed there was no window set before. Set it now.
            // Note that our ViewRootImpl object will not change.
            getViewRootImpl().addWindowCallbacks(this);
            mWindowResizeCallbacksAdded = true;
        }

        updateBackgroundBlurRadius();

        mWindow.onViewRootImplSet(getViewRootImpl());
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelPhase2Check();
        super.onDetachedFromWindow();

        final Window.Callback cb = mWindow.getCallback();
        if (cb != null && mFeatureId < 0) {
            cb.onDetachedFromWindow();
        }

        if (mWindow.mDecorContentParent != null) {
            mWindow.mDecorContentParent.dismissPopups();
        }

        mActionModeController.onDetachedFromWindow();

        removeBackgroundBlurDrawable();

        PhoneWindow.PanelFeatureState st = mWindow.getPanelState(Window.FEATURE_OPTIONS_PANEL, false);
        if (st != null && st.menu != null && mFeatureId < 0) {
            st.menu.close();
        }

        if (mWindowResizeCallbacksAdded) {
            getViewRootImpl().removeWindowCallbacks(this);
            mWindowResizeCallbacksAdded = false;
        }

        mPendingInsetsController.detach();
    }

    @Override
    public void onCloseSystemDialogs(String reason) {
        if (mFeatureId >= 0) {
            mWindow.closeAllPanels();
        }
    }

    public android.view.SurfaceHolder.Callback2 willYouTakeTheSurface() {
        return mFeatureId < 0 ? mWindow.mTakeSurfaceCallback : null;
    }

    public InputQueue.Callback willYouTakeTheInputQueue() {
        return mFeatureId < 0 ? mWindow.mTakeInputQueueCallback : null;
    }

    public void setSurfaceType(int type) {
        mWindow.setType(type);
    }

    public void setSurfaceFormat(int format) {
        mWindow.setFormat(format);
    }

    public void setSurfaceKeepScreenOn(boolean keepOn) {
        if (keepOn) mWindow.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else mWindow.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    @Override
    public void onRootViewScrollYChanged(int rootScrollY) {
        mRootScrollY = rootScrollY;
        updateColorViewTranslations();
    }

    @Override
    public PendingInsetsController providePendingInsetsController() {
        return mPendingInsetsController;
    }



    void setWindow(PhoneWindow phoneWindow) {
        mWindow = phoneWindow;
        mActionModeController.setWindow(phoneWindow);
        Context context = getContext();
        if (context instanceof DecorContext) {
            DecorContext decorContext = (DecorContext) context;
            decorContext.setPhoneWindow(mWindow);
        }
        if (mPendingWindowBackground != null) {
            Drawable background = mPendingWindowBackground;
            mPendingWindowBackground = null;
            setWindowBackground(background);
        }
    }

    @Override
    public Resources getResources() {
        // Make sure the Resources object is propogated from the Context since it can be updated in
        // the Context object.
        return getContext().getResources();
    }

    @Override
    protected void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);

        initializeElevation();

        ViewRootImpl viewRootImpl = getViewRootImpl();
        if (viewRootImpl != null) {
            viewRootImpl.getOnBackInvokedDispatcher().onConfigurationChanged(newConfig);
        }
    }

    @Override
    public void onMovedToDisplay(int displayId, Configuration config) {
        super.onMovedToDisplay(displayId, config);
        // Have to explicitly update displayId because it may use DecorContext
        getContext().updateDisplay(displayId);
    }

    /**
     * Determines if the workspace is entirely covered by the window.
     * @return {@code true} when the window is filling the entire screen/workspace.
     **/
    private boolean isFillingScreen(Configuration config) {
        final boolean isFullscreen = config.windowConfiguration.getWindowingMode()
                == WindowConfiguration.WINDOWING_MODE_FULLSCREEN;
        return isFullscreen && (0 != ((getWindowSystemUiVisibility() | getSystemUiVisibility())
                & View.SYSTEM_UI_FLAG_FULLSCREEN));
    }

    void onResourcesLoaded(LayoutInflater inflater, int layoutResource) {
        final View root = inflater.inflate(layoutResource, null);

        // Put it below the color views.
        addView(root, 0, new ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        mContentRoot = (ViewGroup) root;
        initializeElevation();
    }

    void clearContentView() {
        for (int i = getChildCount() - 1; i >= 0; i--) {
            View v = getChildAt(i);
            if (v != mStatusColorViewState.view && v != mNavigationColorViewState.view) {
                removeViewAt(i);
            }
        }
    }

    @Override
    public void onWindowDragResizeStart() {
        if (mWindow.isDestroyed()) {
            // If the owner's window is gone, we should not be able to come here anymore.
            return;
        }
        getViewRootImpl().requestInvalidateRootRenderNode();
    }

    @Override
    public void onWindowDragResizeEnd() {
        updateColorViews(null /* insets */, false);
        getViewRootImpl().requestInvalidateRootRenderNode();
    }

    @Override
    public boolean onContentDrawn(int offsetX, int offsetY, int sizeX, int sizeY) {
        return false;
    }

    @Override
    public void onRequestDraw(boolean reportNextDraw) {
        if (!reportNextDraw) {
            return;
        }
        // If render thread is gone, just report immediately.
        if (isAttachedToWindow()) {
            getViewRootImpl().reportDrawFinish();
        }
    }

    @Override
    public void onPostDraw(RecordingCanvas canvas) {
        drawLegacyNavigationBarBackground(canvas);
    }

    private void drawLegacyNavigationBarBackground(RecordingCanvas canvas) {
        if (!mDrawLegacyNavigationBarBackground || mDrawLegacyNavigationBarBackgroundHandled) {
            return;
        }
        View v = mNavigationColorViewState.view;
        if (v == null) {
            return;
        }
        canvas.drawRect(v.getLeft(), v.getTop(), v.getRight(), v.getBottom(),
                mLegacyNavigationBarBackgroundPaint);
    }

    /**
     * The elevation gets set for the first time and the framework needs to be informed that
     * the surface layer gets created with the shadow size in mind.
     */
    private void initializeElevation() {
        // TODO(skuhne): Call setMaxElevation here accordingly after b/22668382 got fixed.
        mAllowUpdateElevation = false;
        updateElevation();
    }

    private void updateElevation() {
        final int windowingMode =
                getResources().getConfiguration().windowConfiguration.getWindowingMode();
        final boolean renderShadowsInCompositor = mWindow.mRenderShadowsInCompositor;
        // If rendering shadows in the compositor, don't set an elevation on the view
        if (renderShadowsInCompositor) {
            return;
        }
        float elevation = 0;
        final boolean wasAdjustedForStack = mElevationAdjustedForStack;
        // Do not use a shadow when we are in resizing mode (mBackdropFrameRenderer not null)
        // since the shadow is bound to the content size and not the target size.
        if (windowingMode == WINDOWING_MODE_FREEFORM) {
            elevation = hasWindowFocus() ?
                    DECOR_SHADOW_FOCUSED_HEIGHT_IN_DIP : DECOR_SHADOW_UNFOCUSED_HEIGHT_IN_DIP;
            // Add a maximum shadow height value to the top level view.
            // Note that pinned stack doesn't have focus
            // so maximum shadow height adjustment isn't needed.
            // TODO(skuhne): Remove this if clause once b/22668382 got fixed.
            if (!mAllowUpdateElevation) {
                elevation = DECOR_SHADOW_FOCUSED_HEIGHT_IN_DIP;
            }
            // Convert the DP elevation into physical pixels.
            elevation = dipToPx(elevation);
            mElevationAdjustedForStack = true;
        } else {
            mElevationAdjustedForStack = false;
        }

        // Don't change the elevation if we didn't previously adjust it for the stack it was in
        // or it didn't change.
        if ((wasAdjustedForStack || mElevationAdjustedForStack) && getElevation() != elevation) {
            mWindow.setElevation(elevation);
        }
    }

    /**
     * Converts a DIP measure into physical pixels.
     * @param dip The dip value.
     * @return Returns the number of pixels.
     */
    private float dipToPx(float dip) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dip,
                getResources().getDisplayMetrics());
    }

    private static String getTitleSuffix(WindowManager.LayoutParams params) {
        if (params == null) {
            return "";
        }
        final String[] split = params.getTitle().toString().split("\\.");
        if (split.length > 0) {
            return split[split.length - 1];
        } else {
            return "";
        }
    }

    void updateLogTag(WindowManager.LayoutParams params) {
        mLogTag = TAG + "[" + getTitleSuffix(params) + "]";
    }

    /**
     * @hide
     */
    @Override
    public void requestKeyboardShortcuts(List<KeyboardShortcutGroup> list, int deviceId) {
        final PanelFeatureState st = mWindow.getPanelState(FEATURE_OPTIONS_PANEL, false);
        final Menu menu = st != null ? st.menu : null;
        if (!mWindow.isDestroyed() && mWindow.getCallback() != null) {
            mWindow.getCallback().onProvideKeyboardShortcuts(list, menu, deviceId);
        }
    }

    @Override
    public void dispatchPointerCaptureChanged(boolean hasCapture) {
        Log.i("fde_DecorView", "dispatchPointerCaptureChanged hasCapture: " + hasCapture);
        super.dispatchPointerCaptureChanged(hasCapture);
        if (!mWindow.isDestroyed() && mWindow.getCallback() != null) {
            mWindow.getCallback().onPointerCaptureChanged(hasCapture);
        }

        if (mOpenfdeWindow != null) {
            try {
                mOpenfdeWindow.setPointerCapture(getContext().getPackageName(), hasCapture);
            } catch (RemoteException ignored) {}
        }
    }

    @Override
    public int getAccessibilityViewId() {
        return AccessibilityNodeInfo.ROOT_ITEM_ID;
    }

    @Override
    public WindowInsetsController getWindowInsetsController() {
        if (isAttachedToWindow()) {
            return super.getWindowInsetsController();
        } else {
            return mPendingInsetsController;
        }
    }

    public interface AppJankStatsCallback {
        /**
         * Called when app jank stats are being reported to the platform or when a widget needs
         * to obtain a reference to the JankTracker instance to update states.
         */
        JankTracker getAppJankTracker();
    }

    public void setAppJankStatsCallback(AppJankStatsCallback
            jankStatsReportedCallback) {
        mAppJankStatsCallback = jankStatsReportedCallback;
    }

    @Override
    @FlaggedApi(android.app.jank.Flags.FLAG_DETAILED_APP_JANK_METRICS_API)
    public void reportAppJankStats(@NonNull AppJankStats appJankStats) {
        if (mAppJankStatsCallback != null) {
            JankTracker jankTracker = mAppJankStatsCallback.getAppJankTracker();
            if (jankTracker != null) {
                jankTracker.mergeAppJankStats(appJankStats);
            }
        }
    }

    @Override
    public @Nullable JankTracker getJankTracker() {
        if (mAppJankStatsCallback != null) {
            return mAppJankStatsCallback.getAppJankTracker();
        }
        return null;
    }

    @Override
    public String toString() {
        return super.toString() + "[" + getTitleSuffix(mWindow.getAttributes()) + "]";
    }

    private static class ColorViewState {
        View view = null;
        int targetVisibility = View.INVISIBLE;
        boolean present = false;
        boolean visible;
        int color;

        final ColorViewAttributes attributes;

        ColorViewState(ColorViewAttributes attributes) {
            this.attributes = attributes;
        }
    }

    public static class ColorViewAttributes {

        final int id;
        final int translucentFlag;
        final int verticalGravity;
        final int horizontalGravity;
        final int seascapeGravity;
        final String transitionName;
        final @InsetsType int insetsType;

        private ColorViewAttributes(int translucentFlag, int verticalGravity, int horizontalGravity,
                int seascapeGravity, String transitionName, int id, @InsetsType int insetsType) {
            this.id = id;
            this.translucentFlag = translucentFlag;
            this.verticalGravity = verticalGravity;
            this.horizontalGravity = horizontalGravity;
            this.seascapeGravity = seascapeGravity;
            this.transitionName = transitionName;
            this.insetsType = insetsType;
        }

        public boolean isPresent(boolean requestedVisible, int windowFlags, boolean force) {
            return requestedVisible
                    && ((windowFlags & FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS) != 0 || force);
        }

        public boolean isVisible(boolean present, int color, int windowFlags, boolean force) {
            return present
                    && Color.alpha(color) != 0
                    && ((windowFlags & translucentFlag) == 0 || force);
        }

        public boolean isVisible(@InsetsType int requestedVisibleTypes, int color, int windowFlags,
                boolean force) {
            final boolean requestedVisible = (requestedVisibleTypes & insetsType) != 0;
            final boolean present = isPresent(requestedVisible, windowFlags, force);
            return isVisible(present, color, windowFlags, force);
        }
    }


}
