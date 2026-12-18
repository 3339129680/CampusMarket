"""Exercise v2 from a legacy SQLite fixture and verify the transactional boundaries."""
import base64
import hashlib
import http.cookiejar
import json
import os
import pathlib
import socket
import sqlite3
import subprocess
import tempfile
import time
import urllib.error
import urllib.request
from contextlib import closing

ROOT = pathlib.Path(__file__).resolve().parents[1]
def legacy(path):
    with closing(sqlite3.connect(path)) as db:
        db.executescript("""
        CREATE TABLE users(name TEXT PRIMARY KEY,salt TEXT NOT NULL,hash BLOB NOT NULL);
        CREATE TABLE sessions(token TEXT PRIMARY KEY,name TEXT);
        CREATE TABLE goods(id INTEGER PRIMARY KEY,owner TEXT,title TEXT,category TEXT,price INTEGER,description TEXT,image BLOB,status TEXT DEFAULT '在售');
        CREATE TABLE meetings(id INTEGER PRIMARY KEY,goods INTEGER,buyer TEXT,place TEXT,at INTEGER,state TEXT);
        CREATE TABLE messages(id INTEGER PRIMARY KEY,goods INTEGER,buyer TEXT,sender TEXT,body TEXT);
        INSERT INTO goods VALUES(1,'seller','旧教材','教材',3000,'笔记',X'FFD8FFD9','在售');
        INSERT INTO sessions VALUES('existing-session','buyer');
        INSERT INTO messages VALUES(1,1,'buyer','buyer','历史留言');
        """)
        for name in ['seller','buyer','other']:
            digest=hashlib.pbkdf2_hmac('sha256',b'Campus123',b'salt',100000,32)
            db.execute('INSERT INTO users VALUES(?,?,?)',(name,'salt',digest))
        db.commit()

