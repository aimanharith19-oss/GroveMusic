(async function(){
var n=8000*120,b=new ArrayBuffer(44+n),d=new DataView(b),s=function(o,x){for(var i=0;i<x.length;i++)d.setUint8(o+i,x.charCodeAt(i))};
s(0,'RIFF');d.setUint32(4,36+n,true);s(8,'WAVEfmt ');d.setUint32(16,16,true);d.setUint16(20,1,true);d.setUint16(22,1,true);d.setUint32(24,8000,true);d.setUint32(28,8000,true);d.setUint16(32,1,true);d.setUint16(34,8,true);s(36,'data');d.setUint32(40,n,true);
for(var i=0;i<n;i++)d.setUint8(44+i,128+60*Math.sin(i/4));
document.querySelectorAll('video,ytmusic-player-bar').forEach(function(e){e.remove()});
// with a picture, like YouTube's music videos: 6 s recorded from a canvas and the tone, played round and round
var ac=new AudioContext(),os=ac.createOscillator(),ds=ac.createMediaStreamDestination();os.connect(ds);os.start();
var cv=document.createElement('canvas');cv.width=320;cv.height=180;var g=cv.getContext('2d'),k=0,ti=setInterval(function(){g.fillStyle='hsl('+(k+=9)+',80%,50%)';g.fillRect(0,0,320,180)},40);
var ms=new MediaStream(cv.captureStream(25).getVideoTracks().concat(ds.stream.getAudioTracks())),mr=new MediaRecorder(ms,{mimeType:'video/webm;codecs=vp8,opus'}),ch=[];mr.ondataavailable=function(e){ch.push(e.data)};
mr.start();await new Promise(function(r){setTimeout(r,6000)});await new Promise(function(r){mr.onstop=r;mr.stop()});clearInterval(ti);os.stop();
var v=document.createElement('video');v.loop=true;v.src=URL.createObjectURL(new Blob(ch,{type:'video/webm'}));document.body.prepend(v);
window.__ev=[];['pause','play','visibilitychange'].forEach(function(e){(e[0]=='v'?document:v).addEventListener(e,function(){__ev.push(e+':'+document.visibilityState+':'+Math.round(v.currentTime))})});
window.__n=1;var bar=document.createElementNS('http://www.w3.org/1999/xhtml','ytmusic-player-bar');
document.body.append(bar);while(bar.firstChild)bar.firstChild.remove();
[['title','Yesterday (Official Video)'],['byline','The Beatles \u2022 Help! \u2022 1965'],['next-button','n']].forEach(function(x){var e=document.createElement('div');e.className=x[0];e.textContent=x[1];bar.append(e)});
bar.querySelector('.next-button').onclick=function(){window.__n++;bar.querySelector('.title').textContent='Test Song '+window.__n;v.currentTime=0};
await v.play();Object.defineProperty(v,'duration',{get:function(){return 125}});return [v.paused,v.duration,bar.children.length]})()