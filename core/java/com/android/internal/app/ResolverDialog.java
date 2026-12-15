/*
 * Copyright (C) 2008 The Android Open Source Project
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

package com.android.internal.app;

import static android.Manifest.permission.INTERACT_ACROSS_PROFILES;
import static android.app.admin.DevicePolicyResources.Strings.Core.FORWARD_INTENT_TO_PERSONAL;
import static android.app.admin.DevicePolicyResources.Strings.Core.FORWARD_INTENT_TO_WORK;
import static android.app.admin.DevicePolicyResources.Strings.Core.MINIRESOLVER_OPEN_IN_PERSONAL;
import static android.app.admin.DevicePolicyResources.Strings.Core.MINIRESOLVER_OPEN_IN_WORK;
import static android.app.admin.DevicePolicyResources.Strings.Core.MINIRESOLVER_USE_PERSONAL_BROWSER;
import static android.app.admin.DevicePolicyResources.Strings.Core.MINIRESOLVER_USE_WORK_BROWSER;
import static android.app.admin.DevicePolicyResources.Strings.Core.RESOLVER_CANT_ACCESS_PERSONAL;
import static android.app.admin.DevicePolicyResources.Strings.Core.RESOLVER_CANT_ACCESS_WORK;
import static android.app.admin.DevicePolicyResources.Strings.Core.RESOLVER_CROSS_PROFILE_BLOCKED_TITLE;
import static android.app.admin.DevicePolicyResources.Strings.Core.RESOLVER_PERSONAL_TAB;
import static android.app.admin.DevicePolicyResources.Strings.Core.RESOLVER_PERSONAL_TAB_ACCESSIBILITY;
import static android.app.admin.DevicePolicyResources.Strings.Core.RESOLVER_WORK_PROFILE_NOT_SUPPORTED;
import static android.app.admin.DevicePolicyResources.Strings.Core.RESOLVER_WORK_TAB;
import static android.app.admin.DevicePolicyResources.Strings.Core.RESOLVER_WORK_TAB_ACCESSIBILITY;
import static android.content.Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT;
import static android.content.Intent.FLAG_ACTIVITY_NEW_TASK;
import static android.content.PermissionChecker.PID_UNKNOWN;
import static android.security.Flags.preventIntentRedirect;
import static android.service.chooser.Flags.resolverRespectAutoLaunchSingleChoice;
import static android.stats.devicepolicy.nano.DevicePolicyEnums.RESOLVER_EMPTY_STATE_NO_SHARING_TO_PERSONAL;
import static android.stats.devicepolicy.nano.DevicePolicyEnums.RESOLVER_EMPTY_STATE_NO_SHARING_TO_WORK;
import static android.view.WindowManager.LayoutParams.SYSTEM_FLAG_HIDE_NON_SYSTEM_OVERLAY_WINDOWS;

import static com.android.internal.annotations.VisibleForTesting.Visibility.PROTECTED;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.annotation.StringRes;
import android.annotation.UiThread;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.ActivityThread;
import android.app.Dialog;
import android.app.VoiceInteractor;
import android.app.VoiceInteractor.PickOptionRequest;
import android.app.VoiceInteractor.PickOptionRequest.Option;
import android.app.VoiceInteractor.Prompt;
import android.app.admin.DevicePolicyEventLogger;
import android.app.admin.DevicePolicyManager;
import android.app.admin.DevicePolicyResourcesManager;
import android.compat.annotation.UnsupportedAppUsage;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.PermissionChecker;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.PackageManager.NameNotFoundException;
import android.content.pm.ResolveInfo;
import android.content.pm.UserInfo;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.content.res.TypedArray;
import android.database.DataSetObserver;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.AsyncTask;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PatternMatcher;
import android.os.Process;
import android.os.RemoteException;
import android.os.StrictMode;
import android.os.Trace;
import android.os.UserHandle;
import android.os.UserManager;
import android.provider.MediaStore;
import android.provider.Settings;
import android.stats.devicepolicy.DevicePolicyEnums;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.Slog;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.PointerIcon;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewGroup.LayoutParams;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ListAdapter;
import android.widget.ListView;
import android.widget.Space;
import android.widget.Switch;
import android.widget.TabHost;
import android.widget.TabWidget;
import android.widget.TextView;
import android.widget.Toast;

import com.android.internal.R;
import com.android.internal.annotations.VisibleForTesting;
import com.android.internal.app.AbstractMultiProfilePagerAdapter.CompositeEmptyStateProvider;
import com.android.internal.app.AbstractMultiProfilePagerAdapter.CrossProfileIntentsChecker;
import com.android.internal.app.AbstractMultiProfilePagerAdapter.EmptyStateProvider;
import com.android.internal.app.AbstractMultiProfilePagerAdapter.MyUserIdProvider;
import com.android.internal.app.AbstractMultiProfilePagerAdapter.OnSwitchOnWorkSelectedListener;
import com.android.internal.app.AbstractMultiProfilePagerAdapter.Profile;
import com.android.internal.app.AbstractMultiProfilePagerAdapter.QuietModeManager;
import com.android.internal.app.NoCrossProfileEmptyStateProvider.DevicePolicyBlockerEmptyState;
import com.android.internal.app.chooser.ChooserTargetInfo;
import com.android.internal.app.chooser.DisplayResolveInfo;
import com.android.internal.app.chooser.TargetInfo;
import com.android.internal.content.PackageMonitor;
import com.android.internal.logging.MetricsLogger;
import com.android.internal.logging.nano.MetricsProto;
import com.android.internal.util.LatencyTracker;
import com.android.internal.widget.DismissableView;
import com.android.internal.widget.ResolverDrawerLayout;
import com.android.internal.widget.ViewPager;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Dialog-based counterpart of {@link ResolverActivity}.
 *
 * <p>This dialog is displayed when the system attempts to start an Intent for which there is
 * more than one matching activity, allowing the user to decide which to go to.  It reuses the
 * whole resolution pipeline of {@link ResolverActivity} (multi profile tabs, mini resolver,
 * package monitors, metrics, etc.) but renders and lives as a floating {@link Dialog} instead of
 * an Activity.
 *
 * <p>Because a {@code Dialog} has no Activity-scoped facilities ({@code getIntent()}, {@code
 * finish()}, {@code startActivityAsCaller()}, ...), the hosting context is captured on creation:
 * <ul>
 *     <li>If the context supplied to the constructor is an {@link Activity}, it is kept as the
 *     host used for target launching and voice interaction.</li>
 *     <li>Otherwise the dialog falls back to launching targets directly from the context.</li>
 * </ul>
 *
 * <p>Usage: {@code ResolverDialog.show(activity, intent);}
 */
