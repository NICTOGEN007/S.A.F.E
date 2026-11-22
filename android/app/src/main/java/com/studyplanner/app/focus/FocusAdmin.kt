package com.studyplanner.app.focus

import android.app.admin.DeviceAdminReceiver

/**
 * S.A.F.E's device-admin component. Made the device owner once, over USB
 * (`adb shell dpm set-device-owner com.studyplanner.app/.focus.FocusAdmin`), it lets [FocusEngine] block apps in a way
 * that can't be uninstalled or switched off from Settings. Only S.A.F.E can give it up ([FocusEngine.remove]).
 */
class FocusAdmin : DeviceAdminReceiver()
