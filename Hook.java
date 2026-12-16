package com.nuopi.gwmhook;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGattCallback;
import android.content.Context;
import de.robv.android.xposed.*;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public final class Hook implements IXposedHookLoadPackage {
    private static final String TARGET = "com.gwm.fusion";

    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam p) {
        if (p == null || !TARGET.equals(p.packageName) || !TARGET.equals(p.processName)) return;
        for (int extras = 0; extras <= 2; extras++) {
            Object[] signature = new Object[4 + extras];
            signature[0] = Context.class;
            signature[1] = boolean.class;
            signature[2] = BluetoothGattCallback.class;
            for (int i = 3; i < signature.length - 1; i++) signature[i] = int.class;
            signature[signature.length - 1] = new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (Boolean.TRUE.equals(param.args[1])) {
                        param.args[1] = Boolean.FALSE;
                        XposedBridge.log("GWM BLE: direct connection requested");
                    }
                }
            };
            try {
                XposedHelpers.findAndHookMethod(BluetoothDevice.class, "connectGatt", signature);
            } catch (Throwable error) {
                XposedBridge.log("GWM BLE: connectGatt/" + (3 + extras) + " unavailable: " + error);
            }
        }
    }
}
