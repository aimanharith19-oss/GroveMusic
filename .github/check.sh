#!/bin/bash
set -x
adb install -r GroveMedia.apk || exit 1
P=com.grove.music
for p in READ_MEDIA_VIDEO READ_MEDIA_AUDIO READ_MEDIA_IMAGES POST_NOTIFICATIONS; do adb shell pm grant $P android.permission.$p; done
adb push test43.mp4 /sdcard/Movies/test43.mp4
adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Movies/test43.mp4
adb logcat -c
shot() { adb shell screencap -p /sdcard/s.png; adb pull /sdcard/s.png "$1.png"; }
adb shell monkey -p $P -c android.intent.category.LAUNCHER 1; sleep 25; shot home
adb shell am start -n $P/org.videolan.vlc.gui.video.VideoPlayerActivity -a org.videolan.vlc.gui.video.PLAY_FROM_VIDEOGRID -d file:///sdcard/Movies/test43.mp4 --es item_title test; sleep 12; shot vlc1
adb shell input tap 540 1200; sleep 1; shot vlc2
adb shell am force-stop $P
adb shell am start -n $P/com.grove.music.VlcTest -d file:///sdcard/Movies/test43.mp4; sleep 14; shot grove
adb logcat -d | grep -E "AndroidRuntime|FATAL|VLC/|grove" | tail -80 > log.txt
true
