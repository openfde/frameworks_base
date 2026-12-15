/*
 * Copyright (C) 2023 The Android Open Source Project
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

package com.android.wm.shell.windowdecor

import android.animation.Animator
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.ColorInt
import android.app.ActivityManager.RunningTaskInfo
import android.app.TaskInfo
import android.app.WindowConfiguration.WINDOWING_MODE_FULLSCREEN
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.StateListDrawable
import android.graphics.drawable.shapes.RoundRectShape
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.StateSet
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.MotionEvent.ACTION_HOVER_ENTER
import android.view.MotionEvent.ACTION_HOVER_EXIT
import android.view.MotionEvent.ACTION_HOVER_MOVE
import android.view.MotionEvent.ACTION_OUTSIDE
import android.view.SurfaceControl
import android.view.SurfaceControl.Transaction
import android.view.SurfaceControlViewHost
import android.view.View
import android.view.ViewGroup
import android.view.View.OnClickListener
import android.view.View.OnTouchListener
import android.view.View.SCALE_Y
import android.view.View.TRANSLATION_Y
import android.view.View.TRANSLATION_Z
import android.view.WindowManager
import android.view.WindowlessWindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.widget.Button
import android.widget.TextView
import android.window.TaskConstants
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.toArgb
import androidx.core.animation.addListener
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.core.view.children
import androidx.core.view.isGone
import androidx.core.view.isVisible
import com.android.window.flags.Flags
import com.android.wm.shell.R
import com.android.wm.shell.RootTaskDisplayAreaOrganizer
import com.android.wm.shell.common.DisplayController
import com.android.wm.shell.common.SyncTransactionQueue
import com.android.wm.shell.desktopmode.DesktopModeEventLogger.Companion.InputMethod
import com.android.wm.shell.desktopmode.DesktopModeEventLogger.Companion.getInputMethodFromMotionEvent
import com.android.wm.shell.desktopmode.DesktopModeUiEventLogger
import com.android.wm.shell.desktopmode.DesktopModeUiEventLogger.DesktopUiEventEnum.A11Y_MAXIMIZE_MENU_MAXIMIZE
import com.android.wm.shell.desktopmode.DesktopModeUiEventLogger.DesktopUiEventEnum.A11Y_MAXIMIZE_MENU_RESIZE_LEFT
import com.android.wm.shell.desktopmode.DesktopModeUiEventLogger.DesktopUiEventEnum.A11Y_MAXIMIZE_MENU_RESIZE_RIGHT
import com.android.wm.shell.desktopmode.common.ToggleTaskSizeInteraction.AmbiguousSource
import com.android.wm.shell.desktopmode.isTaskMaximized
import com.android.wm.shell.shared.animation.Interpolators.EMPHASIZED_DECELERATE
import com.android.wm.shell.shared.animation.Interpolators.FAST_OUT_LINEAR_IN
import com.android.wm.shell.splitscreen.SplitScreenController
import com.android.wm.shell.windowdecor.additionalviewcontainer.AdditionalViewHostViewContainer
import com.android.wm.shell.windowdecor.common.DecorThemeUtil
import com.android.wm.shell.windowdecor.common.OPACITY_12
import com.android.wm.shell.windowdecor.common.OPACITY_40
import com.android.wm.shell.windowdecor.common.OPACITY_60
import com.android.wm.shell.windowdecor.common.withAlpha
import java.util.function.Supplier
import android.graphics.Path
/**
 * Menu that appears when user long clicks the layout button. Gives the user the option to maximize
 * the task or restore previous task bounds from the maximized state and to snap the task to the
 * right or left half of the screen.
 */
