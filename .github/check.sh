#!/bin/bash
set -x
adb install -r GroveMedia.apk || exit 1
P=com.grove.music
for p in READ_MEDIA_VIDEO READ_MEDIA_AUDIO READ_MEDIA_IMAGES POST_NOTIFICATIONS; do adb shell pm grant $P android.permission.$p; done
adb push test43.mp4 /sdcard/Movies/test43.mp4
adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Movies/test43.mp4
adb shell settings put secure immersive_mode_confirmations confirmed
adb logcat -c
shot() { adb shell screencap -p /sdcard/s.png; adb pull /sdcard/s.png "$1.png"; }
adb shell monkey -p $P -c android.intent.category.LAUNCHER 1; sleep 25; shot home
adb shell am start -n $P/com.grove.music.VideoActivity -a android.intent.action.VIEW -d file:///storage/emulated/0/Movies/test43.mp4 -t video/mp4; sleep 100; sleep 1; adb shell dumpsys window | grep -i 'not responding' && adb shell input keyevent 4; sleep 10; shot vlc1
adb shell wm size; adb shell input tap 300 900; sleep 1; shot vlc2; sleep 6; shot vlc3; adb shell input keyevent 3; sleep 4; shot pip
adb shell am force-stop $P
adb logcat -d > full.txt; grep -E "AndroidRuntime|FATAL|GroveVlc|VLC|grove" full.txt | grep -v medialibrary | tail -150 > log.txt
true
