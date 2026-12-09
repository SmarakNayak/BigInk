#!/usr/bin/env bash
# Restore the factory com.xrz.standby APK from /system/app/xSettings/xSettings.apk
# to fix the missing volume slider on Bigme HiBreak Pro.
#
# Why: Bigme's MtkSystemUI delegates showing the volume slider to
# content://com.xrz.LogoProvider (in com.xrz.standby). Newer com.xrz.standby
# updates (e.g. 1.15.6, pushed by com.android.settings 2.9.9) add
# android:permission="com.xrz.standby.permission.LOGO_PROVIDER" to LogoProvider,
# which stock MtkSystemUI.apk does not request, causing a silent Permission Denial.
#
# If com.android.settings keeps re-upgrading com.xrz.standby after a reboot,
# you can also revert its update via:
#   adb shell pm uninstall-system-updates com.android.settings

set -euo pipefail

TMP_APK="/data/local/tmp/StandbyApp_factory.apk"
SRC_XSETTINGS="/system/app/xSettings/xSettings.apk"

cleanup() {
    adb shell "rm -f '$TMP_APK'" >/dev/null 2>&1 || true
}
trap cleanup EXIT

echo "Current com.xrz.standby version:"
adb shell "dumpsys package com.xrz.standby | grep -E 'versionName|versionCode' | head -n 2" || true

echo "Extracting factory StandbyApp.apk from $SRC_XSETTINGS..."
adb shell "unzip -p '$SRC_XSETTINGS' assets/apk/StandbyApp.apk > '$TMP_APK' && test -s '$TMP_APK'"

echo "Reinstalling factory com.xrz.standby..."
adb shell "pm uninstall com.xrz.standby"
adb shell "pm install -g '$TMP_APK'"

echo "Restored com.xrz.standby version:"
adb shell "dumpsys package com.xrz.standby | grep -E 'versionName|versionCode' | head -n 2"
