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
import android.view.Display.INVALID_DISPLAY

/** Immutable snapshot of a single window (freeform task on a desk, or a fullscreen task). */
data class OverviewTaskSnapshot(
    val taskId: Int,
    val bounds: Rect,
    val isMinimized: Boolean,
    val title: String,
    val packageName: String,
)

/** Immutable snapshot of one card in the overview strip (either a desk or a fullscreen task). */
data class OverviewItemSnapshot(
    val isFullscreen: Boolean,
    /** Desk id when [isFullscreen] is false; fullscreen task id when [isFullscreen] is true. */
    val itemId: Int,
    /** 1-based desk number for desks; 0 for fullscreen tasks. */
    val deskNumber: Int,
    val label: String,
    /** Windows ordered front-to-back (topmost window first). */
    val windows: List<OverviewTaskSnapshot>,
)

/** Complete ordered overview state shared with Launcher via [RecentsOverviewBinder]. */
data class OverviewStateSnapshot(
    val displayId: Int,
    val sourceIsFullscreen: Boolean,
    val sourceItemId: Int,
    val canCreateDesk: Boolean,
    val items: List<OverviewItemSnapshot>,
)

/**
 * Shared state for the custom Recents/Overview session.
 *
 * Tracks:
 * 1. Whether a custom overview session is active (so desk bookkeeping and front-item tracking do
 *    not react to overview preview reorders/surface transforms).
 * 2. The last user-facing front window/desk before overview opened, so overview always selects the
 *    exact desk or fullscreen app the user came from.
 * 3. The set of task ids whose surfaces are currently transformed for overview presentation.
 */
object DesktopOverviewPresentation {

    private val presentedTasks = HashSet<Int>()

    /** True while the custom Recents overview is open and actively presenting live surfaces. */
    @Volatile
    var isOverviewSessionActive: Boolean = false
        private set

    /** Display currently hosting the active overview session, or [INVALID_DISPLAY]. */
    @Volatile
    var overviewSessionDisplayId: Int = INVALID_DISPLAY
        private set

    /** Task of the window that most recently moved to the front (-1 if an empty desk). */
    @Volatile
    var frontTaskId: Int = -1
        private set

    /** Desk of the window/desk that most recently moved to the front; -1 for a fullscreen window. */
    @Volatile
    var frontDeskId: Int = -1
        private set

    /** Display of the recorded front item. */
    @Volatile
    var frontDisplayId: Int = INVALID_DISPLAY
        private set

    /** Enters or leaves the custom overview session. */
    @Synchronized
    fun setOverviewSessionActive(active: Boolean, displayId: Int = INVALID_DISPLAY) {
        isOverviewSessionActive = active
        overviewSessionDisplayId = if (active) displayId else INVALID_DISPLAY
        if (!active) {
            presentedTasks.clear()
        }
    }

    /** Records the window/desk the user is currently viewing, used to pick the overview source card. */
    @Synchronized
    fun setFrontTask(taskId: Int, deskId: Int, displayId: Int = INVALID_DISPLAY) {
        if (isOverviewSessionActive) return
        frontTaskId = taskId
        frontDeskId = deskId
        if (displayId != INVALID_DISPLAY) {
            frontDisplayId = displayId
        }
    }

    /** Explicitly updates the front item when committing an overview selection on exit. */
    @Synchronized
    fun forceSetFrontTask(taskId: Int, deskId: Int, displayId: Int) {
        frontTaskId = taskId
        frontDeskId = deskId
        frontDisplayId = displayId
    }

    /** Marks [taskId] as presented in overview, so the desk bookkeeping ignores it. */
    @Synchronized
    fun markPresented(taskId: Int) {
        presentedTasks.add(taskId)
    }

    /** Clears the mark for [taskId], either because it was restored or because it went away. */
    @Synchronized
    fun clearPresented(taskId: Int) {
        presentedTasks.remove(taskId)
    }

    /** Clears all presented marks. */
    @Synchronized
    fun clearAllPresented() {
        presentedTasks.clear()
    }

    /** Whether [taskId] is currently presented in overview. */
    @Synchronized
    fun isPresented(taskId: Int): Boolean = presentedTasks.contains(taskId)
}
