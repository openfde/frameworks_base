/*
 * Copyright (C) 2026 The Android Open Source Project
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

package com.android.wm.shell.desktopmode

import android.graphics.Rect
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.util.Log
import com.android.wm.shell.common.ExternalInterfaceBinder

/**
 * Private binder the launcher uses to ask the shell to present windows in overview.
 *
 * <p>This is deliberately not part of [com.android.wm.shell.desktopmode.api.IDesktopMode]: the
 * launcher bundles its own copy of that AIDL, so an old launcher APK would not be able to call new
 * methods and a new launcher would break on an old SystemUI. A small raw binder lets both sides
 * degrade independently.
 *
 * <p>It is registered with [ShellController.addExternalInterface][com.android.wm.shell.sysui
 * .ShellController], so it arrives in the launcher's initialization Bundle under [KEY]. That avoids
 * reading ServiceManager from the launcher (SELinux service labels + hidden API).
 *
 * <p>The wire format and transaction numbers must match
 * `com.android.launcher3.recentsplugin.RecentsOverviewProxy` in the launcher:
 * <pre>
 *   1 showTaskInOverview(int taskId, int l, int t, int r, int b) -> int
 *   2 restoreTaskFromOverview(int taskId)
 *   3 moveTaskToDeskWithoutActivation(int taskId, int deskId) -> int
 *   4 getFrontTaskId() -> int
 *   5 getFrontDeskId() -> int
 *   6 getActiveDeskId(int displayId) -> int
 * </pre>
 */
class RecentsOverviewBinder(
    private val controller: DesktopTasksController,
) : Binder(), ExternalInterfaceBinder {

    companion object {
        /** Key in the launcher initialization Bundle, shared with RecentsOverviewProxy. */
        const val KEY = "FDE_RECENTS"
        const val DESCRIPTOR = "com.fde.recents.IRecentsOverview"

        private const val TAG = "RecentsOverviewBinder"
        private const val TX_SHOW = 1
        private const val TX_RESTORE = 2
        private const val TX_MOVE_TO_DESK = 3
        private const val TX_FRONT_TASK = 4
        private const val TX_FRONT_DESK = 5
        private const val TX_ACTIVE_DESK = 6
    }

    @Volatile
    private var valid = true

    override fun invalidate() {
        valid = false
    }

    override fun asBinder(): IBinder = this

    /**
     * Runs [action] on the shell's main executor and waits for the result. The controller's
     * transition / surface code expects the shell thread. The helper also enforces
     * MANAGE_ACTIVITY_TASKS on the caller (the launcher).
     */
    private fun <R> call(name: String, action: (DesktopTasksController) -> R): R? {
        var result: R? = null
        executeRemoteCallWithTaskPermission(
            controller,
            name,
            { c -> result = action(c) },
            true, /* blocking */
        )
        return result
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (!valid) return false
        try {
            when (code) {
                TX_SHOW -> {
                    data.enforceInterface(DESCRIPTOR)
                    val taskId = data.readInt()
                    val bounds = Rect(
                        data.readInt(), data.readInt(), data.readInt(), data.readInt())
                    val presented = call("showTaskInOverview") {
                        it.showTaskInOverview(taskId, bounds)
                    } ?: false
                    Log.i(TAG, "showTaskInOverview task=$taskId bounds=$bounds -> $presented")
                    reply?.writeNoException()
                    reply?.writeInt(if (presented) 1 else 0)
                    return true
                }
                TX_RESTORE -> {
                    data.enforceInterface(DESCRIPTOR)
                    val taskId = data.readInt()
                    call("restoreTaskFromOverview") { it.restoreTaskFromOverview(taskId) }
                    Log.i(TAG, "restoreTaskFromOverview task=$taskId")
                    reply?.writeNoException()
                    return true
                }
                TX_MOVE_TO_DESK -> {
                    data.enforceInterface(DESCRIPTOR)
                    val taskId = data.readInt()
                    val deskId = data.readInt()
                    val moved = call("moveTaskToDeskWithoutActivation") {
                        it.moveTaskToDeskWithoutActivation(taskId, deskId)
                    } ?: false
                    Log.i(TAG, "moveTaskToDeskWithoutActivation task=$taskId desk=$deskId -> $moved")
                    reply?.writeNoException()
                    reply?.writeInt(if (moved) 1 else 0)
                    return true
                }
                TX_FRONT_TASK -> {
                    data.enforceInterface(DESCRIPTOR)
                    val taskId = call("getFrontTaskId") { it.getFrontTaskId() } ?: -1
                    reply?.writeNoException()
                    reply?.writeInt(taskId)
                    return true
                }
                TX_FRONT_DESK -> {
                    data.enforceInterface(DESCRIPTOR)
                    val deskId = call("getFrontDeskId") { it.getFrontDeskId() } ?: -1
                    reply?.writeNoException()
                    reply?.writeInt(deskId)
                    return true
                }
                TX_ACTIVE_DESK -> {
                    data.enforceInterface(DESCRIPTOR)
                    val displayId = data.readInt()
                    val deskId = call("getActiveDeskId") {
                        it.getActiveDeskIdForOverview(displayId)
                    } ?: -1
                    reply?.writeNoException()
                    reply?.writeInt(deskId)
                    return true
                }
            }
            return super.onTransact(code, data, reply, flags)
        } catch (t: Throwable) {
            Log.w(TAG, "transaction $code failed", t)
            if (reply != null) {
                reply.writeException(t as? Exception ?: RuntimeException(t))
            }
            return true
        }
    }
}
