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

package com.android.server.clipboard;

import static android.app.ActivityManagerInternal.ALLOW_FULL_ONLY;
import static android.app.privatecompute.flags.Flags.enablePccFrameworkSupport;
import static android.companion.virtual.VirtualDeviceParams.DEVICE_POLICY_CUSTOM;
import static android.companion.virtual.VirtualDeviceParams.POLICY_TYPE_CLIPBOARD;
import static android.content.ClipDescription.MIMETYPE_APPLICATION_ACTIVITY;
import static android.content.ClipDescription.MIMETYPE_APPLICATION_SHORTCUT;
import static android.content.ClipDescription.MIMETYPE_APPLICATION_TASK;
import static android.content.ClipDescription.MIMETYPE_TEXT_HTML;
import static android.content.ClipDescription.MIMETYPE_TEXT_INTENT;
import static android.content.ClipDescription.MIMETYPE_TEXT_PLAIN;
import static android.content.ClipDescription.MIMETYPE_TEXT_URILIST;
import static android.content.ClipDescription.MIMETYPE_UNKNOWN;
import static android.content.Context.DEVICE_ID_DEFAULT;
import static android.content.Context.DEVICE_ID_INVALID;

import static com.android.internal.util.FrameworkStatsLog.CLIPBOARD_GET_EVENT_REPORTED__CLIP_DATA_TYPE__MIMETYPE_APPLICATION_ACTIVITY;
import static com.android.internal.util.FrameworkStatsLog.CLIPBOARD_GET_EVENT_REPORTED__CLIP_DATA_TYPE__MIMETYPE_APPLICATION_SHORTCUT;
import static com.android.internal.util.FrameworkStatsLog.CLIPBOARD_GET_EVENT_REPORTED__CLIP_DATA_TYPE__MIMETYPE_APPLICATION_TASK;
import static com.android.internal.util.FrameworkStatsLog.CLIPBOARD_GET_EVENT_REPORTED__CLIP_DATA_TYPE__MIMETYPE_TEXT_HTML;
import static com.android.internal.util.FrameworkStatsLog.CLIPBOARD_GET_EVENT_REPORTED__CLIP_DATA_TYPE__MIMETYPE_TEXT_INTENT;
import static com.android.internal.util.FrameworkStatsLog.CLIPBOARD_GET_EVENT_REPORTED__CLIP_DATA_TYPE__MIMETYPE_TEXT_PLAIN;
import static com.android.internal.util.FrameworkStatsLog.CLIPBOARD_GET_EVENT_REPORTED__CLIP_DATA_TYPE__MIMETYPE_TEXT_URILIST;
import static com.android.internal.util.FrameworkStatsLog.CLIPBOARD_GET_EVENT_REPORTED__CLIP_DATA_TYPE__MIMETYPE_UNKNOWN;
import static com.android.server.clipboard.Flags.clipboardGetEventLogging;

import android.Manifest;
import android.annotation.NonNull;
import android.annotation.Nullable;
import android.annotation.UserIdInt;
import android.annotation.WorkerThread;
import android.app.ActivityManager;
import android.app.ActivityManagerInternal;
import android.app.AppOpsManager;
import android.app.IUriGrantsManager;
import android.app.KeyguardManager;
import android.app.UriGrantsManager;
import android.companion.virtual.VirtualDeviceManager;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.IClipboard;
import android.content.IOnPrimaryClipChangedListener;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.PackageManagerInternal;
import android.content.pm.UserInfo;
import android.database.Cursor;
import android.graphics.drawable.Drawable;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.IUserManager;
import android.os.Looper;
import android.os.Message;
import android.os.Parcel;
import android.os.PersistableBundle;
import android.os.Process;
import android.os.RemoteCallbackList;
import android.os.RemoteException;
import android.os.ServiceManager;
import android.os.SystemClock;
import android.os.SystemProperties;
import android.os.UserHandle;
import android.os.UserManager;
import android.provider.DeviceConfig;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.ArrayMap;
import android.util.ArraySet;
import android.util.IntArray;
import android.util.Pair;
import android.util.SafetyProtectionUtils;
import android.util.Slog;
import android.util.SparseArrayMap;
import android.util.SparseBooleanArray;
import android.util.SparseLongArray;
import android.view.Display;
import android.view.autofill.AutofillManagerInternal;
import android.view.textclassifier.TextClassificationContext;
import android.view.textclassifier.TextClassificationManager;
import android.view.textclassifier.TextClassifier;
import android.view.textclassifier.TextClassifierEvent;
import android.view.textclassifier.TextLinks;
import android.widget.Toast;

import com.android.internal.R;
import com.android.internal.annotations.GuardedBy;
import com.android.internal.annotations.VisibleForTesting;
import com.android.internal.util.FrameworkStatsLog;
import com.android.internal.util.function.pooled.PooledLambda;
import com.android.server.LocalServices;
import com.android.server.SystemService;
import com.android.server.UiThread;
import com.android.server.companion.virtual.VirtualDeviceManagerInternal;
import com.android.server.contentcapture.ContentCaptureManagerInternal;
import com.android.server.uri.UriGrantsManagerInternal;
import com.android.server.wm.WindowManagerInternal;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Implementation of the clipboard for copy and paste.
 * <p>
 * Caution: exception for clipboard data and isInternalSysWindowAppWithWindowFocus, any of data
 * is accessed by userId or uid should be in * the try segment between
 * Binder.clearCallingIdentity and Binder.restoreCallingIdentity.
 * </p>
 */
public class ClipboardService extends SystemService {

    private static final String TAG = "ClipboardService";

    @VisibleForTesting
    public static final long DEFAULT_CLIPBOARD_TIMEOUT_MILLIS = 3600000;

    /**
     * Device config property for whether clipboard auto clear is enabled on the device
     **/
    public static final String PROPERTY_AUTO_CLEAR_ENABLED =
            "auto_clear_enabled";

    /**
     * Device config property for time period in milliseconds after which clipboard is auto
     * cleared
     **/
    public static final String PROPERTY_AUTO_CLEAR_TIMEOUT =
            "auto_clear_timeout";

    // DeviceConfig properties
    private static final String PROPERTY_MAX_CLASSIFICATION_LENGTH = "max_classification_length";
    private static final int DEFAULT_MAX_CLASSIFICATION_LENGTH = 400;

    private static final int[] CLIP_DATA_TYPES_UNKNOWN = {
            CLIPBOARD_GET_EVENT_REPORTED__CLIP_DATA_TYPE__MIMETYPE_UNKNOWN
    };
    private static final long ACCESS_NOTIFICATION_SUPPRESSION_TIMEOUT_MILLIS = 1000L;

    private final ActivityManagerInternal mAmInternal;
    private final IUriGrantsManager mUgm;
    private final UriGrantsManagerInternal mUgmInternal;
    private final WindowManagerInternal mWm;
    private final VirtualDeviceManagerInternal mVdmInternal;
    private final VirtualDeviceManager mVdm;
    private BroadcastReceiver mVirtualDeviceRemovedReceiver;
    private VirtualDeviceManager.VirtualDeviceListener mVirtualDeviceListener;
    private final IUserManager mUm;
    private final PackageManager mPm;
    private final PackageManagerInternal mPmInternal;
    private final AppOpsManager mAppOps;
    private final ContentCaptureManagerInternal mContentCaptureInternal;
    private final AutofillManagerInternal mAutofillInternal;
    private final IBinder mPermissionOwner;
    private final Consumer<ClipData> mClipboardMonitor;
    private final Handler mWorkerHandler;
    private android.openfde.Clipboard waydroidClipboard = null;

    // ---- OpenFDE (waydroid) clipboard bridge configuration ----
    // The host clipboard bridge is a pure string channel. Plain text is transported
    // verbatim, while FILES use the Linux "text/uri-list" convention: newline separated
    // file:// URIs that point to paths the Linux host can open directly.
    private static final String WAYDROID_EXTERNAL_DOC_AUTHORITY =
            "com.android.externalstorage.documents";
    private static final String WAYDROID_EXTERNAL_DOC_ROOT = "primary:";
    private static final String WAYDROID_LINUX_DOC_AUTHORITY =
            "com.android.documentsui.linux.user";
    private static final String WAYDROID_VOLUMES_MOUNT = "/volumes/";
    private static final String WAYDROID_HOST_DATA_PROPERTY = "openfde.host_data_path";
    /**
     * Standard AOSP documents authorities that DocumentsUI also presents (Downloads,
     * Pictures/Music/Videos via MediaStore, ...).  Their documents live on the primary
     * storage volume, i.e. inside the container's {@code /data/media/0}, which the Linux
     * host reaches at {@code openfde.host_data_path}/data/media/0, so they can be resolved
     * to a real host path just like {@code primary:} external-storage documents.  Without
     * these, copying such a file to the Linux file manager silently pushed nothing to the
     * host clipboard (no "Paste" entry).
     */
    private static final String MEDIA_DOC_AUTHORITY = "com.android.providers.media.documents";
    private static final String DOWNLOADS_DOC_AUTHORITY =
            "com.android.providers.downloads.documents";
    /** Metadata keys/values mirrored from DocumentsUI's RuntimeDocumentClipper. */
    private static final String WAYDROID_CLIP_OP_TYPE_KEY = "clipper:opType";
    private static final int WAYDROID_CLIP_OP_COPY = 1;

    // ---- OpenFDE (waydroid) host clipboard read cache ----
    // Reading the Linux host clipboard is a blocking gbinder RPC whose latency
    // bubbles up from spawning wl-paste/xclip on the host, so it must NEVER run
    // while holding {@link #mLock} (a slow/stalled host would otherwise freeze
    // every clipboard caller in the whole system).  Instead the host value is read
    // at most once per {@link #WAYDROID_HOST_PASTE_MAX_AGE_MILLIS} with single-flight
    // semantics, so a burst of clipboard readers collapses to a single (lock-free)
    // RPC and steady-state reads hit the cache.  The host itself bounds the call
    // with its own subprocess timeout (see waydroid clipboard_manager.py), keeping
    // the worst case wait finite and out of the clipboard critical section.
    private static final long WAYDROID_HOST_PASTE_MAX_AGE_MILLIS = 300L;
    private final Object mHostPasteLock = new Object();
    @GuardedBy("mHostPasteLock")
    private String mHostPaste = "";
    @GuardedBy("mHostPasteLock")
    private long mHostPasteTimestamp = 0;


    @GuardedBy("mLock")
    // Maps (userId, deviceId) to Clipboard.
    private final SparseArrayMap<Integer, Clipboard> mClipboards = new SparseArrayMap<>();

    /**
     * The keys are uids that it is known that the user has recently and explicitly authorized
     * reading of the clipboard (e.g. Paste button). The values are the time according to
     * {@link SystemClock#elapsedRealtime()} when the authorization expires.
     */
    @GuardedBy("mLock")
    private final SparseLongArray mUserAuthorizedClipAccesses = new SparseLongArray();

    @GuardedBy("mLock")
    private boolean mShowAccessNotifications =
            ClipboardManager.DEVICE_CONFIG_DEFAULT_SHOW_ACCESS_NOTIFICATIONS;
    @GuardedBy("mLock")
    private boolean mAllowVirtualDeviceSilos =
            ClipboardManager.DEVICE_CONFIG_DEFAULT_ALLOW_VIRTUALDEVICE_SILOS;

    @GuardedBy("mLock")
    private int mMaxClassificationLength = DEFAULT_MAX_CLASSIFICATION_LENGTH;

    private final Object mLock = new Object();

