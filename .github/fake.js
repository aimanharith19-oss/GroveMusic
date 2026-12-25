(async function(){
var ac=new AudioContext(),os=ac.createOscillator(),ds=ac.createMediaStreamDestination();os.connect(ds);os.start();
var cv=document.createElement('canvas');cv.width=320;cv.height=180;var g=cv.getContext('2d'),k=0,ti=setInterval(function(){g.fillStyle='hsl('+(k+=9)+',80%,50%)';g.fillRect(0,0,320,180)},40);
var ms=new MediaStream(cv.captureStream(25).getVideoTracks().concat(ds.stream.getAudioTracks())),mr=new MediaRecorder(ms,{mimeType:'video/webm;codecs=vp8,opus'}),ch=[];mr.ondataavailable=function(e){ch.push(e.data)};
mr.start();await new Promise(function(r){setTimeout(r,4000)});await new Promise(function(r){mr.onstop=r;mr.stop()});clearInterval(ti);os.stop();
var v=document.createElement('video');v.loop=true;v.src=URL.createObjectURL(new Blob(ch,{type:'video/webm'}));document.body.prepend(v);
Object.defineProperty(v,'duration',{get:function(){return 125}});
window.__ev=[];['pause','play'].forEach(function(e){v.addEventListener(e,function(){__ev.push(e+':'+document.visibilityState)})});
// what many websites do: stop when they're no longer on screen
document.addEventListener('visibilitychange',function(){__ev.push('told:'+document.visibilityState);if(document.hidden)v.pause()});
navigator.mediaSession.metadata=new MediaMetadata({title:'Yesterday',artist:'The Beatles',artwork:[{src:'https://i.ytimg.com/vi/aqz-KE-bpKQ/hqdefault.jpg'}]});
navigator.mediaSession.setActionHandler('nexttrack',function(){__ev.push('next');navigator.mediaSession.metadata=new MediaMetadata({title:'Let It Be',artist:'The Beatles'});v.currentTime=0});
await v.play();return [v.paused]})()
