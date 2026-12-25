#!/bin/bash
# opens every main page on a test phone and takes a picture of each
adb install -r GroveMedia.apk || exit 1
P=com.grove.music
for p in READ_MEDIA_VIDEO READ_MEDIA_AUDIO READ_MEDIA_IMAGES POST_NOTIFICATIONS; do adb shell pm grant $P android.permission.$p; done
adb push smp/Music/. /sdcard/Music/ >/dev/null; adb push smp/Movies/. /sdcard/Movies/ >/dev/null; adb push smp/Pictures/. /sdcard/Pictures/ >/dev/null; adb push test43.mp4 /sdcard/Movies/test43.mp4 >/dev/null
adb shell content call --uri content://media/ --method scan_volume --arg external_primary; sleep 8
adb shell settings put secure immersive_mode_confirmations confirmed
adb logcat -c; adb shell settings put global hide_error_dialogs 1
shot() { adb shell screencap -p /sdcard/s.png; adb pull /sdcard/s.png "$1.png" >/dev/null 2>&1; echo "shot $1"; }
dump0() { adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb pull /sdcard/u.xml u.xml >/dev/null 2>&1; }
# the test phone's own "isn't responding" box is put away first
dump() { dump0; for k in 1 2 3; do grep -q "responding" u.xml || break; X=$(python3 -c "
import re,xml.etree.ElementTree as E
for x in E.parse('u.xml').getroot().iter('node'):
    if x.get('text')=='Wait': a=list(map(int,re.findall(r'\\d+',x.get('bounds')))); print((a[0]+a[2])//2,(a[1]+a[3])//2); break"); adb shell input tap $X; sleep 4; dump0; done; }
# tap something by its words or description
t() { dump; X=$(python3 - "$1" "${2:-0}" <<'PY'
import sys,re,xml.etree.ElementTree as E
want,n=sys.argv[1],int(sys.argv[2])
try: r=E.parse('u.xml').getroot()
except Exception as e: sys.exit()
h=[x for x in r.iter('node') if want in (x.get('text'),x.get('content-desc'))] or [x for x in r.iter('node') if want.lower() in ((x.get('text') or '')+(x.get('content-desc') or '')).lower()]
if len(h)>n:
    a=list(map(int,re.findall(r'\d+',h[n].get('bounds')))); print((a[0]+a[2])//2,(a[1]+a[3])//2)
PY
); if [ -z "$X" ]; then echo "NOT FOUND: $1"; else adb shell input tap $X; fi; sleep ${3:-3}; }
back() { adb shell input keyevent 4; sleep 2; }
up() { adb shell input swipe 540 1700 540 600 250; sleep 2; }
start() { adb shell monkey -p $P -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep $1; }
tab() { adb shell am start -n $P/.MainActivity --es tab $1 >/dev/null 2>&1; sleep ${2:-4}; }
left() { adb shell input swipe 950 1300 150 1300 200; sleep 2; }; right() { adb shell input swipe 150 1300 950 1300 200; sleep 2; }
if [ -f .github/quick ]; then
start 25; adb root; sleep 6; adb wait-for-device; V=$P/com.grove.music.VideoActivity
# crossfade 4 s, then song changes by hand (slow, then quick after each other) and one by itself at the end of a song
F=/data/data/$P/shared_prefs/grove.xml
adb shell am force-stop $P; sleep 1; adb shell "grep -q '\"crossfade\"' $F || sed -i 's#</map>#<int name=\"crossfade\" value=\"4\" /></map>#' $F; grep crossfade $F"
start 12
# the video moving to and from the mini player, filmed
adb shell cmd media_session dispatch pause
V=$P/com.grove.music.VideoActivity
film() { adb shell screenrecord --time-limit $2 --size 540x1200 /sdcard/$1.mp4 & sleep 1.5; }
strip() { wait; adb pull /sdcard/$1.mp4 $1.mp4 >/dev/null; ffmpeg -loglevel error -y -i $1.mp4 -vf "fps=${2:-12},scale=150:-2,tile=16x6" -frames:v 1 $1.png; }
pip install -q websocket-client
yt() { echo "$2: $(python3 .github/yt.py $1 ${3:-wikipedia} 2>&1 | tail -1)"; }
echo 'var v=document.querySelector("video");JSON.stringify([v&&v.paused,v&&v.currentTime,document.visibilityState,window.__ev])' > where.js
site() { t "Add a website" 0 1; adb shell input text "$1"; sleep 1; adb shell input keyevent 66; sleep ${2:-20}; }
for k in 1 2 3 4 5 6; do adb shell ping -c1 -W3 en.wikipedia.org >/dev/null 2>&1 && break; sleep 8; done
tab home 3; shot 01-home; t Web 0 3; shot 02-web-empty; site en.wikipedia.org 25; t "Try again" 0 15; shot 03-first; adb forward tcp:9333 localabstract:webview_devtools_remote_$(adb shell pidof $P | tr -d '\r')
yt .github/fake.js start; sleep 4; yt where.js playing
t "All websites" 0 3; shot 04-list; site facebook 20; shot 05-second; yt where.js "first still plays"; t "All websites" 0 2; site reddit.com 20; shot 06-third; t "All websites" 0 3; shot 07-list3
tab music 3; shot 08-music; t "Yesterday" 0 10; shot 09-player; t "Next" 0 4; yt where.js "after next"; shot 10-after-next; back; sleep 2
adb shell input keyevent 3; sleep 3; yt where.js "home 3s"; sleep 40; yt where.js "home 43s"; adb shell cmd statusbar expand-notifications; sleep 3; shot 11-notification; adb shell cmd statusbar collapse; adb shell input keyevent 26; sleep 30; yt where.js "screen off 30s"; adb shell input keyevent 82; sleep 2
start 5; t Web 0 3; t Wikipedia 0 4; shot 12-returned; t More 0 2; shot 13-menu; t "Stop playing when I leave" 0 12; yt .github/fake.js "switch off, start"; sleep 3; adb shell input keyevent 3; sleep 8; yt where.js "switch off, home 8s"; start 5; shot 14-off
echo 'document.querySelector("video").play();document.querySelector("video").requestFullscreen();1' > fs.js; yt fs.js fullscreen; sleep 5; shot 15-full; back; sleep 4; shot 16-full-closed
t Songs 0 1; tab music 2; t Songs 0 2; t "Blue Hour" 0 6; yt where.js "own music started"; back; sleep 2; t Web 0 2; t Web 0 2; t More 0 1; shot 17-end
adb shell am force-stop $P; start 10; t Web 0 3; shot 18-kept
else
start 30; shot 01-home; up; shot 02-home2; up; shot 02-home3
t You; shot 03-you; t "My stats"; shot 04-stats; back
t You; t Settings; shot 05-settings; t Music; shot 06-set-music; back; t Videos; shot 07-set-videos; back; t "Files and clean up"; shot 08-files; back; back
t Music; shot 10-songs; t Artists; shot 11-artists; t Albums; shot 12-albums; t Daybreak 0 4; shot 13-album; t Play 0 6; shot 14-playing; t More; shot 15-playing-more; back
t "Up next"; shot 16-queue; back; t Lyrics; shot 17-lyrics; t Lyrics; back; back; shot 18-mini; t Playlists; shot 19-playlists
tab() { adb shell am start -n $P/.MainActivity --es tab $1 >/dev/null 2>&1; sleep ${2:-4}; }
t Artists; t "Aria Bloom" 0 8; shot 20-artist; back; t Songs; t More; shot 21-song-menu; back
tab videos 8; shot 30-foryou; up; shot 31-foryou2; t TV; shot 32-tv; t "Harbour Lights" 0 6; shot 33-show; back; t MTV; shot 34-mtv; t Others; shot 35-others
t "Garden tour" 0 90; shot 36-watch; adb shell input tap 540 400; sleep 1; shot 37-watch-controls; adb shell input keyevent 3; sleep 4; shot 38-pip
adb shell am force-stop $P; tab home 12; tab photos 5; shot 40-photos; t Albums; shot 41-albums; t Memories; shot 42-memories; t "Clean up"; shot 43-clean
tab comics 10; shot 50-comics; t More; shot 51-read-more; t "Browse sources" 0 6; shot 52-browse; tab comics; t Books 0 5; shot 53-books; t New 0 5; shot 54-new; tab comics; t More; t "Downloads, comic" 0 4; shot 55-more; up; t Settings 0 4; shot 56-comic-settings; t Appearance 0 4; shot 57-appearance; back; back; tab comics; shot 58-comics-again
# swiping: moves between the sections of one tab, stops at the ends, and an up / down scroll never changes the section
left() { adb shell input swipe 950 1300 150 1300 200; sleep 2; }; right() { adb shell input swipe 150 1300 950 1300 200; sleep 2; }
tab music; t Songs; left; shot 90-swipe-artists; left; shot 91-swipe-albums; right; right; right; shot 92-swipe-stop-first; adb shell input swipe 700 1700 450 700 300; sleep 2; shot 93-diagonal-scroll
t Folders; shot 94-folders; left; shot 95-swipe-stop-last; tab videos; t "For you"; left; shot 96-swipe-tv; tab comics; left; shot 97-swipe-books; left; shot 98-swipe-new; left; shot 99-swipe-new-stop
# the book reader and the comics pages on their own (not reachable from outside the app, so opened as root)
for i in $(seq 1 200); do echo "This is line $i of a small test book, long enough to fill a few pages."; done > book.txt; adb push book.txt /sdcard/Download/book.txt >/dev/null
adb root; sleep 6; adb wait-for-device; adb shell appops set $P MANAGE_EXTERNAL_STORAGE allow
adb shell am start -n $P/eu.kanade.tachiyomi.ui.offline.OfflineReaderActivity -d file:///sdcard/Download/book.txt --es title Book; sleep 8; shot 61-reader; adb shell input tap 540 1100; sleep 3; shot 62-reader-options; back
adb shell am start -n $P/eu.kanade.tachiyomi.ui.main.MainActivity -a eu.kanade.tachiyomi.SEARCH --es query light; sleep 8; shot 63-comic-search; back; shot 64-comics-alone; back
tab home; t Search 0 3; adb shell input text "light"; sleep 4; shot 60-search; back; back
tab home; t You; t Settings; t "Black or white"; t White; shot 70-look-white; tab home; shot 71-home-white; tab music; t Songs; shot 72-songs-white; tab videos; shot 73-videos-white; tab comics; shot 74-read-white
tab music; t "Wildflowers" 0 5; shot 75-playing-white
tab videos; t Others; t "Garden tour" 0 40; shot 76-watch-white
adb shell am start -n $P/.MainActivity --es tab stats >/dev/null; sleep 5; shot 77-stats-white
adb shell am start -n $P/eu.kanade.tachiyomi.ui.main.MainActivity -a eu.kanade.tachiyomi.SEARCH --es query light; sleep 8; shot 78-comic-search-white
fi
adb logcat -d > full.txt; grep -E "AndroidRuntime|FATAL|ANR in" full.txt | tail -150 > log.txt
true