    /**
     * Instantiates the clipboard.
     */
    public ClipboardService(Context context) {
        super(context);

        mAmInternal = LocalServices.getService(ActivityManagerInternal.class);
        mUgm = UriGrantsManager.getService();
        mUgmInternal = LocalServices.getService(UriGrantsManagerInternal.class);
        mWm = LocalServices.getService(WindowManagerInternal.class);
        // Can be null; not all products have CDM + VirtualDeviceManager
        mVdmInternal = LocalServices.getService(VirtualDeviceManagerInternal.class);
        mVdm = (mVdmInternal == null) ? null : getContext().getSystemService(
                VirtualDeviceManager.class);
        mPm = getContext().getPackageManager();
        mPmInternal = LocalServices.getService(PackageManagerInternal.class);
        mUm = (IUserManager) ServiceManager.getService(Context.USER_SERVICE);
        mAppOps = (AppOpsManager) getContext().getSystemService(Context.APP_OPS_SERVICE);
        mContentCaptureInternal = LocalServices.getService(ContentCaptureManagerInternal.class);
        mAutofillInternal = LocalServices.getService(AutofillManagerInternal.class);
        final IBinder permOwner = mUgmInternal.newUriPermissionOwner("clipboard");
        mPermissionOwner = permOwner;
        if (Build.IS_EMULATOR) {
            mClipboardMonitor = new EmulatorClipboardMonitor((clip) -> {
                synchronized (mLock) {
                    Clipboard clipboard = getClipboardLocked(0, DEVICE_ID_DEFAULT);
                    if (clipboard != null) {
                        setPrimaryClipInternalLocked(clipboard, clip, Process.SYSTEM_UID,
                                null);
                    }
                }
            });
        } else if (Build.IS_ARC) {
            mClipboardMonitor = new ArcClipboardMonitor((clip, uid) -> {
                setPrimaryClipInternal(clip, uid);
            });
        } else {
            mClipboardMonitor = (clip) -> {};
        }

        updateConfig();
        DeviceConfig.addOnPropertiesChangedListener(DeviceConfig.NAMESPACE_CLIPBOARD,
                getContext().getMainExecutor(), properties -> updateConfig());

        HandlerThread workerThread = new HandlerThread(TAG);
        workerThread.start();
        mWorkerHandler = workerThread.getThreadHandler();
        waydroidClipboard = android.openfde.Clipboard.getInstance(context);

    }

    @Override
    public void onStart() {
        publishBinderService(Context.CLIPBOARD_SERVICE, new ClipboardImpl());
        LocalServices.addService(ClipboardManagerInternal.class, new ClipboardInternalImpl());
        registerVirtualDeviceListener();
    }

    private void registerVirtualDeviceListener() {
        if (mVdm == null || mVirtualDeviceListener != null) {
            return;
        }
        mVirtualDeviceListener = new VirtualDeviceManager.VirtualDeviceListener() {
            @Override
            public void onVirtualDeviceClosed(int deviceId) {
                synchronized (mLock) {
                    for (int i = mClipboards.numMaps() - 1; i >= 0; i--) {
                        mClipboards.delete(mClipboards.keyAt(i), deviceId);
                    }
                }
            }
        };
        mVdm.registerVirtualDeviceListener(getContext().getMainExecutor(), mVirtualDeviceListener);
    }

    @Override
    public void onUserStopped(@NonNull TargetUser user) {
        synchronized (mLock) {
            mClipboards.delete(user.getUserIdentifier());
        }
    }

    private void updateConfig() {
        synchronized (mLock) {
            mShowAccessNotifications = DeviceConfig.getBoolean(
                    DeviceConfig.NAMESPACE_CLIPBOARD,
                    ClipboardManager.DEVICE_CONFIG_SHOW_ACCESS_NOTIFICATIONS,
                    ClipboardManager.DEVICE_CONFIG_DEFAULT_SHOW_ACCESS_NOTIFICATIONS);
            mAllowVirtualDeviceSilos = DeviceConfig.getBoolean(
                    DeviceConfig.NAMESPACE_CLIPBOARD,
                    ClipboardManager.DEVICE_CONFIG_ALLOW_VIRTUALDEVICE_SILOS,
                    ClipboardManager.DEVICE_CONFIG_DEFAULT_ALLOW_VIRTUALDEVICE_SILOS);
            mMaxClassificationLength = DeviceConfig.getInt(DeviceConfig.NAMESPACE_CLIPBOARD,
                    PROPERTY_MAX_CLASSIFICATION_LENGTH, DEFAULT_MAX_CLASSIFICATION_LENGTH);
        }
    }

    private class ListenerInfo {
        final int mUid;
        final String mPackageName;
        final String mAttributionTag;

        ListenerInfo(int uid, String packageName, String attributionTag) {
            mUid = uid;
            mPackageName = packageName;
            mAttributionTag = attributionTag;
        }
    }

    private static class Clipboard {
        public final int userId;
        public final int deviceId;

        final RemoteCallbackList<IOnPrimaryClipChangedListener> primaryClipListeners
                = new RemoteCallbackList<IOnPrimaryClipChangedListener>();

        /** Current primary clip. */
        ClipData primaryClip;
        /** UID that set {@link #primaryClip}. */
        int primaryClipUid = android.os.Process.NOBODY_UID;
        /** Package of the app that set {@link #primaryClip}. */
        String mPrimaryClipPackage;

        /** Uids that have already triggered a toast notification for {@link #primaryClip} */
        final SparseBooleanArray mNotifiedUids = new SparseBooleanArray();

        /**
         * Uids that have already triggered a notification to text classifier for
         * {@link #primaryClip}.
         */
        final SparseBooleanArray mNotifiedTextClassifierUids = new SparseBooleanArray();

        final HashSet<String> activePermissionOwners
                = new HashSet<String>();

        /** The text classifier session that is used to annotate the text in the primary clip. */
        TextClassifier mTextClassifier;

        Clipboard(int userId, int deviceId) {
            this.userId = userId;
            this.deviceId = deviceId;
        }
    }

    /**
     * To check if the application has granted the INTERNAL_SYSTEM_WINDOW permission and window
     * focus.
     * <p>
     * All of applications granted INTERNAL_SYSTEM_WINDOW has the risk to leak clip information to
     * the other user because INTERNAL_SYSTEM_WINDOW is signature level. i.e. platform key. Because
     * some of applications have both of INTERNAL_SYSTEM_WINDOW and INTERACT_ACROSS_USERS_FULL at
     * the same time, that means they show the same window to all of users.
     * </p><p>
     * Unfortunately, all of applications with INTERNAL_SYSTEM_WINDOW starts very early and then
     * the real window show is belong to user 0 rather user X. The result of
     * WindowManager.isUidFocused checking user X window is false.
     * </p>
     * @return true if the app granted INTERNAL_SYSTEM_WINDOW permission.
     */
    private boolean isInternalSysWindowAppWithWindowFocus(String callingPackage) {
        // Shell can access the clipboard for testing purposes.
        if (mPm.checkPermission(Manifest.permission.INTERNAL_SYSTEM_WINDOW,
                    callingPackage) == PackageManager.PERMISSION_GRANTED) {
            if (mWm.isUidFocused(Binder.getCallingUid())) {
                return true;
            }
        }

        return false;
    }

    /**
     * To get the validate current userId.
     * <p>
     * The intending userId needs to be validated by ActivityManagerInternal.handleIncomingUser.
     * To check if the uid of the process have the permission to run as the userId.
     * e.x. INTERACT_ACROSS_USERS_FULL or INTERACT_ACROSS_USERS permission granted.
     * </p>
     * <p>
     * The application with the granted INTERNAL_SYSTEM_WINDOW permission should run as the output
     * of ActivityManagerInternal.handleIncomingUser rather the userId of Binder.getCAllingUid().
     * To use the userId of Binder.getCallingUid() is the root cause that leaks the information
     * comes from user 0 to user X.
     * </p>
     *
     * @param packageName the package name of the calling side
     * @param userId the userId passed by the calling side
     * @return return the intending userId that has been validated by ActivityManagerInternal.
     */
    @UserIdInt
    private int getIntendingUserId(String packageName, @UserIdInt int userId) {
        final int callingUid = Binder.getCallingUid();
        final int callingUserId = UserHandle.getUserId(callingUid);
        if (!UserManager.supportsMultipleUsers() || callingUserId == userId) {
            return callingUserId;
        }

        int intendingUserId = callingUserId;
        intendingUserId = mAmInternal.handleIncomingUser(Binder.getCallingPid(),
                Binder.getCallingUid(), userId, false /* allow all */, ALLOW_FULL_ONLY,
                "checkClipboardServiceCallingUser", packageName);

        return intendingUserId;
    }

    /**
     * To get the current running uid who is intend to run as.
     * In ording to distinguish the nameing and reducing the confusing names, the client client
     * side pass userId that is intend to run as,
     * @return return IntentingUid = validated intenting userId +
     *         UserHandle.getAppId(Binder.getCallingUid())
     */
    private int getIntendingUid(String packageName, @UserIdInt int userId) {
        return UserHandle.getUid(getIntendingUserId(packageName, userId),
                UserHandle.getAppId(Binder.getCallingUid()));
    }

    /**
     * Determines which deviceId to use for selecting a Clipboard, depending on where a given app
     * is running and the device's clipboard policy.
     *
     * @param requestedDeviceId the requested deviceId passed in from the client side
     * @param uid the intended app uid
     * @return a deviceId to use in selecting the appropriate clipboard, or
     * DEVICE_ID_INVALID if this uid should not be allowed access. A value of DEVICE_ID_DEFAULT
     * means just use the "regular" clipboard.
     */
    private int getIntendingDeviceId(int requestedDeviceId, int uid) {
        if (mVdmInternal == null) {
            return DEVICE_ID_DEFAULT;
        }

        ArraySet<Integer> virtualDeviceIds = mVdmInternal.getDeviceIdsForUid(uid);

        synchronized (mLock) {
            if (!mAllowVirtualDeviceSilos
                    && (!virtualDeviceIds.isEmpty() || requestedDeviceId != DEVICE_ID_DEFAULT)) {
                return DEVICE_ID_INVALID;
            }
        }

        // If an app is running on any VirtualDevice, it isn't clear which clipboard they
        // should use, unless all of the devices share the default device's clipboard.
        boolean allDevicesHaveDefaultClipboard = true;
        for (int deviceId : virtualDeviceIds) {
            if (!deviceUsesDefaultClipboard(deviceId)) {
                allDevicesHaveDefaultClipboard = false;
                break;
            }
        }

        // Apps running on a virtual device may get the default clipboard if all the devices the app
        // runs on share that clipboard. Otherwise it's not clear which clipboard to use.
        if (requestedDeviceId == DEVICE_ID_DEFAULT) {
            return allDevicesHaveDefaultClipboard ? DEVICE_ID_DEFAULT : DEVICE_ID_INVALID;
        }

        // At this point the app wants to access a virtual device clipboard. It may do so if:
        //  1. The app owns the VirtualDevice
        //  2. The app is present on the VirtualDevice
        //  3. The VirtualDevice shares the default device clipboard and all virtual devices that
        //     the app is running on do the same.
        int clipboardDeviceId = deviceUsesDefaultClipboard(requestedDeviceId)
                ? DEVICE_ID_DEFAULT
                : requestedDeviceId;

        if (mVdmInternal.getDeviceOwnerUid(requestedDeviceId) == uid
                || virtualDeviceIds.contains(requestedDeviceId)
                || (clipboardDeviceId == DEVICE_ID_DEFAULT && allDevicesHaveDefaultClipboard)) {
            return clipboardDeviceId;
        }

        // The app is running on the default device, even if it requests access to some virtual
        // device clipboard, fallback to the default clipboard.
        if (virtualDeviceIds.isEmpty()) {
            return DEVICE_ID_DEFAULT;
        }

        // Fallback to the device where the app is running, unless it uses the default clipboard.
        int fallbackDeviceId = virtualDeviceIds.valueAt(0);
        return deviceUsesDefaultClipboard(fallbackDeviceId) ? DEVICE_ID_DEFAULT : fallbackDeviceId;
    }

