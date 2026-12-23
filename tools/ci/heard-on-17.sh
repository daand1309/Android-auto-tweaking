#!/bin/bash
# Is the co-driver heard on Android 17 with no screen of its own in view? (RoadService; "Background audio hardening".) Run with an emulator up.
P=com.daand.drivemusic
say() { adb logcat -c; echo "== $1"; adb shell am broadcast --include-stopped-packages -n $P/.SoundProbe -a speak > /dev/null; sleep 3; adb logcat -d | grep -iE "SoundProbe *:|harden|SOUND:" | grep -v adbd | cut -c1-240; }
do_() { adb shell am broadcast --include-stopped-packages -n $P/.SoundProbe -a "$1" > /dev/null; sleep 4; }
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
echo "Android $(adb shell getprop ro.build.version.release) ($(adb shell getprop ro.build.version.sdk_full))"
adb shell cmd audio set-enable-hardening enable
adb shell input keyevent HOME; sleep 2
say "control: without notification access nothing keeps the app near the front, so Android has to refuse it"
adb shell dumpsys deviceidle whitelist +$P          # as on the owner's phone: battery unrestricted
adb shell cmd notification allow_listener $P/$P.DriveMonitorService; sleep 5
adb shell input keyevent HOME; sleep 2
say "in the background, no drive"
do_ drive; say "in the background, during a drive"
adb shell dumpsys activity services $P/.RoadService | grep -E "isForeground|startForegroundCount|types=" | head -4
do_ end; say "after the drive"
adb shell dumpsys audio | grep -i -A12 harden | grep -i -E "harden|$P" | tail -20
