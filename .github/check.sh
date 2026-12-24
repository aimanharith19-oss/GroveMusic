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
pip install -q websocket-client; curl -sL -o b.apk https://github.com/aimanharith19-oss/GroveGuard/raw/dcfdc4d/apk/Bastion-4.0.2.apk; ls -l b.apk; adb install -r -g b.apk
adb shell monkey -p org.grove.guard -c android.intent.category.LAUNCHER 1 >/dev/null; sleep 60; shot 01-bastion
start 4; tab music 5; t YouTube 0 20; shot 02-first; adb shell uptime
cat > ev.py <<'PY'
import json,urllib.request,websocket,sys,time
t=[x for x in json.load(urllib.request.urlopen('http://127.0.0.1:9333/json')) if x['type']=='page'][-1]
print('page',t['url'])
w=websocket.create_connection(t['webSocketDebuggerUrl'],suppress_origin=True); w.settimeout(25)
def c(i,m,p={}): w.send(json.dumps({'id':i,'method':m,'params':p}))
c(1,'Runtime.enable'); c(2,'Log.enable'); c(3,'Network.enable'); c(4,'Page.reload')
url={}; bad=[]; ex=[]; n=0; end=time.time()+25
try:
  while time.time()<end:
    r=json.loads(w.recv()); m=r.get('method'); p=r.get('params',{})
    if m=='Network.requestWillBeSent': url[p['requestId']]=p['request']['url'][:150]; n+=1
    if m=='Network.responseReceived' and (p['response'].get('mimeType')=='text/plain' or p['response']['status']>=400): bad.append((p['type'],p['response']['status'],url.get(p['requestId'])))
    if m=='Network.loadingFailed': bad.append(('fail',p.get('errorText'),url.get(p['requestId'])))
    if m=='Runtime.exceptionThrown': ex.append(json.dumps(p['exceptionDetails'])[:500])
    if m=='Log.entryAdded': ex.append(json.dumps(p['entry'])[:300])
except Exception as e: print('ended',repr(e))
print('requests',n)
for b in bad[:40]: print('blocked',b)
for b in ex[:15]: print('problem',b)
w.settimeout(10)
try:
  c(9,'Runtime.evaluate',{'expression':'document.readyState+" "+document.body.innerText.length+" "+document.querySelectorAll("*").length','returnByValue':True})
  while True:
    r=json.loads(w.recv())
    if r.get('id')==9: print('state',r.get('result')); break
except Exception as e: print('page does not answer',repr(e))
PY
look() { adb forward tcp:9333 localabstract:webview_devtools_remote_$(adb shell pidof $P | tr -d '\r'); python3 ev.py 2>&1 | cut -c1-600; }
cat > vis.py <<'PY'
import json,urllib.request,websocket
t=[x for x in json.load(urllib.request.urlopen('http://127.0.0.1:9333/json')) if x['type']=='page'][-1]
w=websocket.create_connection(t['webSocketDebuggerUrl'],suppress_origin=True); w.settimeout(20)
w.send(json.dumps({'id':1,'method':'Runtime.evaluate','params':{'returnByValue':True,'expression':"""(function(){var b=document.querySelector('ytmusic-browse-response'),c=document.querySelector('ytmusic-carousel-shelf-renderer'),x=c&&c.getBoundingClientRect(),o=[];for(var e=c;e;e=e.parentElement){var g=getComputedStyle(e),q=e.getBoundingClientRect();if(q.height<60||g.display=='none'||g.visibility!='visible'||g.opacity=='0')o.push(e.tagName+'#'+e.id+' '+Math.round(q.height)+' '+g.display+' '+g.overflow)}
return JSON.stringify({all:document.querySelectorAll('*').length,js:!!window.__ggsl,y:x&&Math.round(x.top),h:x&&Math.round(x.height),bad:o})})()"""}}))
while True:
    r=json.loads(w.recv())
    if r.get('id')==1: print('VIS',r['result'].get('result',{}).get('value')); break
PY
for i in 1 2 3 4 5 6 7 8; do
[ $i = 6 ] && adb shell pm disable-user org.grove.guard >/dev/null
adb shell pm clear $P >/dev/null; for p in READ_MEDIA_VIDEO READ_MEDIA_AUDIO READ_MEDIA_IMAGES POST_NOTIFICATIONS; do adb shell pm grant $P android.permission.$p; done
start 6; tab music 4; t YouTube 0 22; shot 1$i-fresh; adb forward tcp:9333 localabstract:webview_devtools_remote_$(adb shell pidof $P | tr -d '\r'); echo "ROUND $i"; python3 vis.py 2>&1 | tail -1; done
adb shell pm enable org.grove.guard >/dev/null; sleep 3; adb shell monkey -p org.grove.guard -c android.intent.category.LAUNCHER 1 >/dev/null; sleep 6
adb shell am force-stop $P; start 5; tab music 3; adb shell kill -STOP $(adb shell pidof org.grove.guard); t YouTube 0 22; shot 20-asleep; echo "ROUND asleep"; adb forward tcp:9333 localabstract:webview_devtools_remote_$(adb shell pidof $P | tr -d '\r'); python3 vis.py | tail -1
adb shell am force-stop org.grove.guard; sleep 8; echo "alive after Bastion closed: $(adb shell pidof $P)"; shot 21-closed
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