    private boolean deviceUsesDefaultClipboard(int deviceId) {
        if (deviceId == DEVICE_ID_DEFAULT || mVdm == null) {
            return true;
        }
        return mVdm.getDevicePolicy(deviceId, POLICY_TYPE_CLIPBOARD) == DEVICE_POLICY_CUSTOM;
    }

    /**
     * To handle the difference between userId and intendingUserId, uid and intendingUid.
     *
     * userId means that comes from the calling side and should be validated by
     * ActivityManagerInternal.handleIncomingUser.
     * After validation of ActivityManagerInternal.handleIncomingUser, the userId is called
     * 'intendingUserId' and the uid is called 'intendingUid'.
     */
    private class ClipboardImpl extends IClipboard.Stub {

        private final Handler mClipboardClearHandler = new ClipboardClearHandler(
                mWorkerHandler.getLooper());

        @Override
        public boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            try {
                return super.onTransact(code, data, reply, flags);
            } catch (RuntimeException e) {
                if (!(e instanceof SecurityException)) {
                    Slog.wtf("clipboard", "Exception: ", e);
                }
                throw e;
            }

        }

        @Override
        public void setPrimaryClip(
                ClipData clip,
                String callingPackage,
                String attributionTag,
                @UserIdInt int userId,
                int deviceId) {
            checkAndSetPrimaryClip(clip, callingPackage, attributionTag, userId, deviceId,
                    callingPackage);
        }

        @android.annotation.EnforcePermission(android.Manifest.permission.SET_CLIP_SOURCE)
        @Override
        public void setPrimaryClipAsPackage(
                ClipData clip,
                String callingPackage,
                String attributionTag,
                @UserIdInt int userId,
                int deviceId,
                String sourcePackage) {
            setPrimaryClipAsPackage_enforcePermission();
            checkAndSetPrimaryClip(clip, callingPackage, attributionTag, userId, deviceId,
                    sourcePackage);
        }

        @Override
        public boolean areClipboardAccessNotificationsEnabledForUser(int userId) {
            int result = getContext().checkCallingOrSelfPermission(
                    Manifest.permission.MANAGE_CLIPBOARD_ACCESS_NOTIFICATION);
            if (result != PackageManager.PERMISSION_GRANTED) {
                throw new SecurityException("areClipboardAccessNotificationsEnable requires "
                        + "permission MANAGE_CLIPBOARD_ACCESS_NOTIFICATION");
            }

            long callingId = Binder.clearCallingIdentity();
            try {
                return Settings.Secure.getIntForUser(getContext().getContentResolver(),
                        Settings.Secure.CLIPBOARD_SHOW_ACCESS_NOTIFICATIONS,
                        getDefaultClipboardAccessNotificationsSetting(), userId) != 0;
            } finally {
                Binder.restoreCallingIdentity(callingId);
            }
        }

        @Override
        public void setClipboardAccessNotificationsEnabledForUser(boolean enable, int userId) {
            int result = getContext().checkCallingOrSelfPermission(
                    Manifest.permission.MANAGE_CLIPBOARD_ACCESS_NOTIFICATION);
            if (result != PackageManager.PERMISSION_GRANTED) {
                throw new SecurityException("areClipboardAccessNotificationsEnable requires "
                        + "permission MANAGE_CLIPBOARD_ACCESS_NOTIFICATION");
            }

            long callingId = Binder.clearCallingIdentity();
            try {
                ContentResolver resolver = getContext()
                        .createContextAsUser(UserHandle.of(userId), 0).getContentResolver();
                Settings.Secure.putInt(resolver,
                        Settings.Secure.CLIPBOARD_SHOW_ACCESS_NOTIFICATIONS, (enable ? 1 : 0));
            } finally {
                Binder.restoreCallingIdentity(callingId);
            }
        }

        private int getDefaultClipboardAccessNotificationsSetting() {
            return DeviceConfig.getBoolean(DeviceConfig.NAMESPACE_CLIPBOARD,
                    ClipboardManager.DEVICE_CONFIG_SHOW_ACCESS_NOTIFICATIONS,
                    ClipboardManager.DEVICE_CONFIG_DEFAULT_SHOW_ACCESS_NOTIFICATIONS) ? 1 : 0;
        }

        private void checkAndSetPrimaryClip(
                ClipData clip,
                String callingPackage,
                String attributionTag,
                @UserIdInt int userId,
                int deviceId,
                String sourcePackage) {
            if (clip == null || clip.getItemCount() <= 0) {
                throw new IllegalArgumentException("No items");
            }
            final int intendingUid = getIntendingUid(callingPackage, userId);
            final int intendingUserId = UserHandle.getUserId(intendingUid);
            final int intendingDeviceId = getIntendingDeviceId(deviceId, intendingUid);
            if (!clipboardAccessAllowed(
                    AppOpsManager.OP_WRITE_CLIPBOARD,
                    callingPackage,
                    attributionTag,
                    intendingUid,
                    intendingUserId,
                    intendingDeviceId)) {
                return;
            }
            checkDataOwner(clip, intendingUid);
            synchronized (mLock) {
                scheduleAutoClear(userId, intendingUid, intendingDeviceId);
                setPrimaryClipInternalLocked(clip, intendingUid, intendingDeviceId, sourcePackage);
            }
            // Push to the OpenFDE host OUTSIDE the clipboard lock and on the worker
            // thread: the host bridge is a blocking Binder RPC that can stall whenever
            // the Linux compositor/clipboard is busy, and running it while holding
            // mLock (or on the caller's binder thread) would turn host latency/hangs
            // into system-wide clipboard ANRs and UI jank.  The push is best-effort
            // and must never block the setter for it; an unexpected host error is
            // swallowed so it can never crash the worker thread (and with it
            // system_server).
            final ClipData clipData = clip;
            mWorkerHandler.post(() -> {
                try {
                    pushClipToHost(clipData);
                } catch (Exception e) {
                    Slog.w(TAG, "Failed to push clip to OpenFDE host", e);
                }
            });
        }

        private void scheduleAutoClear(
                @UserIdInt int userId, int intendingUid, int intendingDeviceId) {
            final long oldIdentity = Binder.clearCallingIdentity();
            try {
                if (DeviceConfig.getBoolean(DeviceConfig.NAMESPACE_CLIPBOARD,
                        PROPERTY_AUTO_CLEAR_ENABLED, true)) {
                    Pair<Integer, Integer> userIdDeviceId = new Pair<>(userId, intendingDeviceId);
                    mClipboardClearHandler.removeEqualMessages(ClipboardClearHandler.MSG_CLEAR,
                            userIdDeviceId);
                    Message clearMessage =
                            Message.obtain(
                                    mClipboardClearHandler,
                                    ClipboardClearHandler.MSG_CLEAR,
                                    userId,
                                    intendingUid,
                                    userIdDeviceId);
                    mClipboardClearHandler.sendMessageDelayed(clearMessage,
                            getTimeoutForAutoClear());
                }
            } finally {
                Binder.restoreCallingIdentity(oldIdentity);
            }
        }

        private long getTimeoutForAutoClear() {
            return DeviceConfig.getLong(DeviceConfig.NAMESPACE_CLIPBOARD,
                    PROPERTY_AUTO_CLEAR_TIMEOUT,
                    DEFAULT_CLIPBOARD_TIMEOUT_MILLIS);
        }

        @Override
        public void clearPrimaryClip(
                String callingPackage, String attributionTag, @UserIdInt int userId, int deviceId) {
            final int intendingUid = getIntendingUid(callingPackage, userId);
            final int intendingUserId = UserHandle.getUserId(intendingUid);
            final int intendingDeviceId = getIntendingDeviceId(deviceId, intendingUid);
            if (!clipboardAccessAllowed(
                    AppOpsManager.OP_WRITE_CLIPBOARD,
                    callingPackage,
                    attributionTag,
                    intendingUid,
                    intendingUserId,
                    intendingDeviceId)) {
                return;
            }
            synchronized (mLock) {
                mClipboardClearHandler.removeEqualMessages(ClipboardClearHandler.MSG_CLEAR,
                        new Pair<>(userId, deviceId));
                setPrimaryClipInternalLocked(null, intendingUid, intendingDeviceId, callingPackage);
            }
        }

        @Override
        public ClipData getPrimaryClip(
                String pkg, String attributionTag, @UserIdInt int userId, int deviceId) {
            final int intendingUid = getIntendingUid(pkg, userId);
            final int intendingUserId = UserHandle.getUserId(intendingUid);
            final int intendingDeviceId = getIntendingDeviceId(deviceId, intendingUid);
            if (!clipboardAccessAllowed(
                            AppOpsManager.OP_READ_CLIPBOARD,
                            pkg,
                            attributionTag,
                            intendingUid,
                            intendingUserId,
                            intendingDeviceId)
                    || isDeviceLocked(intendingUserId, deviceId)) {
                return null;
            }
            // Snapshot the OpenFDE host clipboard BEFORE taking mLock: the host read is
            // a blocking (but host-bounded) RPC that must never run inside the clipboard
            // lock.  The snapshot is cached, so burst reads collapse to a single RPC.
            final String hostPaste = getHostPasteSnapshot();
            synchronized (mLock) {
                try {
                    addActiveOwnerLocked(intendingUid, intendingDeviceId, pkg);
                } catch (SecurityException e) {
                    // Permission could not be granted - URI may be invalid
                    Slog.i(TAG, "Could not grant permission to primary clip. Clearing clipboard.");
                    setPrimaryClipInternalLocked(null, intendingUid, intendingDeviceId, pkg);
                    return null;
                }

                Clipboard clipboard = getClipboardLocked(intendingUserId, intendingDeviceId);
                if (clipboard == null) {
                    return null;
                }
                boolean wasAccessShown = showAccessNotificationLocked(
                        pkg, intendingUid, intendingUserId, clipboard, deviceId);
                notifyTextClassifierLocked(clipboard, pkg, intendingUid);
                if (clipboard.primaryClip != null) {
                    scheduleWriteClipDataStatsLocked(clipboard.primaryClip,
                            clipboard.primaryClipUid, intendingUid, wasAccessShown);
                    scheduleAutoClear(userId, intendingUid, intendingDeviceId);
                }
                return computeEffectivePrimaryClipLocked(clipboard, hostPaste);
            }
        }

        @Override
        public ClipDescription getPrimaryClipDescription(
                String callingPackage, String attributionTag, @UserIdInt int userId, int deviceId) {
            final int intendingUid = getIntendingUid(callingPackage, userId);
            final int intendingUserId = UserHandle.getUserId(intendingUid);
            final int intendingDeviceId = getIntendingDeviceId(deviceId, intendingUid);
            if (!clipboardAccessAllowed(
                            AppOpsManager.OP_READ_CLIPBOARD,
                            callingPackage,
                            attributionTag,
                            intendingUid,
                            intendingUserId,
                            intendingDeviceId,
                            false)
                    || isDeviceLocked(intendingUserId, deviceId)) {
                return null;
            }
            final String hostPaste = getHostPasteSnapshot();
            synchronized (mLock) {
                Clipboard clipboard = getClipboardLocked(intendingUserId, intendingDeviceId);
                if (clipboard != null) {
                    ClipData effective = computeEffectivePrimaryClipLocked(clipboard, hostPaste);
                    if (effective != null) {
                        return effective.getDescription();
                    }
                }
                return null;
            }
        }

