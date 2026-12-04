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

/**
 * Tracks the fullscreen tasks that the launcher is showing inside an overview card.
 *
 * While a task is presented its surface is moved and scaled by
 * [DesktopTasksController.showTaskInOverview]. That changes the task bounds the shell reports, and
 * the desk bookkeeping in [DesktopTaskChangeListener] would read it as "this window moved into a
 * desk": the task would be added to a [com.android.wm.shell.desktopmode.data.DesktopRepository]
 * desk, which in turn reparents it into a desk root task and turns it into a freeform desk window
 * for good.
 *
 * The tasks tracked here are therefore skipped by the desk bookkeeping until
 * [DesktopTasksController.restoreTaskFromOverview] puts the surface back.
 */
object DesktopOverviewPresentation {

    private val presentedTasks = HashSet<Int>()

    /** Task of the window that most recently moved to the front. */
    @Volatile
    var frontTaskId: Int = -1
        private set

    /** Desk of the window that most recently moved to the front; -1 for a fullscreen window. */
    @Volatile
    var frontDeskId: Int = -1
        private set

    /** Records the window the user comes from, used to pick the source card of the overview. */
    @Synchronized
    fun setFrontTask(taskId: Int, deskId: Int) {
        frontTaskId = taskId
        frontDeskId = deskId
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

    /** Whether [taskId] is currently presented in overview. */
    @Synchronized
    fun isPresented(taskId: Int): Boolean = presentedTasks.contains(taskId)
}