@UiThread
public class ResolverDialog extends Dialog implements
        ResolverListAdapter.ResolverListCommunicator {

    // ========================================================================
    // Dialog infrastructure
    // ========================================================================

    /** The raw intent that started the resolution (analog of {@code Activity#getIntent()}). */
    @NonNull
    private final Intent mRawIntent;

    /**
     * The hosting activity used to launch targets with Activity-scoped APIs
     * ({@code startActivityAsCaller}, voice interaction, ...). May be {@code null} when the
     * dialog is created from a non-Activity context.
     */
    @Nullable
    private Activity mHostActivity;

    /** True once the dialog has been dismissed, analogous to {@code Activity#isFinishing()}. */
    private boolean mDismissed;

    /** Main-thread handler used to dismiss a dialog whose window has not been shown yet. */
    private final Handler mUiHandler = new Handler(Looper.getMainLooper());

    /** Parameters captured by the constructor, consumed by {@link #onCreate(Bundle)}. */
    @Nullable
    private CharSequence mInitialTitle;
    private int mInitialDefaultTitleRes;
    @Nullable
    private Intent[] mInitialIntents;
    @Nullable
    private List<ResolveInfo> mInitialResolveInfos;
    private boolean mInitialSupportsAlwaysUseOption;

    /** Effective window title, updated by {@link #setTitle(CharSequence)}. */
    @Nullable
    private CharSequence mTitleText;

    @UnsupportedAppUsage
    public ResolverDialog(@NonNull Context context, @NonNull Intent intent) {
        this(context, intent, null, 0, null, null, true);
        // Safe forwarding mode is enabled by default through the primary entry point,
        // mirroring ResolverActivity.onCreate(Bundle).
        setSafeForwardingMode(true);
    }

    protected ResolverDialog(@NonNull Context context, @NonNull Intent intent,
            @Nullable CharSequence title, int defaultTitleRes, @Nullable Intent[] initialIntents,
            @Nullable List<ResolveInfo> rList, boolean supportsAlwaysUseOption) {
        // The dialog chrome follows the system day/night theme: the resolver_dialog_* colors
        // have light values in values/ and dark values in values-night, so the dialog renders
        // with whatever uiMode the given context is in (no forced night mode). A system theme
        // change recreates the host activity (uiMode is not in its configChanges), which
        // dismisses and re-shows the dialog with the new configuration.
        super(withNightConfiguration(context), R.style.Theme_DeviceDefault_ResolverDialog);
        mRawIntent = new Intent(intent);
        if (context instanceof Activity) {
            mHostActivity = (Activity) context;
        }
        mInitialTitle = title;
        mInitialDefaultTitleRes = defaultTitleRes;
        mInitialIntents = initialIntents;
        mInitialResolveInfos = rList;
        mInitialSupportsAlwaysUseOption = supportsAlwaysUseOption;
    }

    /**
     * Create and show a resolver dialog for the given intent.
     *
     * <p>When {@code context} is an {@link Activity}, the dialog is presented as a window of
     * that activity. Two things are required for that:
     * <ul>
     *     <li>the activity window must already be attached, because the dialog's window token
     *     comes from the activity. Right after {@code Activity#onCreate} that token is still
     *     {@code null}, so showing directly there fails with {@code "token null is not valid;
     *     is your activity running?"}. The show is therefore deferred until the activity's
     *     decor view is attached (next frame, well before the user can interact).</li>
     *     <li>the token must be forwarded explicitly: the dialog may be built from a context
     *     that is not the activity itself, and such a context does not carry the activity's
     *     window manager, so the activity token is copied onto the dialog's window right before
     *     it is shown (see {@link #showWithActivityToken}).</li>
     * </ul>
     *
     * @param context a Context (preferably an Activity) used to build and host the dialog window
     * @param intent  the intent to resolve
     * @return the newly created resolver dialog (already visible, or shown once the activity
     *         window is attached)
     */
    public static ResolverDialog show(@NonNull Context context, @NonNull Intent intent) {
        ResolverDialog dialog = new ResolverDialog(context, intent);
        if (context instanceof Activity activity) {
            final View decor = activity.getWindow().getDecorView();
            if (decor.getWindowToken() == null) {
                // Window not attached yet: queue the show and flush it as soon as the decor
                // is attached to the window manager.
                decor.post(() -> {
                    if (!activity.isFinishing() && !activity.isDestroyed()) {
                        showWithActivityToken(activity, dialog);
                    }
                });
            } else {
                showWithActivityToken(activity, dialog);
            }
            return dialog;
        }
        dialog.show();
        return dialog;
    }

    /**
     * Shows {@code dialog} attached to {@code activity}'s window.
     *
     * <p>A {@link Dialog} must be added with the hosting activity's window token, which is only
     * assigned once the activity window itself has been added to the window manager (which takes
     * place in {@code ActivityThread#handleResumeActivity}, after {@code onCreate}). A dialog
     * normally inherits that token implicitly through the activity's window manager; the
     * {@link ResolverDialog} may be created from a context that has no link to the activity
     * window, so without this explicit copy {@code Dialog#show()} would fail with
     * {@code "token null is not valid"}.
     */
    private static void showWithActivityToken(@NonNull Activity activity,
            @NonNull ResolverDialog dialog) {
        final IBinder token = activity.getWindow().getAttributes().token;
        if (token != null) {
            dialog.getWindow().getAttributes().token = token;
        }
        dialog.show();
    }

        /**
          * Forces the night UI mode on {@code context} when it is not already in night mode, so that
          * the desktop-style dark design (material colors, icons, ...) renders consistently
          * regardless of the device's day/night setting.
          */
        @NonNull
       private static Context withNightConfiguration(@NonNull Context context) {
        final Configuration config =
                        new Configuration(context.getResources().getConfiguration());
            if ((config.uiMode & Configuration.UI_MODE_NIGHT_MASK)
                            != Configuration.UI_MODE_NIGHT_NO) {
                config.uiMode = (config.uiMode & ~Configuration.UI_MODE_NIGHT_MASK)
                                    | Configuration.UI_MODE_NIGHT_NO;
                return context.createConfigurationContext(config);
            }
            return context;
        }


    /**
     * Returns the theme used to present the resolver window.
     *
     * <p>Note: unlike in {@link ResolverActivity} this is applied at construction time (a
     * {@link Dialog} has no {@code setTheme()}), so it cannot be overridden before showing.
     */
    protected int appliedThemeResId() {
        return R.style.Theme_DeviceDefault_ResolverDialog;
    }

    /** Dismiss (and forget) the dialog. Safe to call before the dialog has been shown. */
    @Override
    public void dismiss() {
        if (mDismissed) {
            return;
        }
        mDismissed = true;
        if (isShowing()) {
            super.dismiss();
        } else {
            // The window is not attached yet (e.g. we are still inside onCreate).
            // Dismiss it right after show() attaches the window.
            mUiHandler.post(this::dismissWhenShown);
        }
    }

    private void dismissWhenShown() {
        if (isShowing()) {
            super.dismiss();
        }
    }

    /** Analog of {@code Activity#finish()}. */
    void finish() {
        dismiss();
    }

    @Override
    public void show() {
        if (mDismissed) {
            return;
        }
        super.show();
        // A floating window's decor resets the layout to WRAP_CONTENT when it is installed
        // (PhoneWindow.generateLayout), which would discard the fixed desktop-card size set in
        // onCreate(). Re-apply it after the window has been added so the card is always the same
        // 500dp x 700dp in both UI_MODE_NIGHT_NO and UI_MODE_NIGHT_YES. Once the window is
        // showing, Dialog forwards the updated attributes to WindowManager.updateViewLayout.
        sizeDialogWindow();
    }

    // ========================================================================
    // Activity / Context shims so the ported logic reads identically
    // ========================================================================

    @NonNull
    private Intent getIntent() {
        return mRawIntent;
    }

    @Nullable
    private Uri getReferrer() {
        return mHostActivity != null ? mHostActivity.getReferrer() : null;
    }

    private int getLaunchedFromUid() {
        return mHostActivity != null ? mHostActivity.getLaunchedFromUid() : Process.myUid();
    }

    @Nullable
    private String getLaunchedFromPackage() {
        return mHostActivity != null ? mHostActivity.getLaunchedFromPackage() : null;
    }

    private boolean isVoiceInteraction() {
        return mHostActivity != null && mHostActivity.isVoiceInteraction();
    }

    @Nullable
    private VoiceInteractor getVoiceInteractor() {
        return mHostActivity != null ? mHostActivity.getVoiceInteractor() : null;
    }

    @Nullable
    private CharSequence getTitle() {
        return mTitleText;
    }

    @Override
    public void setTitle(@Nullable CharSequence title) {
        mTitleText = title;
        if (getWindow() != null) {
            super.setTitle(title);
        }
    }

    private boolean isFinishing() {
        return mDismissed;
    }

    private boolean isDestroyed() {
        return mDismissed;
    }

    private boolean isChangingConfigurations() {
        return mHostActivity != null && mHostActivity.isChangingConfigurations();
    }

    private UserHandle getUser() {
        return getContext().getUser();
    }

    private int getUserId() {
        return getContext().getUserId();
    }

    private <T> T getSystemService(Class<T> serviceClass) {
        return getContext().getSystemService(serviceClass);
    }

    private Object getSystemService(String name) {
        return getContext().getSystemService(name);
    }

    private PackageManager getPackageManager() {
        return getContext().getPackageManager();
    }

    private ContentResolver getContentResolver() {
        return getContext().getContentResolver();
    }

    private Resources getResources() {
        return getContext().getResources();
    }

    private String getString(@StringRes int resId) {
        return getContext().getString(resId);
    }

    private String getString(@StringRes int resId, Object... formatArgs) {
        return getContext().getString(resId, formatArgs);
    }

    private Looper getMainLooper() {
        return getContext().getMainLooper();
    }

    private Context getApplicationContext() {
        return getContext().getApplicationContext();
    }

    // ========================================================================
    // Ported from ResolverActivity
    // ========================================================================

    private boolean mSafeForwardingMode;
    private Button mAlwaysButton;
    private Button mOnceButton;
    protected View mProfileView;
    private int mLastSelected = AbsListView.INVALID_POSITION;
    @Nullable private View mLastSelectedItemView;
    private boolean mResolvingHome = false;
    private String mProfileSwitchMessage;
    private int mLayoutId;
    @VisibleForTesting
    protected final ArrayList<Intent> mIntents = new ArrayList<>();
    private PickTargetOptionRequest mPickOptionRequest;
    private String mReferrerPackage;
    private CharSequence mTitle;
    private int mDefaultTitleResId;
    // This dialog is always the intent picker itself.
    private final boolean mIsIntentPicker = true;
    private View mContainer;

    // Whether this dialog was created with a specialized constructor that predefines a list
    // of resolutions to be displayed for the target intent (as in, e.g., the NFC use case).
    private boolean mHasSubclassSpecifiedResolutions;

    // Whether or not this dialog supports choosing a default handler for the intent.
    @VisibleForTesting
    protected boolean mSupportsAlwaysUseOption;
    // TODO(b/417351080): mResolverDrawerLayout is only used in ChooserActivity. Usage should be
    // refactored to use mContainer.
    protected ResolverDrawerLayout mResolverDrawerLayout;
    @UnsupportedAppUsage
    protected PackageManager mPm;
    protected int mLaunchedFromUid;
    private UserHandle mLaunchedFromUserHandle;

    private static final String TAG = "ResolverDialog";
    private static final boolean DEBUG = false;
    private static final String LAST_SHOWN_TAB_KEY = "last_shown_tab_key";

    private boolean mRegistered;

    protected Insets mSystemWindowInsets = null;
    private Space mFooterSpacer = null;

    /** See {@link #setRetainInOnStop}. */
    private boolean mRetainInOnStop;

    protected static final String METRICS_CATEGORY_RESOLVER = "intent_resolver";
    protected static final String METRICS_CATEGORY_CHOOSER = "intent_chooser";

    /** Tracks if we should ignore future broadcasts telling us the work profile is enabled */
    private boolean mWorkProfileHasBeenEnabled = false;

    @VisibleForTesting
    public static boolean ENABLE_TABBED_VIEW = true;
    private static final String TAB_TAG_PERSONAL = "personal";
    private static final String TAB_TAG_WORK = "work";

    private PackageMonitor mPersonalPackageMonitor;
    private PackageMonitor mWorkPackageMonitor;

    @VisibleForTesting
    protected AbstractMultiProfilePagerAdapter mMultiProfilePagerAdapter;

    protected QuietModeManager mQuietModeManager;

    // Intent extra for connected audio devices
    public static final String EXTRA_IS_AUDIO_CAPTURE_DEVICE = "is_audio_capture_device";

    /**
     * Boolean extra to indicate if Resolver Sheet needs to be started in single user mode.
     */
    protected static final String EXTRA_RESTRICT_TO_SINGLE_USER =
            "com.android.internal.app.ResolverDialog.EXTRA_RESTRICT_TO_SINGLE_USER";

    /**
     * Integer extra to indicate which profile should be automatically selected.
     * <p>Can only be used if there is a work profile.
     * <p>Possible values can be either {@link #PROFILE_PERSONAL} or {@link #PROFILE_WORK}.
     */
    protected static final String EXTRA_SELECTED_PROFILE =
            "com.android.internal.app.ResolverDialog.EXTRA_SELECTED_PROFILE";

    /**
     * {@link UserHandle} extra to indicate the user of the user that the starting intent
     * originated from.
     * <p>This is not necessarily the same as {@link #getUserId()} or {@link UserHandle#myUserId()},
     * as there are edge cases when the intent resolver is launched in the other profile.
     * For example, when we have 0 resolved apps in current profile and multiple resolved
     * apps in the other profile, opening a link from the current profile launches the intent
     * resolver in the other one. b/148536209 for more info.
     */
    static final String EXTRA_CALLING_USER =
            "com.android.internal.app.ResolverDialog.EXTRA_CALLING_USER";

    protected static final int PROFILE_PERSONAL = AbstractMultiProfilePagerAdapter.PROFILE_PERSONAL;
    protected static final int PROFILE_WORK = AbstractMultiProfilePagerAdapter.PROFILE_WORK;

    private BroadcastReceiver mWorkProfileStateReceiver;
    private UserHandle mHeaderCreatorUser;
    private UserHandle mPersonalProfileUserHandle;
    private UserHandle mWorkProfileUserHandle;

    @Nullable
    private OnSwitchOnWorkSelectedListener mOnSwitchOnWorkSelectedListener;

    private UserHandle mCloneProfileUserHandle;
    private UserHandle mTabOwnerUserHandleForLaunch;
    private UserHandle mPrivateProfileUserHandle;

    protected final LatencyTracker mLatencyTracker = getLatencyTracker();

    private LatencyTracker getLatencyTracker() {
        return LatencyTracker.getInstance(getContext());
    }

    /**
     * Get the string resource to be used as a label for the link to the resolver activity for an
     * action.
     *
     * @param action The action to resolve
     *
     * @return The string resource to be used as a label
     */
    public static @StringRes int getLabelRes(String action) {
        return ActionTitle.forAction(action).labelRes;
    }

    private enum ActionTitle {
        VIEW(Intent.ACTION_VIEW,
                com.android.internal.R.string.whichViewApplication,
                com.android.internal.R.string.whichViewApplicationNamed,
                com.android.internal.R.string.whichViewApplicationLabel),
        EDIT(Intent.ACTION_EDIT,
                com.android.internal.R.string.whichEditApplication,
                com.android.internal.R.string.whichEditApplicationNamed,
                com.android.internal.R.string.whichEditApplicationLabel),
        SEND(Intent.ACTION_SEND,
                com.android.internal.R.string.whichSendApplication,
                com.android.internal.R.string.whichSendApplicationNamed,
                com.android.internal.R.string.whichSendApplicationLabel),
        SENDTO(Intent.ACTION_SENDTO,
                com.android.internal.R.string.whichSendToApplication,
                com.android.internal.R.string.whichSendToApplicationNamed,
                com.android.internal.R.string.whichSendToApplicationLabel),
        SEND_MULTIPLE(Intent.ACTION_SEND_MULTIPLE,
                com.android.internal.R.string.whichSendApplication,
                com.android.internal.R.string.whichSendApplicationNamed,
                com.android.internal.R.string.whichSendApplicationLabel),
        CAPTURE_IMAGE(MediaStore.ACTION_IMAGE_CAPTURE,
                com.android.internal.R.string.whichImageCaptureApplication,
                com.android.internal.R.string.whichImageCaptureApplicationNamed,
                com.android.internal.R.string.whichImageCaptureApplicationLabel),
        DEFAULT(null,
                com.android.internal.R.string.whichApplication,
                com.android.internal.R.string.whichApplicationNamed,
                com.android.internal.R.string.whichApplicationLabel),
        HOME(Intent.ACTION_MAIN,
                com.android.internal.R.string.whichHomeApplication,
                com.android.internal.R.string.whichHomeApplicationNamed,
                com.android.internal.R.string.whichHomeApplicationLabel);

        // titles for layout that deals with http(s) intents
        public static final int BROWSABLE_TITLE_RES =
                com.android.internal.R.string.whichOpenLinksWith;
        public static final int BROWSABLE_HOST_TITLE_RES =
                com.android.internal.R.string.whichOpenHostLinksWith;
        public static final int BROWSABLE_HOST_APP_TITLE_RES =
                com.android.internal.R.string.whichOpenHostLinksWithApp;
        public static final int BROWSABLE_APP_TITLE_RES =
                com.android.internal.R.string.whichOpenLinksWithApp;

        public final String action;
        public final int titleRes;
        public final int namedTitleRes;
        public final @StringRes int labelRes;

        ActionTitle(String action, int titleRes, int namedTitleRes, @StringRes int labelRes) {
            this.action = action;
            this.titleRes = titleRes;
            this.namedTitleRes = namedTitleRes;
            this.labelRes = labelRes;
        }

        public static ActionTitle forAction(String action) {
            for (ActionTitle title : values()) {
                if (title != HOME && action != null && action.equals(title.action)) {
                    return title;
                }
            }
            return DEFAULT;
        }
    }

    protected PackageMonitor createPackageMonitor(ResolverListAdapter listAdapter) {
        return new PackageMonitor() {
            @Override
            public void onSomePackagesChanged() {
                listAdapter.handlePackagesChanged();
                updateProfileViewButton();
            }

            @Override
            public boolean onPackageChanged(String packageName, int uid, String[] components) {
                // We care about all package changes, not just the whole package itself which is
                // default behavior.
                return true;
            }
        };
    }

    private Intent makeMyIntent() {
        Intent intent = new Intent(getIntent());
        intent.setComponent(null);
        // The resolver activity is set to be hidden from recent tasks.
        // we don't want this attribute to be propagated to the next activity
        // being launched.  Note that if the original Intent also had this
        // flag set, we are now losing it.  That should be a very rare case
        // and we can live with this.
        intent.setFlags(intent.getFlags() & ~Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);

        // If FLAG_ACTIVITY_LAUNCH_ADJACENT was set, ResolverActivity was opened in the alternate
        // side, which means we want to open the target app on the same side as the resolver.
        if ((intent.getFlags() & FLAG_ACTIVITY_LAUNCH_ADJACENT) != 0) {
            intent.setFlags(intent.getFlags() & ~FLAG_ACTIVITY_LAUNCH_ADJACENT);
        }
        return intent;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // The DeviceDefault.Resolver theme does not define a windowGravity, so a plain Dialog
        // would be positioned by the default (top) gravity. Center the window to match the
        // original ResolverActivity look, which used a centered Material dialog theme.
        getWindow().setGravity(Gravity.CENTER);
        // Size the window like a desktop dialog: a fixed 500dp x 600dp card, centered on
        // screen. The size is constant for every show, regardless of the screen or of which
        // app was used before, so reopening the resolver never changes the card dimensions.
        sizeDialogWindow();
        // Use a specialized prompt when we're handling the 'Home' app startActivity()
        final Intent intent = makeMyIntent();
        final Set<String> categories = intent.getCategories();
        if (Intent.ACTION_MAIN.equals(intent.getAction())
                && categories != null
                && categories.size() == 1
                && categories.contains(Intent.CATEGORY_HOME)) {
            // Note: this field is not set to true in the compatibility version.
            mResolvingHome = true;
        }

        onCreate(savedInstanceState, intent, mInitialTitle, mInitialDefaultTitleRes,
                mInitialIntents, mInitialResolveInfos, mInitialSupportsAlwaysUseOption);
    }

    /**
     * Sizes the dialog window to a fixed desktop-style card of exactly {@code 500dp x
     * 600dp}. The size is applied on every show and is deliberately not clamped to the
     * screen or adjusted for which app initiated the resolution, so the card dimensions
     * stay constant even when the dialog is reopened after an app has already been opened.
     * (This is only respected because the dialog theme keeps the window floating in both
     * day and night modes, see Theme.DeviceDefault.ResolverDialog.) The card layout
     * provides its own rounded, bordered background, so the window background is made
     * transparent.
     */
    private void sizeDialogWindow() {
        final DisplayMetrics metrics = getResources().getDisplayMetrics();
        final int width = (int) (metrics.density * 500f);
        final int height = (int) (metrics.density * 700f);
         // Never overflow the screen: keep a small margin on smaller displays.
        final int sideMargin = (int) (metrics.density * 16f);
        final int screenWidth = metrics.widthPixels - 2 * sideMargin;
        final int screenHeight = metrics.heightPixels - 2 * sideMargin;
        getWindow().setLayout(Math.min(width, screenWidth), Math.min(height, screenHeight));

        getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
    }

    /**
     * Compatibility version for bundled services that use this overload without
     * a default title resource.
     */
    @UnsupportedAppUsage
    protected void onCreate(Bundle savedInstanceState, Intent intent,
            CharSequence title, Intent[] initialIntents,
            List<ResolveInfo> rList, boolean supportsAlwaysUseOption) {
        onCreate(savedInstanceState, intent, title, 0, initialIntents, rList,
                supportsAlwaysUseOption);
    }

    /**
     * Core initialization of the resolver dialog, ported from
     * {@code ResolverActivity#onCreate(Bundle, Intent, CharSequence, int, Intent[], List, boolean)}.
     */
    protected void onCreate(Bundle savedInstanceState, Intent intent,
            CharSequence title, int defaultTitleRes, Intent[] initialIntents,
            List<ResolveInfo> rList, boolean supportsAlwaysUseOption) {
        // The theme is applied while constructing the Dialog (Dialog has no setTheme()).

        mHasSubclassSpecifiedResolutions = (rList != null);

        mQuietModeManager = createQuietModeManager();

        // Determine whether we should show that intent is forwarded
        // from managed profile to owner or other way around.
        setProfileSwitchMessage(intent.getContentUserHint());

        mLaunchedFromUid = getLaunchedFromUid();
        mLaunchedFromUserHandle = UserHandle.getUserHandleForUid(mLaunchedFromUid);
        if (mLaunchedFromUid < 0 || UserHandle.isIsolated(mLaunchedFromUid)) {
            // Gulp!
            finish();
            return;
        }

        mPm = getPackageManager();

        mReferrerPackage = getReferrerPackageName();

        // Add our initial intent as the first item, regardless of what else has already been added.
        mIntents.add(0, new Intent(intent));
        mTitle = title;
        mDefaultTitleResId = defaultTitleRes;

        mSupportsAlwaysUseOption = supportsAlwaysUseOption;
        mPersonalProfileUserHandle = fetchPersonalProfileUserHandle();
        mWorkProfileUserHandle = fetchWorkProfileUserProfile();
        mCloneProfileUserHandle = fetchCloneProfileUserHandle();
        mPrivateProfileUserHandle = fetchPrivateProfileUserHandle();
        mTabOwnerUserHandleForLaunch = fetchTabOwnerUserHandleForLaunch();

        // The last argument of createResolverListAdapter is whether to do special handling
        // of the last used choice to highlight it in the list.  We need to always
        // turn this off when running under voice interaction, since it results in
        // a more complicated UI that the current voice interaction flow is not able
        // to handle. We also turn it off when the work tab is shown to simplify the UX.
        // We also turn it off when clonedProfile is present on the device, because we might have
        // different "last chosen" activities in the different profiles, and PackageManager doesn't
        // provide any more information to help us select between them.
        boolean filterLastUsed = filterLastUsedConfig() && mSupportsAlwaysUseOption
                && !isVoiceInteraction() && !shouldShowTabs() && !hasCloneProfile();
        mMultiProfilePagerAdapter =
                createMultiProfilePagerAdapter(initialIntents, rList, filterLastUsed);
        if (configureContentView()) {
            return;
        }

        mPersonalPackageMonitor = createPackageMonitor(
                mMultiProfilePagerAdapter.getPersonalListAdapter());
        mPersonalPackageMonitor.register(
                getContext(), getMainLooper(), getPersonalProfileUserHandle(), false);
        if (shouldShowTabs()) {
            mWorkPackageMonitor = createPackageMonitor(
                    mMultiProfilePagerAdapter.getWorkListAdapter());
            mWorkPackageMonitor.register(
                    getContext(), getMainLooper(), getWorkProfileUserHandle(), false);
        }

        mRegistered = true;

        mContainer = findViewById(R.id.contentPanel);
        if (mContainer != null) {
            // TODO(b/417351080): The flags and insets are the responsibility of the container
            // and should be moved to the container implementation.
            mContainer.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
            mContainer.setOnApplyWindowInsetsListener(this::onApplyWindowInsets);

            if (mContainer instanceof DismissableView container) {
                container.setOnDismissListener(this::finish);
            }

            if (mContainer instanceof final ResolverDrawerLayout rdl) {
                boolean hasTouchScreen = getPackageManager()
                        .hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN);

                if (isVoiceInteraction() || !hasTouchScreen) {
                    rdl.setCollapsed(false);
                }

                mResolverDrawerLayout = rdl;

                for (int i = 0, size = mMultiProfilePagerAdapter.getCount(); i < size; i++) {
                    View view = mMultiProfilePagerAdapter.getItem(i).rootView.findViewById(
                            R.id.resolver_list);
                    if (view != null) {
                        view.setAccessibilityDelegate(new AppListAccessibilityDelegate(rdl));
                    }
                }
            }
        }

        mProfileView = findViewById(R.id.profile_button);
        if (mProfileView != null) {
            mProfileView.setOnClickListener(this::onProfileClick);
            updateProfileViewButton();
        }

        // Wire up the desktop-style dialog chrome (top bar, search box, "always use" toggle).
        setupDialogChrome();

        final Set<String> categories = intent.getCategories();
        MetricsLogger.action(getContext(),
                mMultiProfilePagerAdapter.getActiveListAdapter().hasFilteredItem()
                        ? MetricsProto.MetricsEvent.ACTION_SHOW_APP_DISAMBIG_APP_FEATURED
                        : MetricsProto.MetricsEvent.ACTION_SHOW_APP_DISAMBIG_NONE_FEATURED,
                intent.getAction() + ":" + intent.getType() + ":"
                        + (categories != null ? Arrays.toString(categories.toArray()) : ""));
    }

    protected boolean filterLastUsedConfig() {
        return getResources().getBoolean(R.bool.config_resolverActivityFilterLastUsed);
    }

    protected AbstractMultiProfilePagerAdapter createMultiProfilePagerAdapter(
            Intent[] initialIntents,
            List<ResolveInfo> rList,
            boolean filterLastUsed) {
        AbstractMultiProfilePagerAdapter resolverMultiProfilePagerAdapter = null;
        if (shouldShowTabs()) {
            resolverMultiProfilePagerAdapter =
                    createResolverMultiProfilePagerAdapterForTwoProfiles(
                            initialIntents, rList, filterLastUsed);
        } else {
            resolverMultiProfilePagerAdapter = createResolverMultiProfilePagerAdapterForOneProfile(
                    initialIntents, rList, filterLastUsed);
        }
        return resolverMultiProfilePagerAdapter;
    }

    @VisibleForTesting
    protected MyUserIdProvider createMyUserIdProvider() {
        return new MyUserIdProvider();
    }

    @VisibleForTesting
    protected CrossProfileIntentsChecker createCrossProfileIntentsChecker() {
        return new CrossProfileIntentsChecker(getContentResolver());
    }

    @VisibleForTesting
    protected QuietModeManager createQuietModeManager() {
        UserManager userManager = getSystemService(UserManager.class);
        return new QuietModeManager() {

            private boolean mIsWaitingToEnableWorkProfile = false;

            @Override
            public boolean isQuietModeEnabled(UserHandle workProfileUserHandle) {
                return userManager.isQuietModeEnabled(workProfileUserHandle);
            }

            @Override
            public void requestQuietModeEnabled(boolean enabled, UserHandle workProfileUserHandle) {
                AsyncTask.THREAD_POOL_EXECUTOR.execute(() -> {
                    userManager.requestQuietModeEnabled(enabled, workProfileUserHandle);
                });
                mIsWaitingToEnableWorkProfile = true;
            }

            @Override
            public void markWorkProfileEnabledBroadcastReceived() {
                mIsWaitingToEnableWorkProfile = false;
            }

            @Override
            public boolean isWaitingToEnableWorkProfile() {
                return mIsWaitingToEnableWorkProfile;
            }
        };
    }

    protected EmptyStateProvider createBlockerEmptyStateProvider() {
        final boolean shouldShowNoCrossProfileIntentsEmptyState = getUser().equals(getIntentUser());

        if (!shouldShowNoCrossProfileIntentsEmptyState) {
            // Implementation that doesn't show any blockers
            return new EmptyStateProvider() {};
        }

        final AbstractMultiProfilePagerAdapter.EmptyState
                noWorkToPersonalEmptyState =
                new DevicePolicyBlockerEmptyState(/* context= */ getContext(),
                /* devicePolicyStringTitleId= */ RESOLVER_CROSS_PROFILE_BLOCKED_TITLE,
                /* defaultTitleResource= */ R.string.resolver_cross_profile_blocked,
                /* devicePolicyStringSubtitleId= */ RESOLVER_CANT_ACCESS_PERSONAL,
                /* defaultSubtitleResource= */
                R.string.resolver_cant_access_personal_apps_explanation,
                /* devicePolicyEventId= */ RESOLVER_EMPTY_STATE_NO_SHARING_TO_PERSONAL,
                /* devicePolicyEventCategory= */ ResolverDialog.METRICS_CATEGORY_RESOLVER);

        final AbstractMultiProfilePagerAdapter.EmptyState noPersonalToWorkEmptyState =
                new DevicePolicyBlockerEmptyState(/* context= */ getContext(),
                /* devicePolicyStringTitleId= */ RESOLVER_CROSS_PROFILE_BLOCKED_TITLE,
                /* defaultTitleResource= */ R.string.resolver_cross_profile_blocked,
                /* devicePolicyStringSubtitleId= */ RESOLVER_CANT_ACCESS_WORK,
                /* defaultSubtitleResource= */
                R.string.resolver_cant_access_work_apps_explanation,
                /* devicePolicyEventId= */ RESOLVER_EMPTY_STATE_NO_SHARING_TO_WORK,
                /* devicePolicyEventCategory= */ ResolverDialog.METRICS_CATEGORY_RESOLVER);

        return new NoCrossProfileEmptyStateProvider(
                getPersonalProfileUserHandle(),
                noWorkToPersonalEmptyState,
                noPersonalToWorkEmptyState,
                createCrossProfileIntentsChecker(),
                getTabOwnerUserHandleForLaunch());
    }

    protected EmptyStateProvider createEmptyStateProvider(
            @Nullable UserHandle workProfileUserHandle) {
        final EmptyStateProvider blockerEmptyStateProvider = createBlockerEmptyStateProvider();

        final EmptyStateProvider workProfileOffEmptyStateProvider =
                new WorkProfilePausedEmptyStateProvider(getContext(), workProfileUserHandle,
                        mQuietModeManager,
                        /* onSwitchOnWorkSelectedListener= */
                        () -> { if (mOnSwitchOnWorkSelectedListener != null) {
                            mOnSwitchOnWorkSelectedListener.onSwitchOnWorkSelected();
                        }},
                        getMetricsCategory());

        final EmptyStateProvider noAppsEmptyStateProvider = new NoAppsAvailableEmptyStateProvider(
                getContext(),
                workProfileUserHandle,
                getPersonalProfileUserHandle(),
                getMetricsCategory(),
                getTabOwnerUserHandleForLaunch()
        );

        // Return composite provider, the order matters (the higher, the more priority)
        return new CompositeEmptyStateProvider(
                blockerEmptyStateProvider,
                workProfileOffEmptyStateProvider,
                noAppsEmptyStateProvider
        );
    }

    private ResolverMultiProfilePagerAdapter createResolverMultiProfilePagerAdapterForOneProfile(
            Intent[] initialIntents,
            List<ResolveInfo> rList, boolean filterLastUsed) {
        ResolverListAdapter adapter = createResolverListAdapter(
                /* context */ getContext(),
                /* payloadIntents */ mIntents,
                initialIntents,
                rList,
                filterLastUsed,
                getPersonalProfileUserHandle());

        QuietModeManager quietModeManager = createQuietModeManager();
        return new ResolverMultiProfilePagerAdapter(
                /* context */ getContext(),
                adapter,
                createEmptyStateProvider(/* workProfileUserHandle= */ null),
                quietModeManager,
                /* workProfileUserHandle= */ null,
                getCloneProfileUserHandle());
    }

    private UserHandle getIntentUser() {
        return getIntent().hasExtra(EXTRA_CALLING_USER)
                ? getIntent().getParcelableExtra(EXTRA_CALLING_USER, android.os.UserHandle.class)
                : getUser();
    }

    private ResolverMultiProfilePagerAdapter createResolverMultiProfilePagerAdapterForTwoProfiles(
            Intent[] initialIntents,
            List<ResolveInfo> rList,
            boolean filterLastUsed) {
        // In the edge case when we have 0 apps in the current profile and >1 apps in the other,
        // the intent resolver is started in the other profile. Since this is the only case when
        // this happens, we check for it here and set the current profile's tab.
        int selectedProfile = getCurrentProfile();
        UserHandle intentUser = getIntentUser();
        if (!Objects.equals(getTabOwnerUserHandleForLaunch(), intentUser)) {
            if (getPersonalProfileUserHandle().equals(intentUser)) {
                selectedProfile = PROFILE_PERSONAL;
            } else if (getWorkProfileUserHandle().equals(intentUser)) {
                selectedProfile = PROFILE_WORK;
            }
        } else {
            int selectedProfileExtra = getSelectedProfileExtra();
            if (selectedProfileExtra != -1) {
                selectedProfile = selectedProfileExtra;
            }
        }
        // We only show the default app for the profile of the current user. The filterLastUsed
        // flag determines whether to show a default app and that app is not shown in the
        // resolver list. So filterLastUsed should be false for the other profile.
        ResolverListAdapter personalAdapter = createResolverListAdapter(
                /* context */ getContext(),
                /* payloadIntents */ mIntents,
                selectedProfile == PROFILE_PERSONAL ? initialIntents : null,
                rList,
                (filterLastUsed && UserHandle.myUserId()
                        == getPersonalProfileUserHandle().getIdentifier()),
                /* userHandle */ getPersonalProfileUserHandle());
        UserHandle workProfileUserHandle = getWorkProfileUserHandle();
        ResolverListAdapter workAdapter = createResolverListAdapter(
                /* context */ getContext(),
                /* payloadIntents */ mIntents,
                selectedProfile == PROFILE_WORK ? initialIntents : null,
                rList,
                (filterLastUsed && UserHandle.myUserId()
                        == workProfileUserHandle.getIdentifier()),
                /* userHandle */ workProfileUserHandle);
        QuietModeManager quietModeManager = createQuietModeManager();
        return new ResolverMultiProfilePagerAdapter(
                /* context */ getContext(),
                personalAdapter,
                workAdapter,
                createEmptyStateProvider(getWorkProfileUserHandle()),
                quietModeManager,
                selectedProfile,
                getWorkProfileUserHandle(),
                getCloneProfileUserHandle());
    }

    /**
     * Returns {@link #PROFILE_PERSONAL} or {@link #PROFILE_WORK} if the {@link
     * #EXTRA_SELECTED_PROFILE} extra was supplied, or {@code -1} if no extra was supplied.
     * @throws IllegalArgumentException if the value passed to the {@link #EXTRA_SELECTED_PROFILE}
     * extra is not {@link #PROFILE_PERSONAL} or {@link #PROFILE_WORK}
     */
    int getSelectedProfileExtra() {
        int selectedProfile = -1;
        if (getIntent().hasExtra(EXTRA_SELECTED_PROFILE)) {
            selectedProfile = getIntent().getIntExtra(EXTRA_SELECTED_PROFILE, /* defValue = */ -1);
            if (selectedProfile != PROFILE_PERSONAL && selectedProfile != PROFILE_WORK) {
                throw new IllegalArgumentException(EXTRA_SELECTED_PROFILE + " has invalid value "
                        + selectedProfile + ". Must be either ResolverDialog.PROFILE_PERSONAL or "
                        + "ResolverDialog.PROFILE_WORK.");
            }
        }
        return selectedProfile;
    }

    protected @Profile int getCurrentProfile() {
        return (UserHandle.myUserId() == getPersonalProfileUserHandle().getIdentifier()
                ? PROFILE_PERSONAL : PROFILE_WORK);
    }

    protected UserHandle getPersonalProfileUserHandle() {
        // When launched in single user mode, only personal tab is populated, so we use
        // tabOwnerUserHandleForLaunch as personal tab's user handle.
        if (mIsIntentPicker && isLaunchedInSingleUserMode()) {
            return getTabOwnerUserHandleForLaunch();
        }
        return mPersonalProfileUserHandle;
    }
    protected @Nullable UserHandle getWorkProfileUserHandle() {
        return mWorkProfileUserHandle;
    }

    protected @Nullable UserHandle getCloneProfileUserHandle() {
        return mCloneProfileUserHandle;
    }

    protected UserHandle getTabOwnerUserHandleForLaunch() {
        return mTabOwnerUserHandleForLaunch;
    }

    protected UserHandle getPrivateProfileUserHandle() {
        return mPrivateProfileUserHandle;
    }

    protected UserHandle fetchPersonalProfileUserHandle() {
        // ActivityManager.getCurrentUser() refers to the current Foreground user. When clone/work
        // profile is active, we always make the personal tab from the foreground user.
        // Outside profiles, current foreground user is potentially the same as the sharesheet
        // process's user (UserHandle.myUserId()), so we continue to create personal tab with the
        // current foreground user.
        mPersonalProfileUserHandle = UserHandle.of(ActivityManager.getCurrentUser());
        return mPersonalProfileUserHandle;
    }

    protected @Nullable UserHandle fetchWorkProfileUserProfile() {
        mWorkProfileUserHandle = null;
        UserManager userManager = getSystemService(UserManager.class);
        for (final UserInfo userInfo : userManager
                .getProfiles(mPersonalProfileUserHandle.getIdentifier())) {
            if (userInfo.isManagedProfile()) {
                mWorkProfileUserHandle = userInfo.getUserHandle();
            }
        }
        return mWorkProfileUserHandle;
    }

    protected @Nullable UserHandle fetchCloneProfileUserHandle() {
        mCloneProfileUserHandle = null;
        UserManager userManager = getSystemService(UserManager.class);
        for (final UserInfo userInfo :
                userManager.getProfiles(mPersonalProfileUserHandle.getIdentifier())) {
            if (userInfo.isCloneProfile()) {
                mCloneProfileUserHandle = userInfo.getUserHandle();
            }
        }
        return mCloneProfileUserHandle;
    }

    protected @Nullable UserHandle fetchPrivateProfileUserHandle() {
        mPrivateProfileUserHandle = null;
        UserManager userManager = getSystemService(UserManager.class);
        for (final UserInfo userInfo :
                userManager.getProfiles(mPersonalProfileUserHandle.getIdentifier())) {
            if (userInfo.isPrivateProfile()) {
                mPrivateProfileUserHandle = userInfo.getUserHandle();
                break;
            }
        }
        return mPrivateProfileUserHandle;
    }

    private UserHandle fetchTabOwnerUserHandleForLaunch() {
        // If we are in work or private profile's process, return WorkProfile/PrivateProfile user
        // as owner, otherwise we always return PersonalProfile user as owner
        if (UserHandle.of(UserHandle.myUserId()).equals(getWorkProfileUserHandle())) {
            return mWorkProfileUserHandle;
        } else if (mIsIntentPicker && isLaunchedAsPrivateProfile()) {
            return mPrivateProfileUserHandle;
        }
        return mPersonalProfileUserHandle;
    }

    private boolean hasWorkProfile() {
        return getWorkProfileUserHandle() != null;
    }

    private boolean hasCloneProfile() {
        return getCloneProfileUserHandle() != null;
    }

    protected final boolean isLaunchedAsCloneProfile() {
        return hasCloneProfile()
                && (UserHandle.myUserId() == getCloneProfileUserHandle().getIdentifier());
    }

    protected final boolean isLaunchedAsPrivateProfile() {
        return getPrivateProfileUserHandle() != null
                && (UserHandle.myUserId() == getPrivateProfileUserHandle().getIdentifier());
    }

    protected final boolean isLaunchedInSingleUserMode() {
        // When launched from Private Profile, return true
        if (isLaunchedAsPrivateProfile()) {
            return true;
        }
        return getIntent()
                .getBooleanExtra(EXTRA_RESTRICT_TO_SINGLE_USER, /* defaultValue = */ false);
    }

    protected boolean shouldShowTabs() {
        // No Tabs are shown when launched in single user mode.
        if (mIsIntentPicker && isLaunchedInSingleUserMode()) {
            return false;
        }
        return hasWorkProfile() && ENABLE_TABBED_VIEW;
    }

    protected void onProfileClick(View v) {
        final DisplayResolveInfo dri =
                mMultiProfilePagerAdapter.getActiveListAdapter().getOtherProfile();
        if (dri == null) {
            return;
        }

        // Do not show the profile switch message anymore.
        mProfileSwitchMessage = null;

        onTargetSelected(dri, false);
        finish();
    }

    /**
     * Numerous layouts are supported, each with optional ViewGroups.
     * Make sure the inset gets added to the correct View, using
     * a footer for Lists so it can properly scroll under the navbar.
     */
    protected boolean shouldAddFooterView() {
        if (useLayoutWithDefault()) return true;

        View buttonBar = findViewById(R.id.button_bar);
        if (buttonBar == null || buttonBar.getVisibility() == View.GONE) return true;

        return false;
    }

    protected void applyFooterView(int height) {
        if (mFooterSpacer == null) {
            mFooterSpacer = new Space(getApplicationContext());
        } else {
            ((ResolverMultiProfilePagerAdapter) mMultiProfilePagerAdapter)
                .getActiveAdapterView().removeFooterView(mFooterSpacer);
        }
        mFooterSpacer.setLayoutParams(new AbsListView.LayoutParams(LayoutParams.MATCH_PARENT,
                                                                   mSystemWindowInsets.bottom));
        ((ResolverMultiProfilePagerAdapter) mMultiProfilePagerAdapter)
            .getActiveAdapterView().addFooterView(mFooterSpacer);
    }

    protected WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
        mSystemWindowInsets = insets.getSystemWindowInsets();

        if (mContainer != null) {
            mContainer.setPadding(mSystemWindowInsets.left, mSystemWindowInsets.top,
                    mSystemWindowInsets.right, 0);
        }

        resetButtonBar();

        if (shouldUseMiniResolver()) {
            View buttonContainer = findViewById(R.id.button_bar_container);
            if (buttonContainer != null) {
                buttonContainer.setPadding(0, 0, 0, mSystemWindowInsets.bottom
                        + getResources().getDimensionPixelOffset(
                                R.dimen.resolver_button_bar_spacing));
            }
        }

        // Need extra padding so the list can fully scroll up
        if (shouldAddFooterView()) {
            applyFooterView(mSystemWindowInsets.bottom);
        }

        return insets.consumeSystemWindowInsets();
    }

    /**
     * Configuration change handler, ported from {@code ResolverActivity#onConfigurationChanged}.
     *
     * <p>Note: unlike an Activity, a plain {@link Dialog} does not receive automatic
     * configuration change callbacks from the framework. This method is kept for parity with the
     * Activity implementation and can be invoked manually if the dialog needs to react to
     * configuration changes.
     */
    public void onConfigurationChanged(Configuration newConfig) {
        if (mMultiProfilePagerAdapter == null) {
            return;
        }
        mMultiProfilePagerAdapter.getActiveListAdapter().handlePackagesChanged();
        if (mIsIntentPicker && shouldShowTabs() && !useLayoutWithDefault()
                && !shouldUseMiniResolver()) {
            updateIntentPickerPaddings();
        }

        if (mSystemWindowInsets != null && mContainer != null) {
            mContainer.setPadding(mSystemWindowInsets.left, mSystemWindowInsets.top,
                    mSystemWindowInsets.right, 0);
        }
    }

    private void updateIntentPickerPaddings() {
        View titleCont = findViewById(R.id.title_container);
        if (titleCont != null) {
            titleCont.setPadding(
                    titleCont.getPaddingLeft(),
                    titleCont.getPaddingTop(),
                    titleCont.getPaddingRight(),
                    getResources().getDimensionPixelSize(R.dimen.resolver_title_padding_bottom));
        }
        View buttonBar = findViewById(R.id.button_bar);
        if (buttonBar != null) {
            buttonBar.setPadding(
                    buttonBar.getPaddingLeft(),
                    getResources().getDimensionPixelSize(R.dimen.resolver_button_bar_spacing),
                    buttonBar.getPaddingRight(),
                    getResources().getDimensionPixelSize(R.dimen.resolver_button_bar_spacing));
        }
    }

    @Override // ResolverListCommunicator
    public void sendVoiceChoicesIfNeeded() {
        if (!isVoiceInteraction()) {
            // Clearly not needed.
            return;
        }

        int count = mMultiProfilePagerAdapter.getActiveListAdapter().getCount();
        final Option[] options = new Option[count];
        for (int i = 0, N = options.length; i < N; i++) {
            TargetInfo target = mMultiProfilePagerAdapter.getActiveListAdapter().getItem(i);
            if (target == null) {
                // If this occurs, a new set of targets is being loaded. Let that complete,
                // and have the next call to send voice choices proceed instead.
                return;
            }
            options[i] = optionForChooserTarget(target, i);
        }

        mPickOptionRequest = new PickTargetOptionRequest(
                this, new Prompt(getTitle()), options, null);
        getVoiceInteractor().submitRequest(mPickOptionRequest);
    }

    Option optionForChooserTarget(TargetInfo target, int index) {
        return new Option(target.getDisplayLabel(), index);
    }

    protected final void setAdditionalTargets(Intent[] intents) {
        if (intents != null) {
            for (Intent intent : intents) {
                mIntents.add(intent);
            }
        }
    }

    @Override // SelectableTargetInfoCommunicator ResolverListCommunicator
    public Intent getTargetIntent() {
        return mIntents.isEmpty() ? null : mIntents.get(0);
    }

    protected String getReferrerPackageName() {
        final Uri referrer = getReferrer();
        if (referrer != null && "android-app".equals(referrer.getScheme())) {
            return referrer.getHost();
        }
        return null;
    }

    public int getLayoutResource() {
        // The dialog uses its own desktop-style layout (top bar, search box, sectioned list,
        // "always use" toggle) instead of the sheet-style resolver_list layout.
        return R.layout.resolver_dialog;
    }

    @Override // ResolverListCommunicator
    public void updateProfileViewButton() {
        if (mProfileView == null) {
            return;
        }

        final DisplayResolveInfo dri =
                mMultiProfilePagerAdapter.getActiveListAdapter().getOtherProfile();
        if (dri != null && !shouldShowTabs()) {
            mProfileView.setVisibility(View.VISIBLE);
            View text = mProfileView.findViewById(R.id.profile_button);
            if (!(text instanceof TextView)) {
                text = mProfileView.findViewById(R.id.text1);
            }
            ((TextView) text).setText(dri.getDisplayLabel());
        } else {
            mProfileView.setVisibility(View.GONE);
        }
    }

    private void setProfileSwitchMessage(int contentUserHint) {
        if (contentUserHint != UserHandle.USER_CURRENT &&
                contentUserHint != UserHandle.myUserId()) {
            UserManager userManager = (UserManager) getSystemService(Context.USER_SERVICE);
            UserInfo originUserInfo = userManager.getUserInfo(contentUserHint);
            boolean originIsManaged = originUserInfo != null ? originUserInfo.isManagedProfile()
                    : false;
            boolean targetIsManaged = userManager.isManagedProfile();
            if (originIsManaged && !targetIsManaged) {
                mProfileSwitchMessage = getForwardToPersonalMsg();
            } else if (!originIsManaged && targetIsManaged) {
                mProfileSwitchMessage = getForwardToWorkMsg();
            }
        }
    }

    private String getForwardToPersonalMsg() {
        return getSystemService(DevicePolicyManager.class).getResources().getString(
                FORWARD_INTENT_TO_PERSONAL,
                () -> getString(com.android.internal.R.string.forward_intent_to_owner));
    }

    private String getForwardToWorkMsg() {
        return getSystemService(DevicePolicyManager.class).getResources().getString(
                FORWARD_INTENT_TO_WORK,
                () -> getString(com.android.internal.R.string.forward_intent_to_work));
    }

    /**
     * Turn on launch mode that is safe to use when forwarding intents received from
     * applications and running in system processes.  This mode uses Activity.startActivityAsCaller
     * instead of the normal Activity.startActivity for launching the activity selected
     * by the user.
     *
     * <p>This mode is set to true by default if the dialog is initialized through
     * {@link ResolverDialog#ResolverDialog(Context, Intent)}.  If a subclass calls one of the
     * other constructors, it is set to false by default.  You must set it before showing the
     * dialog, so that it will be set correctly in the case where there is only one intent to
     * resolve and it is thus started immediately.</p>
     */
    public void setSafeForwardingMode(boolean safeForwarding) {
        mSafeForwardingMode = safeForwarding;
    }

    protected CharSequence getTitleForAction(Intent intent, int defaultTitleRes) {
        final ActionTitle title = mResolvingHome
                ? ActionTitle.HOME
                : ActionTitle.forAction(intent.getAction());

        // While there may already be a filtered item, we can only use it in the title if the list
        // is already sorted and all information relevant to it is already in the list.
        final boolean named =
                mMultiProfilePagerAdapter.getActiveListAdapter().getFilteredPosition() >= 0;
        if (title == ActionTitle.DEFAULT && defaultTitleRes != 0) {
            return getString(defaultTitleRes);
        } else {
            return named
                    ? getString(title.namedTitleRes, mMultiProfilePagerAdapter
                            .getActiveListAdapter().getFilteredItem().getDisplayLabel())
                    : getString(title.titleRes);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (mDismissed) {
            return;
        }
        this.getWindow().addSystemFlags(SYSTEM_FLAG_HIDE_NON_SYSTEM_OVERLAY_WINDOWS);
        if (shouldShowTabs()) {
            mWorkProfileStateReceiver = createWorkProfileStateReceiver();
            registerWorkProfileStateReceiver();

            mWorkProfileHasBeenEnabled = isWorkProfileEnabled();
        }

        // Re-register the package monitors if they were unregistered in onStop (e.g. after
        // being temporarily dismissed) -- analog of ResolverActivity#onRestart.
        if (!mRegistered && mMultiProfilePagerAdapter != null) {
            mPersonalPackageMonitor.register(
                    getContext(), getMainLooper(), getPersonalProfileUserHandle(), false);
            if (shouldShowTabs()) {
                if (mWorkPackageMonitor == null) {
                    mWorkPackageMonitor = createPackageMonitor(
                            mMultiProfilePagerAdapter.getWorkListAdapter());
                }
                mWorkPackageMonitor.register(
                        getContext(), getMainLooper(), getWorkProfileUserHandle(), false);
            }
            mRegistered = true;
        }
        mMultiProfilePagerAdapter.getActiveListAdapter().handlePackagesChanged();
        updateProfileViewButton();
        ensureSectionedAdapter();
    }

    private boolean isWorkProfileEnabled() {
        UserHandle workUserHandle = getWorkProfileUserHandle();
        UserManager userManager = getSystemService(UserManager.class);

        return !userManager.isQuietModeEnabled(workUserHandle)
                && userManager.isUserUnlocked(workUserHandle);
    }

    private void registerWorkProfileStateReceiver() {
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_USER_UNLOCKED);
        filter.addAction(Intent.ACTION_MANAGED_PROFILE_AVAILABLE);
        filter.addAction(Intent.ACTION_MANAGED_PROFILE_UNAVAILABLE);
        getContext().registerReceiverAsUser(mWorkProfileStateReceiver, UserHandle.ALL,
                filter, null, null);
    }

    @Override
    protected void onStop() {
        super.onStop();

        final Window window = getWindow();
        final WindowManager.LayoutParams attrs = window.getAttributes();
        attrs.privateFlags &= ~SYSTEM_FLAG_HIDE_NON_SYSTEM_OVERLAY_WINDOWS;
        window.setAttributes(attrs);

        if (mRegistered) {
            if (mPersonalPackageMonitor != null) {
                mPersonalPackageMonitor.unregister();
            }
            if (mWorkPackageMonitor != null) {
                mWorkPackageMonitor.unregister();
            }
            mRegistered = false;
        }
        if (mWorkPackageMonitor != null) {
            getContext().unregisterReceiver(mWorkProfileStateReceiver);
            mWorkPackageMonitor = null;
        }

        cleanup();
    }

    @Override
    public void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        mDismissed = true;
        cleanup();
    }

    private boolean mCleanedUp;

    private void cleanup() {
        if (mCleanedUp) {
            return;
        }
        mCleanedUp = true;
        mDismissed = true;
        if (!isChangingConfigurations() && mPickOptionRequest != null) {
            mPickOptionRequest.cancel();
        }
        if (mMultiProfilePagerAdapter != null) {
            ResolverListAdapter activeAdapter =
                    mMultiProfilePagerAdapter.getActiveListAdapter();
            if (activeAdapter != null) {
                activeAdapter.onDestroy();
            }
            ResolverListAdapter inactiveAdapter =
                    mMultiProfilePagerAdapter.getInactiveListAdapter();
            if (inactiveAdapter != null) {
                inactiveAdapter.onDestroy();
            }
        }
    }

    public @NonNull Bundle onSaveInstanceState() {
        Bundle outState = super.onSaveInstanceState();
        ViewPager viewPager = findViewById(R.id.profile_pager);
        if (viewPager != null) {
            outState.putInt(LAST_SHOWN_TAB_KEY, viewPager.getCurrentItem());
        }
        return outState;
    }

    public void onRestoreInstanceState(@NonNull Bundle savedInstanceState) {
        super.onRestoreInstanceState(savedInstanceState);
        resetButtonBar();
        ViewPager viewPager = findViewById(R.id.profile_pager);
        if (viewPager != null) {
            viewPager.setCurrentItem(savedInstanceState.getInt(LAST_SHOWN_TAB_KEY));
        }
        if (mMultiProfilePagerAdapter != null) {
            mMultiProfilePagerAdapter.clearInactiveProfileCache();
        }
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_ESCAPE) {
            finish();
            return true;
        }

        return super.onKeyUp(keyCode, event);
    }

    private boolean hasManagedProfile() {
        UserManager userManager = (UserManager) getSystemService(Context.USER_SERVICE);
        if (userManager == null) {
            return false;
        }

        try {
            List<UserInfo> profiles = userManager.getProfiles(getUserId());
            for (UserInfo userInfo : profiles) {
                if (userInfo != null && userInfo.isManagedProfile()) {
                    return true;
                }
            }
        } catch (SecurityException e) {
            return false;
        }
        return false;
    }

    private boolean supportsManagedProfiles(ResolveInfo resolveInfo) {
        try {
            ApplicationInfo appInfo = getPackageManager().getApplicationInfo(
                    resolveInfo.activityInfo.packageName, 0 /* default flags */);
            return appInfo.targetSdkVersion >= Build.VERSION_CODES.LOLLIPOP;
        } catch (NameNotFoundException e) {
            return false;
        }
    }

    private void setAlwaysButtonEnabled(boolean hasValidSelection, int checkedPos,
            boolean filtered) {
        if (!mMultiProfilePagerAdapter.getCurrentUserHandle().equals(getUser())) {
            // Never allow the inactive profile to always open an app.
            mAlwaysButton.setEnabled(false);
            return;
        }
        // In case of clonedProfile being active, we do not allow the 'Always' option in the
        // disambiguation dialog of Personal Profile as the package manager cannot distinguish
        // between cross-profile preferred activities.
        if (hasCloneProfile() && !mMultiProfilePagerAdapter
                .getCurrentUserHandle().equals(mWorkProfileUserHandle)) {
            mAlwaysButton.setEnabled(false);
            return;
        }
        boolean enabled = false;
        ResolveInfo ri = null;
        if (hasValidSelection) {
            ri = mMultiProfilePagerAdapter.getActiveListAdapter()
                    .resolveInfoForPosition(checkedPos, filtered);
            if (ri == null) {
                Log.e(TAG, "Invalid position supplied to setAlwaysButtonEnabled");
                return;
            } else if (ri.targetUserId != UserHandle.USER_CURRENT) {
                Log.e(TAG, "Attempted to set selection to resolve info for another user");
                return;
            } else {
                enabled = true;
            }

            mAlwaysButton.setText(getResources()
                    .getString(R.string.activity_resolver_use_always));
        }

        if (ri != null) {
            ActivityInfo activityInfo = ri.activityInfo;

            boolean hasRecordPermission =
                    mPm.checkPermission(android.Manifest.permission.RECORD_AUDIO,
                            activityInfo.packageName)
                            == android.content.pm.PackageManager.PERMISSION_GRANTED;

            if (!hasRecordPermission) {
                // OK, we know the record permission, is this a capture device
                boolean hasAudioCapture =
                        getIntent().getBooleanExtra(
                                ResolverDialog.EXTRA_IS_AUDIO_CAPTURE_DEVICE, false);
                enabled = !hasAudioCapture;
            }
        }
        mAlwaysButton.setEnabled(enabled);
    }

    public void onButtonClick(View v) {
        final int id = v.getId();
        ListView listView = (ListView) mMultiProfilePagerAdapter.getActiveAdapterView();
        ResolverListAdapter currentListAdapter = mMultiProfilePagerAdapter.getActiveListAdapter();
        int which = currentListAdapter.hasFilteredItem()
                ? currentListAdapter.getFilteredPosition()
                : listPosToBaseListPos(listView, listView.getCheckedItemPosition());
        boolean hasIndexBeenFiltered = !currentListAdapter.hasFilteredItem();
        startSelected(which, id == R.id.button_always, hasIndexBeenFiltered);
    }

    public void startSelected(int which, boolean always, boolean hasIndexBeenFiltered) {
        if (isFinishing()) {
            return;
        }
        ResolveInfo ri = mMultiProfilePagerAdapter.getActiveListAdapter()
                .resolveInfoForPosition(which, hasIndexBeenFiltered);
        if (mResolvingHome && hasManagedProfile() && !supportsManagedProfiles(ri)) {
            Toast.makeText(getContext(),
                    getWorkProfileNotSupportedMsg(
                            ri.activityInfo.loadLabel(getPackageManager()).toString()),
                    Toast.LENGTH_LONG).show();
            return;
        }

        TargetInfo target = mMultiProfilePagerAdapter.getActiveListAdapter()
                .targetInfoForPosition(which, hasIndexBeenFiltered);
        if (target == null) {
            return;
        }
        if (onTargetSelected(target, always)) {
            logDisambigResult(always);
            finish();
        }
    }

    private String getWorkProfileNotSupportedMsg(String launcherName) {
        return getSystemService(DevicePolicyManager.class).getResources().getString(
                RESOLVER_WORK_PROFILE_NOT_SUPPORTED,
                () -> getString(
                        com.android.internal.R.string.activity_resolver_work_profiles_support,
                        launcherName),
                launcherName);
    }

    /**
     * Replace me in subclasses!
     */
    @Override // ResolverListCommunicator
    public Intent getReplacementIntent(ActivityInfo aInfo, Intent defIntent) {
        return defIntent;
    }

    @Override // ResolverListCommunicator
    public final void onPostListReady(ResolverListAdapter listAdapter, boolean doPostProcessing,
            boolean rebuildCompleted) {
        if (isDestroyed()) {
            return;
        }
        if (isAutolaunching()) {
            return;
        }
        if (mIsIntentPicker) {
            ((ResolverMultiProfilePagerAdapter) mMultiProfilePagerAdapter)
                    .setUseLayoutWithDefault(useLayoutWithDefault());
        }
        if (mMultiProfilePagerAdapter.shouldShowEmptyStateScreen(listAdapter)) {
            mMultiProfilePagerAdapter.showEmptyResolverListEmptyState(listAdapter);
        } else {
            mMultiProfilePagerAdapter.showListView(listAdapter);
        }
        // showEmptyResolverListEmptyState can mark the tab as loaded,
        // which is a precondition for auto launching
        if (rebuildCompleted && maybeAutolaunchActivity()) {
            return;
        }
        if (doPostProcessing) {
            maybeCreateHeader(listAdapter);
            // Preselection must happen before resetButtonBar to ensure the buttons are activated.
            maybePreselectTarget(listAdapter);
            resetButtonBar();
            onListRebuilt(listAdapter, rebuildCompleted);
        }
    }

    /** Preselect the existing preferred activity (if any) if AutoLaunchSingleChoice is false */
    protected void maybePreselectTarget(ResolverListAdapter listAdapter) {
        final ListView listView =
                (ListView) mMultiProfilePagerAdapter.getActiveAdapterView();

        // In the redesigned dialog the last used app is shown as the highlighted row; it is
        // the default selection so that the OK button can open it directly. Only treat the
        // highlighted row as the selection when there really is a last used item in the list
        // (getFilteredItem() != null); hasFilteredItem() alone can be true while no such item
        // exists, which would enable the OK button for a card that has nothing to open.
        if (listAdapter.getFilteredItem() != null) {
            mCardSelected = true;
            updateDialogChromeState();
            return;
        }
        mCardSelected = false;

        // Only pre-select target when ResolverActivity is launched with a single intent otherwise
        // there might be multiple items in the list might be preferred activities for different
        // intents.
        if (resolverRespectAutoLaunchSingleChoice() && mIntents.size() == 1
                && !getIntent().getBooleanExtra(Intent.EXTRA_AUTO_LAUNCH_SINGLE_CHOICE, true)) {
            for (int i = 0; i < listAdapter.getDisplayResolveInfoCount(); i++) {
                if (listAdapter.getDisplayResolveInfo(i).isPreferredActivity()) {
                    if (listView != null) {
                        final int listPos = displayIndexToListPos(listView, listAdapter, i);
                        if (listPos != AbsListView.INVALID_POSITION) {
                            listView.setItemChecked(listPos, true);
                        }
                    }
                    break;
                }
            }
        }
        updateDialogChromeState();
    }

    protected void onListRebuilt(ResolverListAdapter listAdapter, boolean rebuildCompleted) {
        final ItemClickListener listener = new ItemClickListener();
        setupAdapterListView((ListView) mMultiProfilePagerAdapter.getActiveAdapterView(), listener);
        // Present the list with the highlighted row and section headers.
        ensureSectionedAdapter();
        if (shouldShowTabs() && mIsIntentPicker) {
            if (findViewById(R.id.contentPanel) instanceof ResolverDrawerLayout rdl) {
                rdl.setMaxCollapsedHeight(getResources()
                        .getDimensionPixelSize(useLayoutWithDefault()
                                ? R.dimen.resolver_max_collapsed_height_with_default_with_tabs
                                : R.dimen.resolver_max_collapsed_height_with_tabs));
            }
        }
    }

    protected boolean onTargetSelected(TargetInfo target, boolean always) {
        final ResolveInfo ri = target.getResolveInfo();
        Log.d(TAG,"resolver_bella  onTargetSelected  always "+always);
        final Intent intent = target != null ? target.getResolvedIntent() : null;

        if (intent != null && (mSupportsAlwaysUseOption
                || mMultiProfilePagerAdapter.getActiveListAdapter().hasFilteredItem())
                && mMultiProfilePagerAdapter.getActiveListAdapter().getUnfilteredResolveList() != null) {
            // Build a reasonable intent filter, based on what matched.
            IntentFilter filter = new IntentFilter();
            Intent filterIntent;

            if (intent.getSelector() != null) {
                filterIntent = intent.getSelector();
            } else {
                filterIntent = intent;
            }

            String action = filterIntent.getAction();
            if (action != null) {
                Log.d(TAG,"resolver_bella  onTargetSelected  action "+action);
                filter.addAction(action);
            }
            Set<String> categories = filterIntent.getCategories();
            if (categories != null) {
                for (String cat : categories) {
                    filter.addCategory(cat);
                }
            }
            filter.addCategory(Intent.CATEGORY_DEFAULT);

            int cat = ri.match & IntentFilter.MATCH_CATEGORY_MASK;
            Uri data = filterIntent.getData();
            if (cat == IntentFilter.MATCH_CATEGORY_TYPE) {
                String mimeType = filterIntent.resolveType(getContext());
                if (mimeType != null) {
                    try {
                        filter.addDataType(mimeType);
                    } catch (IntentFilter.MalformedMimeTypeException e) {
                        Log.w("ResolverDialog", e);
                        filter = null;
                    }
                }
            }
            if (data != null && data.getScheme() != null) {
                // We need the data specification if there was no type,
                // OR if the scheme is not one of our magical "file:"
                // or "content:" schemes (see IntentFilter for the reason).
                if (cat != IntentFilter.MATCH_CATEGORY_TYPE
                        || (!"file".equals(data.getScheme())
                                && !"content".equals(data.getScheme()))) {
                    filter.addDataScheme(data.getScheme());

                    // Look through the resolved filter to determine which part
                    // of it matched the original Intent.
                    Iterator<PatternMatcher> pIt = ri.filter.schemeSpecificPartsIterator();
                    if (pIt != null) {
                        String ssp = data.getSchemeSpecificPart();
                        while (ssp != null && pIt.hasNext()) {
                            PatternMatcher p = pIt.next();
                            if (p.match(ssp)) {
                                filter.addDataSchemeSpecificPart(p.getPath(), p.getType());
                                break;
                            }
                        }
                    }
                    Iterator<IntentFilter.AuthorityEntry> aIt = ri.filter.authoritiesIterator();
                    if (aIt != null) {
                        while (aIt.hasNext()) {
                            IntentFilter.AuthorityEntry a = aIt.next();
                            if (a.match(data) >= 0) {
                                int port = a.getPort();
                                filter.addDataAuthority(a.getHost(),
                                        port >= 0 ? Integer.toString(port) : null);
                                break;
                            }
                        }
                    }
                    pIt = ri.filter.pathsIterator();
                    if (pIt != null) {
                        String path = data.getPath();
                        while (path != null && pIt.hasNext()) {
                            PatternMatcher p = pIt.next();
                            if (p.match(path)) {
                                filter.addDataPath(p.getPath(), p.getType());
                                break;
                            }
                        }
                    }
                }
            }

            if (filter != null) {
                final int N = mMultiProfilePagerAdapter.getActiveListAdapter()
                        .getUnfilteredResolveList().size();
                ComponentName[] set;
                // If we don't add back in the component for forwarding the intent to a managed
                // profile, the preferred activity may not be updated correctly (as the set of
                // components we tell it we knew about will have changed).
                final boolean needToAddBackProfileForwardingComponent =
                        mMultiProfilePagerAdapter.getActiveListAdapter().getOtherProfile() != null;
                if (!needToAddBackProfileForwardingComponent) {
                    set = new ComponentName[N];
                } else {
                    set = new ComponentName[N + 1];
                }

                int bestMatch = 0;
                for (int i=0; i<N; i++) {
                    ResolveInfo r = mMultiProfilePagerAdapter.getActiveListAdapter()
                            .getUnfilteredResolveList().get(i).getResolveInfoAt(0);
                    set[i] = new ComponentName(r.activityInfo.packageName,
                            r.activityInfo.name);
                    if (r.match > bestMatch) bestMatch = r.match;
                }

                if (needToAddBackProfileForwardingComponent) {
                    set[N] = mMultiProfilePagerAdapter.getActiveListAdapter()
                            .getOtherProfile().getResolvedComponentName();
                    final int otherProfileMatch = mMultiProfilePagerAdapter.getActiveListAdapter()
                            .getOtherProfile().getResolveInfo().match;
                    if (otherProfileMatch > bestMatch) bestMatch = otherProfileMatch;
                }

                if (always) {
                    final int userId = getUserId();
                    final PackageManager pm = getPackageManager();

                    // Set the preferred Activity
                    pm.addUniquePreferredActivity(filter, bestMatch, set, intent.getComponent());

                    if (ri.handleAllWebDataURI) {
                        // Set default Browser if needed
                        final String packageName = pm.getDefaultBrowserPackageNameAsUser(userId);
                        if (TextUtils.isEmpty(packageName)) {
                            pm.setDefaultBrowserPackageNameAsUser(
                                    ri.activityInfo.packageName, userId);
                        }
                    }
                } else {
                    try {
                        Log.d(TAG,"resolver_bella  getActiveListAdapter  action "+action);
                        mMultiProfilePagerAdapter.getActiveListAdapter()
                                .mResolverListController.setLastChosen(intent, filter, bestMatch);
                    } catch (RemoteException re) {
                        Log.d(TAG, "Error calling setLastChosenActivity\n" + re);
                    }
                }
            }
        }

        if (target != null) {
            safelyStartActivity(target);

            // Rely on the ActivityManager to pop up a dialog regarding app suspension
            // and return false
            if (target.isSuspended()) {
                return false;
            }
        }

        return true;
    }

    /** Start the activity specified by the {@link TargetInfo}.*/
    public final void safelyStartActivity(TargetInfo cti) {
        // In case cloned apps are present, we would want to start those apps in cloned user
        // space, which will not be same as adaptor's userHandle. resolveInfo.userHandle
        // identifies the correct user space in such cases.
        UserHandle activityUserHandle = cti.getResolveInfo().userHandle;
        safelyStartActivityAsUser(cti, activityUserHandle, null);
    }

    /**
     * Start activity as a fixed user handle.
     * @param cti TargetInfo to be launched.
     * @param user User to launch this activity as.
     */
    public final void safelyStartActivityAsUser(TargetInfo cti, UserHandle user) {
        safelyStartActivityAsUser(cti, user, null);
    }

    protected final void safelyStartActivityAsUser(
            TargetInfo cti, UserHandle user, @Nullable Bundle options) {
        // We're dispatching intents that might be coming from legacy apps, so
        // don't kill ourselves.
        StrictMode.disableDeathOnFileUriExposure();
        try {
            safelyStartActivityInternal(cti, user, options);
        } finally {
            StrictMode.enableDeathOnFileUriExposure();
        }
    }

    @VisibleForTesting
    protected void safelyStartActivityInternal(
            TargetInfo cti, UserHandle user, @Nullable Bundle options) {
        // If the target is suspended, the activity will not be successfully launched.
        // Do not unregister from package manager updates in this case
        if (!cti.isSuspended() && mRegistered) {
            if (mPersonalPackageMonitor != null) {
                mPersonalPackageMonitor.unregister();
            }
            if (mWorkPackageMonitor != null) {
                mWorkPackageMonitor.unregister();
            }
            mRegistered = false;
        }
        // If needed, show that intent is forwarded
        // from managed profile to owner or other way around.
        if (mProfileSwitchMessage != null) {
            Toast.makeText(getContext(), mProfileSwitchMessage, Toast.LENGTH_LONG).show();
        }
        if (!mSafeForwardingMode) {
            if (mHostActivity != null) {
                if (cti.startAsUser(mHostActivity, options, user)) {
                    onActivityStarted(cti);
                    maybeLogCrossProfileTargetLaunch(cti, user);
                }
            } else if (startTargetDirect(cti, options, user)) {
                onActivityStarted(cti);
                maybeLogCrossProfileTargetLaunch(cti, user);
            }
            return;
        }
        try {
            if (mHostActivity != null) {
                if (startTargetAsCaller(cti, options, user.getIdentifier())) {
                    onActivityStarted(cti);
                    maybeLogCrossProfileTargetLaunch(cti, user);
                }
            } else if (startTargetDirect(cti, options, user)) {
                onActivityStarted(cti);
                maybeLogCrossProfileTargetLaunch(cti, user);
            }
        } catch (RuntimeException e) {
            Slog.wtf(TAG, "Unable to launch as uid " + mLaunchedFromUid
                    + " package " + getLaunchedFromPackage() + ", while running in "
                    + ActivityThread.currentProcessName(), e);
        }
    }

    /**
     * Launch {@code cti} as if the original caller (the app that initiated the resolution) had
     * performed the start, using {@code Activity#startActivityAsCaller}. This mirrors {@code
     * DisplayResolveInfo#startAsCaller(ResolverActivity, Bundle, int)}, which requires an
     * Activity; because a {@link Dialog} is not an Activity, the equivalent calls are performed
     * directly against the hosting activity.
     */
    private boolean startTargetAsCaller(TargetInfo cti, Bundle options, int userId) {
        final Intent intent = cti.getResolvedIntent();
        // Replicates DisplayResolveInfo#startAsCaller: the package-private statics on
        // TargetInfo (com.android.internal.app.chooser) are not accessible from this class,
        // so their logic is inlined below.
        prepareIntentForCrossProfileLaunch(intent, userId);
        refreshIntentCreatorToken(intent);
        mHostActivity.startActivityAsCaller(intent, options, false, userId);
        return true;
    }

    /**
     * Fallback for non-Activity hosts: start the target directly from the dialog's context.
     */
    private boolean startTargetDirect(TargetInfo cti, Bundle options, UserHandle user) {
        final Intent intent = cti.getResolvedIntent();
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        prepareIntentForCrossProfileLaunch(intent, user.getIdentifier());
        refreshIntentCreatorToken(intent);
        getContext().startActivity(intent, options);
        return true;
    }

    /**
     * Inline copy of {@code TargetInfo.prepareIntentForCrossProfileLaunch} (package-private).
     * Fixes the URIs in {@code intent} if cross-profile sharing is required before launching it
     * as another user.
     */
    private static void prepareIntentForCrossProfileLaunch(Intent intent, int targetUserId) {
        final int currentUserId = UserHandle.myUserId();
        if (targetUserId != currentUserId) {
            intent.fixUris(currentUserId);
        }
    }

    /**
     * Inline copy of {@code TargetInfo.refreshIntentCreatorToken} (package-private). Refreshes the
     * intent's creator token with its current intent key fields.
     */
    private static void refreshIntentCreatorToken(Intent intent) {
        if (!preventIntentRedirect()) return;
        try {
            intent.setCreatorToken(
                    ActivityManager.getService().refreshIntentCreatorToken(
                            intent.cloneForCreatorToken()));
        } catch (RemoteException e) {
            throw new RuntimeException("Failure from system", e);
        }
    }

    private void maybeLogCrossProfileTargetLaunch(TargetInfo cti, UserHandle currentUserHandle) {
        if (!hasWorkProfile() || currentUserHandle.equals(getUser())) {
            return;
        }
        DevicePolicyEventLogger
                .createEvent(DevicePolicyEnums.RESOLVER_CROSS_PROFILE_TARGET_OPENED)
                .setBoolean(currentUserHandle.equals(getPersonalProfileUserHandle()))
                .setStrings(getMetricsCategory(),
                        cti instanceof ChooserTargetInfo ? "direct_share" : "other_target")
                .write();
    }

    public void onActivityStarted(TargetInfo cti) {
        // Do nothing
    }

    @Override // ResolverListCommunicator
    public boolean shouldGetActivityMetadata() {
        return false;
    }

    public boolean shouldAutoLaunchSingleChoice(TargetInfo target) {
        return !target.isSuspended();
    }

    void showTargetDetails(ResolveInfo ri) {
        Intent in = new Intent().setAction(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(Uri.fromParts("package", ri.activityInfo.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT);
        getContext().startActivityAsUser(in, mMultiProfilePagerAdapter.getCurrentUserHandle());
    }

    @VisibleForTesting
    protected ResolverListAdapter createResolverListAdapter(Context context,
            List<Intent> payloadIntents, Intent[] initialIntents, List<ResolveInfo> rList,
            boolean filterLastUsed, UserHandle userHandle) {
        Intent startIntent = getIntent();
        boolean isAudioCaptureDevice =
                startIntent.getBooleanExtra(EXTRA_IS_AUDIO_CAPTURE_DEVICE, false);
        UserHandle initialIntentsUserSpace = isLaunchedAsCloneProfile()
                && userHandle.equals(getPersonalProfileUserHandle())
                ? getCloneProfileUserHandle() : userHandle;
        return new ResolverListAdapter(context, payloadIntents, initialIntents, rList,
                filterLastUsed, createListController(userHandle), this,
                isAudioCaptureDevice, initialIntentsUserSpace);
    }

    private AbstractResolverComparator makeResolverComparator(UserHandle userHandle) {
        if (mHasSubclassSpecifiedResolutions) {
            return new NoOpResolverComparator(
                    getContext(), getTargetIntent(),
                    getResolverRankerServiceUserHandleList(userHandle));
        } else {
            return new ResolverRankerServiceResolverComparator(
                   getContext(),
                   getTargetIntent(),
                   getReferrerPackageName(),
                   null,
                   null,
                   getResolverRankerServiceUserHandleList(userHandle));
        }
    }

    @VisibleForTesting
    protected ResolverListController createListController(UserHandle userHandle) {
        UserHandle queryIntentsUser = getQueryIntentsUser(userHandle);
        AbstractResolverComparator resolverComparator = makeResolverComparator(userHandle);
        return new ResolverListController(
                getContext(),
                mPm,
                getTargetIntent(),
                getReferrerPackageName(),
                mLaunchedFromUid,
                userHandle,
                resolverComparator,
                queryIntentsUser);
    }

    /**
     * Sets up the content view.
     * @return <code>true</code> if the dialog is finishing and creation should halt.
     */
    private boolean configureContentView() {
        if (mMultiProfilePagerAdapter.getActiveListAdapter() == null) {
            throw new IllegalStateException("mMultiProfilePagerAdapter.getCurrentListAdapter() "
                    + "cannot be null.");
        }
        Trace.beginSection("configureContentView");
        // We partially rebuild the inactive adapter to determine if we should auto launch
        // isTabLoaded will be true here if the empty state screen is shown instead of the list.
        boolean rebuildCompleted = mMultiProfilePagerAdapter.rebuildActiveTab(true)
                || mMultiProfilePagerAdapter.getActiveListAdapter().isTabLoaded();
        if (shouldShowTabs()) {
            boolean rebuildInactiveCompleted = mMultiProfilePagerAdapter.rebuildInactiveTab(false)
                    || mMultiProfilePagerAdapter.getInactiveListAdapter().isTabLoaded();
            rebuildCompleted = rebuildCompleted && rebuildInactiveCompleted;
        }

        if (shouldUseMiniResolver()) {
            configureMiniResolverContent();
            Trace.endSection();
            return false;
        }

        if (useLayoutWithDefault()) {
            mLayoutId = R.layout.resolver_list_with_default;
        } else {
            mLayoutId = getLayoutResource();
        }
        setContentView(mLayoutId);
        mMultiProfilePagerAdapter.setupViewPager(findViewById(R.id.profile_pager));
        boolean result = postRebuildList(rebuildCompleted);
        Trace.endSection();
        return result;
    }

    /**
     * Mini resolver is shown when the user is choosing between browser[s] in this profile and a
     * single app in the other profile (see shouldUseMiniResolver()). It shows the single app icon
     * and asks the user if they'd like to open that cross-profile app or use the in-profile
     * browser.
     */
    private void configureMiniResolverContent() {
        mLayoutId = R.layout.miniresolver;
        setContentView(mLayoutId);

        DisplayResolveInfo sameProfileResolveInfo =
                mMultiProfilePagerAdapter.getActiveListAdapter().mDisplayList.get(0);
        boolean inWorkProfile = getCurrentProfile() == PROFILE_WORK;

        final ResolverListAdapter inactiveAdapter =
                mMultiProfilePagerAdapter.getInactiveListAdapter();
        final DisplayResolveInfo otherProfileResolveInfo = inactiveAdapter.mDisplayList.get(0);

        // Load the icon asynchronously
        ImageView icon = findViewById(R.id.icon);
        inactiveAdapter.new LoadIconTask(otherProfileResolveInfo) {
            @Override
            protected void onPostExecute(Drawable drawable) {
                if (!isDestroyed()) {
                    otherProfileResolveInfo.setDisplayIcon(drawable);
                    new ResolverListAdapter.ViewHolder(icon).bindIcon(otherProfileResolveInfo);
                }
            }
        }.execute();

        CharSequence targetDisplayLabel = otherProfileResolveInfo.getDisplayLabel();

        DevicePolicyResourcesManager devicePolicyResourcesManager = getSystemService(
                DevicePolicyManager.class).getResources();

        if (inWorkProfile) {
            ((TextView) findViewById(R.id.open_cross_profile)).setText(
                    devicePolicyResourcesManager.getString(MINIRESOLVER_OPEN_IN_PERSONAL,
                            () -> getString(R.string.miniresolver_open_in_personal,
                                    targetDisplayLabel),
                            targetDisplayLabel));
            ((Button) findViewById(R.id.use_same_profile_browser)).setText(
                    devicePolicyResourcesManager.getString(MINIRESOLVER_USE_WORK_BROWSER,
                            () -> getString(R.string.miniresolver_use_work_browser)));
        } else {
            ((TextView) findViewById(R.id.open_cross_profile)).setText(
                    devicePolicyResourcesManager.getString(MINIRESOLVER_OPEN_IN_WORK,
                            () -> getString(R.string.miniresolver_open_in_work,
                                    targetDisplayLabel),
                            targetDisplayLabel));
            ((Button) findViewById(R.id.use_same_profile_browser)).setText(
                    devicePolicyResourcesManager.getString(MINIRESOLVER_USE_PERSONAL_BROWSER,
                            () -> getString(R.string.miniresolver_use_personal_browser)));
        }

        findViewById(R.id.use_same_profile_browser).setOnClickListener(
                v -> {
                    safelyStartActivity(sameProfileResolveInfo);
                    finish();
                });

        findViewById(R.id.button_open).setOnClickListener(v -> {
            Intent intent = otherProfileResolveInfo.getResolvedIntent();
            safelyStartActivityAsUser(otherProfileResolveInfo,
                    inactiveAdapter.mResolverListController.getUserHandle());
            finish();
        });
    }

    /**
     * Mini resolver should be used when all of the following are true:
     * 1. This is the intent picker (ResolverActivity).
     * 2. This profile only has web browser matches.
     * 3. The other profile has a single non-browser match.
     */
    private boolean shouldUseMiniResolver() {
        if (!mIsIntentPicker) {
            return false;
        }
        if (mMultiProfilePagerAdapter.getActiveListAdapter() == null
                || mMultiProfilePagerAdapter.getInactiveListAdapter() == null) {
            return false;
        }
        List<DisplayResolveInfo> sameProfileList =
                mMultiProfilePagerAdapter.getActiveListAdapter().mDisplayList;
        List<DisplayResolveInfo> otherProfileList =
                mMultiProfilePagerAdapter.getInactiveListAdapter().mDisplayList;

        if (sameProfileList.isEmpty()) {
            Log.d(TAG, "No targets in the current profile");
            return false;
        }

        if (otherProfileList.size() != 1) {
            Log.d(TAG, "Found " + otherProfileList.size() + " resolvers in the other profile");
            return false;
        }

        if (otherProfileList.get(0).getResolveInfo().handleAllWebDataURI) {
            Log.d(TAG, "Other profile is a web browser");
            return false;
        }

        for (DisplayResolveInfo info : sameProfileList) {
            if (!info.getResolveInfo().handleAllWebDataURI) {
                Log.d(TAG, "Non-browser found in this profile");
                return false;
            }
        }

        return true;
    }

    /**
     * Finishing procedures to be performed after the list has been rebuilt.
     * </p>Subclasses must call postRebuildListInternal at the end of postRebuildList.
     * @param rebuildCompleted
     * @return <code>true</code> if the dialog is finishing and creation should halt.
     */
    protected boolean postRebuildList(boolean rebuildCompleted) {
        return postRebuildListInternal(rebuildCompleted);
    }

    /**
     * Finishing procedures to be performed after the list has been rebuilt.
     * @param rebuildCompleted
     * @return <code>true</code> if the dialog is finishing and creation should halt.
     */
    final boolean postRebuildListInternal(boolean rebuildCompleted) {
        int count = mMultiProfilePagerAdapter.getActiveListAdapter().getUnfilteredCount();

        // We only rebuild asynchronously when we have multiple elements to sort. In the case where
        // we're already done, we can check if we should auto-launch immediately.
        if (rebuildCompleted && maybeAutolaunchActivity()) {
            return true;
        }

        setupViewVisibilities();

        if (shouldShowTabs()) {
            setupProfileTabs();
        }

        return false;
    }

    private int isPermissionGranted(String permission, int uid) {
        return ActivityManager.checkComponentPermission(permission, uid,
                /* owningUid= */-1, /* exported= */ true);
    }

    /**
     * @return {@code true} if a resolved target is autolaunched, otherwise {@code false}
     */
    private boolean maybeAutolaunchActivity() {
        int numberOfProfiles = mMultiProfilePagerAdapter.getItemCount();
        if (resolverRespectAutoLaunchSingleChoice()
                && !getIntent().getBooleanExtra(Intent.EXTRA_AUTO_LAUNCH_SINGLE_CHOICE, true)) {
            return false;
        } else if (numberOfProfiles == 1 && maybeAutolaunchIfSingleTarget()) {
            return true;
        } else if (numberOfProfiles == 2
                && mMultiProfilePagerAdapter.getActiveListAdapter().isTabLoaded()
                && mMultiProfilePagerAdapter.getInactiveListAdapter().isTabLoaded()
                && (maybeAutolaunchIfNoAppsOnInactiveTab()
                        || maybeAutolaunchIfCrossProfileSupported())) {
            return true;
        }
        return false;
    }

    private boolean maybeAutolaunchIfSingleTarget() {
        int count = mMultiProfilePagerAdapter.getActiveListAdapter().getUnfilteredCount();
        if (count != 1) {
            return false;
        }

        if (mMultiProfilePagerAdapter.getActiveListAdapter().getOtherProfile() != null) {
            return false;
        }

        // Only one target, so we're a candidate to auto-launch!
        final TargetInfo target = mMultiProfilePagerAdapter.getActiveListAdapter()
                .targetInfoForPosition(0, false);
        if (shouldAutoLaunchSingleChoice(target)) {
            safelyStartActivity(target);
            finish();
            return true;
        }
        return false;
    }

    private boolean maybeAutolaunchIfNoAppsOnInactiveTab() {
        int count = mMultiProfilePagerAdapter.getActiveListAdapter().getUnfilteredCount();
        if (count != 1) {
            return false;
        }
        ResolverListAdapter inactiveListAdapter =
                mMultiProfilePagerAdapter.getInactiveListAdapter();
        if (inactiveListAdapter.getUnfilteredCount() != 0) {
            return false;
        }
        TargetInfo target = mMultiProfilePagerAdapter.getActiveListAdapter()
                .targetInfoForPosition(0, false);
        safelyStartActivity(target);
        finish();
        return true;
    }

    /**
     * When we have a personal and a work profile, we auto launch in the following scenario:
     * - There is 1 resolved target on each profile
     * - That target is the same app on both profiles
     * - The target app has permission to communicate cross profiles
     * - The target app has declared it supports cross-profile communication via manifest metadata
     */
    private boolean maybeAutolaunchIfCrossProfileSupported() {
        ResolverListAdapter activeListAdapter = mMultiProfilePagerAdapter.getActiveListAdapter();
        int count = activeListAdapter.getUnfilteredCount();
        if (count != 1) {
            return false;
        }
        ResolverListAdapter inactiveListAdapter =
                mMultiProfilePagerAdapter.getInactiveListAdapter();
        if (inactiveListAdapter.getUnfilteredCount() != 1) {
            return false;
        }
        TargetInfo activeProfileTarget = activeListAdapter
                .targetInfoForPosition(0, false);
        TargetInfo inactiveProfileTarget = inactiveListAdapter.targetInfoForPosition(0, false);
        if (!Objects.equals(activeProfileTarget.getResolvedComponentName(),
                inactiveProfileTarget.getResolvedComponentName())) {
            return false;
        }
        if (!shouldAutoLaunchSingleChoice(activeProfileTarget)) {
            return false;
        }
        String packageName = activeProfileTarget.getResolvedComponentName().getPackageName();
        if (!canAppInteractCrossProfiles(packageName)) {
            return false;
        }

        DevicePolicyEventLogger
                .createEvent(DevicePolicyEnums.RESOLVER_AUTOLAUNCH_CROSS_PROFILE_TARGET)
                .setBoolean(activeListAdapter.getUserHandle()
                        .equals(getPersonalProfileUserHandle()))
                .setStrings(getMetricsCategory())
                .write();
        safelyStartActivity(activeProfileTarget);
        finish();
        return true;
    }

    /**
     * Returns whether the package has the necessary permissions to interact across profiles on
     * behalf of a given user.
     *
     * <p>This means meeting the following condition:
     * <ul>
     *     <li>The app's {@link ApplicationInfo#crossProfile} flag must be true, and at least
     *     one of the following conditions must be fulfilled</li>
     *     <li>{@code Manifest.permission.INTERACT_ACROSS_USERS_FULL} granted.</li>
     *     <li>{@code Manifest.permission.INTERACT_ACROSS_USERS} granted.</li>
     *     <li>{@code Manifest.permission.INTERACT_ACROSS_PROFILES} granted, or the corresponding
     *     AppOps {@code android:interact_across_profiles} is set to "allow".</li>
     * </ul>
     *
     */
    private boolean canAppInteractCrossProfiles(String packageName) {
        ApplicationInfo applicationInfo;
        try {
            applicationInfo = getPackageManager().getApplicationInfo(packageName, 0);
        } catch (NameNotFoundException e) {
            Log.e(TAG, "Package " + packageName + " does not exist on current user.");
            return false;
        }
        if (!applicationInfo.crossProfile) {
            return false;
        }

        int packageUid = applicationInfo.uid;

        if (isPermissionGranted(android.Manifest.permission.INTERACT_ACROSS_USERS_FULL,
                packageUid) == PackageManager.PERMISSION_GRANTED) {
            return true;
        }
        if (isPermissionGranted(android.Manifest.permission.INTERACT_ACROSS_USERS, packageUid)
                == PackageManager.PERMISSION_GRANTED) {
            return true;
        }
        if (PermissionChecker.checkPermissionForPreflight(getContext(), INTERACT_ACROSS_PROFILES,
                PID_UNKNOWN, packageUid, packageName) == PackageManager.PERMISSION_GRANTED) {
            return true;
        }
        return false;
    }

    private boolean isAutolaunching() {
        return !mRegistered && isFinishing();
    }

    private void setupProfileTabs() {
        maybeHideDivider();
        TabHost tabHost = findViewById(R.id.profile_tabhost);
        tabHost.setup();
        ViewPager viewPager = findViewById(R.id.profile_pager);
        viewPager.setSaveEnabled(false);

        Button personalButton = (Button) getLayoutInflater().inflate(
                R.layout.resolver_profile_tab_button, tabHost.getTabWidget(), false);
        personalButton.setText(getPersonalTabLabel());
        personalButton.setContentDescription(getPersonalTabAccessibilityLabel());

        TabHost.TabSpec tabSpec = tabHost.newTabSpec(TAB_TAG_PERSONAL)
                .setContent(R.id.profile_pager)
                .setIndicator(personalButton);
        tabHost.addTab(tabSpec);

        Button workButton = (Button) getLayoutInflater().inflate(
                R.layout.resolver_profile_tab_button, tabHost.getTabWidget(), false);
        workButton.setText(getWorkTabLabel());
        workButton.setContentDescription(getWorkTabAccessibilityLabel());

        tabSpec = tabHost.newTabSpec(TAB_TAG_WORK)
                .setContent(R.id.profile_pager)
                .setIndicator(workButton);
        tabHost.addTab(tabSpec);

        TabWidget tabWidget = tabHost.getTabWidget();
        tabWidget.setVisibility(View.VISIBLE);
        updateActiveTabStyle(tabHost);

        tabHost.setOnTabChangedListener(tabId -> {
            updateActiveTabStyle(tabHost);
            if (TAB_TAG_PERSONAL.equals(tabId)) {
                viewPager.setCurrentItem(0);
            } else {
                viewPager.setCurrentItem(1);
            }
            setupViewVisibilities();
            maybeLogProfileChange();
            onProfileTabSelected();
            DevicePolicyEventLogger
                    .createEvent(DevicePolicyEnums.RESOLVER_SWITCH_TABS)
                    .setInt(viewPager.getCurrentItem())
                    .setStrings(getMetricsCategory())
                    .write();
        });

        viewPager.setVisibility(View.VISIBLE);
        tabHost.setCurrentTab(mMultiProfilePagerAdapter.getCurrentPage());
        mMultiProfilePagerAdapter.setOnProfileSelectedListener(
                new AbstractMultiProfilePagerAdapter.OnProfileSelectedListener() {
                    @Override
                    public void onProfileSelected(int index) {
                        tabHost.setCurrentTab(index);
                        resetButtonBar();
                        resetCheckedItem();
                    }

                    @Override
                    public void onProfilePageStateChanged(int state) {
                        onHorizontalSwipeStateChanged(state);
                    }
                });
        mOnSwitchOnWorkSelectedListener = () -> {
            final View workTab = tabHost.getTabWidget().getChildAt(1);
            boolean wasFocusable = workTab.isFocusable();
            boolean wasFocusableInTouchMode = workTab.isFocusableInTouchMode();
            workTab.setFocusable(true);
            workTab.setFocusableInTouchMode(true);
            workTab.requestFocus();
            // Reset the focusable-in-touch-mode flag, as taps are processed differently in this
            // mode. When an unfocused view is tapped, it requests focus first. If the request
            // succeeds, the rest of the touch event processing logic is ignored (e.g., the
            // onClickListener is not invoked).
            workTab.setFocusableInTouchMode(wasFocusableInTouchMode);
            workTab.setFocusable(wasFocusable);
        };
    }

    private String getPersonalTabLabel() {
        return getSystemService(DevicePolicyManager.class).getResources().getString(
                RESOLVER_PERSONAL_TAB, () -> getString(R.string.resolver_personal_tab));
    }

    private String getWorkTabLabel() {
        return getSystemService(DevicePolicyManager.class).getResources().getString(
                RESOLVER_WORK_TAB, () -> getString(R.string.resolver_work_tab));
    }

    void onHorizontalSwipeStateChanged(int state) {}

    private void maybeHideDivider() {
        if (!mIsIntentPicker) {
            return;
        }
        final View divider = findViewById(R.id.divider);
        if (divider == null) {
            return;
        }
        divider.setVisibility(View.GONE);
    }

    /**
     * Callback called when user changes the profile tab.
     * <p>This method is intended to be overridden by subclasses.
     */
    protected void onProfileTabSelected() {
        // The newly active profile's list view needs its own sectioned wrapper; the previous
        // tab's selection (including the highlighted row) does not carry over.
        mCardSelected = false;
        ensureSectionedAdapter();
        updateDialogChromeState();
    }

    private void resetCheckedItem() {
        if (!mIsIntentPicker) {
            return;
        }
        mLastSelected = ListView.INVALID_POSITION;
        mLastSelectedItemView = null;
        ListView inactiveListView = (ListView) mMultiProfilePagerAdapter.getInactiveAdapterView();
        if (inactiveListView.getCheckedItemCount() > 0) {
            inactiveListView.setItemChecked(inactiveListView.getCheckedItemPosition(), false);
        }
    }

    private String getPersonalTabAccessibilityLabel() {
        return getSystemService(DevicePolicyManager.class).getResources().getString(
                RESOLVER_PERSONAL_TAB_ACCESSIBILITY,
                () -> getString(R.string.resolver_personal_tab_accessibility));
    }

    private String getWorkTabAccessibilityLabel() {
        return getSystemService(DevicePolicyManager.class).getResources().getString(
                RESOLVER_WORK_TAB_ACCESSIBILITY,
                () -> getString(R.string.resolver_work_tab_accessibility));
    }

    private static int getAttrColor(Context context, int attr) {
        TypedArray ta = context.obtainStyledAttributes(new int[]{attr});
        int colorAccent = ta.getColor(0, 0);
        ta.recycle();
        return colorAccent;
    }

    private void updateActiveTabStyle(TabHost tabHost) {
        int currentTab = tabHost.getCurrentTab();
        TextView selected = (TextView) tabHost.getTabWidget().getChildAt(currentTab);
        TextView unselected = (TextView) tabHost.getTabWidget().getChildAt(1 - currentTab);
        selected.setSelected(true);
        unselected.setSelected(false);
    }

    private void setupViewVisibilities() {
        ResolverListAdapter activeListAdapter = mMultiProfilePagerAdapter.getActiveListAdapter();
        if (!mMultiProfilePagerAdapter.shouldShowEmptyStateScreen(activeListAdapter)) {
            addUseDifferentAppLabelIfNecessary(activeListAdapter);
        }
    }

    /**
     * Add a label to signify that the user can pick a different app.
     * @param adapter The adapter used to provide data to item views.
     */
    public void addUseDifferentAppLabelIfNecessary(ResolverListAdapter adapter) {
        // In the redesigned dialog the last chosen app is shown as the highlighted row at the
        // top of the list, so the "use a different app" stub header is not needed.
    }

    // ========================================================================
    // Redesigned dialog chrome (desktop style), see layout resolver_dialog.xml
    // ========================================================================

    /** Number of apps shown under the "Recommended apps" section header. */
    private static final int RECOMMENDED_SECTION_SIZE = 4;

    /** Top bar OK ("Open") button. */
    private TextView mOpenButton;
    /** Top bar cancel button. */
    private TextView mCancelButton;
    /** Search box filtering the app list. */
    private EditText mSearchView;
    /** "Always use for this file type" toggle. */
    private Switch mAlwaysSwitch;
    /** File type sub-label below the toggle (e.g. "image/jpeg"). */
    private TextView mFileTypeLabel;
    /** True when the highlighted "last used" row is the current selection. */
    private boolean mCardSelected;

    /** True once the dialog window has been remapped to a gravity-free ({@code TOP|LEFT})
     *  layout so that {@code x}/{@code y} are plain screen coordinates. */
    private boolean mWindowFreePlaced;
    /** Raw screen coordinates and window x/y captured when a drag gesture started. */
    private float mDragStartRawX;
    private float mDragStartRawY;
    private int mDragStartWindowX;
    private int mDragStartWindowY;
    /** Raw screen coordinates and window size captured when a resize gesture started. */
    private float mResizeStartRawX;
    private float mResizeStartRawY;
    private int mResizeStartWidth;
    private int mResizeStartHeight;
    private int mResizeStartWindowX;
    private int mResizeStartWindowY;

    /** Resize direction flags used by {@link #onResizeTouch(int, MotionEvent)}. */
    private static final int RESIZE_TOP = 1;
    private static final int RESIZE_BOTTOM = 2;
    private static final int RESIZE_LEFT = 4;
    private static final int RESIZE_RIGHT = 8;

    /**
     * Wires up the desktop-style dialog chrome (top bar buttons, search box, "always use"
     * toggle, file type label). Does nothing for the other layouts (e.g. the mini resolver).
     */
    private void setupDialogChrome() {
        if (mLayoutId != R.layout.resolver_dialog) {
            return;
        }
        mOpenButton = findViewById(R.id.resolver_dialog_ok);
        mCancelButton = findViewById(R.id.resolver_dialog_cancel);
        mSearchView = findViewById(R.id.resolver_dialog_search);
        mAlwaysSwitch = findViewById(R.id.resolver_dialog_always_switch);
        mFileTypeLabel = findViewById(R.id.resolver_dialog_file_type);

        if (mCancelButton != null) {
            mCancelButton.setOnClickListener(v -> finish());
        }
        if (mOpenButton != null) {
            mOpenButton.setOnClickListener(v -> onOpenButtonClick());
        }
        if (mSearchView != null) {
            mSearchView.addTextChangedListener(new TextWatcher() {
                @Override
                public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                }

                @Override
                public void onTextChanged(CharSequence s, int start, int before, int count) {
                }

                @Override
                public void afterTextChanged(Editable s) {
                    applySearchFilter(s == null ? null : s.toString());
                }
            });
        }
        if (mAlwaysSwitch != null) {
            mAlwaysSwitch.setOnCheckedChangeListener((buttonView, isChecked) ->
                    updateDialogChromeState());
        }

        final String type = getIntent().resolveType(getContext());
        if (mFileTypeLabel != null) {
            if (!TextUtils.isEmpty(type)) {
                mFileTypeLabel.setText(type);
                mFileTypeLabel.setVisibility(View.VISIBLE);
            } else {
                mFileTypeLabel.setVisibility(View.GONE);
            }
        }
        updateDialogChromeState();
        setupDialogFreeform();
    }

    /**
     * Makes the desktop-style resolver card movable (drag by its top bar). The window size
     * stays fixed at {@code 500dp x 600dp} (see {@link #sizeDialogWindow()}); only its
     * position can be changed by dragging. This turns the dialog into a plain floating
     * window sized and positioned explicitly through {@link WindowManager#updateViewLayout},
     * so it never wraps into a fullscreen window, and removes the dim/scrim that a
     * {@link Dialog} normally draws behind itself.
     *
     * <p>On the first drag gesture the window is remapped to a
     * {@link Gravity#TOP} | {@link Gravity#LEFT} layout (seeded from the decor view's current
     * on-screen position so switching gravity does not make the window jump); after that
     * {@code x}/{@code y} are plain screen coordinates.
     */
    private void setupDialogFreeform() {
        final Window window = getWindow();
        if (window == null) {
            return;
        }
        // Floating desktop card: no dim/scrim behind the dialog window.
        window.setDimAmount(0f);
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);

        // Tapping anywhere outside the card dismisses the dialog. Because this is a
        // non-fullscreen floating window without a dim layer, a tap on the blank area never
        // lands on the decor (it hits the transparent host window beneath), so the stock
        // Dialog "touched outside" handling cannot fire on its own. Asking the window manager
        // to watch outside touches delivers ACTION_OUTSIDE to us, which
        // Dialog.onTouchEvent -> Window.shouldCloseOnTouch() turns into a cancel()/dismiss().
        setCanceledOnTouchOutside(true);
        window.addFlags(WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH);

        final View topBar = findViewById(R.id.resolver_dialog_topbar);
        if (topBar != null) {
            topBar.setOnTouchListener(this::onTopBarTouch);
        }

    }

    /**
     * Wires one resize hot-spot: dragging it resizes the window with the opposite
     * edge/corner fixed, and hovering it shows the cursor used for that resize direction.
     */
    private void attachResizeEdge(int viewId, int resizeMask, int hoverPointerType) {
        final View edge = findViewById(viewId);
        if (edge == null) {
            return;
        }
        edge.setOnTouchListener((v, event) -> onResizeTouch(resizeMask, event));
        final Context context = getContext();
        edge.setOnHoverListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_HOVER_ENTER:
                case MotionEvent.ACTION_HOVER_MOVE:
                    // Desktop-style resize cursor while the mouse hovers the edge/corner.
                    edge.setPointerIcon(PointerIcon.getSystemIcon(context, hoverPointerType));
                    return true;
                case MotionEvent.ACTION_HOVER_EXIT:
                    edge.setPointerIcon(PointerIcon.getSystemIcon(context,
                            PointerIcon.TYPE_DEFAULT));
                    return true;
                default:
                    return true;
            }
        });
    }

    private boolean onTopBarTouch(View view, MotionEvent event) {
        final Window window = getWindow();
        if (window == null) {
            return false;
        }
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                ensureFreeWindowLayout();
                final WindowManager.LayoutParams attrs = window.getAttributes();
                mDragStartRawX = event.getRawX();
                mDragStartRawY = event.getRawY();
                mDragStartWindowX = attrs.x;
                mDragStartWindowY = attrs.y;
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                final WindowManager.LayoutParams attrs = window.getAttributes();
                final int newX = Math.round(mDragStartWindowX
                        + (event.getRawX() - mDragStartRawX));
                final int newY = Math.round(mDragStartWindowY
                        + (event.getRawY() - mDragStartRawY));
                attrs.x = clampWindowX(newX, attrs.width);
                attrs.y = clampWindowY(newY, attrs.height);
                window.getWindowManager().updateViewLayout(window.getDecorView(), attrs);
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                return true;
            default:
                return false;
        }
    }

    private boolean onResizeTouch(int resizeMask, MotionEvent event) {
        final Window window = getWindow();
        if (window == null) {
            return false;
        }
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                ensureFreeWindowLayout();
                final WindowManager.LayoutParams attrs = window.getAttributes();
                mResizeStartRawX = event.getRawX();
                mResizeStartRawY = event.getRawY();
                mResizeStartWidth = attrs.width;
                mResizeStartHeight = attrs.height;
                mResizeStartWindowX = attrs.x;
                mResizeStartWindowY = attrs.y;
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                final WindowManager.LayoutParams attrs = window.getAttributes();
                final DisplayMetrics metrics = getResources().getDisplayMetrics();
                final int minWidth = Math.round(metrics.density * 320f);
                final int minHeight = Math.round(metrics.density * 400f);
                final float dx = event.getRawX() - mResizeStartRawX;
                final float dy = event.getRawY() - mResizeStartRawY;
                final int origRight = mResizeStartWindowX + mResizeStartWidth;
                final int origBottom = mResizeStartWindowY + mResizeStartHeight;
                int width = mResizeStartWidth;
                int height = mResizeStartHeight;
                if ((resizeMask & RESIZE_LEFT) != 0) {
                    width -= Math.round(dx);
                } else if ((resizeMask & RESIZE_RIGHT) != 0) {
                    width += Math.round(dx);
                }
                if ((resizeMask & RESIZE_TOP) != 0) {
                    height -= Math.round(dy);
                } else if ((resizeMask & RESIZE_BOTTOM) != 0) {
                    height += Math.round(dy);
                }
                // Keep a usable minimum size and never grow past the screen.
                width = Math.max(minWidth, Math.min(width, metrics.widthPixels));
                height = Math.max(minHeight, Math.min(height, metrics.heightPixels));
                attrs.width = width;
                attrs.height = height;
                // Keep the edge opposite to the dragged one fixed on screen. When clamping the
                // position the window stays fully inside the visible area anyway.
                attrs.x = (resizeMask & RESIZE_LEFT) != 0
                        ? origRight - width : mResizeStartWindowX;
                attrs.y = (resizeMask & RESIZE_TOP) != 0
                        ? origBottom - height : mResizeStartWindowY;
                attrs.x = clampWindowX(attrs.x, attrs.width);
                attrs.y = clampWindowY(attrs.y, attrs.height);
                window.getWindowManager().updateViewLayout(window.getDecorView(), attrs);
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                return true;
            default:
                return false;
        }
    }

    /**
     * Remaps the window to {@code Gravity.TOP | Gravity.LEFT} the first time a drag/resize
     * gesture starts, so that {@code x}/{@code y} become plain screen coordinates (instead of
     * offsets from the gravity anchor). The current on-screen position is read from the decor
     * view, so changing the gravity does not move the window.
     */
    private void ensureFreeWindowLayout() {
        if (mWindowFreePlaced) {
            return;
        }
        final Window window = getWindow();
        if (window == null) {
            return;
        }
        final WindowManager.LayoutParams attrs = window.getAttributes();
        final View decor = window.getDecorView();
        final int[] location = new int[2];
        decor.getLocationOnScreen(location);
        attrs.gravity = Gravity.TOP | Gravity.LEFT;
        attrs.x = location[0];
        attrs.y = location[1];
        window.getWindowManager().updateViewLayout(decor, attrs);
        mWindowFreePlaced = true;
    }

    /** Clamps a window x so the dialog stays fully on screen horizontally. */
    private int clampWindowX(int x, int width) {
        return Math.max(0, Math.min(x, getResources().getDisplayMetrics().widthPixels - width));
    }

    /** Clamps a window y so the dialog stays fully on screen vertically. */
    private int clampWindowY(int y, int height) {
        return Math.max(0, Math.min(y, getResources().getDisplayMetrics().heightPixels - height));
    }

    /**
     * Top bar OK button: opens the selected app (the highlighted "last used" row when it is
     * selected, otherwise the checked list item), honoring the "always use" toggle.
     */
    private void onOpenButtonClick() {
        if (isFinishing()) {
            return;
        }
        final boolean always = isAlwaysToggleOn();
        if (mCardSelected) {
            final DisplayResolveInfo filteredItem =
                    mMultiProfilePagerAdapter.getActiveListAdapter().getFilteredItem();
            if (filteredItem != null && onTargetSelected(filteredItem, always)) {
                logDisambigResult(always);
                finish();
            }
            return;
        }
        final ListView listView = (ListView) mMultiProfilePagerAdapter.getActiveAdapterView();
        if (listView == null) {
            return;
        }
        final int checkedPos = listView.getCheckedItemPosition();
        if (checkedPos == ListView.INVALID_POSITION) {
            return;
        }
        final int basePos = listPosToBaseListPos(listView, checkedPos);
        if (basePos == AbsListView.INVALID_POSITION) {
            return;
        }
        startSelected(basePos, always, true);
    }

    private boolean isAlwaysToggleOn() {
        return mAlwaysSwitch != null && mAlwaysSwitch.isChecked();
    }

    /** Applies the search box query to the wrapped list adapter of the active profile. */
    private void applySearchFilter(@Nullable String query) {
        final ListView listView = (ListView) mMultiProfilePagerAdapter.getActiveAdapterView();
        if (listView == null) {
            return;
        }
        final ListAdapter adapter = listView.getAdapter();
        if (adapter instanceof SectionedListAdapter sectioned) {
            sectioned.applyFilter(query);
        }
        updateDialogChromeState();
    }

    /** Enables/disables the OK button based on the current selection (card or checked item). */
    private void updateDialogChromeState() {
        if (mOpenButton == null) {
            return;
        }
        boolean hasSelection = mCardSelected;
        if (!hasSelection) {
            final ListView listView =
                    (ListView) mMultiProfilePagerAdapter.getActiveAdapterView();
            if (listView != null) {
                hasSelection = listView.getCheckedItemPosition() != ListView.INVALID_POSITION;
            }
        }
        mOpenButton.setEnabled(hasSelection);
    }

    /**
     * Opens the highlighted "last used" app, honoring the "always use" toggle.
     */
    private void onHighlightedRowClicked() {
        if (isFinishing()) {
            return;
        }
        final DisplayResolveInfo item =
                mMultiProfilePagerAdapter.getActiveListAdapter().getFilteredItem();
        if (item == null) {
            return;
        }
        final boolean always = isAlwaysToggleOn();
        if (onTargetSelected(item, always)) {
            logDisambigResult(always);
            finish();
        }
    }

    /** Logs the outcome of a disambiguation (always/once/tap + hidden featured metric). */
    private void logDisambigResult(boolean always) {
        if (always && mSupportsAlwaysUseOption) {
            MetricsLogger.action(
                    getContext(), MetricsProto.MetricsEvent.ACTION_APP_DISAMBIG_ALWAYS);
        } else if (mSupportsAlwaysUseOption) {
            MetricsLogger.action(
                    getContext(), MetricsProto.MetricsEvent.ACTION_APP_DISAMBIG_JUST_ONCE);
        } else {
            MetricsLogger.action(
                    getContext(), MetricsProto.MetricsEvent.ACTION_APP_DISAMBIG_TAP);
        }
        MetricsLogger.action(getContext(),
                mMultiProfilePagerAdapter.getActiveListAdapter().hasFilteredItem()
                        ? MetricsProto.MetricsEvent.ACTION_HIDE_APP_DISAMBIG_APP_FEATURED
                        : MetricsProto.MetricsEvent.ACTION_HIDE_APP_DISAMBIG_NONE_FEATURED);
    }

    /**
     * Wraps the active profile's ListView with a {@link SectionedListAdapter} (highlighted
     * "last used" row + "Recommended apps" / "Other apps" section headers) if it is not
     * wrapped yet, and refreshes the highlighted row's icon.
     */
    @Nullable
    private SectionedListAdapter ensureSectionedAdapter() {
        final ListView listView = (ListView) mMultiProfilePagerAdapter.getActiveAdapterView();
        if (listView == null) {
            return null;
        }
        final ListAdapter current = listView.getAdapter();
        SectionedListAdapter sectioned;
        if (current instanceof SectionedListAdapter wrapped) {
            sectioned = wrapped;
        } else if (current instanceof ResolverListAdapter base) {
            sectioned = new SectionedListAdapter(listView, base);
            listView.setAdapter(sectioned);
            // ListView.setAdapter clears the checked state, so re-apply the preselection and
            // refresh the button states afterwards.
            maybePreselectTarget(base);
            resetButtonBar();
        } else {
            return null;
        }
        // (Re)load the highlighted row's icon (the filtered/last used app); the task is a
        // no-op when there is no filtered item.
        final View highlightedRow = sectioned.getHighlightedRow();
        if (highlightedRow != null) {
            sectioned.getWrappedAdapter().loadFilteredItemIconTaskAsync(
                    highlightedRow.findViewById(R.id.resolver_dialog_row_icon));
        }
        updateDialogChromeState();
        return sectioned;
    }

    /**
     * Maps a position in the (possibly sectioned) list view to a position in the wrapped
     * {@link ResolverListAdapter}.
     *
     * @return the base list position, or {@code AbsListView.INVALID_POSITION} for structural
     *     rows (highlighted row, section headers).
     */
    private int listPosToBaseListPos(@Nullable ListView listView, int listPos) {
        if (listView == null || listPos < 0) {
            return AbsListView.INVALID_POSITION;
        }
        final ListAdapter adapter = listView.getAdapter();
        if (adapter instanceof SectionedListAdapter sectioned) {
            return sectioned.baseListPositionAt(listPos);
        }
        return listPos;
    }

    /** Inverse of {@link #listPosToBaseListPos(ListView, int)} for app rows. */
    private int baseListPosToListPos(@Nullable ListView listView, int basePos) {
        if (listView == null || basePos < 0) {
            return AbsListView.INVALID_POSITION;
        }
        final ListAdapter adapter = listView.getAdapter();
        if (adapter instanceof SectionedListAdapter sectioned) {
            return sectioned.positionAtBaseListPos(basePos);
        }
        return basePos;
    }

    /**
     * Maps a display-list index to a list view position, accounting for the filtered (last
     * chosen) item which is presented as the highlighted row rather than a list item.
     */
    private int displayIndexToListPos(@Nullable ListView listView, ResolverListAdapter adapter,
            int displayIndex) {
        int basePos = displayIndex;
        if (adapter.hasFilteredItem()) {
            final int filteredDisplayPos = adapter.getFilteredPosition();
            if (displayIndex == filteredDisplayPos) {
                return AbsListView.INVALID_POSITION;
            }
            basePos = displayIndex < filteredDisplayPos ? displayIndex : displayIndex - 1;
        }
        return baseListPosToListPos(listView, basePos);
    }

    private void setupAdapterListView(ListView listView, ItemClickListener listener) {
        listView.setOnItemClickListener(listener);
        listView.setOnItemLongClickListener(listener);

        if (mSupportsAlwaysUseOption) {
            listView.setChoiceMode(AbsListView.CHOICE_MODE_SINGLE);
        }
    }

    /**
     * Configure the area above the app selection list (title, content preview, etc).
     */
    private void maybeCreateHeader(ResolverListAdapter listAdapter) {
        if (mHeaderCreatorUser != null
                && !listAdapter.getUserHandle().equals(mHeaderCreatorUser)) {
            return;
        }
        if (!shouldShowTabs()
                && listAdapter.getCount() == 0 && listAdapter.getPlaceholderCount() == 0) {
            final TextView titleView = findViewById(R.id.title);
            if (titleView != null) {
                titleView.setVisibility(View.GONE);
            }
        }

        CharSequence title = mTitle != null
                ? mTitle
                : getTitleForAction(getTargetIntent(), mDefaultTitleResId);

        // The heading follows the desktop dialog design: "Choose an app to open <file>" when
        // the target file (or its type) is known, otherwise the regular resolver title.
        final String targetName = getFileNameForHeading();
        final CharSequence heading = !TextUtils.isEmpty(targetName)
                ? getString(R.string.resolver_dialog_choose_app_for_file, targetName)
                : title;

        if (!TextUtils.isEmpty(heading)) {
            final TextView titleView = findViewById(R.id.title);
            if (titleView != null) {
                titleView.setText(heading);
            }
            setTitle(title);
        }

        final ImageView iconView = findViewById(R.id.icon);
        if (iconView != null) {
            listAdapter.loadFilteredItemIconTaskAsync(iconView);
        }
        mHeaderCreatorUser = listAdapter.getUserHandle();
    }

    /**
     * Best-effort file name (or file type) of the intent being resolved, used to build the
     * "Choose an app to open {@code <file>}" heading.
     */
    @Nullable
    private String getFileNameForHeading() {
        final Intent intent = getIntent();
        final String extraTitle = intent.getStringExtra(Intent.EXTRA_TITLE);
        if (!TextUtils.isEmpty(extraTitle)) {
            return extraTitle;
        }
        final Uri data = intent.getData();
        if (data != null) {
            final String name = data.getLastPathSegment();
            if (!TextUtils.isEmpty(name)) {
                return name;
            }
        }
        final String type = intent.resolveType(getContext());
        if (!TextUtils.isEmpty(type)) {
            return type;
        }
        return null;
    }

    protected void resetButtonBar() {
        if (!mSupportsAlwaysUseOption) {
            updateDialogChromeState();
            return;
        }
        final ViewGroup buttonLayout = findViewById(R.id.button_bar);
        if (buttonLayout == null) {
            Log.e(TAG, "Layout unexpectedly does not have a button bar");
            return;
        }
        ResolverListAdapter activeListAdapter =
                mMultiProfilePagerAdapter.getActiveListAdapter();
        View buttonBarDivider = findViewById(R.id.resolver_button_bar_divider);
        if (!useLayoutWithDefault()) {
            int inset = mSystemWindowInsets != null ? mSystemWindowInsets.bottom : 0;
            buttonLayout.setPadding(buttonLayout.getPaddingLeft(), buttonLayout.getPaddingTop(),
                    buttonLayout.getPaddingRight(), getResources().getDimensionPixelSize(
                            R.dimen.resolver_button_bar_spacing) + inset);
        }
        if (activeListAdapter.isTabLoaded()
                && mMultiProfilePagerAdapter.shouldShowEmptyStateScreen(activeListAdapter)
                && !useLayoutWithDefault()) {
            buttonLayout.setVisibility(View.INVISIBLE);
            if (buttonBarDivider != null) {
                buttonBarDivider.setVisibility(View.INVISIBLE);
            }
            setButtonBarIgnoreOffset(/* ignoreOffset */ false);
            return;
        }
        if (buttonBarDivider != null) {
            buttonBarDivider.setVisibility(View.VISIBLE);
        }
        buttonLayout.setVisibility(View.VISIBLE);
        setButtonBarIgnoreOffset(/* ignoreOffset */ true);

        mOnceButton = (Button) buttonLayout.findViewById(R.id.button_once);
        mAlwaysButton = (Button) buttonLayout.findViewById(R.id.button_always);

        resetAlwaysOrOnceButtonBar();
        updateDialogChromeState();
    }

    /**
     * Updates the button bar container {@code ignoreOffset} layout param.
     * <p>Setting this to {@code true} means that the button bar will be glued to the bottom of
     * the screen.
     */
    private void setButtonBarIgnoreOffset(boolean ignoreOffset) {
        View container = findViewById(R.id.button_bar_container);
        if (container != null
                && container.getLayoutParams() instanceof ResolverDrawerLayout.LayoutParams lp) {
            lp.ignoreOffset = ignoreOffset;
            container.setLayoutParams(lp);
        }
    }

    private void resetAlwaysOrOnceButtonBar() {
        // Disable both buttons initially
        setAlwaysButtonEnabled(false, ListView.INVALID_POSITION, false);
        mOnceButton.setEnabled(false);

        int filteredPosition = mMultiProfilePagerAdapter.getActiveListAdapter()
                .getFilteredPosition();
        if (useLayoutWithDefault() && filteredPosition != ListView.INVALID_POSITION) {
            setAlwaysButtonEnabled(true, filteredPosition, false);
            mOnceButton.setEnabled(true);
            // Focus the button if we already have the default option
            mOnceButton.requestFocus();
            return;
        }

        // When the items load in, if an item was already selected, enable the buttons
        ListView currentAdapterView = (ListView) mMultiProfilePagerAdapter.getActiveAdapterView();
        if (currentAdapterView != null
                && currentAdapterView.getCheckedItemPosition() != ListView.INVALID_POSITION) {
            final int checkedBasePos = listPosToBaseListPos(
                    currentAdapterView, currentAdapterView.getCheckedItemPosition());
            if (checkedBasePos != AbsListView.INVALID_POSITION) {
                setAlwaysButtonEnabled(true, checkedBasePos, true);
                mOnceButton.setEnabled(true);
            }
        }
    }

    @Override // ResolverListCommunicator
    public boolean useLayoutWithDefault() {
        // The redesigned dialog always renders the resolver_dialog layout; the "default app"
        // (last chosen) is presented as the highlighted row at the top of the list instead of
        // the "use a different app" header of the resolver_list_with_default layout.
        return false;
    }

    /**
     * If {@code retainInOnStop} is set to true, we will not finish ourselves when onStop gets
     * called and we are launched in a new task.
     */
    protected void setRetainInOnStop(boolean retainInOnStop) {
        mRetainInOnStop = retainInOnStop;
    }

    /**
     * Check a simple match for the component of two ResolveInfos.
     */
    @Override // ResolverListCommunicator
    public boolean resolveInfoMatch(ResolveInfo lhs, ResolveInfo rhs) {
        return lhs == null ? rhs == null
                : lhs.activityInfo == null ? rhs.activityInfo == null
                : Objects.equals(lhs.activityInfo.name, rhs.activityInfo.name)
                && Objects.equals(lhs.activityInfo.packageName, rhs.activityInfo.packageName)
                        // Comparing against resolveInfo.userHandle in case cloned apps are present,
                        // as they will have the same activityInfo.
                && Objects.equals(lhs.userHandle, rhs.userHandle);
    }

    protected String getMetricsCategory() {
        return METRICS_CATEGORY_RESOLVER;
    }

    @Override // ResolverListCommunicator
    public void onHandlePackagesChanged(ResolverListAdapter listAdapter) {
        if (listAdapter == mMultiProfilePagerAdapter.getActiveListAdapter()) {
            if (listAdapter.getUserHandle().equals(getWorkProfileUserHandle())
                    && mQuietModeManager.isWaitingToEnableWorkProfile()) {
                // We have just turned on the work profile and entered the pass code to start it,
                // now we are waiting to receive the ACTION_USER_UNLOCKED broadcast. There is no
                // point in reloading the list now, since the work profile user is still
                // turning on.
                return;
            }
            boolean listRebuilt = mMultiProfilePagerAdapter.rebuildActiveTab(true);
            if (listRebuilt) {
                ResolverListAdapter activeListAdapter =
                        mMultiProfilePagerAdapter.getActiveListAdapter();
                activeListAdapter.notifyDataSetChanged();
                if (activeListAdapter.getCount() == 0 && !inactiveListAdapterHasItems()) {
                    // We no longer have any items...  just finish the dialog.
                    finish();
                }
            }
        } else {
            mMultiProfilePagerAdapter.clearInactiveProfileCache();
        }
    }

    private boolean inactiveListAdapterHasItems() {
        if (!shouldShowTabs()) {
            return false;
        }
        return mMultiProfilePagerAdapter.getInactiveListAdapter().getCount() > 0;
    }

    private BroadcastReceiver createWorkProfileStateReceiver() {
        return new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                String action = intent.getAction();
                if (!TextUtils.equals(action, Intent.ACTION_USER_UNLOCKED)
                        && !TextUtils.equals(action, Intent.ACTION_MANAGED_PROFILE_UNAVAILABLE)
                        && !TextUtils.equals(action, Intent.ACTION_MANAGED_PROFILE_AVAILABLE)) {
                    return;
                }

                int userId = intent.getIntExtra(Intent.EXTRA_USER_HANDLE, -1);

                if (userId != getWorkProfileUserHandle().getIdentifier()) {
                    return;
                }

                if (isWorkProfileEnabled()) {
                    if (mWorkProfileHasBeenEnabled) {
                        return;
                    }

                    mWorkProfileHasBeenEnabled = true;
                    mQuietModeManager.markWorkProfileEnabledBroadcastReceived();
                } else {
                    // Must be an UNAVAILABLE broadcast, so we watch for the next availability
                    mWorkProfileHasBeenEnabled = false;
                }

                if (mMultiProfilePagerAdapter.getCurrentUserHandle()
                        .equals(getWorkProfileUserHandle())) {
                    mMultiProfilePagerAdapter.rebuildActiveTab(true);
                } else {
                    mMultiProfilePagerAdapter.clearInactiveProfileCache();
                }
            }
        };
    }

    public static final class ResolvedComponentInfo {
        public final ComponentName name;
        private final List<Intent> mIntents = new ArrayList<>();
        private final List<ResolveInfo> mResolveInfos = new ArrayList<>();
        private boolean mPinned;
        private boolean mFixedAtTop;
        private boolean mPreferredActivity;

        public ResolvedComponentInfo(ComponentName name, Intent intent, ResolveInfo info) {
            this.name = name;
            add(intent, info);
        }

        public void add(Intent intent, ResolveInfo info) {
            mIntents.add(intent);
            mResolveInfos.add(info);
        }

        public int getCount() {
            return mIntents.size();
        }

        public Intent getIntentAt(int index) {
            return index >= 0 ? mIntents.get(index) : null;
        }

        public ResolveInfo getResolveInfoAt(int index) {
            return index >= 0 ? mResolveInfos.get(index) : null;
        }

        public int findIntent(Intent intent) {
            for (int i = 0, N = mIntents.size(); i < N; i++) {
                if (intent.equals(mIntents.get(i))) {
                    return i;
                }
            }
            return -1;
        }

        public int findResolveInfo(ResolveInfo info) {
            for (int i = 0, N = mResolveInfos.size(); i < N; i++) {
                if (info.equals(mResolveInfos.get(i))) {
                    return i;
                }
            }
            return -1;
        }

        public boolean isPinned() {
            return mPinned;
        }

        public void setPinned(boolean pinned) {
            mPinned = pinned;
        }

        public boolean isFixedAtTop() {
            return mFixedAtTop;
        }

        public void setFixedAtTop(boolean isFixedAtTop) {
            mFixedAtTop = isFixedAtTop;
        }

        public boolean isPreferredActivity() {
            return mPreferredActivity;
        }

        public void setPreferredActivity(boolean isPreferredActivity) {
            mPreferredActivity = isPreferredActivity;
        }
    }

    /**
     * Presents a {@link ResolverListAdapter} in the desktop dialog design: an optional
     * highlighted "last used" row at the top, a "Recommended apps" section header, the first
     * {@link #RECOMMENDED_SECTION_SIZE} apps, an "Other apps" section header for the remaining
     * apps, and optional filtering by the search box query.
     *
     * <p>Positions in this adapter differ from the wrapped adapter's positions; use
     * {@link #baseListPositionAt(int)} and {@link #positionAtBaseListPos(int)} to map them.
     */
    private class SectionedListAdapter extends BaseAdapter {
        /** Item view type of the highlighted "last used" row. */
        private static final int VIEW_TYPE_HIGHLIGHTED_ROW = 0;
        /** Item view type of the "Recommended apps" section header. */
        private static final int VIEW_TYPE_RECOMMENDED_HEADER = 1;
        /** Item view type of the "Other apps" section header. */
        private static final int VIEW_TYPE_OTHER_HEADER = 2;
        /** Item view type of the regular app rows (created by the wrapped adapter). */
        private static final int VIEW_TYPE_APP_ROW = 3;

        private final ListView mListView;
        private final ResolverListAdapter mBase;
        private final LayoutInflater mInflater;
        /**
         * Forwards the wrapped adapter's change notifications: the list view observes this
         * adapter, while the wrapped adapter (which loads icons/labels asynchronously) notifies
         * its own observers.
         */
        private final DataSetObserver mChangeForwarder = new DataSetObserver() {
            @Override
            public void onChanged() {
                notifyDataSetChanged();
            }

            @Override
            public void onInvalidated() {
                notifyDataSetChanged();
            }
        };

        @Nullable
        private View mHighlightedRow;
        @Nullable
        private View mRecommendedHeader;
        @Nullable
        private View mOtherAppsHeader;

        /**
         * Toggles the hovered state of the regular app rows. resolve_list_item is not itself
         * clickable, so ListView never flips its children into the hovered state on its own; this
         * makes the desktop mouse cursor light the row up through the state_hovered entry of
         * resolver_dialog_list_item_bg.
         */
        private final View.OnHoverListener mListRowHoverListener = (v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_HOVER_ENTER:
                case MotionEvent.ACTION_HOVER_MOVE:
                    if (!v.isHovered()) {
                        v.setHovered(true);
                    }
                    return true;
                case MotionEvent.ACTION_HOVER_EXIT:
                    if (v.isHovered()) {
                        v.setHovered(false);
                    }
                    return true;
                default:
                    return false;
            }
        };

        /** Base list positions matching the current query; {@code null} means "all". */
        @Nullable
        private List<Integer> mMatchedPositions;
        /** Cached labels for search matching (labels are loaded asynchronously). */
        private final Map<DisplayResolveInfo, CharSequence> mLabelCache = new HashMap<>();

        SectionedListAdapter(ListView listView, ResolverListAdapter base) {
            mListView = listView;
            mBase = base;
            mInflater = LayoutInflater.from(getContext());
            mBase.registerDataSetObserver(mChangeForwarder);
        }

        ResolverListAdapter getWrappedAdapter() {
            return mBase;
        }

        @Nullable
        View getHighlightedRow() {
            return mHighlightedRow;
        }

        private int baseCount() {
            return mBase.getCount();
        }

        private boolean hasHighlightedRow() {
            // Only present a highlighted row when there is an actual "last used" item in the
            // current resolution. hasFilteredItem() can be true while getFilteredItem() is
            // null (the stored last-chosen is not in the resolved list), which would render a
            // phantom/empty card above the "Recommended apps" section.
            return mBase.getFilteredItem() != null;
        }

        /** @return the base list positions shown (in display order) after filtering. */
        @NonNull
        private List<Integer> matchedPositions() {
            if (mMatchedPositions != null) {
                return mMatchedPositions;
            }
            final List<Integer> all = new ArrayList<>(baseCount());
            for (int i = 0; i < baseCount(); i++) {
                all.add(i);
            }
            return all;
        }

        /** @return the offset (within the matched items) of the "other apps" header, or -1. */
        private int otherAppsHeaderOffset() {
            return matchedPositions().size() > RECOMMENDED_SECTION_SIZE
                    ? RECOMMENDED_SECTION_SIZE : -1;
        }

        @Override
        public int getCount() {
            int count = 0;
            if (hasHighlightedRow()) {
                count++;
            }
            if (baseCount() > 0) {
                count++; // "recommended apps" header
            }
            count += matchedPositions().size();
            if (otherAppsHeaderOffset() >= 0) {
                count++;
            }
            return count;
        }

        /**
         * Maps a position of this adapter to a position of the wrapped resolver list.
         *
         * @return the base list position, or {@code AbsListView.INVALID_POSITION} for
         *     structural rows (highlighted row, section headers).
         */
        int baseListPositionAt(int position) {
            int p = position;
            if (hasHighlightedRow()) {
                if (p == 0) {
                    return AbsListView.INVALID_POSITION;
                }
                p--;
            }
            if (baseCount() > 0) {
                if (p == 0) {
                    return AbsListView.INVALID_POSITION; // "recommended apps" header
                }
                p--;
            }
            final List<Integer> matched = matchedPositions();
            final int otherOffset = otherAppsHeaderOffset();
            // otherOffset == -1 means no "Other apps" section; only offset for it when present.
            // Without the guard, p > -1 is always true and every row would be shifted one back,
            // mapping the first app row to -1.
            if (otherOffset >= 0 && p == otherOffset) {
                return AbsListView.INVALID_POSITION; // "other apps" header
            }
            if (otherOffset >= 0 && p > otherOffset) {
                p--;
            }
            if (p < 0 || p >= matched.size()) {
                return AbsListView.INVALID_POSITION;
            }
            return matched.get(p);
        }

        /** Inverse of {@link #baseListPositionAt(int)} for app rows. */
        int positionAtBaseListPos(int basePos) {
            final List<Integer> matched = matchedPositions();
            final int index = matched.indexOf(basePos);
            if (index < 0) {
                return AbsListView.INVALID_POSITION; // filtered out by the search query
            }
            int p = index;
            final int otherOffset = otherAppsHeaderOffset();
            // Items from index otherOffset onwards sit below the "other apps" header.
            if (otherOffset >= 0 && index >= otherOffset) {
                p++;
            }
            if (baseCount() > 0) {
                p++; // "recommended apps" header
            }
            if (hasHighlightedRow()) {
                p++;
            }
            return p;
        }

        /** Filters the shown apps by the given (case-insensitive) substring of the label. */
        void applyFilter(@Nullable String query) {
            final String trimmed = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
            if (trimmed.isEmpty()) {
                mMatchedPositions = null;
            } else {
                final List<Integer> matches = new ArrayList<>();
                for (int i = 0; i < baseCount(); i++) {
                    final TargetInfo target = mBase.getItem(i);
                    if (target == null) {
                        continue;
                    }
                    if (labelOf(target).toString().toLowerCase(Locale.ROOT).contains(trimmed)) {
                        matches.add(i);
                    }
                }
                mMatchedPositions = matches;
            }
            mLabelCache.clear();
            notifyDataSetChanged();
        }

        private CharSequence labelOf(TargetInfo target) {
            if (!(target instanceof DisplayResolveInfo dri)) {
                return "";
            }
            if (dri.hasDisplayLabel()) {
                return dri.getDisplayLabel();
            }
            CharSequence cached = mLabelCache.get(dri);
            if (cached == null) {
                final ActivityInfo activityInfo = dri.getResolveInfo().activityInfo;
                cached = activityInfo == null ? "" : activityInfo.loadLabel(getPackageManager());
                mLabelCache.put(dri, cached);
            }
            return cached;
        }

        @Override
        public TargetInfo getItem(int position) {
            final int basePos = baseListPositionAt(position);
            return basePos >= 0 ? mBase.getItem(basePos) : null;
        }

        @Override
        public long getItemId(int position) {
            final int basePos = baseListPositionAt(position);
            return basePos >= 0 ? mBase.getItemId(basePos) : 0L;
        }

        @Override
        public boolean areAllItemsEnabled() {
            return false;
        }

        @Override
        public boolean isEnabled(int position) {
            return baseListPositionAt(position) >= 0;
        }

        @Override
        public int getViewTypeCount() {
            // Highlighted row, recommended-apps header, other-apps header and app rows.
            return 4;
        }

        @Override
        public int getItemViewType(int position) {
            // Must mirror getView() exactly so that ListView only recycles a convertView of a
            // compatible item type. The highlighted row and the section headers use different
            // layouts/tags; handing one of them to the wrapped adapter's getView() would crash
            // (its ViewHolder lookup assumes every row is a "resolve_list_item").
            if (hasHighlightedRow() && position == 0) {
                return VIEW_TYPE_HIGHLIGHTED_ROW;
            }
            int p = position;
            if (hasHighlightedRow()) {
                p--;
            }
            if (baseCount() > 0 && p == 0) {
                return VIEW_TYPE_RECOMMENDED_HEADER;
            }
            if (baseCount() > 0) {
                p--;
            }
            if (p == otherAppsHeaderOffset()) {
                return VIEW_TYPE_OTHER_HEADER;
            }
            return VIEW_TYPE_APP_ROW;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            if (hasHighlightedRow() && position == 0) {
                return ensureHighlightedRow();
            }
            int p = position;
            if (hasHighlightedRow()) {
                p--;
            }
            if (baseCount() > 0 && p == 0) {
                return ensureSectionHeader(mRecommendedHeader,
                        R.string.resolver_dialog_section_recommended);
            }
            if (baseCount() > 0) {
                p--;
            }
            final List<Integer> matched = matchedPositions();
            final int otherOffset = otherAppsHeaderOffset();
            // otherOffset == -1 means there is no "Other apps" section; only account for the
            // header when it actually exists, otherwise p already indexes into `matched`.
            // (The previous unconditional "p > otherOffset" shift decremented every row when
            // otherOffset was -1, mapping the first app row to -1 -> IndexOutOfBounds.)
            if (otherOffset >= 0 && p == otherOffset) {
                return ensureSectionHeader(mOtherAppsHeader,
                        R.string.resolver_dialog_section_other);
            }
            if (otherOffset >= 0 && p > otherOffset) {
                p--;
            }
            // Only a recycled app-row view is reusable: the highlighted row and the section
            // headers use different layouts and do not carry the wrapped adapter's ViewHolder
            // tag. Recycling of foreign views is already prevented by getItemViewType(); the
            // check below is a defensive backup that drops any incompatible convertView so the
            // wrapped adapter never tries to bind an app row onto a header/highlight view.
            if (convertView != null
                    && !(convertView.getTag() instanceof ResolverListAdapter.ViewHolder)) {
                convertView = null;
            }
            final View row = mBase.getView(matched.get(p), convertView, parent);
            if (row != null) {
                row.setOnHoverListener(mListRowHoverListener);
            }
            return row;
        }

        private View ensureHighlightedRow() {
            if (mHighlightedRow == null) {
                mHighlightedRow = mInflater.inflate(
                        R.layout.resolver_dialog_highlight_row, mListView, false);
                mHighlightedRow.setOnClickListener(v -> onHighlightedRowClicked());
            }
            // Rebind the label on every bind so that asynchronously loaded labels show up.
            final DisplayResolveInfo item = mBase.getFilteredItem();
            if (item == null) {
                // No valid "last used" item for this resolution: never show stale content.
                mHighlightedRow.setVisibility(View.GONE);
                return mHighlightedRow;
            }
            mHighlightedRow.setVisibility(View.VISIBLE);
            final TextView label = mHighlightedRow.findViewById(R.id.resolver_dialog_row_label);
            final CharSequence text = item.hasDisplayLabel() ? item.getDisplayLabel() : "";
            if (!TextUtils.equals(text, label.getText())) {
                label.setText(text);
            }
            // Always (re)bind the icon against the current item. The loader is bound to the
            // item through a tag on the view, so it no-ops when the icon is already correct,
            // drops stale icons when the item changed, and never lets an older async load
            // overwrite the icon of a newer item. This guarantees the icon always matches the
            // label above the "Recommended apps" section.
            final ImageView iconView = mHighlightedRow.findViewById(
                    R.id.resolver_dialog_row_icon);
            mBase.loadFilteredItemIcon(iconView, item);
            return mHighlightedRow;
        }

        private View ensureSectionHeader(@Nullable View cached, @StringRes int textRes) {
            if (cached == null) {
                cached = mInflater.inflate(R.layout.resolver_dialog_section_header,
                        mListView, false);
                ((TextView) cached).setText(textRes);
                if (textRes == R.string.resolver_dialog_section_recommended) {
                    mRecommendedHeader = cached;
                } else {
                    mOtherAppsHeader = cached;
                }
            }
            return cached;
        }
    }

    class ItemClickListener implements AdapterView.OnItemClickListener,
            AdapterView.OnItemLongClickListener {
        @Override
        public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
            final ListView listView = parent instanceof ListView ? (ListView) parent : null;
            if (listView != null) {
                position -= listView.getHeaderViewsCount();
            }
            if (position < 0) {
                // Header views don't count.
                return;
            }
            // Translate the (possibly sectioned) list position to the wrapped list adapter's
            // position; structural rows (highlighted row, section headers) are ignored.
            position = listPosToBaseListPos(listView, position);
            if (position == AbsListView.INVALID_POSITION) {
                return;
            }
            // If we're still loading, we can't yet enable the buttons.
            if (mMultiProfilePagerAdapter.getActiveListAdapter()
                    .resolveInfoForPosition(position, true) == null) {
                return;
            }
            ListView currentAdapterView =
                    (ListView) mMultiProfilePagerAdapter.getActiveAdapterView();
            final int checkedPos = currentAdapterView.getCheckedItemPosition();
            final boolean hasValidSelection = checkedPos != ListView.INVALID_POSITION;
            if (!useLayoutWithDefault()
                    && (!hasValidSelection || mLastSelected != checkedPos)
                    && mAlwaysButton != null) {
                final int checkedBasePos = listPosToBaseListPos(currentAdapterView, checkedPos);
                if (checkedBasePos != AbsListView.INVALID_POSITION) {
                    setAlwaysButtonEnabled(hasValidSelection, checkedBasePos, true);
                }
                mOnceButton.setEnabled(hasValidSelection);
                if (hasValidSelection) {
                    currentAdapterView.smoothScrollToPosition(checkedPos);
                    mOnceButton.requestFocus();
                }
                mLastSelected = checkedPos;
                if (mLastSelectedItemView != null) {
                    mLastSelectedItemView.setStateDescription(null);
                }
                mLastSelectedItemView = view;
                mLastSelectedItemView.setStateDescription(
                        getString(com.android.internal.R.string.selected));
                // A list item was selected: the highlighted row is no longer the selection.
                mCardSelected = false;
                updateDialogChromeState();
            } else {
                startSelected(position, isAlwaysToggleOn(), true);
            }
        }

        @Override
        public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
            final ListView listView = parent instanceof ListView ? (ListView) parent : null;
            if (listView != null) {
                position -= listView.getHeaderViewsCount();
            }
            if (position < 0) {
                // Header views don't count.
                return false;
            }
            // Translate the (possibly sectioned) list position to the wrapped list adapter's
            // position; structural rows (highlighted row, section headers) are ignored.
            position = listPosToBaseListPos(listView, position);
            if (position == AbsListView.INVALID_POSITION) {
                return false;
            }
            ResolveInfo ri = mMultiProfilePagerAdapter.getActiveListAdapter()
                    .resolveInfoForPosition(position, true);
            showTargetDetails(ri);
            return true;
        }

    }

    static final boolean isSpecificUriMatch(int match) {
        match = match&IntentFilter.MATCH_CATEGORY_MASK;
        return match >= IntentFilter.MATCH_CATEGORY_HOST
                && match <= IntentFilter.MATCH_CATEGORY_PATH;
    }

    static class PickTargetOptionRequest extends PickOptionRequest {
        private final ResolverDialog mResolverDialog;

        public PickTargetOptionRequest(@Nullable ResolverDialog resolverDialog,
                @Nullable Prompt prompt, Option[] options,
                @Nullable Bundle extras) {
            super(prompt, options, extras);
            mResolverDialog = resolverDialog;
        }

        @Override
        public void onCancel() {
            super.onCancel();
            final ResolverDialog ra = mResolverDialog;
            if (ra != null) {
                ra.mPickOptionRequest = null;
                ra.finish();
            }
        }

        @Override
        public void onPickOptionResult(boolean finished, Option[] selections, Bundle result) {
            super.onPickOptionResult(finished, selections, result);
            if (selections.length != 1) {
                // TODO In a better world we would filter the UI presented here and let the
                // user refine. Maybe later.
                return;
            }

            final ResolverDialog ra = mResolverDialog;
            if (ra != null) {
                final TargetInfo ti = ra.mMultiProfilePagerAdapter.getActiveListAdapter()
                        .getItem(selections[0].getIndex());
                if (ra.onTargetSelected(ti, false)) {
                    ra.mPickOptionRequest = null;
                    ra.finish();
                }
            }
        }
    }

    protected void maybeLogProfileChange() {}

    /**
     * Returns the {@link UserHandle} to use when querying resolutions for intents in a
     * {@link ResolverListController} configured for the provided {@code userHandle}.
     */
    protected final UserHandle getQueryIntentsUser(UserHandle userHandle) {
        // In case launching app is in clonedProfile, and we are building the personal tab, intent
        // resolution will be attempted as clonedUser instead of user 0. This is because intent
        // resolution from user 0 and clonedUser is not guaranteed to return same results.
        // We do not care about the case when personal adapter is started with non-root user
        // (secondary user case), as clone profile is guaranteed to be non-active in that case.
        UserHandle queryIntentsUser = userHandle;
        if (isLaunchedAsCloneProfile() && userHandle.equals(getPersonalProfileUserHandle())) {
            queryIntentsUser = getCloneProfileUserHandle();
        }
        return queryIntentsUser;
    }

    /**
     * Returns the {@link List} of {@link UserHandle} to pass on to the
     * {@link ResolverRankerServiceResolverComparator} as per the provided {@code userHandle}.
     */
    @VisibleForTesting(visibility = PROTECTED)
    public final List<UserHandle> getResolverRankerServiceUserHandleList(UserHandle userHandle) {
        return getResolverRankerServiceUserHandleListInternal(userHandle);
    }

    @VisibleForTesting
    protected List<UserHandle> getResolverRankerServiceUserHandleListInternal(UserHandle
            userHandle) {
        List<UserHandle> userList = new ArrayList<>();
        userList.add(userHandle);
        // Add clonedProfileUserHandle to the list only if we are:
        // a. Building the Personal Tab.
        // b. CloneProfile exists on the device.
        if (userHandle.equals(getPersonalProfileUserHandle())
                && getCloneProfileUserHandle() != null) {
            userList.add(getCloneProfileUserHandle());
        }
        return userList;
    }

    /**
     * An a11y delegate that expands resolver drawer when gesture navigation reaches a partially
     * invisible target in the list.
     */
    public static class AppListAccessibilityDelegate extends View.AccessibilityDelegate {
        private final ResolverDrawerLayout mDrawer;
        @Nullable
        private final View mBottomBar;
        private final Rect mRect = new Rect();

        public AppListAccessibilityDelegate(ResolverDrawerLayout drawer) {
            mDrawer = drawer;
            mBottomBar = mDrawer.findViewById(R.id.button_bar_container);
        }

        @Override
        public boolean onRequestSendAccessibilityEvent(@androidx.annotation.NonNull ViewGroup host,
                @NonNull View child,
                @NonNull AccessibilityEvent event) {
            boolean result = super.onRequestSendAccessibilityEvent(host, child, event);
            if (result && event.getEventType() == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED
                    && mDrawer.isCollapsed()) {
                child.getBoundsOnScreen(mRect);
                int childTop = mRect.top;
                int childBottom = mRect.bottom;
                mDrawer.getBoundsOnScreen(mRect, true);
                int bottomBarHeight = mBottomBar == null ? 0 : mBottomBar.getHeight();
                int drawerTop = mRect.top;
                int drawerBottom = mRect.bottom - bottomBarHeight;
                if (drawerTop > childTop || childBottom > drawerBottom) {
                    mDrawer.setCollapsed(false);
                }
            }
            return result;
        }
    }
}
