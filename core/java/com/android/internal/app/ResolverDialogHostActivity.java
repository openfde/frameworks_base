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

package com.android.internal.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.view.Window;

/**
 * Transparent host {@link Activity} that presents the {@link ResolverDialog}.
 *
 * <p>{@code PackageManagerService} synthesizes this activity (in the {@code android} package and
 * {@code system:ui} process) as the default target for ambiguous intents — the same place where
 * {@code ResolverActivity} used to be launched. This host renders nothing of its own: in
 * {@link #onCreate(Bundle)} it opens the original intent in a {@link ResolverDialog} and finishes
 * as soon as the dialog is dismissed, so the task identity is released and the chosen target (or
 * the invoking app, on cancel) comes back to the foreground.
 *
 * <p>Note: the dialog cannot be shown synchronously from {@code onCreate} because a Dialog is a
 * child window of its hosting Activity and the activity's window token is not available until the
 * window has been attached (after {@code onCreate}). {@link ResolverDialog#show(Context, Intent)}
 * therefore defers the actual {@code show()} until the host window is attached (next frame).
 *
 * <p>Because the host is the activity that "owns" the launched-from identity, every Activity-only
 * resolver feature keeps working through it: {@code startActivityAsCaller} for launching the
 * selected target under the original caller's uid, {@code getReferrer}, {@code getLaunchedFromUid}
 * and voice-interaction routing are all provided by {@code ResolverDialog} via this host.
 */
public class ResolverDialogHostActivity extends Activity {

    private ResolverDialog mResolverDialog;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        // This host renders nothing of its own. Drop the default title bar: it would show the
        // synthesized activity's label (the action title, e.g. "打开") as a stray caption next
        // to the dialog. Must be requested before the window decor is created.
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        super.onCreate(savedInstanceState);

        // This host must not render anything itself: make its window fully transparent and
        // undimmed, so that only the ResolverDialog (which brings its own dim layer) is visible.
        hideHostWindow();

        final Intent intent = getIntent();
        mResolverDialog = ResolverDialog.show(this, intent);
        // Close the (invisible) host once the dialog is gone.
        mResolverDialog.setOnDismissListener(d -> finish());
    }

    private void hideHostWindow() {
        final Window window = getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setDimAmount(0f);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (mResolverDialog != null) {
            mResolverDialog.dismiss();
            mResolverDialog = null;
        }
    }
}