        @Override
        public boolean hasPrimaryClip(
                String callingPackage, String attributionTag, @UserIdInt int userId, int deviceId) {
            final int intendingUid = getIntendingUid(callingPackage, userId);
            final int intendingUserId = UserHandle.getUserId(intendingUid);
            final int intendingDeviceId = getIntendingDeviceId(deviceId, intendingUid);
            if (!clipboardAccessAllowed(
                            AppOpsManager.OP_READ_CLIPBOARD,
                            callingPackage,
                            attributionTag,
                            intendingUid,
                            intendingUserId,
                            intendingDeviceId,
                            false)
                    || isDeviceLocked(intendingUserId, deviceId)) {
                return false;
            }
            synchronized (mLock) {
                Clipboard clipboard = getClipboardLocked(intendingUserId, intendingDeviceId);
                if (clipboard != null && clipboard.primaryClip != null) {
                    return true;
                }
            }
            // The OpenFDE host may hold the clipboard even when the local Android
            // clipboard is empty (e.g. content copied from Linux).  Reads go through
            // the cached snapshot so a slow host can never stall clipboard callers.
            String waydroidPaste = getHostPasteSnapshot();
            if (!TextUtils.isEmpty(waydroidPaste)) {
                Slog.d(TAG, "bella_waydroid hasPrimaryClip waydroidPaste " + waydroidPaste);
                return true;
            }
            return false;
        }

        @Override
        public void addPrimaryClipChangedListener(
                IOnPrimaryClipChangedListener listener,
                String callingPackage,
                String attributionTag,
                @UserIdInt int userId,
                int deviceId) {
            final int intendingUid = getIntendingUid(callingPackage, userId);
            final int intendingUserId = UserHandle.getUserId(intendingUid);
            final int intendingDeviceId = getIntendingDeviceId(deviceId, intendingUid);
            if (intendingDeviceId == DEVICE_ID_INVALID) {
                Slog.i(TAG, "addPrimaryClipChangedListener invalid deviceId for userId:"
                        + userId + " uid:" + intendingUid + " callingPackage:" + callingPackage
                        + " requestedDeviceId:" + deviceId);
                return;
            }
            synchronized (mLock) {
                Clipboard clipboard = getClipboardLocked(intendingUserId, intendingDeviceId);
                if (clipboard == null) {
                    return;
                }
                clipboard.primaryClipListeners
                        .register(
                                listener,
                                new ListenerInfo(intendingUid, callingPackage, attributionTag));
            }
        }

        @Override
        public void removePrimaryClipChangedListener(
                IOnPrimaryClipChangedListener listener,
                String callingPackage,
                String attributionTag,
                @UserIdInt int userId,
                int deviceId) {
            final int intendingUid = getIntendingUid(callingPackage, userId);
            final int intendingUserId = getIntendingUserId(callingPackage, userId);
            final int intendingDeviceId = getIntendingDeviceId(deviceId, intendingUid);
            if (intendingDeviceId == DEVICE_ID_INVALID) {
                Slog.i(TAG, "removePrimaryClipChangedListener invalid deviceId for userId:"
                        + userId + " uid:" + intendingUid + " callingPackage:" + callingPackage);
                return;
            }
            synchronized (mLock) {
                Clipboard clipboard = getClipboardLocked(intendingUserId,
                                intendingDeviceId);
                if (clipboard != null) {
                    clipboard.primaryClipListeners.unregister(listener);
                }
            }
        }

        @Override
        public boolean hasClipboardText(
                String callingPackage, String attributionTag, int userId, int deviceId) {
            final int intendingUid = getIntendingUid(callingPackage, userId);
            final int intendingUserId = UserHandle.getUserId(intendingUid);
            final int intendingDeviceId = getIntendingDeviceId(deviceId, intendingUid);
            if (!clipboardAccessAllowed(
                            AppOpsManager.OP_READ_CLIPBOARD,
                            callingPackage,
                            attributionTag,
                            intendingUid,
                            intendingUserId,
                            intendingDeviceId,
                            false)
                    || isDeviceLocked(intendingUserId, deviceId)) {
                return false;
            }
            synchronized (mLock) {
                Clipboard clipboard = getClipboardLocked(intendingUserId, intendingDeviceId);
                if (clipboard != null && clipboard.primaryClip != null) {
                    CharSequence text = clipboard.primaryClip.getItemAt(0).getText();
                    if (text != null && text.length() > 0) {
                        return true;
                    }
                }
            }
            // Fall back to the OpenFDE host clipboard, but do not report files as text.
            String waydroidPaste = getHostPasteSnapshot();
            if (!TextUtils.isEmpty(waydroidPaste)) {
                return !android.openfde.Clipboard.isFileUriList(waydroidPaste);
            }
            return false;
        }

        @android.annotation.EnforcePermission(android.Manifest.permission.SET_CLIP_SOURCE)
        @Override
        public String getPrimaryClipSource(
                String callingPackage, String attributionTag, int userId, int deviceId) {
            getPrimaryClipSource_enforcePermission();
            final int intendingUid = getIntendingUid(callingPackage, userId);
            final int intendingUserId = UserHandle.getUserId(intendingUid);
            final int intendingDeviceId = getIntendingDeviceId(deviceId, intendingUid);
            if (!clipboardAccessAllowed(
                            AppOpsManager.OP_READ_CLIPBOARD,
                            callingPackage,
                            attributionTag,
                            intendingUid,
                            intendingUserId,
                            intendingDeviceId,
                            false)
                    || isDeviceLocked(intendingUserId, deviceId)) {
                return null;
            }
            synchronized (mLock) {
                Clipboard clipboard = getClipboardLocked(intendingUserId, intendingDeviceId);
                if (clipboard != null && clipboard.primaryClip != null) {
                    return clipboard.mPrimaryClipPackage;
                }
                return null;
            }
        }

        private class ClipboardClearHandler extends Handler {

            public static final int MSG_CLEAR = 101;

            ClipboardClearHandler(Looper looper) {
                super(looper);
            }