def main():
    with closing(socket.socket()) as sock:
        sock.bind(('127.0.0.1',0));port=sock.getsockname()[1]
    base=f'http://127.0.0.1:{port}'
    opener=urllib.request.build_opener(urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()))
    csrf=''
    def call(path,token='',body=None,expect=200,admin=False,csrf_override=None):
        headers={'Authorization':'Bearer '+token,'Content-Type':'application/json'}
        if admin:headers.update({'Origin':base,'X-Market-Client':'console','X-CSRF-Token':csrf if csrf_override is None else csrf_override})
        req=urllib.request.Request(base+path,None if body is None else json.dumps(body).encode(),headers)
        try:
            with opener.open(req,timeout=10) as r:
                code=r.status;raw=r.read()
                value=json.loads(raw) if 'json' in r.headers.get('Content-Type','') else raw
        except urllib.error.HTTPError as e:code,value=e.code,json.load(e)
        assert code==expect,(path,code,value);return value
    with tempfile.TemporaryDirectory() as tmp:
        path=pathlib.Path(tmp)/'market.db';legacy(path)
        settings=subprocess.run(['java','-XshowSettings:properties','-version'],capture_output=True,text=True,errors='replace').stderr
        java=pathlib.Path(next(x.split('=',1)[1].strip() for x in settings.splitlines() if 'java.home =' in x))/'bin/java'
        libs=os.environ.get('MARKET_SERVER_LIB',str(ROOT/'server/build/install/server/lib'))
        proc=subprocess.Popen([str(java),'-cp',libs+'/*','market.ServerKt',str(path),str(port)])
        try:
            for _ in range(80):
                try:call('/health');break
                except OSError:time.sleep(.2)
            backup=next(path.parent.glob('*.before-v2-*.db'))
            with closing(sqlite3.connect(backup)) as old:assert old.execute('pragma user_version').fetchone()==(0,)
            b='existing-session';s=call('/login',body={'name':'seller','password':'Campus123'})['token']
            assert call('/goods/1',b)['quality']=='未注明' and call('/goods/1',b)['photoCount']==1
            assert call('/goods/1/messages',b)[0]['body']=='历史留言'
            print('PASS legacy backup, preserved images, session, history')
            assert b'/admin/site.js' in call('/admin') and call('/admin/site.css')
            call('/manage/data',b,expect=401)
            csrf=call('/manage/setup',body={'password':'TestingOnly2026'},admin=True)['csrf']
            call('/manage/setup',body={'password':'TestingOnly2026'},admin=True,expect=409)
            imgs=[base64.b64encode(bytes([255,216,n,255,217])).decode() for n in range(6)]
            item={'title':'数据库原理','description':'校园取书','category':'教材','price':3000,'quality':'几乎全新','images':imgs,'requestKey':'retry-one'}
            first=call('/goods',s,item);g=first['id'];p='/goods/'+str(g)
            assert first['photoCount']==6 and call('/goods',s,item)['id']==g
            assert [call(p+'/image/'+str(i),b) for i in range(6)]==list(map(base64.b64decode,imgs))
            edited=call(p+'/edit',s,{**item,'images':[5,0,2],'revision':0});assert edited['photoCount']==3
            assert call(p+'/image',b)==base64.b64decode(imgs[-1])
            call(p+'/edit',s,{**item,'revision':0},expect=409)
            call('/goods',s,{**item,'requestKey':'invalid','images':imgs+imgs},expect=400)
            call(p+'/hide',s,{});assert g not in [x['id'] for x in call('/goods',b)]
            call(p+'/show',s,{})
            print('PASS six photos, order, idempotent publish, stale edit, limits, relist')
            call('/favorites',b,{'add':[g,g]})
            b2=call('/login',body={'name':'buyer','password':'Campus123'})['token']
            assert [x['id'] for x in call('/favorites',b2)]==[g]
            m=call(p+'/messages',b,{'body':'可以面交吗'})[-1]
            assert call('/inbox',s)[0]['unread']==1
            call(p+'/read',s,{'buyer':'buyer','last':m['id']})
            assert call('/inbox',s)[0]['unread']==0
            call(p+'/messages',s,{'body':'可以','buyer':'buyer'})
            m=call(p+'/messages',b)[-1];call(p+'/read',b,{'last':m['id']})
            assert call('/inbox',b2)[0]['unread']==0
            print('PASS favorites, inbox, unread cursor across account sessions')
            meet={'place':'图书馆','at':int(time.time()*1000)+86400000}
            call(p+'/reserve',b,meet)
            for action,data in [('price',{'price':2000}),('hide',{}),('edit',item)]:call(p+'/'+action,s,data,expect=409)
            call(p+'/cancel',s,{});call(p+'/reserve',b,meet)
            def mod(kind,target,action,reason,**kw):
                return call('/manage/moderate',body=dict(kind=kind,target=str(target),action=action,reason=reason),admin=True,**kw)
            mod('goods',g,'restrict','核实描述',csrf_override='invalid',expect=403)
            mod('goods',g,'restrict','核实描述')
            assert call('/meetings',b)[0]['reason']=='核实描述' and call('/meetings',s)[0]['state']=='已取消'
            assert call(p,b)['blocked']==1 and g not in [x['id'] for x in call('/goods',b)]
            call(p+'/show',s,{},expect=409);call(p+'/reserve',b,meet,expect=409)
            mod('goods',g,'restore','已核实');call(p+'/reserve',b,meet)
            mod('users','seller','restrict','核实账号')
            call('/mine',s,expect=401);call('/login',body={'name':'seller','password':'Campus123'},expect=403)
            assert call('/meetings',b)[0]['reason']=='核实账号'
            mod('users','seller','restore','身份已核实')
            assert all(x['state']=='已取消' for x in call('/meetings',b))
            assert len(call('/manage/data')['audit'])==4
            call('/manage/logout',body={},admin=True);call('/manage/data',expect=401)
            print('PASS admin separation, CSRF, reservation locks, forced cancellation, restore and audit')
        finally:
            proc.terminate();proc.wait()
if __name__=='__main__': main()