class LayoutMenu(
    private val syncQueue: SyncTransactionQueue,
    private val rootTdaOrganizer: RootTaskDisplayAreaOrganizer,
    private val displayController: DisplayController,
    private val windowDecorationActions: WindowDecorationActions,
    private val taskInfo: RunningTaskInfo,
    private val decorWindowContext: Context,
    private val positionSupplier: (Int, Int) -> Point,
    private val transactionSupplier: Supplier<Transaction> = Supplier { Transaction() },
    private val desktopModeUiEventLogger: DesktopModeUiEventLogger,
    private val splitScreenController: SplitScreenController,
) {
    private var layoutMenu: AdditionalViewHostViewContainer? = null
    private var layoutMenuView: LayoutMenuView? = null
    // fde start MAGIC WINDOW -> parallel world
    private var parallelWorldDialog: ParallelWorldConfigureDialog? = null
    // fde end
    private lateinit var viewHost: SurfaceControlViewHost
    private lateinit var leash: SurfaceControl
    private val cornerRadius =
        loadDimensionPixelSize(R.dimen.desktop_mode_layout_menu_corner_radius).toFloat()
    private lateinit var menuPosition: Point
    private val menuPadding = loadDimensionPixelSize(R.dimen.desktop_mode_menu_padding)
    private val mainHandler = Handler(Looper.getMainLooper())

    /** Position the menu relative to the caption's position. */
    fun positionMenu(t: Transaction) {
        menuPosition =
            positionSupplier(
                layoutMenuView?.measureWidth() ?: 0,
                layoutMenuView?.measureHeight() ?: 0,
            )
        t.setPosition(leash, menuPosition.x.toFloat(), menuPosition.y.toFloat())
    }

    /** Creates and shows the maximize window. */
    fun show(
        isTaskInImmersiveMode: Boolean,
        showImmersiveOption: Boolean,
        showSnapOptions: Boolean,
        onHoverListener: (Boolean) -> Unit,
        onOutsideTouchListener: () -> Unit,
        onLayoutMenuClickedListener: () -> Unit,
    ) {
        if (layoutMenu != null) return
        createLayoutMenu(
            isTaskInImmersiveMode = isTaskInImmersiveMode,
            showImmersiveOption = showImmersiveOption,
            showSnapOptions = showSnapOptions,
            windowDecorationActions = windowDecorationActions,
            onHoverListener = onHoverListener,
            onOutsideTouchListener = onOutsideTouchListener,
            onLayoutMenuClickedListener = onLayoutMenuClickedListener,
        )
        layoutMenuView?.let { view ->
            view.animateOpenMenu(onEnd = { view.requestAccessibilityFocus() })
        }
    }

    /** Closes the maximize window and releases its view. */
    fun close(onEnd: () -> Unit) {
        // fde start MAGIC WINDOW -> parallel world
        parallelWorldDialog?.dismiss()
        parallelWorldDialog = null
        // fde end
        val view = layoutMenuView
        val menu = layoutMenu
        if (view == null) {
            menu?.releaseView()
        } else {
            view.animateCloseMenu(
                onEnd = {
                    menu?.releaseView()
                    onEnd.invoke()
                }
            )
        }
        layoutMenu = null
        layoutMenuView = null
    }

    // fde start MAGIC WINDOW -> parallel world
    /**
     * Asks the user to confirm that the current page becomes the main window of the parallel world
     * before configuring the application and enabling the feature for it.
     */
    private fun showConfigureDialog(backgroundColor: Int, textColor: Int, accentColor: Int) {
        if (parallelWorldDialog != null) {
            Log.d(TAG, "showConfigureDialog: a dialog is already open, task=${taskInfo.taskId}")
            return
        }
        Log.d(TAG, "showConfigureDialog: task=${taskInfo.taskId} package=${taskInfo.topActivity}")
        // The menu closes itself when one of its entries is clicked (the click listener is invoked
        // before this): create the dialog once the menu is gone, so that the closing menu cannot
        // take the focus or the input of the dialog away.
        mainHandler.postDelayed({
            if (parallelWorldDialog != null) {
                return@postDelayed
            }
            val dialog =
                ParallelWorldConfigureDialog(
                    context = decorWindowContext,
                    displayController = displayController,
                    transactionSupplier = transactionSupplier,
                    rootTdaOrganizer = rootTdaOrganizer,
                    taskInfo = taskInfo,
                    backgroundColor = backgroundColor,
                    textColor = textColor,
                    accentColor = accentColor,
                    onConfirm = {
                        windowDecorationActions.onConfigureParallelWorldMain(taskInfo.taskId)
                    },
                    onDismiss = { parallelWorldDialog = null },
                )
            parallelWorldDialog = dialog
            dialog.show()
        }, DIALOG_AFTER_MENU_DELAY_MS)
    }
    // fde end

    /** Create a layout menu that is attached to the display area. */
    private fun createLayoutMenu(
        isTaskInImmersiveMode: Boolean,
        showImmersiveOption: Boolean,
        showSnapOptions: Boolean,
        windowDecorationActions: WindowDecorationActions,
        onHoverListener: (Boolean) -> Unit,
        onOutsideTouchListener: () -> Unit,
        onLayoutMenuClickedListener: () -> Unit,
    ) {
        val t = transactionSupplier.get()
        val builder = SurfaceControl.Builder()
        rootTdaOrganizer.attachToDisplayArea(taskInfo.displayId, builder)
        leash = builder.setName("Maximize Menu").setContainerLayer().build()
        val windowManager =
            WindowlessWindowManager(
                taskInfo.configuration,
                leash,
                null, // HostInputToken
            )
        viewHost =
            SurfaceControlViewHost(
                decorWindowContext,
                displayController.getDisplay(taskInfo.displayId),
                windowManager,
                "LayoutMenu",
            )
        layoutMenuView =
            LayoutMenuView(
                    context = decorWindowContext,
                    windowDecorationActions = windowDecorationActions,
                    desktopModeUiEventLogger = desktopModeUiEventLogger,
                    sizeToggleDirection = getSizeToggleDirection(),
                    immersiveConfig =
                        if (showImmersiveOption) {
                            LayoutMenuView.ImmersiveConfig.Visible(
                                getImmersiveToggleDirection(isTaskInImmersiveMode)
                            )
                        } else {
                            LayoutMenuView.ImmersiveConfig.Hidden
                        },
                    showSnapOptions = showSnapOptions,
                    menuPadding = menuPadding,
                    splitScreenController = splitScreenController,
                    // fde start MAGIC WINDOW -> parallel world
                    onConfigureParallelWorld = { backgroundColor, textColor, accentColor ->
                        showConfigureDialog(backgroundColor, textColor, accentColor)
                    },
                    // fde end
                )
                .also { menuView ->
                    menuView.bind(taskInfo)
                    menuView.onMenuHoverListener = onHoverListener
                    menuView.onOutsideTouchListener = onOutsideTouchListener
                    menuView.onLayoutMenuClickedListener = onLayoutMenuClickedListener
                    val menuWidth = menuView.measureWidth()
                    val menuHeight = menuView.measureHeight()
                    menuPosition = positionSupplier(menuWidth, menuHeight)
                    val lp =
                        WindowManager.LayoutParams(
                            menuWidth,
                            menuHeight,
                            WindowManager.LayoutParams.TYPE_APPLICATION,
                            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                            PixelFormat.TRANSPARENT,
                        )
                    lp.title = "Maximize Menu for Task=" + taskInfo.taskId
                    lp.setTrustedOverlay()
                    viewHost.setView(menuView.rootView, lp)
                }

        // Bring menu to front when open
        t.setLayer(leash, TaskConstants.TASK_CHILD_LAYER_FLOATING_MENU)
            .setPosition(leash, menuPosition.x.toFloat(), menuPosition.y.toFloat())
            .setCornerRadius(leash, cornerRadius)
            .show(leash)
        layoutMenu = AdditionalViewHostViewContainer(leash, viewHost, transactionSupplier)

        syncQueue.runInSync { transaction ->
            transaction.merge(t)
            t.close()
        }
    }

    private fun getSizeToggleDirection(): LayoutMenuView.SizeToggleDirection {
        val displayId = taskInfo.displayId
        val displayLayout =
            displayController.getDisplayLayout(displayId)
                ?: error("Could not get display layout for display=$displayId")
        val maximized = isTaskMaximized(taskInfo, displayLayout)
        return if (maximized) LayoutMenuView.SizeToggleDirection.RESTORE
        else LayoutMenuView.SizeToggleDirection.MAXIMIZE
    }

    private fun getImmersiveToggleDirection(
        isTaskImmersive: Boolean
    ): LayoutMenuView.ImmersiveToggleDirection =
        if (isTaskImmersive) {
            LayoutMenuView.ImmersiveToggleDirection.EXIT
        } else {
            LayoutMenuView.ImmersiveToggleDirection.ENTER
        }

    private fun loadDimensionPixelSize(resourceId: Int): Int {
        return if (resourceId == Resources.ID_NULL) {
            0
        } else {
            decorWindowContext.resources.getDimensionPixelSize(resourceId)
        }
    }

    /**
     * The view within the Layout Menu, presents maximize, restore and snap-to-side options for
     * resizing a Task.
     */
    class LayoutMenuView(
        context: Context,
        private val windowDecorationActions: WindowDecorationActions,
        private val desktopModeUiEventLogger: DesktopModeUiEventLogger,
        private val sizeToggleDirection: SizeToggleDirection,
        immersiveConfig: ImmersiveConfig,
        showSnapOptions: Boolean,
        private val menuPadding: Int,
        private val splitScreenController: SplitScreenController,
        // fde start MAGIC WINDOW -> parallel world
        /** Invoked when the user enables the parallel world on an unconfigured application. */
        private val onConfigureParallelWorld: (backgroundColor: Int, textColor: Int,
            accentColor: Int) -> Unit = { _, _, _ -> },
        // fde end
    ) : OnClickListener, OnTouchListener {
        val rootView =
            LayoutInflater.from(context)
                .inflate(
                    if (Flags.enableConsolidatedWindowOptions())
                        R.layout.desktop_mode_window_decor_layout_menu
                    else R.layout.desktop_mode_window_decor_layout_menu_legacy,
                    null, /* root */
                ) as CaptionMenuLayout
        private val container = requireViewById(R.id.container)
        private val immersiveToggleContainer =
            requireViewById(R.id.layout_menu_immersive_toggle_container) as View
        private val immersiveToggleButtonText =
            requireViewById(R.id.layout_menu_immersive_toggle_button_text) as TextView
        private val immersiveToggleButton =
            requireViewById(R.id.layout_menu_immersive_toggle_button) as Button
        private val fullscreenToggleButton =
            requireViewById(R.id.layout_menu_fullscreen_toggle_button) as Button
        private val sizeToggleContainer =
            requireViewById(R.id.layout_menu_size_toggle_container) as View
        private val sizeToggleFullscreenContainer =
            requireViewById(R.id.layout_menu_fullscreen_toggle_container) as View
        private val sizeToggleButtonText =
            requireViewById(R.id.layout_menu_size_toggle_button_text) as TextView
        private val sizeToggleFullscreenButtonText =
            requireViewById(R.id.layout_menu_fullscreen_toggle_button_text) as TextView
        private val sizeToggleButton =
            requireViewById(R.id.layout_menu_size_toggle_button) as Button
        private val snapContainer = requireViewById(R.id.layout_menu_snap_container) as View
        private val snapWindowText = requireViewById(R.id.layout_menu_snap_window_text) as TextView
        private val snapButtonsLayout = requireViewById(R.id.layout_menu_snap_menu_layout)
        // fde start MAGIC WINDOW -> parallel world
        private val parallelWorldContainer =
            requireViewById(R.id.layout_menu_parallel_world_container) as View
        private val parallelWorldButton =
            requireViewById(R.id.layout_menu_parallel_world_button) as Button
        // fde end
        private val windowingPillView =
            if (Flags.enableConsolidatedWindowOptions())
                requireViewById(R.id.windowing_pill) as WindowingPillView
            else null

        // If layout direction is RTL, layout menu will be mirrored, switching the order of the
        // snap right/left buttons.
        val isRtl: Boolean =
            (context.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL)
        private val snapRightButton =
            if (isRtl) {
                requireViewById(R.id.layout_menu_snap_left_button) as Button
            } else {
                requireViewById(R.id.layout_menu_snap_right_button) as Button
            }
        private val snapLeftButton =
            if (isRtl) {
                requireViewById(R.id.layout_menu_snap_right_button) as Button
            } else {
                requireViewById(R.id.layout_menu_snap_left_button) as Button
            }

        private val menuButtons =
            listOf(snapLeftButton, snapRightButton, immersiveToggleButton,fullscreenToggleButton, sizeToggleButton,
                // fde start MAGIC WINDOW -> parallel world
                parallelWorldButton
                // fde end
            )

        /**
         * The four modes of the menu: the container used for hit testing and the button(s) whose
         * selection state draws the hover highlight. The split option has no button here because
         * its two halves are tinted separately by [updateSplitSnapSelection].
         */
        private val hoverOptions: List<Pair<View, List<View>>> =
            listOf(
                sizeToggleContainer to listOf(sizeToggleButton),
                sizeToggleFullscreenContainer to listOf(fullscreenToggleButton),
                // The split halves are tinted by updateSplitSnapSelection, not by selection.
                snapContainer to emptyList(),
                // fde start MAGIC WINDOW -> parallel world
                parallelWorldContainer to listOf(parallelWorldButton),
                // fde end
            )

        private val optionHitRect = Rect()

        /** Last applied split selection, used to avoid re-applying the same drawable state. */
        private var snapSelection: SnapToHalfSelection? = null

        private val decorThemeUtil = DecorThemeUtil(context)

        private val outlineRadius =
            context.resources.getDimensionPixelSize(
                R.dimen.desktop_mode_layout_menu_buttons_outline_radius
            )
        private val outlineStroke =
            context.resources.getDimensionPixelSize(
                R.dimen.desktop_mode_layout_menu_buttons_outline_stroke
            )
        private val fillRadius =
            context.resources.getDimensionPixelSize(
                R.dimen.desktop_mode_layout_menu_buttons_fill_radius
            )

        private val immersiveFillPadding =
            context.resources.getDimensionPixelSize(
                R.dimen.desktop_mode_layout_menu_immersive_button_fill_padding
            )
        private val maximizeFillPaddingDefault =
            context.resources.getDimensionPixelSize(
                R.dimen.desktop_mode_layout_menu_snap_and_maximize_buttons_fill_padding
            )
        private val maximizeRestoreFillPaddingVertical =
            context.resources.getDimensionPixelSize(
                R.dimen.desktop_mode_layout_menu_restore_button_fill_vertical_padding
            )
        private val maximizeRestoreFillPaddingHorizontal =
            context.resources.getDimensionPixelSize(
                R.dimen.desktop_mode_layout_menu_restore_button_fill_horizontal_padding
            )
        private val maximizeFillPaddingRect =
            Rect(
                maximizeFillPaddingDefault,
                maximizeFillPaddingDefault,
                maximizeFillPaddingDefault,
                maximizeFillPaddingDefault,
            )

        private val maximizeRestoreFillPaddingRect =
            Rect(
                maximizeRestoreFillPaddingHorizontal,
                maximizeRestoreFillPaddingVertical,
                maximizeRestoreFillPaddingHorizontal,
                maximizeRestoreFillPaddingVertical,
            )
        private val immersiveFillPaddingRect =
            Rect(
                immersiveFillPadding,
                immersiveFillPadding,
                immersiveFillPadding,
                immersiveFillPadding,
            )

        // 全屏按钮沿用 desktop_mode_layout_menu_fullscreen_button_background.xml 的分层结构：
        // 外框 -> 背景 -> 内层底板 -> 全屏图标，各层之间的内缩。
        private val fullscreenFramePadding =
            context.resources.getDimensionPixelSize(
                R.dimen.desktop_mode_layout_menu_fullscreen_frame_padding
            )
        private val fullscreenIconPadding =
            context.resources.getDimensionPixelSize(
                R.dimen.desktop_mode_layout_menu_fullscreen_icon_padding
            )

        // fde start MAGIC WINDOW -> parallel world
        private val parallelWorldText =
            requireViewById(R.id.layout_menu_parallel_world_text) as TextView
        // fde end

        private val hoverTempRect = Rect()
        private var menuAnimatorSet: AnimatorSet? = null
        private lateinit var taskInfo: RunningTaskInfo
        private lateinit var style: MenuStyle
        /** The last input method used to interact with the menu's view. */
        private var lastInputMethod: InputMethod = InputMethod.UNKNOWN_INPUT_METHOD

        /** Invoked whenever the hover state of the menu changes. */
        var onMenuHoverListener: ((Boolean) -> Unit)? = null
        /** Invoked whenever a click occurs outside the menu */
        var onOutsideTouchListener: (() -> Unit)? = null
        /** Invoked whenever a click occurs outside the menu */
        var onLayoutMenuClickedListener: (() -> Unit)? = null

        init {
            rootView.onInterceptHoverListener = { event ->
                // The overlay covers the entire menu, so it's a convenient way to monitor whether
                // the menu is hovered as a whole or not.
                when (event.action) {
                    ACTION_HOVER_ENTER -> onMenuHoverListener?.invoke(true)
                    ACTION_HOVER_EXIT -> onMenuHoverListener?.invoke(false)
                }
                // One place owns the highlight of every mode, including the split halves. The
                // framework's state_hovered alone is not reliable here: the menu lives in a
                // SurfaceControlViewHost window and can stay open while the pointer sits on the
                // caption button, so a missed HOVER_EXIT used to leave a mode highlighted.
                updateHoveredOption(event)
            }

//            immersiveToggleContainer.isGone = immersiveConfig is ImmersiveConfig.Hidden
            sizeToggleContainer.isVisible = true
            sizeToggleFullscreenContainer.isVisible = true
            snapContainer.isGone = !showSnapOptions

            menuButtons.forEach {
                it.setOnClickListener(this)
                it.setOnTouchListener(this)
            }

            // Both split buttons are inflated from the same <shape> resource and therefore share
            // one GradientDrawable.ConstantState. Without mutate(), setTint() on one half also
            // colours the other half and persists in the Resources cache, so a half that was once
            // highlighted can stay highlighted in this and in later menus.
            snapLeftButton.background?.mutate()
            snapRightButton.background?.mutate()

            rootView.setOnTouchListener { _, event ->
                if (event.actionMasked == ACTION_OUTSIDE) {
                    onOutsideTouchListener?.invoke()
                    return@setOnTouchListener false
                }
                true
            }

            sizeToggleButton.accessibilityDelegate =
                object : View.AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(
                        host: View,
                        info: AccessibilityNodeInfo,
                    ) {

                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.addAction(
                            AccessibilityAction(
                                AccessibilityAction.ACTION_CLICK.id,
                                context.getString(
                                    R.string.layout_menu_talkback_action_maximize_restore_text
                                ),
                            )
                        )
                        host.isClickable = true
                    }

                    override fun performAccessibilityAction(
                        host: View,
                        action: Int,
                        args: Bundle?,
                    ): Boolean {
                        if (action == AccessibilityAction.ACTION_CLICK.id) {
                            desktopModeUiEventLogger.log(taskInfo, A11Y_MAXIMIZE_MENU_MAXIMIZE)
                            windowDecorationActions.onMaximizeOrRestore(
                                taskInfo.taskId,
                                AmbiguousSource.MAXIMIZE_MENU,
                                InputMethod.ACCESSIBILITY,
                            )
                        }
                        return super.performAccessibilityAction(host, action, args)
                    }
                }

            snapLeftButton.accessibilityDelegate =
                object : View.AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(
                        host: View,
                        info: AccessibilityNodeInfo,
                    ) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.addAction(
                            AccessibilityAction(
                                AccessibilityAction.ACTION_CLICK.id,
                                context.getString(
                                    R.string.layout_menu_talkback_action_snap_left_text
                                ),
                            )
                        )
                        host.isClickable = true
                    }

                    override fun performAccessibilityAction(
                        host: View,
                        action: Int,
                        args: Bundle?,
                    ): Boolean {
                        if (action == AccessibilityAction.ACTION_CLICK.id) {
                            desktopModeUiEventLogger.log(taskInfo, A11Y_MAXIMIZE_MENU_RESIZE_LEFT)
                            windowDecorationActions.onLeftSnap(
                                taskInfo.taskId,
                                InputMethod.ACCESSIBILITY,
                            )
                        }
                        return super.performAccessibilityAction(host, action, args)
                    }
                }

            snapRightButton.accessibilityDelegate =
                object : View.AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(
                        host: View,
                        info: AccessibilityNodeInfo,
                    ) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.addAction(
                            AccessibilityAction(
                                AccessibilityAction.ACTION_CLICK.id,
                                context.getString(
                                    R.string.layout_menu_talkback_action_snap_right_text
                                ),
                            )
                        )
                        host.isClickable = true
                    }

                    override fun performAccessibilityAction(
                        host: View,
                        action: Int,
                        args: Bundle?,
                    ): Boolean {
                        if (action == AccessibilityAction.ACTION_CLICK.id) {
                            desktopModeUiEventLogger.log(taskInfo, A11Y_MAXIMIZE_MENU_RESIZE_RIGHT)
                            windowDecorationActions.onRightSnap(
                                taskInfo.taskId,
                                InputMethod.ACCESSIBILITY,
                            )
                        }
                        return super.performAccessibilityAction(host, action, args)
                    }
                }

            // Maximize/restore button.
            val sizeToggleBtnTextId =
                if (sizeToggleDirection == SizeToggleDirection.RESTORE)
                    R.string.desktop_mode_layout_menu_restore_button_text
                else R.string.desktop_mode_layout_menu_maximize_button_text
            val sizeToggleBtnText = context.resources.getText(sizeToggleBtnTextId)
            sizeToggleButton.contentDescription = sizeToggleBtnText
            sizeToggleButtonText.text = sizeToggleBtnText

            val sizeToggleBtnA11yTextId =
                if (sizeToggleDirection == SizeToggleDirection.RESTORE)
                    R.string.app_header_talkback_action_restore_button_text
                else R.string.app_header_talkback_action_maximize_button_text
            val sizeToggleBtnA11yText = context.resources.getText(sizeToggleBtnA11yTextId)
            ViewCompat.replaceAccessibilityAction(
                sizeToggleButton,
                AccessibilityActionCompat.ACTION_CLICK,
                sizeToggleBtnA11yText,
                null,
            )

            // Immersive enter/exit button.
            if (immersiveConfig is ImmersiveConfig.Visible) {
                val immersiveToggleBtnTextId =
                    when (immersiveConfig.direction) {
                        ImmersiveToggleDirection.ENTER -> {
                            R.string.desktop_mode_layout_menu_immersive_button_text
                        }

                        ImmersiveToggleDirection.EXIT -> {
                            R.string.desktop_mode_layout_menu_immersive_restore_button_text
                        }
                    }
                val immersiveToggleBtnText = context.resources.getText(immersiveToggleBtnTextId)
                immersiveToggleButton.contentDescription = immersiveToggleBtnText
                immersiveToggleButtonText.text = immersiveToggleBtnText

                val immersiveToggleBtnA11yTextId =
                    when (immersiveConfig.direction) {
                        ImmersiveToggleDirection.ENTER -> {
                            R.string.layout_menu_talkback_action_immersive_enter_text
                        }

                        ImmersiveToggleDirection.EXIT -> {
                            R.string.layout_menu_talkback_action_immersive_restore_text
                        }
                    }
                val immersiveToggleBtnA11yText =
                    context.resources.getText(immersiveToggleBtnA11yTextId)
                ViewCompat.replaceAccessibilityAction(
                    immersiveToggleButton,
                    AccessibilityActionCompat.ACTION_CLICK,
                    immersiveToggleBtnA11yText,
                    null,
                )
            }

            // To prevent aliasing.
            sizeToggleButton.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            sizeToggleButtonText.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            sizeToggleFullscreenButtonText.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            parallelWorldText.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            immersiveToggleButton.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            immersiveToggleButtonText.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            fullscreenToggleButton.setLayerType(View.LAYER_TYPE_SOFTWARE, null)

            if (Flags.enableConsolidatedWindowOptions()) {
                requireWindowingPillView()
                    .initialize(
                        windowDecorationActions,
                        desktopModeUiEventLogger,
                        /* shouldShowDesktopModeButton= */ true,
                        onPillItemClicked = { onLayoutMenuClickedListener?.invoke() },
                    )
            }
        }

        override fun onClick(v: View) {
            // fde start MAGIC WINDOW -> parallel world
            var configureParallelWorld = false
            // fde end
            when (v.id) {
                R.id.layout_menu_immersive_toggle_button -> {
                    windowDecorationActions.onImmersiveOrRestore(taskInfo)
                }
                R.id.layout_menu_fullscreen_toggle_button ->{
                    windowDecorationActions.onToFullscreen(taskInfo.taskId)
                }
                R.id.layout_menu_size_toggle_button -> {
                    windowDecorationActions.onMaximizeOrRestore(
                        taskInfo.taskId,
                        AmbiguousSource.MAXIMIZE_MENU,
                        lastInputMethod,
                    )
                }
                R.id.layout_menu_snap_right_button -> {
                    windowDecorationActions.onRightSnap(taskInfo.taskId, lastInputMethod)
                }
                R.id.layout_menu_snap_left_button -> {
                    windowDecorationActions.onLeftSnap(taskInfo.taskId, lastInputMethod)
                }
                // fde start MAGIC WINDOW -> parallel world
                R.id.layout_menu_parallel_world_button -> {
                    val isParallelWorldOn =
                        taskInfo.magicWindowType == TaskInfo.MAGIC_WINDOW_TYPE_IN_PARALLEL
                            || taskInfo.magicWindowEnabled
                    if (!isParallelWorldOn
                        && (taskInfo.magicWindowType == TaskInfo.MAGIC_WINDOW_TYPE_NONE
                            || taskInfo.magicWindowUserConfigured)) {
                        // The application is not configured by the device config: the user decides
                        // which page is the main window. Ask for confirmation on every entry, so
                        // that the main window can be changed by entering the parallel world from
                        // another page. The dialog is shown after the menu is closed, see below.
                        configureParallelWorld = true
                    } else {
                        windowDecorationActions.onSetParallelWorldEnabled(
                            taskInfo.taskId, !isParallelWorldOn)
                    }
                }
                // fde end
            }
            onLayoutMenuClickedListener?.invoke()
            // fde start MAGIC WINDOW -> parallel world
            if (configureParallelWorld) {
                onConfigureParallelWorld(style.backgroundColor, style.textColor,
                    style.snapOptions.activeSnapSideColor)
            }
            // fde end
        }

        override fun onTouch(v: View, ev: MotionEvent): Boolean {
            lastInputMethod = getInputMethodFromMotionEvent(ev)
            return false
        }

        /** Bind the menu views to the new [RunningTaskInfo] data. */
        fun bind(taskInfo: RunningTaskInfo) {
            this.taskInfo = taskInfo
            this.style = calculateMenuStyle(taskInfo)

            // The legacy layout puts the same background drawable on both the root and the inner
            // container. Tint both explicitly (and mutate them) instead of relying on the shared
            // ConstantState: when the resource cache returns independent drawables the inner one
            // kept the XML colour, which follows system night mode rather than the title bar.
            for (view in listOf(rootView, container)) {
                view.background?.mutate()?.setTint(style.backgroundColor)
            }
            if (Flags.enableConsolidatedWindowOptions()) {
                requireWindowingPillView().background?.mutate()?.setTint(style.backgroundColor)
            }

            // Maximize option.
            sizeToggleButton.background = style.maximizeOption.drawable

            // Immersive option.
            immersiveToggleButton.background = style.immersiveOption.drawable

            // Fullscreen option. 完全由代码按 DecorThemeUtil 解析出的主题生成边框、背景与
            // 激活态颜色，和最大化/沉浸按钮共用同一套绘制逻辑（见 createFullscreenDrawable）。
            fullscreenToggleButton.background = style.fullscreenOption.drawable

            // Snap options.
            resetOptionHighlight()

            // fde start MAGIC WINDOW -> parallel world
            // The parallel world entry is offered for every task: for the packages of the device
            // config it toggles the feature, for the others it offers to configure the current
            // page as the main window first.
            val isFullscreenTask =
                taskInfo.configuration.windowConfiguration.windowingMode == WINDOWING_MODE_FULLSCREEN
            val parallelWorldType = taskInfo.magicWindowType
            val isParallelWorldTask = parallelWorldType == TaskInfo.MAGIC_WINDOW_TYPE_IN_PARALLEL
            val isParallelWorldOn = isParallelWorldTask || taskInfo.magicWindowEnabled
            fullscreenToggleButton.isEnabled = !isParallelWorldOn
            sizeToggleFullscreenContainer.isEnabled = !isParallelWorldOn
            fullscreenToggleButton.alpha =
                if (fullscreenToggleButton.isEnabled) 1f else DISABLED_OPTION_ALPHA
            sizeToggleFullscreenButtonText.alpha =
                if (fullscreenToggleButton.isEnabled) 1f else DISABLED_OPTION_ALPHA
            val isParallelWorldConfigured = parallelWorldType != TaskInfo.MAGIC_WINDOW_TYPE_NONE
            parallelWorldContainer.isVisible = true
            parallelWorldButton.isEnabled = !isFullscreenTask
            parallelWorldContainer.isEnabled = !isFullscreenTask
            parallelWorldButton.alpha = if (parallelWorldButton.isEnabled) 1f else DISABLED_OPTION_ALPHA
            parallelWorldText.alpha =
                if (parallelWorldButton.isEnabled) 1f else DISABLED_OPTION_ALPHA
            // The on/off state is conveyed by the label ("进入/退出平行视界"). Selection is
            // reserved for the hover highlight; setting it here made the mode stay highlighted
            // forever whenever the feature was enabled.
            parallelWorldButton.background = style.parallelWorldOption.drawable
            parallelWorldText.setText(
                when {
                    isParallelWorldOn -> R.string.parallel_world_exit_text
                    isParallelWorldConfigured -> R.string.parallel_world_enter_text
                    else -> R.string.parallel_world_enable_text
                })
            // fde end

            if (Flags.enableConsolidatedWindowOptions()) {
                val isInSplitScreen = splitScreenController.isTaskInSplitScreen(taskInfo.taskId)
                requireWindowingPillView().bind(taskInfo, isInSplitScreen)
            }

            // Do this last so it also covers the windowing pill's labels. All label colours must
            // come from the same ColorScheme as the menu background: the XML defaults are
            // @color/materialColorOnSurface, which follows *system* night mode, not the app's
            // title bar theme. Mixing the two produced white text on a white menu (or dark text
            // on a dark menu) whenever those two themes disagreed.
            applyTextColorToLabels()
        }

        /** Applies the menu's foreground colour to every label, including collapsed rows. */
        private fun applyTextColorToLabels() {
            fun View.applyRecursively() {
                if (this is TextView) setTextColor(style.textColor)
                if (this is ViewGroup) {
                    for (i in 0 until childCount) getChildAt(i).applyRecursively()
                }
            }
            rootView.applyRecursively()
        }

        /** Animate the opening of the menu */
        fun animateOpenMenu(onEnd: () -> Unit) {
            val animatingControls =
                mutableListOf<View>(
                    sizeToggleButton,
                    sizeToggleButtonText,
                    sizeToggleFullscreenButtonText,
                    parallelWorldText,
                    immersiveToggleButton,
                    immersiveToggleButtonText,
                    fullscreenToggleButton,
                    snapButtonsLayout,
                    snapWindowText,
                )
            if (Flags.enableConsolidatedWindowOptions()) {
                animatingControls.addAll(requireWindowingPillView().children.toList())
            }
            animatingControls.forEach { view ->
                view.setLayerType(View.LAYER_TYPE_HARDWARE, null)
                // Alpha animation is delayed by [CONTROLS_ALPHA_OPEN_MENU_ANIMATION_DELAY_MS]. So
                // we here reset the alpha value to 0, so that the animation can start from 0 and
                // fade in.
                view.alpha = 0.0f
            }
            menuAnimatorSet = AnimatorSet()
            val animators =
                mutableListOf<Animator>(
                    ValueAnimator.ofFloat(STARTING_MENU_HEIGHT_SCALE, 1f).apply {
                        duration = OPEN_MENU_HEIGHT_ANIMATION_DURATION_MS
                        interpolator = EMPHASIZED_DECELERATE
                        addUpdateListener {
                            // Animate padding so that controls stay pinned to the bottom of
                            // the menu.
                            val value = animatedValue as Float
                            val topPadding = menuPadding - ((1 - value) * measureHeight()).toInt()
                            container.setPadding(menuPadding, topPadding, menuPadding, menuPadding)
                        }
                    },
                    ValueAnimator.ofFloat(1 / STARTING_MENU_HEIGHT_SCALE, 1f).apply {
                        duration = OPEN_MENU_HEIGHT_ANIMATION_DURATION_MS
                        interpolator = EMPHASIZED_DECELERATE
                        addUpdateListener {
                            // Scale up the children of the layout menu so that the menu
                            // scale is cancelled out and only the background is scaled.
                            val value = animatedValue as Float
                            animatingControls.forEach { view -> view.scaleY = value }
                        }
                    },
                    ValueAnimator.ofFloat(0f, 1f).apply {
                        duration = ALPHA_ANIMATION_DURATION_MS
                        startDelay = CONTROLS_ALPHA_OPEN_MENU_ANIMATION_DELAY_MS
                        addUpdateListener {
                            val value = animatedValue as Float
                            animatingControls.forEach { view ->
                                view.alpha = value * (if (view.isEnabled) 1f else DISABLED_OPTION_ALPHA)
                            }
                        }
                    },
                )

            val animatingContainers = mutableListOf<View>()
            if (Flags.enableConsolidatedWindowOptions()) {
                animatingContainers.add(container)
                animatingContainers.add(requireWindowingPillView())
            } else {
                animatingContainers.add(rootView)
            }
            animatingContainers.forEach { view ->
                animators.add(
                    ObjectAnimator.ofFloat(view, SCALE_Y, STARTING_MENU_HEIGHT_SCALE, 1f).apply {
                        duration = OPEN_MENU_HEIGHT_ANIMATION_DURATION_MS
                        interpolator = EMPHASIZED_DECELERATE
                    }
                )
                animators.add(
                    ObjectAnimator.ofFloat(
                            view,
                            TRANSLATION_Y,
                            (STARTING_MENU_HEIGHT_SCALE - 1) * view.measureHeight(),
                            0f,
                        )
                        .apply {
                            duration = OPEN_MENU_HEIGHT_ANIMATION_DURATION_MS
                            interpolator = EMPHASIZED_DECELERATE
                        }
                )
                animators.add(
                    ObjectAnimator.ofInt(view.background, "alpha", 0, MAX_DRAWABLE_ALPHA_VALUE)
                        .apply { duration = ALPHA_ANIMATION_DURATION_MS }
                )
                animators.add(
                    ObjectAnimator.ofFloat(view, TRANSLATION_Z, 0f, MENU_Z_TRANSLATION).apply {
                        duration = ELEVATION_ANIMATION_DURATION_MS
                        startDelay = CONTROLS_ALPHA_OPEN_MENU_ANIMATION_DELAY_MS
                    }
                )
            }

            menuAnimatorSet?.playTogether(animators)
            menuAnimatorSet?.addListener(
                onEnd = {
                    animatingControls.forEach { view ->
                        view.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
                    }
                    onEnd.invoke()
                }
            )
            menuAnimatorSet?.start()
        }

        /** Animate the closing of the menu */
        fun animateCloseMenu(onEnd: (() -> Unit)) {
            val animatingControls =
                mutableListOf<View>(
                    sizeToggleButton,
                    sizeToggleButtonText,
                    sizeToggleFullscreenButtonText,
                    parallelWorldText,
                    immersiveToggleButton,
                    immersiveToggleButtonText,
                    fullscreenToggleButton,
                    snapButtonsLayout,
                    snapWindowText,
                )
            if (Flags.enableConsolidatedWindowOptions()) {
                animatingControls.addAll(requireWindowingPillView().children.toList())
            }
            animatingControls.forEach { view -> view.setLayerType(View.LAYER_TYPE_HARDWARE, null) }
            cancelAnimation()
            menuAnimatorSet = AnimatorSet()
            val animators =
                mutableListOf<Animator>(
                    ValueAnimator.ofFloat(1f, STARTING_MENU_HEIGHT_SCALE).apply {
                        duration = CLOSE_MENU_HEIGHT_ANIMATION_DURATION_MS
                        interpolator = FAST_OUT_LINEAR_IN
                        addUpdateListener {
                            // Animate padding so that controls stay pinned to the bottom of
                            // the menu.
                            val value = animatedValue as Float
                            val topPadding = menuPadding - ((1 - value) * measureHeight()).toInt()
                            container.setPadding(menuPadding, topPadding, menuPadding, menuPadding)
                        }
                    },
                    ValueAnimator.ofFloat(1f, 1 / STARTING_MENU_HEIGHT_SCALE).apply {
                        duration = CLOSE_MENU_HEIGHT_ANIMATION_DURATION_MS
                        interpolator = FAST_OUT_LINEAR_IN
                        addUpdateListener {
                            // Scale up the children of the layout menu so that the menu
                            // scale is cancelled out and only the background is scaled.
                            val value = animatedValue as Float
                            animatingControls.forEach { view -> view.scaleY = value }
                        }
                    },
                    ValueAnimator.ofFloat(1f, 0f).apply {
                        duration = ALPHA_ANIMATION_DURATION_MS
                        addUpdateListener {
                            val value = animatedValue as Float
                            animatingControls.forEach { view -> view.alpha = value }
                        }
                    },
                )

            val animatingContainers = mutableListOf<View>()
            if (Flags.enableConsolidatedWindowOptions()) {
                animatingContainers.add(container)
                animatingContainers.add(requireWindowingPillView())
            } else {
                animatingContainers.add(rootView)
            }
            animatingContainers.forEach { view ->
                animators.add(
                    ObjectAnimator.ofFloat(view, SCALE_Y, 1f, STARTING_MENU_HEIGHT_SCALE).apply {
                        duration = CLOSE_MENU_HEIGHT_ANIMATION_DURATION_MS
                        interpolator = FAST_OUT_LINEAR_IN
                    }
                )
                animators.add(
                    ObjectAnimator.ofFloat(
                            view,
                            TRANSLATION_Y,
                            0f,
                            (STARTING_MENU_HEIGHT_SCALE - 1) * view.measureHeight(),
                        )
                        .apply {
                            duration = CLOSE_MENU_HEIGHT_ANIMATION_DURATION_MS
                            interpolator = FAST_OUT_LINEAR_IN
                        }
                )
                animators.add(
                    ObjectAnimator.ofInt(view.background, "alpha", MAX_DRAWABLE_ALPHA_VALUE, 0)
                        .apply {
                            startDelay = CONTAINER_ALPHA_CLOSE_MENU_ANIMATION_DELAY_MS
                            duration = ALPHA_ANIMATION_DURATION_MS
                        }
                )
                animators.add(
                    ObjectAnimator.ofFloat(view, TRANSLATION_Z, MENU_Z_TRANSLATION, 0f).apply {
                        duration = ELEVATION_ANIMATION_DURATION_MS
                    }
                )
            }

            menuAnimatorSet?.playTogether(animators)
            menuAnimatorSet?.addListener(
                onEnd = {
                    animatingControls.forEach { view ->
                        view.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
                    }
                    onEnd?.invoke()
                }
            )
            menuAnimatorSet?.start()
        }

        /** Request that the accessibility service focus on the menu. */
        fun requestAccessibilityFocus() {
            // Focus the first button in the menu by default.
            if (immersiveToggleContainer.isVisible) {
                immersiveToggleButton.post {
                    immersiveToggleButton.sendAccessibilityEvent(
                        AccessibilityEvent.TYPE_VIEW_FOCUSED
                    )
                }
                return
            }
            sizeToggleButton.post {
                sizeToggleButton.sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_FOCUSED)
            }
        }

        /** Cancel the menu animation. */
        private fun cancelAnimation() {
            menuAnimatorSet?.cancel()
        }

        /** Returns the option container under (x, y), expressed in rootView coordinates. */
        private fun findHoveredOption(x: Float, y: Float): View? {
            for ((optionContainer, _) in hoverOptions) {
                if (!optionContainer.isVisible || !optionContainer.isEnabled) continue
                optionContainer.getDrawingRect(optionHitRect)
                rootView.offsetDescendantRectToMyCoords(optionContainer, optionHitRect)
                if (optionHitRect.contains(x.toInt(), y.toInt())) return optionContainer
            }
            return null
        }

        /**
         * Applies the hover highlight to exactly one mode. Selection is the single source of
         * truth here (instead of the framework's state_hovered): a HOVER_EXIT that is dropped by
         * the view host, or a pointer moving back to the caption button while this menu stays
         * open, can no longer leave a mode highlighted forever.
         */
        private fun updateHoveredOption(event: MotionEvent) {
            val option =
                when (event.action) {
                    ACTION_HOVER_ENTER, ACTION_HOVER_MOVE -> findHoveredOption(event.x, event.y)
                    ACTION_HOVER_EXIT -> null
                    else -> return
                }

            // Clear everything first, including any stale framework-managed hover state.
            menuButtons.forEach { button ->
                button.isHovered = false
                button.isSelected = false
            }
            hoverOptions.firstOrNull { it.first == option }?.second?.forEach { button ->
                button.isSelected = true
            }

            if (option == snapContainer) {
                snapButtonsLayout.getDrawingRect(hoverTempRect)
                rootView.offsetDescendantRectToMyCoords(snapButtonsLayout, hoverTempRect)
                updateSplitSnapSelection(
                    if (event.x < hoverTempRect.centerX()) SnapToHalfSelection.LEFT
                    else SnapToHalfSelection.RIGHT
                )
            } else {
                // Leaving the split option (or leaving the menu entirely) must always clear it.
                updateSplitSnapSelection(SnapToHalfSelection.NONE)
            }
        }

        /** Clears every highlight, e.g. when the menu is (re)bound. */
        private fun resetOptionHighlight() {
            menuButtons.forEach { button ->
                button.isHovered = false
                button.isSelected = false
            }
            snapSelection = null
            updateSplitSnapSelection(SnapToHalfSelection.NONE)
        }

        /** Update the view state to a new snap to half selection. */
        private fun updateSplitSnapSelection(selection: SnapToHalfSelection) {
            // Hover moves are frequent; re-applying the drawables on every event causes flicker
            // and keeps re-inflating the shared background resource.
            if (snapSelection == selection) return
            snapSelection = selection
            when (selection) {
                SnapToHalfSelection.NONE -> deactivateSnapOptions()
                SnapToHalfSelection.LEFT -> activateSnapOption(activateLeft = true)
                SnapToHalfSelection.RIGHT -> activateSnapOption(activateLeft = false)
            }
        }

        private fun calculateMenuStyle(taskInfo: RunningTaskInfo): MenuStyle {
            // The menu must follow the app's title bar, not the system night mode and not a fixed
            // palette. getColorScheme(taskInfo) resolves getAppTheme(taskInfo), which is exactly
            // the value AppHeaderViewHolder.getHeaderBackground()/FullscreenHeaderViewHolder use:
            // a dark title bar -> darkColors, a light title bar -> lightColors.
            // Every colour below (menu background, labels, icon layers, snap strokes) is derived
            // from this one scheme, so foreground and background can never clash.
            val colorScheme = decorThemeUtil.getColorScheme(taskInfo)
            val menuBackgroundColor = colorScheme.surfaceContainerLow.toArgb()
            return MenuStyle(
                backgroundColor = menuBackgroundColor,
                textColor = colorScheme.onSurface.toArgb(),
                maximizeOption =
                    MenuStyle.MaximizeOption(
                        drawable =
                            createMaximizeOrImmersiveDrawable(
                                menuBackgroundColor,
                                colorScheme,
                                fillPadding =
                                    when (sizeToggleDirection) {
                                        SizeToggleDirection.MAXIMIZE -> maximizeFillPaddingRect
                                        SizeToggleDirection.RESTORE ->
                                            maximizeRestoreFillPaddingRect
                                    },
                                // 最大化/恢复的最内层换成代码绘制的显示器图标。
                                iconDirection = sizeToggleDirection,
                            )
                    ),
                immersiveOption =
                    MenuStyle.ImmersiveOption(
                        drawable =
                            createMaximizeOrImmersiveDrawable(
                                menuBackgroundColor,
                                colorScheme,
                                fillPadding = immersiveFillPaddingRect,
                            )
                    ),
                fullscreenOption =
                    MenuStyle.FullscreenOption(
                        drawable =
                            createFullscreenDrawable(
                                menuBackgroundColor,
                                colorScheme,
                                platePadding = maximizeFillPaddingDefault,
                            )
                    ),
                snapOptions =
                    MenuStyle.SnapOptions(
                        inactiveSnapSideColor = colorScheme.outlineVariant.toArgb(),
                        semiActiveSnapSideColor =
                            colorScheme.primary.toArgb().withAlpha(OPACITY_40),
                        activeSnapSideColor = colorScheme.primary.toArgb(),
                        inactiveStrokeColor =
                            colorScheme.outlineVariant.toArgb().withAlpha(OPACITY_60),
                        activeStrokeColor = colorScheme.primary.toArgb(),
                        inactiveBackgroundColor = menuBackgroundColor,
                        activeBackgroundColor = colorScheme.primary.toArgb().withAlpha(OPACITY_12),
                    ),
                // fde start MAGIC WINDOW -> parallel world
                parallelWorldOption =
                    MenuStyle.ParallelWorldOption(
                        drawable = createParallelWorldOptionDrawable(colorScheme),
                    ),
                // fde end
            )
        }

        // fde start MAGIC WINDOW -> parallel world
        /**
         * 平行视界开关的样式：按钮本身就是 ic_embedded 那台"双面板"图标，铺满整个按钮、不留
         * 外边距，外面也不再画外框和背景。配色参考全屏按钮、随主题变化：
         * 外框描边 = outlineVariant@60% / primary，双面板 = outlineVariant / primary，
         * 标题栏与分隔线 = 菜单底色（即全屏图标的颜色）。
         *
         * 外框填充取比菜单底色深一档的 surfaceContainerHighest（激活态仍是 primary@12%）：
         * 全屏按钮用的 surfaceContainerLow 和菜单背景是同一个颜色，直接照搬的话外框那一圈
         * 看起来就是空的、图标显得没铺满。
         */
        private fun createParallelWorldOptionDrawable(colorScheme: ColorScheme): StateListDrawable {
            val primary = colorScheme.primary.toArgb()
            val outlineVariant = colorScheme.outlineVariant.toArgb()
            val menuBackgroundColor = colorScheme.surfaceContainerLow.toArgb()
            val activeIcon =
                createParallelWorldIconDrawable(
                    frameColor = primary,
                    backgroundColor = primary.withAlpha(OPACITY_12),
                    plateColor = primary,
                    detailColor = menuBackgroundColor,
                )
            val inactiveIcon =
                createParallelWorldIconDrawable(
                    frameColor = outlineVariant.withAlpha(OPACITY_60),
                    // 比菜单底色深一档，保证外框是"填满的"而不是和背景融成一片。
                    backgroundColor = colorScheme.surfaceContainerHighest.toArgb(),
                    plateColor = outlineVariant,
                    detailColor = menuBackgroundColor,
                )
            return StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), activeIcon)
                addState(intArrayOf(android.R.attr.state_focused), activeIcon)
                addState(intArrayOf(android.R.attr.state_selected), activeIcon)
                addState(intArrayOf(android.R.attr.state_hovered), activeIcon)
                addState(StateSet.WILD_CARD, inactiveIcon)
            }
        }

        /**
         * 平行视界图标，形状完全按 ic_embedded.xml 用代码绘制（不引用该资源）：
         * 外部圆角边框 + 两块内部面板（中间略微重叠，接缝处留下矢量图里的小缺口）
         * + 两条顶部标题栏 + 中间分隔线。
         *
         * 矢量图 1024 视口里画面本体是 x[176,848] × y[296,744]，这里整体映射到按钮区域，
         * 所以图标铺满按钮；各处的圆角半径也按矢量图的比例换算，按钮宽高比不同时会等比拉伸。
         *
         * 配色参考全屏按钮、随主题变化：外框填充 = 背景色，外框描边 = 外框色，
         * 内部面板 = 底板色，标题栏 / 分隔线 = 全屏图标色（菜单底色，叠在底板上才看得见）。
         *
         * @param frameColor 外框描边色，对应全屏按钮的外框色。
         * @param backgroundColor 外框填充色，对应全屏按钮的背景色。
         * @param plateColor 内部面板颜色，对应全屏按钮的内层底板色。
         * @param detailColor 标题栏与分隔线颜色，对应全屏按钮的图标色。
         */
        private fun createParallelWorldIconDrawable(
            @ColorInt frameColor: Int,
            @ColorInt backgroundColor: Int,
            @ColorInt plateColor: Int,
            @ColorInt detailColor: Int,
        ): Drawable =
            object : Drawable() {
                private val bodyFillPaint =
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = backgroundColor
                        style = Paint.Style.FILL
                    }
                private val bodyStrokePaint =
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = frameColor
                        style = Paint.Style.STROKE
                        strokeWidth = outlineStroke * 2f
                        strokeJoin = Paint.Join.ROUND
                    }
                private val platePaint =
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = plateColor
                        style = Paint.Style.FILL
                    }
                private val detailPaint =
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = detailColor
                        style = Paint.Style.FILL
                    }
                private val iconPath = Path()

                override fun draw(canvas: Canvas) {
                    val b = bounds
                    if (b.isEmpty) return
                    val width = b.width().toFloat()
                    val height = b.height().toFloat()
                    // ic_embedded.xml 画面本体：x[176,848]（宽 672）、y[296,744]（高 448）。
                    fun x(v: Float) = b.left + (v - 176f) / 672f * width
                    fun y(v: Float) = b.top + (v - 296f) / 448f * height

                    fun fillRoundedRect(
                        paint: Paint,
                        l: Float,
                        t: Float,
                        r: Float,
                        bo: Float,
                        rx: Float,
                        ry: Float,
                    ) {
                        iconPath.reset()
                        iconPath.addRoundRect(RectF(l, t, r, bo), rx, ry, Path.Direction.CW)
                        canvas.drawPath(iconPath, paint)
                    }

                    fun fillTopRoundedRect(
                        paint: Paint,
                        l: Float,
                        t: Float,
                        r: Float,
                        bo: Float,
                        rx: Float,
                        ry: Float,
                    ) {
                        iconPath.reset()
                        iconPath.addRoundRect(
                            RectF(l, t, r, bo),
                            floatArrayOf(rx, ry, rx, ry, 0f, 0f, 0f, 0f),
                            Path.Direction.CW,
                        )
                        canvas.drawPath(iconPath, paint)
                    }

                    // 外部圆角边框（矢量图半径 48）：填充 + 描边。
                    val frameRx = 48f / 672f * width
                    val frameRy = 48f / 448f * height
                    fillRoundedRect(bodyFillPaint, x(176f), y(296f), x(848f), y(744f), frameRx, frameRy)
                    fillRoundedRect(bodyStrokePaint, x(176f), y(296f), x(848f), y(744f), frameRx, frameRy)

                    // 内部双面板（矢量图半径 20）：两块在中间重叠，接缝处留下矢量图里的小缺口。
                    val panelRx = 20f / 672f * width
                    val panelRy = 20f / 448f * height

                    fillRoundedRect(
                        platePaint,
                        x(244f), y(380f),
                        x(500f), y(656f),
                        panelRx, panelRy
                    )
                    fillRoundedRect(
                        platePaint,
                        x(508f), y(380f),
                        x(780f), y(656f),
                        panelRx, panelRy
                    )

                    // 双面板顶部标题栏：左右同步缩进，只有上面两个角是圆角。
                    fillTopRoundedRect(
                        detailPaint,
                        x(244f), y(380f),
                        x(500f), y(416f),
                        panelRx, panelRy
                    )
                    fillTopRoundedRect(
                        detailPaint,
                        x(508f), y(380f),
                        x(780f), y(416f),
                        panelRx, panelRy
                    )

                    // 中间分隔线：保持原来的中心位置不变。
                    val dividerHalfWidth = width * 0.007f
                    val centerX = x(504f)

                    iconPath.reset()
                    iconPath.addRect(
                        centerX - dividerHalfWidth,
                        y(470f),
                        centerX + dividerHalfWidth,
                        y(562f),
                        Path.Direction.CW,
                    )
                    canvas.drawPath(iconPath, detailPaint)
                }

                override fun setAlpha(alpha: Int) {
                    bodyFillPaint.alpha = alpha
                    bodyStrokePaint.alpha = alpha
                    platePaint.alpha = alpha
                    detailPaint.alpha = alpha
                    invalidateSelf()
                }

                override fun setColorFilter(colorFilter: ColorFilter?) {
                    bodyFillPaint.colorFilter = colorFilter
                    bodyStrokePaint.colorFilter = colorFilter
                    platePaint.colorFilter = colorFilter
                    detailPaint.colorFilter = colorFilter
                    invalidateSelf()
                }

                override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
            }
        // fde end

        /** Measure width of the root view of this menu. */
        fun measureWidth(): Int {
            rootView.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
            return rootView.measuredWidth
        }

        /** Measure height of the root view of this menu. */
        fun measureHeight(): Int {
            return rootView.measureHeight()
        }

        private fun View.measureHeight(): Int {
            measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
            return measuredHeight
        }

        private fun deactivateSnapOptions() {
            // TODO(b/346440693): the background/colorStateList set on these buttons is overridden
            //  to a static resource & color on manually tracked hover events, which defeats the
            //  point of state lists and selector states. Look into whether changing that is
            //  possible, similar to the maximize option. Also to include support for the
            //  semi-active state (when the "other" snap option is selected).
            val snapSideColorList =
                ColorStateList(
                    arrayOf(
                        intArrayOf(android.R.attr.state_pressed),
                        intArrayOf(android.R.attr.state_focused),
                        intArrayOf(android.R.attr.state_selected),
                        intArrayOf(),
                    ),
                    intArrayOf(
                        style.snapOptions.activeSnapSideColor,
                        style.snapOptions.activeSnapSideColor,
                        style.snapOptions.activeSnapSideColor,
                        style.snapOptions.inactiveSnapSideColor,
                    ),
                )
            snapLeftButton.background?.setTintList(snapSideColorList)
            snapRightButton.background?.setTintList(snapSideColorList)
            with(snapButtonsLayout) {
                setBackgroundResource(R.drawable.desktop_mode_layout_menu_layout_background)
                // setBackgroundResource hands out a drawable sharing the cached ConstantState;
                // mutate before changing colours so other views/resources are not affected.
                (background.mutate() as GradientDrawable).apply {
                    setColor(style.snapOptions.inactiveBackgroundColor)
                    setStroke(outlineStroke, style.snapOptions.inactiveStrokeColor)
                }
            }
        }

        private fun activateSnapOption(activateLeft: Boolean) {
            // Regardless of which side is active, the background of the snap options layout (that
            // includes both sides) is considered "active".
            with(snapButtonsLayout) {
                setBackgroundResource(
                    R.drawable.desktop_mode_layout_menu_layout_background_on_hover
                )
                (background.mutate() as GradientDrawable).apply {
                    setColor(style.snapOptions.activeBackgroundColor)
                    setStroke(outlineStroke, style.snapOptions.activeStrokeColor)
                }
            }
            if (activateLeft) {
                // Highlight snap left button, partially highlight the other side.
                snapLeftButton.background.setTint(style.snapOptions.activeSnapSideColor)
                snapRightButton.background.setTint(style.snapOptions.semiActiveSnapSideColor)
            } else {
                // Highlight snap right button, partially highlight the other side.
                snapRightButton.background.setTint(style.snapOptions.activeSnapSideColor)
                snapLeftButton.background.setTint(style.snapOptions.semiActiveSnapSideColor)
            }
        }

        /**
         * 最大化/恢复/沉浸按钮的完整样式（状态列表）。
         *
         * @param iconDirection 不为空时（最大化/恢复）按钮本身就是 ic_maximize /
         *   ic_free_window 那台显示器：铺满整个按钮、不留外边距，外面也不再画外框和背景，
         *   但配色沿用全屏按钮那一套主题色（外框 / 背景 / 底板三层，随主题变化）；
         *   为空时（沉浸按钮）沿用原来的边框 + 背景 + 圆角矩形填充样式。
         */
        private fun createMaximizeOrImmersiveDrawable(
            @ColorInt menuBackgroundColor: Int,
            colorScheme: ColorScheme,
            fillPadding: Rect,
            iconDirection: SizeToggleDirection? = null,
        ): StateListDrawable {
            if (iconDirection != null) {
                val isRestore = iconDirection == SizeToggleDirection.RESTORE
                val primary = colorScheme.primary.toArgb()
                val outlineVariant = colorScheme.outlineVariant.toArgb()
                // 和 createFullscreenDrawable 用同一组颜色值：
                // 外框 = outlineVariant@60% / primary，背景 = surfaceContainerLow / primary@12%，
                // 底板 = outlineVariant / primary。
                val activeIcon =
                    createWindowIconDrawable(
                        isRestore = isRestore,
                        frameColor = primary,
                        backgroundColor = primary.withAlpha(OPACITY_12),
                        plateColor = primary,
                    )
                val inactiveIcon =
                    createWindowIconDrawable(
                        isRestore = isRestore,
                        frameColor = outlineVariant.withAlpha(OPACITY_60),
                        backgroundColor = colorScheme.surfaceContainerLow.toArgb(),
                        plateColor = outlineVariant,
                    )
                return StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_pressed), activeIcon)
                    addState(intArrayOf(android.R.attr.state_focused), activeIcon)
                    addState(intArrayOf(android.R.attr.state_selected), activeIcon)
                    addState(intArrayOf(android.R.attr.state_hovered), activeIcon)
                    addState(StateSet.WILD_CARD, inactiveIcon)
                }
            }
            val activeStrokeAndFill = colorScheme.primary.toArgb()
            val activeBackground = colorScheme.primary.toArgb().withAlpha(OPACITY_12)
            val activeDrawable =
                createMaximizeOrImmersiveButtonDrawable(
                    strokeColor = activeStrokeAndFill,
                    fillColor = activeStrokeAndFill,
                    backgroundColor = activeBackground,
                    // Add a mask with the menu background's color because the active background
                    // color is
                    // semi transparent, otherwise the transparency will reveal the stroke/fill
                    // color
                    // behind it.
                    backgroundMask = menuBackgroundColor,
                    fillPadding = fillPadding,
                )
            return StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), activeDrawable)
                addState(intArrayOf(android.R.attr.state_focused), activeDrawable)
                addState(intArrayOf(android.R.attr.state_selected), activeDrawable)
                addState(intArrayOf(android.R.attr.state_hovered), activeDrawable)
                // Inactive drawable.
                addState(
                    StateSet.WILD_CARD,
                    createMaximizeOrImmersiveButtonDrawable(
                        strokeColor = colorScheme.outlineVariant.toArgb().withAlpha(OPACITY_60),
                        fillColor = colorScheme.outlineVariant.toArgb(),
                        backgroundColor = colorScheme.surfaceContainerLow.toArgb(),
                        backgroundMask = null, // not needed because the bg color is fully opaque
                        fillPadding = fillPadding,
                    ),
                )
            }
        }

        /**
         * 全屏按钮的完整样式。
         *
         * 分层结构与 desktop_mode_layout_menu_fullscreen_button_background.xml 保持一致：
         * 外框 -> 背景 -> 内层底板 -> 全屏图标；但每一层的颜色都换成最大化/沉浸按钮使用的那套
         * 主题色（来自 [DecorThemeUtil.getColorScheme]），因此会跟随深/浅色主题与应用主题变化。
         */
        private fun createFullscreenDrawable(
            @ColorInt menuBackgroundColor: Int,
            colorScheme: ColorScheme,
            platePadding: Int,
        ): StateListDrawable {
            val activeColor = colorScheme.primary.toArgb()
            val activeDrawable =
                createFullscreenButtonDrawable(
                    frameColor = activeColor,
                    backgroundColor = activeColor.withAlpha(OPACITY_12),
                    plateColor = activeColor,
                    iconColor = menuBackgroundColor,
                    // 激活态背景是半透明的，加一层菜单底色的遮罩，避免透出下面的外框颜色。
                    backgroundMask = menuBackgroundColor,
                    platePadding = platePadding,
                )
            return StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), activeDrawable)
                addState(intArrayOf(android.R.attr.state_focused), activeDrawable)
                addState(intArrayOf(android.R.attr.state_selected), activeDrawable)
                addState(intArrayOf(android.R.attr.state_hovered), activeDrawable)
                // Inactive drawable.
                addState(
                    StateSet.WILD_CARD,
                    createFullscreenButtonDrawable(
                        frameColor =
                            colorScheme.outlineVariant
                                .toArgb()
                                .withAlpha(OPACITY_60),
                        backgroundColor = colorScheme.surfaceContainerLow.toArgb(),
                        plateColor = colorScheme.outlineVariant.toArgb(),
                        iconColor = menuBackgroundColor,
                        backgroundMask = null,
                        platePadding = platePadding,
                    ),
                )
            }
        }

        /**
         * [createFullscreenDrawable] 的单层实现，自下而上依次是：外框、遮罩（可选）、背景、
         * 内层底板、全屏图标，层级与内缩和
         * desktop_mode_layout_menu_fullscreen_button_background.xml 一一对应
         * （外框铺满，背景内缩 [fullscreenFramePadding]，底板内缩 [platePadding]，
         * 图标内缩 [fullscreenIconPadding]）。
         */
        private fun createFullscreenButtonDrawable(
            @ColorInt frameColor: Int,
            @ColorInt backgroundColor: Int,
            @ColorInt plateColor: Int,
            @ColorInt iconColor: Int,
            @ColorInt backgroundMask: Int?,
            platePadding: Int,
        ): LayerDrawable {
            val layers = mutableListOf<Drawable>()
            val insets = mutableListOf<Int>()
            fun addLayer(drawable: Drawable, inset: Int) {
                layers.add(drawable)
                insets.add(inset)
            }

            // fullscreen_outsize：外框铺满整个按钮。
            addLayer(createFullscreenRoundRect(frameColor), 0)
            // 激活态半透明背景的遮罩。
            backgroundMask?.let {
                addLayer(createFullscreenRoundRect(it), fullscreenFramePadding)
            }
            // fullscreen_second：背景。
            addLayer(createFullscreenRoundRect(backgroundColor), fullscreenFramePadding)
            // fullscreen_inner_bg：内层底板。
            addLayer(createFullscreenRoundRect(plateColor), platePadding)
            // fullscreen_inner_icon：全屏图标。
            addLayer(createFullscreenIconDrawable(iconColor), fullscreenIconPadding)

            return LayerDrawable(layers.toTypedArray()).apply {
                insets.forEachIndexed { index, inset ->
                    if (inset > 0) setLayerInset(index, inset)
                }
            }
        }

        private fun createFullscreenRoundRect(@ColorInt color: Int): ShapeDrawable =
            ShapeDrawable().apply {
                shape = RoundRectShape(FloatArray(8) { outlineRadius.toFloat() }, null, null)
                paint.color = color
                paint.style = Paint.Style.FILL
            }

        /**
         * 全屏图标（四角括号），对应 XML 里的 fullscreen_inner_icon。
         *
         * 直接按 [Drawable.getBounds] 绘制，描边粗细固定为 2dp，不会被按钮的宽高比拉伸。
         * 颜色由调用方按主题传入，这里用菜单底色，使其在 primary / outlineVariant 的内层
         * 底板上都能看清（作用等同于 XML 里的白色图标）。
         */
        private fun createFullscreenIconDrawable(@ColorInt iconColor: Int): Drawable =
            object : Drawable() {
                private val iconPaint =
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = iconColor
                        style = Paint.Style.STROKE
                        strokeCap = Paint.Cap.BUTT
                        strokeJoin = Paint.Join.MITER
                        // 与系统全屏图标一致的描边粗细。
                        strokeWidth = outlineStroke * 2f
                    }
                private val iconPath = Path()

                override fun draw(canvas: Canvas) {
                    val b = bounds
                    if (b.isEmpty) return
                    // 描边以路径为中心，向内收半个描边宽度，避免边缘被裁掉。
                    val halfStroke = iconPaint.strokeWidth / 2f
                    val left = b.left + halfStroke
                    val top = b.top + halfStroke
                    val right = b.right - halfStroke
                    val bottom = b.bottom - halfStroke
                    // 角标长度：横向约占 13%、纵向约占 27%，与 ic_fullscreen 观感一致。
                    val legX = (right - left) * 0.13f
                    val legY = (bottom - top) * 0.27f

                    iconPath.reset()
                    // 左上
                    iconPath.moveTo(left, top + legY)
                    iconPath.lineTo(left, top)
                    iconPath.lineTo(left + legX, top)
                    // 右上
                    iconPath.moveTo(right - legX, top)
                    iconPath.lineTo(right, top)
                    iconPath.lineTo(right, top + legY)
                    // 右下
                    iconPath.moveTo(right, bottom - legY)
                    iconPath.lineTo(right, bottom)
                    iconPath.lineTo(right - legX, bottom)
                    // 左下
                    iconPath.moveTo(left + legX, bottom)
                    iconPath.lineTo(left, bottom)
                    iconPath.lineTo(left, bottom - legY)

                    canvas.drawPath(iconPath, iconPaint)
                }

                override fun setAlpha(alpha: Int) {
                    iconPaint.alpha = alpha
                    invalidateSelf()
                }

                override fun setColorFilter(colorFilter: ColorFilter?) {
                    iconPaint.colorFilter = colorFilter
                    invalidateSelf()
                }

                override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
            }

        /**
         * 最大化/恢复按钮的显示器图标。形状完全照 ic_maximize.xml / ic_free_window.xml 用代码
         * 绘制（不引用那两个资源），写法同 [createParallelWorldIconDrawable]。
         *
         * 两张矢量图里显示器本体都在 x[176,848] × y[296,744]（宽 672、高 448），这里把这块
         * 区域整体映射到按钮区域，因此图标铺满按钮；外框、屏幕、底部支撑块各处的圆角半径也按
         * 矢量图的比例换算。
         *
         * 配色参考全屏按钮、随主题变化，取值与全屏按钮逐层一致：显示器本体填充 = 背景色，
         * 本体描边 = 外框色，屏幕 / 底座 = 底板色（见 [createFullscreenDrawable]）。
         *
         * @param isRestore true 时对应 ic_free_window.xml：屏幕区域明显更小
         *   （x[322,702] × y[376,616]，半径 12）；false 时对应 ic_maximize.xml：屏幕几乎
         *   铺满显示器（x[208,816] × y[324,676]，半径 36）。
         * @param frameColor 显示器本体描边色，对应全屏按钮的外框色。
         * @param backgroundColor 显示器本体填充色，对应全屏按钮的背景色。
         * @param plateColor 屏幕与底座颜色，对应全屏按钮的内层底板色。
         */
        private fun createWindowIconDrawable(
            isRestore: Boolean,
            @ColorInt frameColor: Int,
            @ColorInt backgroundColor: Int,
            @ColorInt plateColor: Int,
        ): Drawable =
            object : Drawable() {
                private val bodyFillPaint =
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = backgroundColor
                        style = Paint.Style.FILL
                    }
                private val bodyStrokePaint =
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = frameColor
                        style = Paint.Style.STROKE
                        strokeWidth = outlineStroke * 2f
                        strokeJoin = Paint.Join.ROUND
                    }
                private val platePaint =
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = plateColor
                        style = Paint.Style.FILL
                    }
                private val iconPath = Path()

                override fun draw(canvas: Canvas) {
                    val b = bounds
                    if (b.isEmpty) return
                    val width = b.width().toFloat()
                    val height = b.height().toFloat()
                    // ic_maximize.xml / ic_free_window.xml 画面本体：x[176,848]（宽 672）、
                    // y[296,744]（高 448），整体映射到按钮区域。
                    fun x(v: Float) = b.left + (v - 176f) / 672f * width
                    fun y(v: Float) = b.top + (v - 296f) / 448f * height

                    fun fillRoundedRect(
                        paint: Paint,
                        l: Float,
                        t: Float,
                        r: Float,
                        bo: Float,
                        rx: Float,
                        ry: Float,
                    ) {
                        iconPath.reset()
                        iconPath.addRoundRect(RectF(l, t, r, bo), rx, ry, Path.Direction.CW)
                        canvas.drawPath(iconPath, paint)
                    }

                    // 显示器外框（矢量图半径 48）：填充 + 描边。描边以按钮边缘为中心，
                    // 外缘会被裁掉一半。
                    val bodyRx = 48f / 672f * width
                    val bodyRy = 48f / 448f * height
                    fillRoundedRect(bodyFillPaint, x(176f), y(296f), x(848f), y(744f), bodyRx, bodyRy)
                    fillRoundedRect(bodyStrokePaint, x(176f), y(296f), x(848f), y(744f), bodyRx, bodyRy)

                    // 屏幕区域：恢复态对应 ic_free_window.xml（x[322,702] × y[376,616]，
                    // 半径 12，明显更小），最大化对应 ic_maximize.xml（x[208,816] × y[324,676]，
                    // 半径 36，几乎铺满显示器）。
                    val screenLeft = x(if (isRestore) 322f else 208f)
                    val screenRight = x(if (isRestore) 702f else 816f)
                    val screenTop = y(if (isRestore) 376f else 324f)
                    val screenBottom = y(if (isRestore) 616f else 676f)
                    val screenRadiusX = (if (isRestore) 12f else 36f) / 672f * width
                    val screenRadiusY = (if (isRestore) 12f else 36f) / 448f * height
                    fillRoundedRect(
                        platePaint,
                        screenLeft,
                        screenTop,
                        screenRight,
                        screenBottom,
                        screenRadiusX,
                        screenRadiusY,
                    )

                    // 底部支撑块（两个状态相同）：x[404,620] × y[672,736]，半径 20。
                    val standRx = 20f / 672f * width
                    val standRy = 20f / 448f * height
                    fillRoundedRect(
                        platePaint,
                        x(404f), y(672f),
                        x(620f), y(736f),
                        standRx,
                        standRy,
                    )
                }

                override fun setAlpha(alpha: Int) {
                    bodyFillPaint.alpha = alpha
                    bodyStrokePaint.alpha = alpha
                    platePaint.alpha = alpha
                    invalidateSelf()
                }

                override fun setColorFilter(colorFilter: ColorFilter?) {
                    bodyFillPaint.colorFilter = colorFilter
                    bodyStrokePaint.colorFilter = colorFilter
                    platePaint.colorFilter = colorFilter
                    invalidateSelf()
                }

                override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
            }

        private fun createMaximizeOrImmersiveButtonDrawable(
            @ColorInt strokeColor: Int,
            @ColorInt fillColor: Int,
            @ColorInt backgroundColor: Int,
            @ColorInt backgroundMask: Int?,
            fillPadding: Rect,
        ): LayerDrawable {
            val layers = mutableListOf<Drawable>()
            // First (bottom) layer, effectively the button's border ring once its inner shape is
            // covered by the next layers.
            layers.add(
                ShapeDrawable().apply {
                    shape =
                        RoundRectShape(
                            FloatArray(8) { outlineRadius.toFloat() },
                            null /* inset */,
                            null, /* innerRadii */
                        )
                    paint.color = strokeColor
                    paint.style = Paint.Style.FILL
                }
            )
            // Second layer, a mask for the next (background) layer if needed because of
            // transparency.
            backgroundMask?.let { color ->
                layers.add(
                    ShapeDrawable().apply {
                        shape =
                            RoundRectShape(
                                FloatArray(8) { outlineRadius.toFloat() },
                                null /* inset */,
                                null, /* innerRadii */
                            )
                        paint.color = color
                        paint.style = Paint.Style.FILL
                    }
                )
            }
            // Third layer, the "background" padding between the border and the fill.
            layers.add(
                ShapeDrawable().apply {
                    shape =
                        RoundRectShape(
                            FloatArray(8) { outlineRadius.toFloat() },
                            null /* inset */,
                            null, /* innerRadii */
                        )
                    paint.color = backgroundColor
                    paint.style = Paint.Style.FILL
                }
            )
            // Final layer, the inner most rounded-rect "fill".
            layers.add(
                ShapeDrawable().apply {
                    shape =
                        RoundRectShape(
                            FloatArray(8) { fillRadius.toFloat() },
                            null /* inset */,
                            null, /* innerRadii */
                        )
                    paint.color = fillColor
                    paint.style = Paint.Style.FILL
                }
            )

            return LayerDrawable(layers.toTypedArray()).apply {
                when (numberOfLayers) {
                    3 -> {
                        setLayerInset(1, outlineStroke)
                        setLayerInset(
                            2,
                            fillPadding.left,
                            fillPadding.top,
                            fillPadding.right,
                            fillPadding.bottom,
                        )
                    }
                    4 -> {
                        setLayerInset(intArrayOf(1, 2), outlineStroke)
                        setLayerInset(
                            3,
                            fillPadding.left,
                            fillPadding.top,
                            fillPadding.right,
                            fillPadding.bottom,
                        )
                    }
                    else -> error("Unexpected number of layers: $numberOfLayers")
                }
            }
        }

        private fun LayerDrawable.setLayerInset(index: IntArray, inset: Int) {
            for (i in index) {
                setLayerInset(i, inset, inset, inset, inset)
            }
        }

        private fun LayerDrawable.setLayerInset(index: Int, inset: Int) {
            setLayerInset(index, inset, inset, inset, inset)
        }

        private fun requireViewById(id: Int) = rootView.requireViewById<View>(id)

        private fun requireWindowingPillView() =
            checkNotNull(windowingPillView) {
                "windowingPillView should not be null with flag enabled"
            }

        /** The style to apply to the menu. */
        data class MenuStyle(
            @ColorInt val backgroundColor: Int,
            @ColorInt val textColor: Int,
            val maximizeOption: MaximizeOption,
            val immersiveOption: ImmersiveOption,
            val fullscreenOption: FullscreenOption,
            val snapOptions: SnapOptions,
            // fde start MAGIC WINDOW -> parallel world
            val parallelWorldOption: ParallelWorldOption,
            // fde end
        ) {
            data class MaximizeOption(val drawable: StateListDrawable)

            data class ImmersiveOption(val drawable: StateListDrawable)

            data class FullscreenOption(val drawable: StateListDrawable)

            // fde start MAGIC WINDOW -> parallel world
            data class ParallelWorldOption(val drawable: StateListDrawable)
            // fde end

            data class SnapOptions(
                @ColorInt val inactiveSnapSideColor: Int,
                @ColorInt val semiActiveSnapSideColor: Int,
                @ColorInt val activeSnapSideColor: Int,
                @ColorInt val inactiveStrokeColor: Int,
                @ColorInt val activeStrokeColor: Int,
                @ColorInt val inactiveBackgroundColor: Int,
                @ColorInt val activeBackgroundColor: Int,
            )
        }

        /** The possible selection states of the half-snap menu option. */
        enum class SnapToHalfSelection {
            NONE,
            LEFT,
            RIGHT,
        }

        /** The possible immersive configs for this menu instance. */
        sealed class ImmersiveConfig {
            data class Visible(val direction: ImmersiveToggleDirection) : ImmersiveConfig()

            data object Hidden : ImmersiveConfig()
        }

        /** The possible selection states of the size toggle button in the layout menu. */
        enum class SizeToggleDirection {
            MAXIMIZE,
            RESTORE,
        }

        /** The possible selection states of the immersive toggle button in the layout menu. */
        enum class ImmersiveToggleDirection {
            ENTER,
            EXIT,
        }
    }

    companion object {
        // Open menu animation constants
        private const val ALPHA_ANIMATION_DURATION_MS = 50L
        private const val MAX_DRAWABLE_ALPHA_VALUE = 255
        private const val STARTING_MENU_HEIGHT_SCALE = 0.8f
        private const val OPEN_MENU_HEIGHT_ANIMATION_DURATION_MS = 300L
        private const val CLOSE_MENU_HEIGHT_ANIMATION_DURATION_MS = 200L
        private const val ELEVATION_ANIMATION_DURATION_MS = 50L
        private const val CONTROLS_ALPHA_OPEN_MENU_ANIMATION_DELAY_MS = 33L
        private const val CONTAINER_ALPHA_CLOSE_MENU_ANIMATION_DELAY_MS = 33L
        private const val MENU_Z_TRANSLATION = 1f
        private const val DISABLED_OPTION_ALPHA = 0.4f
        // fde start MAGIC WINDOW -> parallel world
        private const val TAG = "ParallelWorld"
        /** Time to wait for the layout menu to close before showing the configure dialog. */
        private const val DIALOG_AFTER_MENU_DELAY_MS = 250L
        // fde end
    }
}

