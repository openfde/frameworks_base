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
import android.os.RemoteException
import android.util.Log
import android.view.Display.DEFAULT_DISPLAY
import com.android.wm.shell.common.ExternalInterfaceBinder

/**
 * Private binder the launcher uses to drive the custom Recents/Overview session.
 *
 * Registered via [com.android.wm.shell.sysui.ShellController.addExternalInterface] under [KEY],
 * so it arrives in the launcher's initialization Bundle alongside [IDesktopMode] without touching
 * prebuilt AIDL stubs or ServiceManager SELinux policies.
 *
 * Wire protocol (must match `com.android.quickstep.views.customrecents.CustomRecentsProxy`):
 * <pre>
 *   Legacy v1 (kept compatible):
 *     1  showTaskInOverview(taskId, l, t, r, b) -> int
 *     2  restoreTaskFromOverview(taskId)
 *     3  moveTaskToDeskWithoutActivation(taskId, deskId) -> int
 *     4  getFrontTaskId() -> int
 *     5  getFrontDeskId() -> int
 *     6  getActiveDeskId(displayId) -> int
 *
 *   Custom Recents v2:
 *     10 enterOverviewSession(displayId) -> OverviewStateSnapshot
 *     11 getOverviewState(displayId) -> OverviewStateSnapshot
 *     12 presentOverviewItem(displayId, isFullscreen, itemId, cornerRadiusPx,
 *                            targetCount, [taskId, l, t, r, b]...,
 *                            hiddenCount, [taskId]...) -> int
 *     13 createDeskInOverview(displayId) -> int
 *     14 removeDeskInOverview(displayId, deskId) -> int
 *     15 closeFullscreenTaskInOverview(taskId) -> int
 *     16 commitAndExitOverview(displayId, isFullscreen, itemId, focusTaskId) -> int
 *     17 cancelOverviewSession(displayId)
 *     18 unfullscreenTaskInOverview(displayId, taskId, preferredDeskId) -> int (targetDeskId or -1)
 * </pre>
 */
