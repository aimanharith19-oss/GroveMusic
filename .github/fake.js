(async function(){
var n=8000*120,b=new ArrayBuffer(44+n),d=new DataView(b),s=function(o,x){for(var i=0;i<x.length;i++)d.setUint8(o+i,x.charCodeAt(i))};
s(0,'RIFF');d.setUint32(4,36+n,true);s(8,'WAVEfmt ');d.setUint32(16,16,true);d.setUint16(20,1,true);d.setUint16(22,1,true);d.setUint32(24,8000,true);d.setUint32(28,8000,true);d.setUint16(32,1,true);d.setUint16(34,8,true);s(36,'data');d.setUint32(40,n,true);
for(var i=0;i<n;i++)d.setUint8(44+i,128+60*Math.sin(i/4));
document.querySelectorAll('video,ytmusic-player-bar').forEach(function(e){e.remove()});
var v=document.createElement('video');v.src=URL.createObjectURL(new Blob([b],{type:'audio/wav'}));document.body.prepend(v);
var p=document.createElement('div');p.innerHTML='';var q=document.createElement('ytmusic-player-bar-x');
window.__n=1;var bar=document.createElementNS('http://www.w3.org/1999/xhtml','ytmusic-player-bar');
document.body.append(bar);while(bar.firstChild)bar.firstChild.remove();
[['title','Test Song 1'],['byline','Test Artist \u2022 Test Album \u2022 2026'],['next-button','n']].forEach(function(x){var e=document.createElement('div');e.className=x[0];e.textContent=x[1];bar.append(e)});
bar.querySelector('.next-button').onclick=function(){window.__n++;bar.querySelector('.title').textContent='Test Song '+window.__n;v.currentTime=0};
await v.play();return [v.paused,v.duration,bar.children.length]})()