            public void handleMessage(@NonNull Message msg) {
                switch (msg.what) {
                    case MSG_CLEAR:
                        final int userId = msg.arg1;
                        final int intendingUid = msg.arg2;
                        final int intendingDeviceId = ((Pair<Integer, Integer>) msg.obj).second;
                        synchronized (mLock) {
                            Clipboard clipboard = getClipboardLocked(userId, intendingDeviceId);
                            if (clipboard != null && clipboard.primaryClip != null) {
                                FrameworkStatsLog.write(FrameworkStatsLog.CLIPBOARD_CLEARED,
                                        FrameworkStatsLog.CLIPBOARD_CLEARED__SOURCE__AUTO_CLEAR);
                                setPrimaryClipInternalLocked(
                                        null, intendingUid, intendingDeviceId, null);
                            }
                        }
                        break;
                    default:
                        Slog.wtf(TAG, "ClipboardClearHandler received unknown message " + msg.what);
                }
            }
        }

    }

    private class ClipboardInternalImpl implements ClipboardManagerInternal {

        @Override
        public void notifyUserAuthorizedClipAccess(int uid) {
            long elapsedRealtime = SystemClock.elapsedRealtime();
            synchronized (mLock) {
                mUserAuthorizedClipAccesses.put(uid,
                        elapsedRealtime + ACCESS_NOTIFICATION_SUPPRESSION_TIMEOUT_MILLIS);
            }
            mWorkerHandler.postDelayed(PooledLambda.obtainRunnable(
                            ClipboardInternalImpl::pruneUserAuthorizedClipAccesses, this),
                    ACCESS_NOTIFICATION_SUPPRESSION_TIMEOUT_MILLIS + 1);
        }

        private void pruneUserAuthorizedClipAccesses() {
            long elapsedRealtime = SystemClock.elapsedRealtime();
            synchronized (mLock) {
                for (int i = mUserAuthorizedClipAccesses.size() - 1; i >= 0; i--) {
                    if (mUserAuthorizedClipAccesses.valueAt(i) < elapsedRealtime) {
                        mUserAuthorizedClipAccesses.removeAt(i);
                    }
                }
            }
        }
    }

    @GuardedBy("mLock")
    private @Nullable Clipboard getClipboardLocked(@UserIdInt int userId, int deviceId) {
        Clipboard clipboard = mClipboards.get(userId, deviceId);
        if (clipboard == null) {
            try {
                if (!mUm.isUserRunning(userId)) {
                    Slog.w(TAG, "getClipboardLocked called with not running userId " + userId);
                    return null;
                }
            } catch (RemoteException e) {
                Slog.e(TAG, "RemoteException calling UserManager: " + e);
                return null;
            }
            if (deviceId != DEVICE_ID_DEFAULT
                    && mVdm != null && !mVdm.isValidVirtualDeviceId(deviceId)) {
                Slog.w(TAG, "getClipboardLocked called with invalid (possibly released) deviceId "
                        + deviceId);
                return null;
            }
            clipboard = new Clipboard(userId, deviceId);
            mClipboards.add(userId, deviceId, clipboard);
        }
        return clipboard;
    }

    List<UserInfo> getRelatedProfiles(@UserIdInt int userId) {
        final List<UserInfo> related;
        final long origId = Binder.clearCallingIdentity();
        try {
            related = mUm.getProfiles(userId, true);
        } catch (RemoteException e) {
            Slog.e(TAG, "Remote Exception calling UserManager: " + e);
            return null;
        } finally{
            Binder.restoreCallingIdentity(origId);
        }
        return related;
    }

    /** Check if the user has the given restriction set. Default to true if error occured during
     * calling UserManager, so it fails safe.
     */
    private boolean hasRestriction(String restriction, int userId) {
        try {
            return mUm.hasUserRestriction(restriction, userId);
        } catch (RemoteException e) {
            Slog.e(TAG, "Remote Exception calling UserManager.getUserRestrictions: ", e);
            // Fails safe
            return true;
        }
    }

    void setPrimaryClipInternal(@Nullable ClipData clip, int uid) {
        synchronized (mLock) {
            setPrimaryClipInternalLocked(clip, uid, DEVICE_ID_DEFAULT, null);
        }
    }

    @GuardedBy("mLock")
    private void setPrimaryClipInternalLocked(
            @Nullable ClipData clip, int uid, int deviceId, @Nullable String sourcePackage) {
        if (deviceId == DEVICE_ID_DEFAULT) {
            mClipboardMonitor.accept(clip);
        }

        final int userId = UserHandle.getUserId(uid);

        // Update this user
        Clipboard clipboard = getClipboardLocked(userId, deviceId);
        if (clipboard == null) {
            return;
        }
        setPrimaryClipInternalLocked(clipboard, clip, uid, sourcePackage);

        // Update related users
        List<UserInfo> related = getRelatedProfiles(userId);
        if (related != null) {
            int size = related.size();
            if (size > 1) { // Related profiles list include the current profile.
                final boolean canCopy = !hasRestriction(
                        UserManager.DISALLOW_CROSS_PROFILE_COPY_PASTE, userId);
                // Copy clip data to related users if allowed. If disallowed, then remove
                // primary clip in related users to prevent pasting stale content.
                if (!canCopy) {
                    clip = null;
                } else if (clip == null) {
                    // do nothing for canCopy == true and clip == null case
                    // To prevent from NPE happen in 'new ClipData(clip)' when run
                    // android.content.cts.ClipboardManagerTest#testClearPrimaryClip
                } else {
                    // We want to fix the uris of the related user's clip without changing the
                    // uris of the current user's clip.
                    // So, copy the ClipData, and then copy all the items, so that nothing
                    // is shared in memory.
                    clip = new ClipData(clip);
                    for (int i = clip.getItemCount() - 1; i >= 0; i--) {
                        clip.setItemAt(i, new ClipData.Item(clip.getItemAt(i)));
                    }
                    clip.fixUrisLight(userId);
                }
                for (int i = 0; i < size; i++) {
                    int id = related.get(i).id;
                    if (id != userId) {
                        final boolean canCopyIntoProfile = !hasRestriction(
                                UserManager.DISALLOW_SHARE_INTO_MANAGED_PROFILE, id);
                        if (canCopyIntoProfile) {
                            Clipboard relatedClipboard = getClipboardLocked(id, deviceId);
                            if (relatedClipboard != null) {
                                setPrimaryClipInternalNoClassifyLocked(relatedClipboard, clip, uid,
                                        sourcePackage);
                            }
                        }
                    }
                }
            }
        }
    }

    void setPrimaryClipInternal(Clipboard clipboard, @Nullable ClipData clip,
            int uid) {
        synchronized (mLock) {
            setPrimaryClipInternalLocked(clipboard, clip, uid, null);
        }
    }

    @GuardedBy("mLock")
    private void setPrimaryClipInternalLocked(Clipboard clipboard, @Nullable ClipData clip,
            int uid, @Nullable String sourcePackage) {
        final int userId = UserHandle.getUserId(uid);
        if (clip != null) {
            startClassificationLocked(clip, userId, clipboard.deviceId);
        }

        setPrimaryClipInternalNoClassifyLocked(clipboard, clip, uid, sourcePackage);
    }

    @GuardedBy("mLock")
    private void setPrimaryClipInternalNoClassifyLocked(Clipboard clipboard,
            @Nullable ClipData clip, int uid, @Nullable String sourcePackage) {
        revokeUris(clipboard);
        clipboard.activePermissionOwners.clear();
        if (clip == null && clipboard.primaryClip == null) {
            return;
        }
        clipboard.primaryClip = clip;
        clipboard.mNotifiedUids.clear();
        clipboard.mNotifiedTextClassifierUids.clear();
        if (clip != null) {
            clipboard.primaryClipUid = uid;
            clipboard.mPrimaryClipPackage = sourcePackage;
        } else {
            clipboard.primaryClipUid = android.os.Process.NOBODY_UID;
            clipboard.mPrimaryClipPackage = null;
        }
        if (clip != null) {
            final ClipDescription description = clip.getDescription();
            if (description != null) {
                description.setTimestamp(System.currentTimeMillis());
            }
        }
        sendClipChangedBroadcast(clipboard);
    }

    private void sendClipChangedBroadcast(Clipboard clipboard) {
        final long ident = Binder.clearCallingIdentity();
        final int n = clipboard.primaryClipListeners.beginBroadcast();
        try {
            for (int i = 0; i < n; i++) {
                try {
                    ListenerInfo li = (ListenerInfo)
                            clipboard.primaryClipListeners.getBroadcastCookie(i);

                    if (clipboardAccessAllowed(
                            AppOpsManager.OP_READ_CLIPBOARD,
                            li.mPackageName,
                            li.mAttributionTag,
                            li.mUid,
                            UserHandle.getUserId(li.mUid),
                            clipboard.deviceId)) {
                        clipboard.primaryClipListeners.getBroadcastItem(i)
                                .dispatchPrimaryClipChanged();
                    }
                } catch (RemoteException | SecurityException e) {
                    // The RemoteCallbackList will take care of removing
                    // the dead object for us.
                }
            }
        } finally {
            clipboard.primaryClipListeners.finishBroadcast();
            Binder.restoreCallingIdentity(ident);
        }
    }

    @GuardedBy("mLock")
    private void startClassificationLocked(@NonNull ClipData clip, @UserIdInt int userId,
            int deviceId) {
        CharSequence text = (clip.getItemCount() == 0) ? null : clip.getItemAt(0).getText();
        if (TextUtils.isEmpty(text) || text.length() > mMaxClassificationLength) {
            clip.getDescription().setClassificationStatus(
                    ClipDescription.CLASSIFICATION_NOT_PERFORMED);
            return;
        }
        TextClassifier classifier;
        final long ident = Binder.clearCallingIdentity();
        try {
            classifier = createTextClassificationManagerAsUser(userId)
                    .createTextClassificationSession(
                            new TextClassificationContext.Builder(
                                    getContext().getPackageName(),
                                    TextClassifier.WIDGET_TYPE_CLIPBOARD
                            ).build()
                    );
        } finally {
            Binder.restoreCallingIdentity(ident);
        }
        if (text.length() > classifier.getMaxGenerateLinksTextLength()) {
            clip.getDescription().setClassificationStatus(
                    ClipDescription.CLASSIFICATION_NOT_PERFORMED);
            return;
        }
        mWorkerHandler.post(() -> doClassification(text, clip, classifier, userId, deviceId));
    }

    @WorkerThread
    private void doClassification(
            CharSequence text, ClipData clip, TextClassifier classifier, @UserIdInt int userId,
            int deviceId) {
        TextLinks.Request request = new TextLinks.Request.Builder(text).build();
        TextLinks links = classifier.generateLinks(request);

        // Find the highest confidence for each entity in the text.
        ArrayMap<String, Float> confidences = new ArrayMap<>();
        for (TextLinks.TextLink link : links.getLinks()) {
            for (int i = 0; i < link.getEntityCount(); i++) {
                String entity = link.getEntity(i);
                float conf = link.getConfidenceScore(entity);
                if (conf > confidences.getOrDefault(entity, 0f)) {
                    confidences.put(entity, conf);
                }
            }
        }

        synchronized (mLock) {
            Clipboard clipboard = getClipboardLocked(userId, deviceId);
            if (clipboard == null) {
                return;
            }
            if (clipboard.primaryClip == clip) {
                applyClassificationAndSendBroadcastLocked(
                        clipboard, confidences, links, classifier);

                // Also apply to related profiles if needed
                List<UserInfo> related = getRelatedProfiles(userId);
                if (related != null) {
                    int size = related.size();
                    for (int i = 0; i < size; i++) {
                        int id = related.get(i).id;
                        if (id != userId) {
                            final boolean canCopyIntoProfile = !hasRestriction(
                                    UserManager.DISALLOW_SHARE_INTO_MANAGED_PROFILE, id);
                            if (canCopyIntoProfile) {
                                Clipboard relatedClipboard = getClipboardLocked(id, deviceId);
                                if (relatedClipboard != null
                                        && hasTextLocked(relatedClipboard, text)) {
                                    applyClassificationAndSendBroadcastLocked(
                                            relatedClipboard, confidences, links, classifier);
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @GuardedBy("mLock")
    private void applyClassificationAndSendBroadcastLocked(
            Clipboard clipboard, ArrayMap<String, Float> confidences, TextLinks links,
            TextClassifier classifier) {
        clipboard.mTextClassifier = classifier;
        clipboard.primaryClip.getDescription().setConfidenceScores(confidences);
        if (!links.getLinks().isEmpty()) {
            clipboard.primaryClip.getItemAt(0).setTextLinks(links);
        }
        sendClipChangedBroadcast(clipboard);
    }

    @GuardedBy("mLock")
    private boolean hasTextLocked(Clipboard clipboard, @NonNull CharSequence text) {
        return clipboard.primaryClip != null
                && clipboard.primaryClip.getItemCount() > 0
                && text.equals(clipboard.primaryClip.getItemAt(0).getText());
    }

    private boolean isDeviceLocked(@UserIdInt int userId, int deviceId) {
        final long token = Binder.clearCallingIdentity();
        try {
            final KeyguardManager keyguardManager = getContext().getSystemService(
                    KeyguardManager.class);
            return keyguardManager != null && keyguardManager.isDeviceLocked(userId, deviceId);
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private void checkUriOwner(Uri uri, int sourceUid) {
        if (uri == null || !ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) return;

        final long ident = Binder.clearCallingIdentity();
        try {
            // This will throw SecurityException if caller can't grant
            mUgmInternal.checkGrantUriPermission(sourceUid, null,
                    ContentProvider.getUriWithoutUserId(uri),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    ContentProvider.getUserIdFromUri(uri, UserHandle.getUserId(sourceUid)));
        } finally {
            Binder.restoreCallingIdentity(ident);
        }
    }

    private void checkItemOwner(ClipData.Item item, int uid) {
        if (item.getUri() != null) {
            checkUriOwner(item.getUri(), uid);
        }
        Intent intent = item.getIntent();
        if (intent != null && intent.getData() != null) {
            checkUriOwner(intent.getData(), uid);
        }
    }

    private void checkDataOwner(ClipData data, int uid) {
        final int N = data.getItemCount();
        for (int i=0; i<N; i++) {
            checkItemOwner(data.getItemAt(i), uid);
        }
    }

    private void grantUriPermission(Uri uri, int sourceUid, String targetPkg,
            int targetUserId) {
        if (uri == null || !ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) return;

        final long ident = Binder.clearCallingIdentity();
        try {
            mUgm.grantUriPermissionFromOwner(mPermissionOwner, sourceUid, targetPkg,
                    ContentProvider.getUriWithoutUserId(uri),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    ContentProvider.getUserIdFromUri(uri, UserHandle.getUserId(sourceUid)),
                    targetUserId);
        } catch (RemoteException ignored) {
            // Ignored because we're in same process
        } finally {
            Binder.restoreCallingIdentity(ident);
        }
    }

    private void grantItemPermission(ClipData.Item item, int sourceUid, String targetPkg,
            int targetUserId) {
        if (item.getUri() != null) {
            grantUriPermission(item.getUri(), sourceUid, targetPkg, targetUserId);
        }
        Intent intent = item.getIntent();
        if (intent != null && intent.getData() != null) {
            grantUriPermission(intent.getData(), sourceUid, targetPkg, targetUserId);
        }
    }

    @GuardedBy("mLock")
    private void addActiveOwnerLocked(int uid, int deviceId, String pkg) {
        final int targetUserHandle = UserHandle.getCallingUserId();
        final long oldIdentity = Binder.clearCallingIdentity();
        try {
            if (!mPmInternal.isSameApp(pkg, 0, uid, targetUserHandle)) {
                throw new SecurityException("Calling uid " + uid + " does not own package " + pkg);
            }
        } finally {
            Binder.restoreCallingIdentity(oldIdentity);
        }
        Clipboard clipboard = getClipboardLocked(UserHandle.getUserId(uid), deviceId);
        if (clipboard != null && clipboard.primaryClip != null
                && !clipboard.activePermissionOwners.contains(pkg)) {
            final int N = clipboard.primaryClip.getItemCount();
            for (int i = 0; i < N; i++) {
                grantItemPermission(clipboard.primaryClip.getItemAt(i), clipboard.primaryClipUid,
                        pkg, UserHandle.getUserId(uid));
            }
            clipboard.activePermissionOwners.add(pkg);
        }
    }

    private void revokeUriPermission(Uri uri, int sourceUid) {
        if (uri == null || !ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) return;

        final long ident = Binder.clearCallingIdentity();
        try {
            mUgmInternal.revokeUriPermissionFromOwner(mPermissionOwner,
                    ContentProvider.getUriWithoutUserId(uri),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    ContentProvider.getUserIdFromUri(uri, UserHandle.getUserId(sourceUid)));
        } finally {
            Binder.restoreCallingIdentity(ident);
        }
    }

    private void revokeItemPermission(ClipData.Item item, int sourceUid) {
        if (item.getUri() != null) {
            revokeUriPermission(item.getUri(), sourceUid);
        }
        Intent intent = item.getIntent();
        if (intent != null && intent.getData() != null) {
            revokeUriPermission(intent.getData(), sourceUid);
        }
    }

    private void revokeUris(Clipboard clipboard) {
        if (clipboard.primaryClip == null) {
            return;
        }
        final int N = clipboard.primaryClip.getItemCount();
        for (int i=0; i<N; i++) {
            revokeItemPermission(clipboard.primaryClip.getItemAt(i), clipboard.primaryClipUid);
        }
    }

    private boolean clipboardAccessAllowed(
            int op,
            String callingPackage,
            String attributionTag,
            int uid,
            @UserIdInt int userId,
            int intendingDeviceId) {
        return clipboardAccessAllowed(op, callingPackage, attributionTag, uid, userId,
                intendingDeviceId, true);
    }

    private boolean clipboardAccessAllowed(
            int op,
            String callingPackage,
            String attributionTag,
            int uid,
            @UserIdInt int userId,
            int intendingDeviceId,
            boolean shouldNoteOp) {

        boolean allowed;

        // First, verify package ownership to ensure use below is safe.
        mAppOps.checkPackage(uid, callingPackage);

        if (intendingDeviceId == DEVICE_ID_INVALID) {
            Slog.w(TAG, "Clipboard access denied to " + uid + "/" + callingPackage
                    + " due to invalid device id");
            return false;
        }

        // Shell can access the clipboard for testing purposes.
        if (mPm.checkPermission(android.Manifest.permission.READ_CLIPBOARD_IN_BACKGROUND,
                    callingPackage) == PackageManager.PERMISSION_GRANTED) {
            allowed = true;
        } else {
            // The default IME is always allowed to access the clipboard.
            allowed = isDefaultIme(userId, callingPackage);
        }

        switch (op) {
            case AppOpsManager.OP_READ_CLIPBOARD:
                // Clipboard can only be read by applications with focus..
                // or the application have the INTERNAL_SYSTEM_WINDOW and INTERACT_ACROSS_USERS_FULL
                // at the same time. e.x. SystemUI. It needs to check the window focus of
                // Binder.getCallingUid(). Without checking, the user X can't copy any thing from
                // INTERNAL_SYSTEM_WINDOW to the other applications.
                if (!allowed) {
                    allowed = isDefaultDeviceAndUidFocused(intendingDeviceId, uid)
                            || isVirtualDeviceAndUidFocused(intendingDeviceId, uid)
                            || isInternalSysWindowAppWithWindowFocus(callingPackage);
                }
                if (!allowed && mContentCaptureInternal != null) {
                    // ...or the Content Capture Service
                    // The uid parameter of mContentCaptureInternal.isContentCaptureServiceForUser
                    // is used to check if the uid has the permission BIND_CONTENT_CAPTURE_SERVICE.
                    // if the application has the permission, let it to access user's clipboard.
                    // To passed synthesized uid user#10_app#systemui may not tell the real uid.
                    // userId must pass intending userId. i.e. user#10.
                    allowed = mContentCaptureInternal.isContentCaptureServiceForUser(uid, userId);
                }
                if (!allowed && mAutofillInternal != null) {
                    // ...or the Augmented Autofill Service
                    // The uid parameter of mAutofillInternal.isAugmentedAutofillServiceForUser
                    // is used to check if the uid has the permission BIND_AUTOFILL_SERVICE.
                    // if the application has the permission, let it to access user's clipboard.
                    // To passed synthesized uid user#10_app#systemui may not tell the real uid.
                    // userId must pass intending userId. i.e. user#10.
                    allowed = mAutofillInternal.isAugmentedAutofillServiceForUser(uid, userId);
                }
                if (!allowed && intendingDeviceId != DEVICE_ID_DEFAULT) {
                    // Privileged apps which own a VirtualDevice are allowed to read its clipboard
                    // in the background.
                    allowed = (mVdmInternal != null)
                            && mVdmInternal.getDeviceOwnerUid(intendingDeviceId) == uid;
                }
                break;
            case AppOpsManager.OP_WRITE_CLIPBOARD:
                // Writing is allowed without focus.
                allowed = true;
                break;
            default:
                throw new IllegalArgumentException("Unknown clipboard appop " + op);
        }
        if (!allowed) {
            Slog.e(TAG, "Denying clipboard access to " + callingPackage
                    + ", application is not in focus nor is it a system service for "
                    + "user " + userId);
            return false;
        }
        // Finally, check the app op.
        int appOpsResult;
        if (shouldNoteOp) {
            appOpsResult = mAppOps.noteOp(op, uid, callingPackage, attributionTag, null);
        } else {
            appOpsResult = mAppOps.checkOp(op, uid, callingPackage);
        }

        return appOpsResult == AppOpsManager.MODE_ALLOWED;
    }

    private boolean isDefaultDeviceAndUidFocused(int intendingDeviceId, int uid) {
        return intendingDeviceId == DEVICE_ID_DEFAULT && mWm.isUidFocused(uid);
    }

    private boolean isVirtualDeviceAndUidFocused(int intendingDeviceId, int uid) {
        if (intendingDeviceId == DEVICE_ID_DEFAULT || mVdm == null) {
            return false;
        }
        int topFocusedDisplayId = mWm.getTopFocusedDisplayId();
        int focusedDeviceId = mVdm.getDeviceIdForDisplayId(topFocusedDisplayId);
        return (focusedDeviceId == intendingDeviceId) && mWm.isUidFocused(uid);
    }

    private boolean isDefaultIme(int userId, String packageName) {
        String defaultIme = Settings.Secure.getStringForUser(getContext().getContentResolver(),
                Settings.Secure.DEFAULT_INPUT_METHOD, userId);
        if (!TextUtils.isEmpty(defaultIme)) {
            final ComponentName imeComponent = ComponentName.unflattenFromString(defaultIme);
            if (imeComponent == null) {
                return false;
            }
            final String imePkg = imeComponent.getPackageName();
            return imePkg.equals(packageName);
        }
        return false;
    }

    @GuardedBy("mLock")
    private boolean shouldSuppressAccessNotificationForUidLocked(int uid) {
        long elapsedRealtime = SystemClock.elapsedRealtime();
        long expiration = mUserAuthorizedClipAccesses.get(uid, elapsedRealtime);

        if (expiration > elapsedRealtime) {
            return true;
        }

        mUserAuthorizedClipAccesses.delete(uid);
        return false;
    }

    /**
     * Shows a toast to inform the user that an app has accessed the clipboard. This is only done if
     * the setting is enabled, and if the accessing app is not the source of the data and is not the
     * IME, the content capture service, or the autofill service. The notification is also only
     * shown once per clip for each app.
     *
     * @return whether the access notification was shown.
     */
    @GuardedBy("mLock")
    private boolean showAccessNotificationLocked(String callingPackage, int uid,
            @UserIdInt int userId, Clipboard clipboard, int accessDeviceId) {
        if (clipboard.primaryClip == null) {
            return false;
        }
        // Don't notify if a trusted component has confirmed the user decided on clip access.
        if (shouldSuppressAccessNotificationForUidLocked(uid)) {
            return false;
        }
        if (Settings.Secure.getInt(getContext().getContentResolver(),
                Settings.Secure.CLIPBOARD_SHOW_ACCESS_NOTIFICATIONS,
                (mShowAccessNotifications ? 1 : 0)) == 0) {
            return false;
        }
        // Don't notify if the app accessing the clipboard is the same as the current owner.
        if (UserHandle.isSameApp(getPccAwareUid(uid), getPccAwareUid(clipboard.primaryClipUid))) {
            return false;
        }
        // Exclude special cases: IME, ContentCapture, Autofill.
        if (isDefaultIme(userId, callingPackage)) {
            return false;
        }
        if (mContentCaptureInternal != null
                && mContentCaptureInternal.isContentCaptureServiceForUser(uid, userId)) {
            return false;
        }
        if (mAutofillInternal != null
                && mAutofillInternal.isAugmentedAutofillServiceForUser(uid, userId)) {
            return false;
        }
        if (mPm.checkPermission(Manifest.permission.SUPPRESS_CLIPBOARD_ACCESS_NOTIFICATION,
                callingPackage) == PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        // Don't notify if this access is coming from the privileged app which owns the device.
        if (clipboard.deviceId != DEVICE_ID_DEFAULT && mVdmInternal != null
                && mVdmInternal.getDeviceOwnerUid(clipboard.deviceId) == uid) {
            return false;
        }
        // Don't notify if already notified for this uid and clip.
        if (clipboard.mNotifiedUids.get(uid)) {
            return false;
        }

        final ArraySet<Context> toastContexts = getToastContexts(clipboard, accessDeviceId);
        boolean[] wasAccessShown = {false};
        Binder.withCleanCallingIdentity(() -> {
            try {
                CharSequence callingAppLabel = mPm.getApplicationLabel(
                        mPm.getApplicationInfoAsUser(callingPackage, 0, userId));
                String message =
                        getContext().getString(R.string.pasted_from_clipboard, callingAppLabel);
                Slog.i(TAG, message);
                for (int i = 0; i < toastContexts.size(); i++) {
                    Context toastContext = toastContexts.valueAt(i);
                    Toast toastToShow;
                    if (SafetyProtectionUtils.shouldShowSafetyProtectionResources(getContext())) {
                        Drawable safetyProtectionIcon = getContext()
                                .getDrawable(R.drawable.ic_safety_protection);
                        toastToShow = Toast.makeCustomToastWithIcon(toastContext,
                                UiThread.get().getLooper(), message,
                                Toast.LENGTH_LONG, safetyProtectionIcon);
                    } else {
                        toastToShow = Toast.makeText(
                                toastContext, UiThread.get().getLooper(), message,
                                Toast.LENGTH_LONG);
                    }
                    toastToShow.show();
                    wasAccessShown[0] = true;
                }
            } catch (PackageManager.NameNotFoundException e) {
                // do nothing
            }
        });

        clipboard.mNotifiedUids.put(uid, true);
        return wasAccessShown[0];
    }

    /**
     * Returns the context(s) to use for toasts related to this clipboard. Normally this will just
     * contain a single context referencing the default display.
     *
     * If the clipboard is for a VirtualDevice, we attempt to return the single DisplayContext for
     * the focused VirtualDisplay for that device, but might need to return the contexts for
     * multiple displays if the VirtualDevice has several but none of them were focused.
     *
     * If the clipboard is NOT for a VirtualDevice, but it's being accessed from a VirtualDevice,
     * this means that the clipboard is shared between the default and that device. In this case we
     * need to show a toast in both places.
     */
    private ArraySet<Context> getToastContexts(Clipboard clipboard, int accessDeviceId)
            throws IllegalStateException {
        ArraySet<Context> contexts = new ArraySet<>();
        if (clipboard.deviceId == DEVICE_ID_DEFAULT || accessDeviceId == DEVICE_ID_DEFAULT) {
            // Always show the toast on the default display when the default clipboard is accessed -
            // also when the clipboard is shared with a virtual device and accessed from there.
            // Same when any clipboard is accessed from the default device.
            contexts.add(getContext());
        }

        if ((accessDeviceId == DEVICE_ID_DEFAULT && clipboard.deviceId == DEVICE_ID_DEFAULT)
                || mVdmInternal == null) {
            // No virtual devices involved.
            return contexts;
        }

        // At this point the clipboard is either accessed from a virtual device, or it is a virtual
        // device clipboard, so show a toast on the relevant virtual display(s).
        DisplayManager displayManager = getContext().getSystemService(DisplayManager.class);
        ArraySet<Integer> displayIds = mVdmInternal.getDisplayIdsForDevice(accessDeviceId);
        int topFocusedDisplayId = mWm.getTopFocusedDisplayId();

        if (displayIds.contains(topFocusedDisplayId)) {
            Display display = displayManager.getDisplay(topFocusedDisplayId);
            if (display != null) {
                contexts.add(getContext().createDisplayContext(display));
                return contexts;
            }
        }

        for (int i = 0; i < displayIds.size(); i++) {
            Display display = displayManager.getDisplay(displayIds.valueAt(i));
            if (display != null) {
                contexts.add(getContext().createDisplayContext(display));
            }
        }
        if (contexts.isEmpty()) {
            Slog.e(TAG, "getToastContexts Couldn't find any VirtualDisplays for VirtualDevice "
                    + accessDeviceId);
            // Since we couldn't find any VirtualDisplays to use at all, just fall through to using
            // the default display below.
            contexts.add(getContext());
        }

        return contexts;
    }

    /**
     * Returns true if the provided {@link ClipData} represents a single piece of text. That is, if
     * there is only on {@link ClipData.Item}, and that item contains a non-empty piece of text and
     * no URI or Intent. Note that HTML may be provided along with text so the presence of
     * HtmlText in the clip does not prevent this method returning true.
     */
    private static boolean isText(@NonNull ClipData data) {
        if (data.getItemCount() > 1) {
            return false;
        }
        ClipData.Item item = data.getItemAt(0);

        return !TextUtils.isEmpty(item.getText()) && item.getUri() == null
                && item.getIntent() == null;
    }

    /** Potentially notifies the text classifier that an app is accessing a text clip. */
    @GuardedBy("mLock")
    private void notifyTextClassifierLocked(
            Clipboard clipboard, String callingPackage, int callingUid) {
        if (clipboard.primaryClip == null) {
            return;
        }
        ClipData.Item item = clipboard.primaryClip.getItemAt(0);
        if (item == null) {
            return;
        }
        if (!isText(clipboard.primaryClip)) {
            return;
        }
        TextClassifier textClassifier = clipboard.mTextClassifier;
        // Don't notify text classifier if we haven't used it to annotate the text in the clip.
        if (textClassifier == null) {
            return;
        }
        // Don't notify text classifier if the app reading the clipboard does not have the focus.
        if (!mWm.isUidFocused(callingUid)) {
            return;
        }
        // Don't notify text classifier again if already notified for this uid and clip.
        if (clipboard.mNotifiedTextClassifierUids.get(callingUid)) {
            return;
        }
        clipboard.mNotifiedTextClassifierUids.put(callingUid, true);
        Binder.withCleanCallingIdentity(() -> {
            TextClassifierEvent.TextLinkifyEvent pasteEvent =
                    new TextClassifierEvent.TextLinkifyEvent.Builder(
                            TextClassifierEvent.TYPE_READ_CLIPBOARD)
                            .setEventContext(new TextClassificationContext.Builder(
                                    callingPackage, TextClassifier.WIDGET_TYPE_CLIPBOARD)
                                    .build())
                            .setExtras(
                                    Bundle.forPair("source_package", clipboard.mPrimaryClipPackage))
                            .build();
            textClassifier.onTextClassifierEvent(pasteEvent);
        });
    }

    private TextClassificationManager createTextClassificationManagerAsUser(@UserIdInt int userId) {
        Context context = getContext().createContextAsUser(UserHandle.of(userId), /* flags= */ 0);
        return context.getSystemService(TextClassificationManager.class);
    }

    private static int mimeTypeToClipDataType(@NonNull String mimeType) {
        switch (mimeType) {
            case MIMETYPE_TEXT_PLAIN:
                return CLIPBOARD_GET_EVENT_REPORTED__CLIP_DATA_TYPE__MIMETYPE_TEXT_PLAIN;
            case MIMETYPE_TEXT_HTML:
                return CLIPBOARD_GET_EVENT_REPORTED__CLIP_DATA_TYPE__MIMETYPE_TEXT_HTML;
            case MIMETYPE_TEXT_URILIST:
                return CLIPBOARD_GET_EVENT_REPORTED__CLIP_DATA_TYPE__MIMETYPE_TEXT_URILIST;
            case MIMETYPE_TEXT_INTENT:
                return CLIPBOARD_GET_EVENT_REPORTED__CLIP_DATA_TYPE__MIMETYPE_TEXT_INTENT;
            case MIMETYPE_APPLICATION_ACTIVITY:
                return CLIPBOARD_GET_EVENT_REPORTED__CLIP_DATA_TYPE__MIMETYPE_APPLICATION_ACTIVITY;
            case MIMETYPE_APPLICATION_SHORTCUT:
                return CLIPBOARD_GET_EVENT_REPORTED__CLIP_DATA_TYPE__MIMETYPE_APPLICATION_SHORTCUT;
            case MIMETYPE_APPLICATION_TASK:
                return CLIPBOARD_GET_EVENT_REPORTED__CLIP_DATA_TYPE__MIMETYPE_APPLICATION_TASK;
            case MIMETYPE_UNKNOWN:
                // fallthrough
            default:
                return CLIPBOARD_GET_EVENT_REPORTED__CLIP_DATA_TYPE__MIMETYPE_UNKNOWN;
        }
    }

    @GuardedBy("mLock")
    private void scheduleWriteClipDataStatsLocked(@NonNull ClipData clipData, int sourceUid,
            int intendingUid, boolean wasAccessShown) {
        if (!clipboardGetEventLogging()) {
            return;
        }
        final boolean isUserInitiated =
                mUserAuthorizedClipAccesses.indexOfKey(intendingUid) >= 0;
        final ClipDescription description = clipData.getDescription();
        if (description != null) {
            final IntArray mimeTypes = new IntArray();
            boolean isSensitive = false;
            final int secondsSinceSet = (int) TimeUnit.MILLISECONDS.toSeconds(
                    System.currentTimeMillis() - description.getTimestamp());
            for (int i = description.getMimeTypeCount() - 1; i >= 0; i--) {
                final String mimeType = description.getMimeType(i);
                if (mimeType != null) {
                    final int clipDataType = mimeTypeToClipDataType(mimeType);
                    if (!mimeTypes.contains(clipDataType)) {
                        mimeTypes.add(clipDataType);
                    }
                }
                PersistableBundle extras = description.getExtras();
                if (extras != null) {
                    if (extras.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false)) {
                        isSensitive = true;
                    }
                }
            }
            // The getUidProcessState() will hit AMS lock which might be slow, while getting the
            // clip data might be on the critical UI path. So post to the work thread.
            // There could be race conditions where the UID state might have been changed
            // between now and the work thread execution time, but this should be acceptable.
            boolean finalIsSensitive = isSensitive;
            mWorkerHandler.post(() -> FrameworkStatsLog.write(
                    FrameworkStatsLog.CLIPBOARD_GET_EVENT_REPORTED,
                    sourceUid, intendingUid,
                    ActivityManager
                            .processStateAmToProto(mAmInternal.getUidProcessState(intendingUid)),
                    mimeTypes.toArray(), secondsSinceSet, finalIsSensitive, isUserInitiated,
                    wasAccessShown));
        } else {
            mWorkerHandler.post(() -> FrameworkStatsLog.write(
                    FrameworkStatsLog.CLIPBOARD_GET_EVENT_REPORTED,
                    sourceUid, intendingUid,
                    ActivityManager
                            .processStateAmToProto(mAmInternal.getUidProcessState(intendingUid)),
                    CLIP_DATA_TYPES_UNKNOWN, /* time_since_set_in_secs = */ 0,
                    /* is_sensitive = */ false, isUserInitiated, wasAccessShown));
        }
    }

    private int getPccAwareUid(int uid) {
        if (enablePccFrameworkSupport() && Process.isPrivateComputeCoreUid(uid)) {
            final int appUid = mPm.getAppUidForPrivateComputeCoreUid(uid);
            if (appUid != Process.INVALID_UID) {
                return appUid;
            }
        }
        return uid;
    }

    // --------------------------------------------------------------------------
    // OpenFDE (waydroid) host clipboard bridge
    // --------------------------------------------------------------------------

    /**
     * Pushes a clip that was just set on the Android clipboard to the Linux host.
     * Plain text is sent verbatim; file clips are resolved to Linux host file paths
     * and transported as a newline separated {@code file://} uri-list so the host
     * treats them as actual files (this is the Linux "text/uri-list" convention).
     */
    private void pushClipToHost(ClipData clip) {
        if (waydroidClipboard == null || clip == null || clip.getItemCount() <= 0) {
            return;
        }
        List<String> hostPaths = clipToHostPaths(clip, true);
        if (hostPaths != null && !hostPaths.isEmpty()) {
            Slog.d(TAG, "bella_waydroid checkAndSetPrimaryClip file(s) " + hostPaths);
            waydroidClipboard.sendClipboardFiles(hostPaths);
            return;
        }
        ClipData.Item firstItem = clip.getItemAt(0);
        if (firstItem != null && firstItem.getText() != null) {
            String text = firstItem.getText().toString();
            Slog.d(TAG, "bella_waydroid checkAndSetPrimaryClip text " + text);
            waydroidClipboard.sendClipboardData(text);
        }
    }

    /**
     * Merges the local Android clipboard with the OpenFDE host clipboard and returns
     * the clip an app should receive. The host clipboard is authoritative when it has
     * content; a host file uri-list that matches a clip copied from Android earlier is
     * returned as the local clip to preserve copy/move metadata (op type, source parent).
     */
    @GuardedBy("mLock")
    private ClipData computeEffectivePrimaryClipLocked(Clipboard clipboard, String hostPaste) {
        if (waydroidClipboard == null || waydroidClipboard.getService() == null) {
            return clipboard.primaryClip;
        }
        if (TextUtils.isEmpty(hostPaste)) {
            return clipboard.primaryClip;
        }
        Slog.d(TAG, "bella_waydroid getPrimaryClip waydroidPaste " + hostPaste);

        List<String> hostPaths = android.openfde.Clipboard.getFileUriList(hostPaste);
        if (hostPaths != null && !hostPaths.isEmpty()) {
            // Host has file(s). If they are exactly the files copied from Android
            // earlier, keep the local clip so its op-type / source-parent metadata
            // (used by DocumentsUI/Launcher paste) survives the round trip.
            List<String> localPaths = clipToHostPaths(clipboard.primaryClip);
            if (sameFilePaths(localPaths, hostPaths)) {
                return clipboard.primaryClip;
            }
            return buildHostFileClip(hostPaths);
        }

        // Host has plain text. Prefer the local clip when it is the same text.
        if (clipboard.primaryClip != null && clipboard.primaryClip.getItemCount() > 0) {
            ClipData.Item first = clipboard.primaryClip.getItemAt(0);
            if (first.getText() != null && first.getUri() == null) {
                if (hostPaste.contentEquals(first.getText())) {
                    return clipboard.primaryClip;
                }
            }
        }
        return buildTextClip(hostPaste);
    }

    /**
     * Reads the OpenFDE host clipboard safely, returning an empty string when the host
     * service is unavailable or the read fails.
     */
    private String safeGetWaydroidClipboard() {
        if (waydroidClipboard == null || waydroidClipboard.getService() == null) {
            return "";
        }
        try {
            String value = waydroidClipboard.getClipboardData();
            return value != null ? value : "";
        } catch (Exception e) {
            Slog.w(TAG, "Failed to read OpenFDE (waydroid) clipboard", e);
            return "";
        }
    }

    /**
     * Returns a coherent snapshot of the OpenFDE host clipboard and caches it for a
     * short time, single-fighting concurrent readers so a burst collapses into at most
     * one host RPC.
     *
     * <p>This is the ONLY place the host clipboard is read on behalf of the read
     * paths (getPrimaryClip/getPrimaryClipDescription/hasPrimaryClip), and it is
     * always called on a binder thread OUTSIDE the clipboard {@link #mLock}.  The
     * dedicated {@code mHostPasteLock} (never {@code mLock}) is held only around the
     * host query, so even while a host read is in flight no other clipboard client can
     * be blocked system-wide, and the wait is bounded by the host-side subprocess
     * timeout.  This makes the bridge incur no ANRs, no crashes and no steady-state
     * overhead for uninterested callers.</p>
     */
    private String getHostPasteSnapshot() {
        final long now = SystemClock.uptimeMillis();
        synchronized (mHostPasteLock) {
            if (now - mHostPasteTimestamp <= WAYDROID_HOST_PASTE_MAX_AGE_MILLIS) {
                return mHostPaste;
            }
            // Cache is stale: perform a single host query while holding the dedicated
            // (narrow) lock so concurrent readers share one RPC instead of each
            // waiting on the host independently.
            final String value = safeGetWaydroidClipboard();
            mHostPaste = value;
            mHostPasteTimestamp = SystemClock.uptimeMillis();
            return value;
        }
    }

    /**
     * Converts a single Android {@link Uri} (content:// document or file://) into a
     * Linux host filesystem path so the host can resolve it to a real file.
     *
     * <ul>
     *   <li>External-storage documents ({@code primary:...}) map to the container's
     *       {@code /data/media/0/...} which lives on the host under the
     *       {@code openfde.host_data_path} data directory.</li>
     *   <li>OpenFDE Linux-volume documents ({@code com.android.documentsui.linux.user})
     *       carry an absolute container path {@code /volumes/<uuid>/...}; stripping the
     *       {@code /volumes/<uuid>} prefix yields the real host path.</li>
     *   <li>{@code file://} URIs are assumed to already be host paths.</li>
     * </ul>
     *
     * @param allowResolve when {@code true} (only ever called off the clipboard lock, e.g.
     *     on the worker thread) the standard AOSP documents roots (MediaStore, Downloads)
     *     are resolved to their on-disk path before mapping; when {@code false} only the
     *     lock-free, purely local mappings above are used.
     * @return host path, or {@code null} when the uri cannot be mapped.
     */
    private String toHostPath(Uri uri) {
        return toHostPath(uri, false);
    }

    private String toHostPath(Uri uri, boolean allowResolve) {
        if (uri == null) {
            return null;
        }
        if ("file".equals(uri.getScheme())) {
            return uri.getPath();
        }
        if (!"content".equals(uri.getScheme())) {
            return null;
        }
        final String authority = uri.getAuthority();
        final String docId;
        try {
            docId = DocumentsContract.getDocumentId(uri);
        } catch (Exception e) {
            return null;
        }
        if (docId == null) {
            return null;
        }
        if (WAYDROID_EXTERNAL_DOC_AUTHORITY.equals(authority)
                && docId.startsWith(WAYDROID_EXTERNAL_DOC_ROOT)) {
            final String rel = docId.substring(WAYDROID_EXTERNAL_DOC_ROOT.length());
            if (rel.isEmpty() || rel.startsWith("/")) {
                return null;
            }
            String hostDataPath = SystemProperties.get(WAYDROID_HOST_DATA_PROPERTY);
            if (TextUtils.isEmpty(hostDataPath)) {
                Slog.w(TAG, "Waydroid host data path property missing for external storage clip");
                return null;
            }
            return hostDataPath + "/data/media/0/" + rel;
        }
        if (WAYDROID_LINUX_DOC_AUTHORITY.equals(authority)
                && docId.startsWith(WAYDROID_VOLUMES_MOUNT)) {
            final int slash = docId.indexOf('/', WAYDROID_VOLUMES_MOUNT.length());
            if (slash <= 0 || slash >= docId.length() - 1) {
                return null;
            }
            return docId.substring(slash);
        }
        // Standard AOSP documents roots are resolved ONLY when explicitly allowed, i.e. off
        // the clipboard lock: resolving goes over content-provider Binder queries which must
        // never run while holding the (global) clipboard lock or on the setter's binder thread.
        if (allowResolve) {
            String containerPath = null;
            if (MEDIA_DOC_AUTHORITY.equals(authority)) {
                final String mediaId = mediaStoreIdFromDocId(docId);
                if (mediaId != null) {
                    containerPath = resolveMediaStorePath(mediaId);
                }
            } else if (DOWNLOADS_DOC_AUTHORITY.equals(authority)) {
                containerPath = resolveDownloadsPath(docId);
            }
            if (containerPath != null) {
                final String hostPath = containerPathToHostPath(containerPath);
                if (hostPath != null) {
                    return hostPath;
                }
            }
            Slog.d(TAG, "bella_waydroid no host path for authority=" + authority
                    + " docId=" + docId
                    + (containerPath != null ? " (path outside primary volume)" : " (unresolved)"));
        }
        return null;
    }

    /**
     * Maps a container filesystem path (as read back from MediaStore/Downloads) to the
     * Linux host path.  Files on the primary volume live at {@code /storage/emulated/0/...}
     * (FUSE view of {@code /data/media/0/...}); the host only sees the container's
     * {@code /data/media/0} directory, under {@code openfde.host_data_path}.  Anything
     * outside the primary volume cannot be handed to the host this way.
     */
    private String containerPathToHostPath(String containerPath) {
        if (containerPath == null) {
            return null;
        }
        String rel = null;
        if (containerPath.startsWith("/storage/emulated/0/")) {
            rel = containerPath.substring("/storage/emulated/0/".length());
        } else if (containerPath.startsWith("/data/media/0/")) {
            rel = containerPath.substring("/data/media/0/".length());
        }
        if (rel == null || rel.isEmpty()) {
            return null;
        }
        final String hostDataPath = SystemProperties.get(WAYDROID_HOST_DATA_PROPERTY);
        if (TextUtils.isEmpty(hostDataPath)) {
            Slog.w(TAG, "Waydroid host data path property missing for resolved external clip");
            return null;
        }
        return hostDataPath + "/data/media/0/" + rel;
    }

    /**
     * Extracts the MediaStore row id from a media-documents docId such as
     * {@code image:123} / {@code video:123} / {@code audio:123} / {@code downloads:123}.
     */
    private String mediaStoreIdFromDocId(String docId) {
        if (docId == null) {
            return null;
        }
        final int colon = docId.lastIndexOf(':');
        if (colon < 0 || colon == docId.length() - 1) {
            return null;
        }
        final String tail = docId.substring(colon + 1);
        for (int i = 0; i < tail.length(); i++) {
            if (!Character.isDigit(tail.charAt(i))) {
                return null;
            }
        }
        return tail;
    }

    /**
     * Reads the {@code _data} column for a MediaStore file row
     * ({@code content://media/external/file/<id>}).
     */
    private String resolveMediaStorePath(String rawId) {
        final int id;
        try {
            id = Integer.parseInt(rawId);
        } catch (NumberFormatException e) {
            return null;
        }
        final Uri fileUri = ContentUris.withAppendedId(
                MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), id);
        final String path = querySingleData(fileUri);
        if (path == null) {
            Slog.w(TAG, "bella_waydroid failed to resolve media store file id=" + id);
        }
        return path;
    }

    /**
     * Resolves a Downloads-documents docId to a container file path.  Supports the
     * documented forms: {@code raw:<path>} (already an absolute path), {@code msf:<id>}
     * (MediaStore row) and {@code downloads/<id>} (DownloadsProvider row, falling back to
     * MediaStore since the DownloadProvider table is often empty on modern builds).
     */
    private String resolveDownloadsPath(String docId) {
        if (docId == null) {
            return null;
        }
        String raw = stripTypePrefix(docId, "raw");
        if (raw != null && raw.startsWith("/")) {
            return raw;
        }
        String idPart = stripTypePrefix(docId, "msf");
        if (idPart == null) {
            idPart = stripTypePrefix(docId, "downloads");
        }
        if (idPart == null || idPart.isEmpty()) {
            return null;
        }
        final int id;
        try {
            id = Integer.parseInt(idPart);
        } catch (NumberFormatException e) {
            return null;
        }
        final Uri downloadUri = ContentUris.withAppendedId(
                Uri.parse("content://downloads/my_downloads"), id);
        final String fromDownloads = querySingleData(downloadUri);
        if (fromDownloads != null) {
            return fromDownloads;
        }
        return resolveMediaStorePath(idPart);
    }

    /**
     * Awaits a single {@code _data} value, tolerating missing rows / permissions.
     */
    private String querySingleData(Uri uri) {
        final String[] projection = { MediaStore.Files.FileColumns.DATA };
        try (Cursor cursor = getContext().getContentResolver().query(
                uri, projection, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                return cursor.getString(0);
            }
        } catch (Exception e) {
            Slog.w(TAG, "bella_waydroid query path failed for " + uri, e);
        }
        return null;
    }

    /**
     * Strips {@code prefix} followed by an optional {@code ':'}/{@code '/'} separator,
     * returning {@code null} when {@code value} does not start with the prefix.
     */
    private static String stripTypePrefix(String value, String prefix) {
        if (value == null || !value.startsWith(prefix)) {
            return null;
        }
        int index = prefix.length();
        if (index < value.length()
                && (value.charAt(index) == ':' || value.charAt(index) == '/')) {
            index++;
        }
        return value.substring(index);
    }

    /**
     * Returns the Linux host paths represented by a file ClipData, or {@code null} when
     * the clip is not (entirely) a file list (e.g. it contains plain text).
     *
     * @param allowResolve whether unresolved content:// documents may be resolved through
     *     content providers (only safe off the clipboard lock, see {@link #toHostPath}).
     */
    private List<String> clipToHostPaths(ClipData clip) {
        return clipToHostPaths(clip, false);
    }

    private List<String> clipToHostPaths(ClipData clip, boolean allowResolve) {
        if (clip == null || clip.getItemCount() <= 0) {
            return null;
        }
        List<String> result = new ArrayList<>(clip.getItemCount());
        for (int i = 0; i < clip.getItemCount(); i++) {
            ClipData.Item item = clip.getItemAt(i);
            if (item == null || item.getUri() == null) {
                return null;
            }
            // File copies carry a uri; a pure text item means this is a text clip.
            if (item.getText() != null) {
                return null;
            }
            String hostPath = toHostPath(item.getUri(), allowResolve);
            if (hostPath == null) {
                return null;
            }
            result.add(hostPath);
        }
        return result;
    }

    /** Builds a text/plain {@link ClipData} from a host text value. */
    private static ClipData buildTextClip(CharSequence text) {
        return new ClipData("host clipboard",
                new String[]{ClipDescription.MIMETYPE_TEXT_PLAIN},
                new ClipData.Item(text));
    }

    /**
     * Builds a text/uri-list {@link ClipData} whose items are {@code file://} host URIs,
     * tagged as a copy operation so DocumentsUI/Launcher can paste them as files.
     */
    private static ClipData buildHostFileClip(List<String> hostPaths) {
        if (hostPaths == null || hostPaths.isEmpty()) {
            return null;
        }
        ClipData clip = null;
        for (String path : hostPaths) {
            // Uri.fromFile handles encoding of spaces/special characters and always
            // yields an absolute file:/// URI; consumers read it back via getPath().
            ClipData.Item item = new ClipData.Item(Uri.fromFile(new java.io.File(path)));
            if (clip == null) {
                clip = new ClipData("host clipboard",
                        new String[]{ClipDescription.MIMETYPE_TEXT_URILIST}, item);
            } else {
                clip.addItem(item);
            }
        }
        PersistableBundle extras = new PersistableBundle();
        extras.putInt(WAYDROID_CLIP_OP_TYPE_KEY, WAYDROID_CLIP_OP_COPY);
        clip.getDescription().setExtras(extras);
        return clip;
    }

    private static boolean sameFilePaths(List<String> a, List<String> b) {
        if (a == null || b == null || a.size() != b.size()) {
            return false;
        }
        return new HashSet<>(a).equals(new HashSet<>(b));
    }
}