class RecentsOverviewBinder(
    private val controller: DesktopTasksController,
) : Binder(), ExternalInterfaceBinder {

    companion object {
        /** Key in the launcher initialization Bundle, shared with CustomRecentsProxy. */
        const val KEY = "FDE_RECENTS"
        const val DESCRIPTOR = "com.fde.recents.IRecentsOverview"

        private const val TAG = "RecentsOverviewBinder"
        private const val TX_SHOW = 1
        private const val TX_RESTORE = 2
        private const val TX_MOVE_TO_DESK = 3
        private const val TX_FRONT_TASK = 4
        private const val TX_FRONT_DESK = 5
        private const val TX_ACTIVE_DESK = 6

        private const val TX_ENTER_OVERVIEW = 10
        private const val TX_GET_OVERVIEW_STATE = 11
        private const val TX_PRESENT_ITEM = 12
        private const val TX_CREATE_DESK = 13
        private const val TX_REMOVE_DESK = 14
        private const val TX_CLOSE_FULLSCREEN = 15
        private const val TX_COMMIT_EXIT = 16
        private const val TX_CANCEL_OVERVIEW = 17
        private const val TX_UNFULLSCREEN_TASK = 18
    }

    @Volatile
    private var valid = true

    private val deathLock = Any()
    private var linkedClientToken: IBinder? = null
    private var linkedDeathRecipient: IBinder.DeathRecipient? = null
    private var linkedDisplayId: Int = DEFAULT_DISPLAY

    override fun invalidate() {
        valid = false
        clearClientDeathToken()
    }

    override fun asBinder(): IBinder = this

    private fun registerClientDeathToken(token: IBinder?, displayId: Int) {
        if (token == null) return
        var alreadyDead = false
        synchronized(deathLock) {
            if (linkedClientToken === token && linkedDisplayId == displayId) {
                return
            }
            unlinkLocked()
            val recipient = IBinder.DeathRecipient {
                synchronized(deathLock) {
                    if (linkedClientToken === token) {
                        linkedClientToken = null
                        linkedDeathRecipient = null
                    }
                }
                Log.w(TAG, "Overview client process died; cancelling session display=$displayId")
                controller.onOverviewClientDied(displayId)
            }
            try {
                token.linkToDeath(recipient, 0)
                linkedClientToken = token
                linkedDeathRecipient = recipient
                linkedDisplayId = displayId
            } catch (e: RemoteException) {
                Log.w(TAG, "registerClientDeathToken: client already dead display=$displayId", e)
                alreadyDead = true
            }
        }
        if (alreadyDead) {
            controller.onOverviewClientDied(displayId)
        }
    }

    private fun clearClientDeathToken() {
        synchronized(deathLock) {
            unlinkLocked()
        }
    }

    private fun unlinkLocked() {
        val token = linkedClientToken
        val recipient = linkedDeathRecipient
        linkedClientToken = null
        linkedDeathRecipient = null
        if (token != null && recipient != null) {
            try {
                token.unlinkToDeath(recipient, 0)
            } catch (_: NoSuchElementException) {
                // Already unlinked or dead.
            }
        }
    }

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

    private fun writeSnapshot(reply: Parcel, snapshot: OverviewStateSnapshot?) {
        if (snapshot == null) {
            reply.writeInt(0)
            return
        }
        reply.writeInt(1)
        reply.writeInt(snapshot.displayId)
        reply.writeInt(if (snapshot.sourceIsFullscreen) 1 else 0)
        reply.writeInt(snapshot.sourceItemId)
        reply.writeInt(if (snapshot.canCreateDesk) 1 else 0)
        reply.writeInt(snapshot.items.size)
        for (item in snapshot.items) {
            reply.writeInt(if (item.isFullscreen) 1 else 0)
            reply.writeInt(item.itemId)
            reply.writeInt(item.deskNumber)
            reply.writeString(item.label)
            reply.writeInt(item.windows.size)
            for (win in item.windows) {
                reply.writeInt(win.taskId)
                reply.writeInt(win.bounds.left)
                reply.writeInt(win.bounds.top)
                reply.writeInt(win.bounds.right)
                reply.writeInt(win.bounds.bottom)
                reply.writeInt(if (win.isMinimized) 1 else 0)
                reply.writeString(win.title)
                reply.writeString(win.packageName)
            }
        }
        reply.writeInt(snapshot.liveTaskIds.size)
        for (liveTaskId in snapshot.liveTaskIds) {
            reply.writeInt(liveTaskId)
        }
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
                TX_ENTER_OVERVIEW -> {
                    data.enforceInterface(DESCRIPTOR)
                    val displayId = data.readInt()
                    val clientToken = if (data.dataAvail() > 0) data.readStrongBinder() else null
                    val snapshot = call("enterOverviewSession") { it.enterOverviewSession(displayId) }
                    if (snapshot != null) {
                        registerClientDeathToken(clientToken, displayId)
                    }
                    reply?.writeNoException()
                    if (reply != null) writeSnapshot(reply, snapshot)
                    return true
                }
                TX_GET_OVERVIEW_STATE -> {
                    data.enforceInterface(DESCRIPTOR)
                    val displayId = data.readInt()
                    val snapshot = call("getOverviewState") { it.getOverviewState(displayId) }
                    reply?.writeNoException()
                    if (reply != null) writeSnapshot(reply, snapshot)
                    return true
                }
                TX_PRESENT_ITEM -> {
                    data.enforceInterface(DESCRIPTOR)
                    val displayId = data.readInt()
                    val isFullscreen = data.readInt() != 0
                    val itemId = data.readInt()
                    val cornerRadiusPx = data.readFloat()
                    val targetCount = data.readInt().coerceAtLeast(0)
                    val taskTargets = LinkedHashMap<Int, Rect>(targetCount)
                    for (i in 0 until targetCount) {
                        val tid = data.readInt()
                        val rect = Rect(
                            data.readInt(),
                            data.readInt(),
                            data.readInt(),
                            data.readInt(),
                        )
                        taskTargets[tid] = rect
                    }
                    val hiddenCount = data.readInt().coerceAtLeast(0)
                    val hiddenIds = HashSet<Int>(hiddenCount)
                    for (i in 0 until hiddenCount) {
                        hiddenIds.add(data.readInt())
                    }
                    val ok = call("presentOverviewItem") {
                        it.presentOverviewItem(
                            displayId = displayId,
                            isFullscreen = isFullscreen,
                            itemId = itemId,
                            taskTargets = taskTargets,
                            hiddenTaskIds = hiddenIds,
                            cornerRadiusPx = cornerRadiusPx,
                        )
                    } ?: false
                    reply?.writeNoException()
                    reply?.writeInt(if (ok) 1 else 0)
                    return true
                }
                TX_CREATE_DESK -> {
                    data.enforceInterface(DESCRIPTOR)
                    val displayId = data.readInt()
                    val created = call("createDeskInOverview") {
                        it.createDeskInOverview(displayId)
                    } ?: false
                    reply?.writeNoException()
                    reply?.writeInt(if (created) 1 else 0)
                    return true
                }
                TX_REMOVE_DESK -> {
                    data.enforceInterface(DESCRIPTOR)
                    val displayId = data.readInt()
                    val deskId = data.readInt()
                    val removed = call("removeDeskInOverview") {
                        it.removeDeskInOverview(displayId, deskId)
                    } ?: false
                    reply?.writeNoException()
                    reply?.writeInt(if (removed) 1 else 0)
                    return true
                }
                TX_CLOSE_FULLSCREEN -> {
                    data.enforceInterface(DESCRIPTOR)
                    val taskId = data.readInt()
                    val closed = call("closeFullscreenTaskInOverview") {
                        it.closeFullscreenTaskInOverview(taskId)
                    } ?: false
                    reply?.writeNoException()
                    reply?.writeInt(if (closed) 1 else 0)
                    return true
                }
                TX_COMMIT_EXIT -> {
                    data.enforceInterface(DESCRIPTOR)
                    val displayId = data.readInt()
                    val isFullscreen = data.readInt() != 0
                    val itemId = data.readInt()
                    val focusTaskId = if (data.dataAvail() > 0) data.readInt() else -1
                    clearClientDeathToken()
                    val committed = call("commitAndExitOverview") {
                        it.commitAndExitOverview(displayId, isFullscreen, itemId, focusTaskId)
                    } ?: false
                    reply?.writeNoException()
                    reply?.writeInt(if (committed) 1 else 0)
                    return true
                }
                TX_CANCEL_OVERVIEW -> {
                    data.enforceInterface(DESCRIPTOR)
                    val displayId = data.readInt()
                    clearClientDeathToken()
                    call("cancelOverviewSession") { it.cancelOverviewSession(displayId) }
                    reply?.writeNoException()
                    return true
                }
                TX_UNFULLSCREEN_TASK -> {
                    data.enforceInterface(DESCRIPTOR)
                    val displayId = data.readInt()
                    val taskId = data.readInt()
                    val preferredDeskId = if (data.dataAvail() > 0) data.readInt() else -1
                    val targetDeskId = call("unfullscreenTaskInOverview") {
                        it.unfullscreenTaskInOverview(displayId, taskId, preferredDeskId)
                    } ?: -1
                    reply?.writeNoException()
                    reply?.writeInt(targetDeskId)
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
