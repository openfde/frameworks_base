/*
 * Copyright (C) 2026 Openfde Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 */

package com.android.server.display;

import android.os.Handler;
import android.os.IBinder;
import android.os.RemoteException;
import android.os.ServiceManager;
import android.util.Slog;
import android.view.Display;

import vendor.openfde.display.IOpenfdeDisplay;
import vendor.openfde.display.IOpenfdeDisplayCallback;

/**
 * OpenFDE: receives display mode requests from HWC through the
 * vendor.openfde.display AIDL service (event driven, no property polling) and
 * applies them as the user preferred mode of the default display.
 */
final class OpenfdeDisplayModeClient {
    private static final String TAG = "OpenfdeDisplayModeClient";
    private static final String SERVICE = IOpenfdeDisplay.DESCRIPTOR + "/default";
    private static final long RETRY_MS = 2000;

    /** Applies a requested mode; always invoked on the handler's thread. */
    interface ModeApplier {
        void apply(Display.Mode mode);
    }

    /** Applies a settled display topology; always invoked on the handler's thread. */
    interface TopologyApplier {
        // position: 1=left, 2=right, 3=top, 4=bottom
        void apply(int position);
    }

    private final Handler mHandler;
    private final ModeApplier mApplier;
    private final TopologyApplier mTopologyApplier;

    private final IOpenfdeDisplayCallback.Stub mCallback = new IOpenfdeDisplayCallback.Stub() {
        @Override
        public void onExternalDisplayEvent(int event) {
            // Handled by SystemUI.
        }

        @Override
        public void onDisplayModeRequest(int width, int height, float refreshRate) {
            if (width <= 0 || height <= 0 || refreshRate <= 0) {
                return;
            }
            Slog.i(TAG, "HWC requests display mode " + width + "x" + height + "@" + refreshRate);
            mHandler.post(() -> mApplier.apply(new Display.Mode(width, height, refreshRate)));
        }

        @Override
        public void onDisplayTopologyChanged(int position) {
            Slog.i(TAG, "HWC reports display topology position=" + position);
            mHandler.post(() -> mTopologyApplier.apply(position));
        }

        @Override
        public int getInterfaceVersion() {
            return IOpenfdeDisplayCallback.VERSION;
        }

        @Override
        public String getInterfaceHash() {
            return IOpenfdeDisplayCallback.HASH;
        }
    };

    OpenfdeDisplayModeClient(Handler handler, ModeApplier applier,
            TopologyApplier topologyApplier) {
        mHandler = handler;
        mApplier = applier;
        mTopologyApplier = topologyApplier;
    }

    void start() {
        new Thread(this::connect, TAG).start();
    }

    // Blocks in waitForDeclaredService, so it must not run on a service thread.
    private void connect() {
        while (true) {
            try {
                IBinder binder = ServiceManager.waitForDeclaredService(SERVICE);
                if (binder == null) {
                    Thread.sleep(RETRY_MS);
                    continue;
                }
                IOpenfdeDisplay service = IOpenfdeDisplay.Stub.asInterface(binder);
                service.registerCallback(mCallback);
                binder.linkToDeath(() -> {
                    Slog.w(TAG, "vendor.openfde.display died, reconnecting");
                    start();
                }, 0);
                Slog.i(TAG, "registered display mode callback");
                return;
            } catch (RemoteException e) {
                Slog.w(TAG, "register failed, retrying", e);
            } catch (InterruptedException e) {
                return;
            }
            try {
                Thread.sleep(RETRY_MS);
            } catch (InterruptedException e) {
                return;
            }
        }
    }
}