/** A factory interface to create a [LayoutMenu]. */
interface LayoutMenuFactory {
    fun create(
        syncQueue: SyncTransactionQueue,
        rootTdaOrganizer: RootTaskDisplayAreaOrganizer,
        displayController: DisplayController,
        windowDecorationActions: WindowDecorationActions,
        taskInfo: RunningTaskInfo,
        decorWindowContext: Context,
        positionSupplier: (Int, Int) -> Point,
        transactionSupplier: Supplier<Transaction>,
        desktopModeUiEventLogger: DesktopModeUiEventLogger,
        splitScreenController: SplitScreenController,
    ): LayoutMenu
}

/** A [LayoutMenuFactory] implementation that creates a [LayoutMenu]. */
object DefaultLayoutMenuFactory : LayoutMenuFactory {
    override fun create(
        syncQueue: SyncTransactionQueue,
        rootTdaOrganizer: RootTaskDisplayAreaOrganizer,
        displayController: DisplayController,
        windowDecorationActions: WindowDecorationActions,
        taskInfo: RunningTaskInfo,
        decorWindowContext: Context,
        positionSupplier: (Int, Int) -> Point,
        transactionSupplier: Supplier<Transaction>,
        desktopModeUiEventLogger: DesktopModeUiEventLogger,
        splitScreenController: SplitScreenController,
    ): LayoutMenu {
        return LayoutMenu(
            syncQueue,
            rootTdaOrganizer,
            displayController,
            windowDecorationActions,
            taskInfo,
            decorWindowContext,
            positionSupplier,
            transactionSupplier,
            desktopModeUiEventLogger,
            splitScreenController,
        )
    }
}
