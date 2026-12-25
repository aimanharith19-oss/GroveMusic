import json,sys,urllib.request,websocket
t=[x for x in json.load(urllib.request.urlopen('http://127.0.0.1:9333/json')) if sys.argv[2] in x['url']][0]
w=websocket.create_connection(t['webSocketDebuggerUrl'],suppress_origin=True)
w.send(json.dumps({'id':1,'method':'Runtime.evaluate','params':{'expression':open(sys.argv[1]).read(),'userGesture':True,'awaitPromise':True,'returnByValue':True}}))
while True:
    r=json.loads(w.recv())
    if r.get('id')==1: print('page says',json.dumps(r.get('result'))[:600]); break
