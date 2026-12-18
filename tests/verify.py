"""Verify an isolated local server. Run with Python 3 after :server:installDist."""
import os, base64, concurrent.futures, http.cookiejar, json, pathlib, socket, subprocess, tempfile, time
import urllib.request, urllib.error, urllib.parse
from contextlib import closing
ROOT=pathlib.Path(__file__).resolve().parents[1]
def main():
    with closing(socket.socket()) as sock:
        sock.bind(('127.0.0.1',0));port=sock.getsockname()[1]
    def request(path, token='', body=None, raw=False):
        data=None if body is None else json.dumps(body).encode()
        req=urllib.request.Request(f'http://127.0.0.1:{port}'+path,data,{'Authorization':'Bearer '+token,'Content-Type':'application/json'})
        try:
            with urllib.request.urlopen(req,timeout=8) as r:
                result=r.read()
                return r.status,result if raw else json.loads(result)
        except urllib.error.HTTPError as e:return e.code,json.load(e)
    def ok(*args,**kwargs):
        code,data=request(*args,**kwargs);assert code==200,(code,data);return data
    def console():
        jar=http.cookiejar.CookieJar()
        opener=urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar))
        def call(path,body=None,csrf_token=None):
            data=None if body is None else json.dumps(body).encode()
            req=urllib.request.Request(f'http://127.0.0.1:{port}/manage/'+path,data,
                {'Content-Type':'application/json','X-Market-Client':'console','Origin':f'http://127.0.0.1:{port}'})
            if csrf_token:req.add_header('X-CSRF-Token',csrf_token)
            try:
                with opener.open(req,timeout=8) as r:return r.status,json.loads(r.read())
            except urllib.error.HTTPError as e:return e.code,json.load(e)
        return call
    with tempfile.TemporaryDirectory() as tmp:
        settings=subprocess.run(['java','-XshowSettings:properties','-version'],capture_output=True,text=True,errors='replace').stderr
        java_home=next(line.split('=',1)[1].strip() for line in settings.splitlines() if 'java.home =' in line)
        proc=subprocess.Popen([str(pathlib.Path(java_home)/'bin'/'java'),'-cp',os.environ.get('CAMPUS_SERVER_CLASSPATH', str(ROOT/'server/build/install/server/lib/*')),'market.ServerKt',tmp+'/test.db',str(port)])
        try:
            for _ in range(80):
                try:ok('/health');break
                except OSError:time.sleep(.15)
            def login(n,route='/login'):return ok(route,'',{'name':n,'password':'Campus123'})['token']
            s,b,c=login('seller'),login('buyer'),login('visitor','/register')
            assert request('/goods')[0]==401
            listing=ok('/goods',s)
            assert listing['total']>=4 and len(listing['items'])>=4,listing
            jpg=ok('/goods/1/image',s,raw=True)
            gid=ok('/goods',s,{'title':'数据库原理','description':'九成新','category':'教材','price':3000,'shipping':1,'area':'东校区','image':base64.b64encode(jpg).decode()})['id']
            p='/goods/'+str(gid)
            detail=ok(p,b)
            assert detail['title']=='数据库原理' and detail['shipping']==1 and detail['area']=='东校区' and detail['wants']==0,detail
            assert ok(p+'/image',b,raw=True)==jpg
            print('PASS register, authenticated publishing, cross-account list/detail/image')
            page=ok('/goods?limit=2&offset=0',b)
            assert len(page['items'])==2 and page['total']>=5 and page['more'] is True,page
            found=ok('/goods?q='+urllib.parse.quote('数据库'),b)
            assert found['total']>=1 and all('数据库' in g['title'] for g in found['items']),found
            ok(p+'/hide',s,{})
            hidden=ok('/goods?limit=2&offset=0',b)
            assert hidden['total']==page['total']-1 and all(g['id']!=gid for g in hidden['items']),hidden
            ok(p+'/show',s,{})
            assert ok('/goods?limit=2&offset=0',b)['items'][0]['id']==gid
            print('PASS pagination and keyword search run on the server')
            tree=ok('/categories/tree', b)
            assert {n['id'] for n in tree if not n['parent']}=={'acg','games','digital','study','clothes','home','sports','other'}
            cosplay=next(n for n in tree if n['id']=='cosplay-clothes')
            assert cosplay['parent']=='acg' and next(f for f in cosplay['fields'] if f['key']=='sizes')['multiple']
            payload={'title':'期末回归 Cosplay 服装','description':'分类属性测试','price':3200,'categoryId':'cosplay-clothes',
                     'quality':'全新','images':[base64.b64encode(jpg).decode()],
                     'attributes':{'work':['明日方舟'],'sizes':['S','M'],'set':['是'],'platform':['Switch']}}
            costume=ok('/goods',s,payload)
            costume_path='/goods/'+str(costume['id'])
            detail_attributes=json.loads(ok(costume_path,b)['attributesJson'])
            assert detail_attributes=={'work':['明日方舟'],'sizes':['S','M'],'set':['是']},detail_attributes
            for category_id in ('acg','cosplay-clothes'):
                assert [g['id'] for g in ok('/goods?q=Cosplay&categoryId='+category_id,b)['items']]==[costume['id']]
            assert ok('/goods?q=Cosplay&categoryId=games',b)['total']==0
            assert request('/goods',s,dict(payload,categoryId='acg'))[0]==400
            assert request('/goods',s,dict(payload,categoryId='acg-unsorted'))[0]==400
            assert request('/goods',s,dict(payload,attributes={'sizes':['20XL']}))[0]==400
            assert request('/goods',s,dict(payload,quality='未注明'))[0]==400
            print('PASS category tree, combined filters, Cosplay attributes and publishing validation')

            ok(p+'/messages',b,{'body':'可以面交吗？'})
            ok(p+'/messages',s,{'buyer':'buyer','body':'图书馆见'})
            assert len(ok(p+'/messages',b))==2 and not ok(p+'/messages',c)
            assert ok(p+'/threads',s)==[{'buyer':'buyer'}]
            ok('/profile',b,{'nickname':'买家昵称'})
            thread=next(row for row in ok('/inbox',s) if row['goods']==gid and row['buyer']=='buyer')
            assert thread['peerNickname']=='买家昵称' and thread['unread']==1,thread
            last=ok(p+'/messages?buyer=buyer',s)[-1]['id']
            ok(p+'/read',s,{'buyer':'buyer','last':last})
            assert next(row for row in ok('/inbox',s) if row['goods']==gid and row['buyer']=='buyer')['unread']==0
            print('PASS buyer and seller replies, conversation isolation')
            assert ok(p+'/want',c,{})['wanted'] is True
            assert ok(p+'/want',c,{})['wanted'] is False
            assert request(p+'/want',s,{})[0]==400
            ok(p+'/report',c,{'reason':'虚假信息','detail':'描述与实物不符'})
            assert request(p+'/report',c,{'reason':'其他'})[0]==409
            print('PASS want toggle and duplicate report guard')
            assert request(p+'/price',b,{'price':100})[0]==403
            assert ok(p+'/price',s,{'price':2500})['price']==2500
            meet={'place':'图书馆','at':int(time.time()*1000)+86400000}
            with concurrent.futures.ThreadPoolExecutor(2) as pool:
                results=list(pool.map(lambda token:request(p+'/reserve',token,meet)[0],[b,c]))
            assert sorted(results)==[200,409],results
            winner=[b,c][results.index(200)]
            assert len(ok('/meetings',winner))==len(ok('/meetings',s))==1
            assert ok(p+'/cancel',winner,{})['status']=='在售'
            ok(p+'/reserve',b,meet);ok(p+'/sell',s,{})
            assert ok('/goods?q='+urllib.parse.quote('数据库原理'),b)['total']==0
            assert ok(p,s)['sold']==1
            assert request(p+'/reserve',c,meet)[0]==409 and ok('/meetings',b)[0]['state']=='已成交'
            assert request(p+'/want',c,{})[0]==409
            assert ok('/favorites',b,{'remove':[]})==[]
            assert request('/favorites',b,{})[0]==400
            print('PASS sold item refuses want, favorites accept remove-only and reject empty body')
            gid2=ok('/goods',s,{'title':'订单测试','description':'自动化','category':'数码','price':5000,'image':base64.b64encode(jpg).decode()})['id']
            p2='/goods/'+str(gid2)
            order=ok(p2+'/order',b,{})
            assert order['state']=='待付款'
            order_search='/goods?q='+urllib.parse.quote('订单测试')
            assert ok(order_search,c)['total']==1
            assert request(p2+'/order',b,{})[0]==409
            oid=str(order['id'])
            assert request('/orders/'+oid,c)[0]==403
            assert ok('/orders/'+oid,s)['peerNickname']=='买家昵称'
            assert ok(p2+'/messages?buyer=buyer',s)==[]
            assert ok(p2+'/messages',s,{'buyer':'buyer','body':'可以约时间交付'})[-1]['sender']=='seller'
            assert ok('/orders/'+oid+'/pay',b,{})['state']=='已付款'
            assert ok(order_search,c)['total']==0
            assert request('/orders/'+oid+'/ship',b,{})[0]==403
            assert ok('/orders/'+oid+'/ship',s,{})['state']=='已发货'
            assert ok('/orders/'+oid,b)['shipped']>0
            assert ok('/orders/'+oid+'/confirm',b,{})['state']=='已完成'
            assert request('/orders/'+oid+'/confirm',b,{})[0]==409
            assert ok('/goods?q='+urllib.parse.quote('订单测试'),b)['total']==0
            assert ok(p2,b)['sold']==1
            assert ok(p2+'/reviews',b)==[]
            ok('/orders/'+oid+'/review',b,{'rating':'好评','body':'很好'})
            assert ok('/orders/'+oid,b)['reviewedByMe']==1 and ok('/orders/'+oid,s)['reviewedByMe']==0
            assert ok(p2+'/reviews',b)==[]
            before_mutual=next(e for e in ok('/users/seller',b)['events'] if e['type']=='卖出' and e['goods']==gid2)
            assert before_mutual.get('review') is None,before_mutual
            ok('/orders/'+oid+'/review',s,{'rating':'好评','body':'爽快'})
            assert len(ok(p2+'/reviews',b))==2
            assert len(ok('/orders/'+oid,b)['orderReviews'])==2
            prof=ok('/users/seller',b)
            assert prof['credit']=='极好' and prof['hasAvatar'],prof
            sale=next(e for e in prof['events'] if e['type']=='卖出' and e['goods']==gid2)
            assert sale['review']['author']=='buyer' and sale['review']['target']=='seller',sale
            assert sale['review']['order_id']==int(oid) and sale['review']['body']=='很好',sale
            assert sale['at']==before_mutual['at'],sale
            assert all(e['type']!='评价' for e in prof['events'])
            assert all('review' not in e for e in ok('/users/buyer',s)['events'])
            print('PASS order pay/ship/confirm, mutual reviews visible only after both, seller profile')
            print('PASS price change, ownership check, competing reservations, cancellation, resale guard')
            ok('/logout',b,{});assert request('/goods',b)[0]==401
            assert request('/goods',b)[1]['code']=='unauthorized'
            print('PASS logout revokes token, errors carry a machine code')
            name='李 四'
            ok('/register','',{'name':name,'password':'Campus123'})
            visitor=login(name)
            ok(p+'/messages',visitor,{'body':'周末可以吗'})
            quoted=urllib.parse.quote(name)
            thread=ok(p+'/messages?buyer='+quoted,s)
            assert len(thread)==1 and thread[0]['body']=='周末可以吗',thread
            assert len(ok(p+'/messages?buyer=buyer',s))==2
            print('PASS percent-encoded buyer name resolves to its own thread')
            writer=console()
            assert writer('session')[1]['setup'] is True
            code,setup_admin=writer('setup',{'name':'curator','password':'Curator2026'})
            assert code==200,setup_admin
            csrf=setup_admin['csrf'];assert setup_admin['role']=='write'
            b=login('buyer')
            assert writer('category',{'name':'测试根目录','sort':25,'active':1},csrf)[0]==200
            root=next(n for n in ok('/categories/tree',b) if n['name']=='测试根目录')
            assert writer('category',{'name':'测试子目录','parent':root['id'],'sort':3,'active':1},csrf)[0]==200
            leaf=next(n for n in ok('/categories/tree',b) if n['parent']==root['id'])
            assert writer('category',{'id':leaf['id'],'name':'改名后','sort':1,'active':1},csrf)[0]==200
            assert writer('reclassify',{'goods':str(costume['id']),'categoryId':leaf['id']},csrf)[0]==200
            moved=ok(costume_path,b)
            assert moved['categoryName']=='改名后' and moved['categoryRoot']=='测试根目录'
            assert json.loads(moved['attributesJson'])=={} and moved['revision']==costume['revision']+1
            assert writer('category',{'id':root['id'],'name':root['name'],'sort':25,'active':0},csrf)[0]==200
            assert not any(n['id']==leaf['id'] for n in ok('/categories/tree',b))
            assert request('/goods',s,dict(payload,categoryId=leaf['id']))[0]==400
            assert ok(costume_path,b)['categoryId']==leaf['id']
            print('PASS admin category creation, rename, recategorization and inherited disabling')

            code,stats=writer('stats')
            assert code==200 and stats['goods']>=5 and 'days' in stats,stats
            code,data=writer('data')
            assert code==200 and data['reports'] and data['reports'][0]['state']=='待处理',data.get('reports')
            rid=data['reports'][0]['id']
            assert writer('report',{'id':rid,'action':'handle','reason':'举报核实：信息不实'},csrf)[0]==200
            assert ok(p,s)['blocked']==1
            assert all(g['id']!=gid for g in ok('/goods?limit=2&offset=0',s)['items'])
            assert writer('admin',{'name':'reader','password':'Reader2026','role':'read'},csrf)[0]==200
            reader=console()
            code,read_session=reader('login',{'name':'reader','password':'Reader2026'})
            assert code==200 and read_session['role']=='read',read_session
            code,denied=reader('moderate',{'kind':'goods','target':'1','action':'restrict','reason':'x'},read_session['csrf'])
            assert code==403 and denied['code']=='forbidden',(code,denied)
            code,wrong=writer('login',{'name':'curator','password':'wrong-pass'})
            assert code==401 and '还可尝试' in wrong['error'],wrong
            assert writer('password',{'oldPassword':'Curator2026','newPassword':'Curator2027'},csrf)[0]==200
            assert writer('admin',{'action':'reset','name':'reader','password':'Reader2027'},csrf)[0]==200
            reader=console()
            code,read_session=reader('login',{'name':'reader','password':'Reader2027'})
            assert code==200 and read_session['role']=='read',read_session
            assert writer('admin',{'action':'disable','name':'reader'},csrf)[0]==200
            code,blocked=reader('login',{'name':'reader','password':'Reader2027'})
            assert code==403,blocked
            assert writer('admin',{'action':'enable','name':'reader'},csrf)[0]==200
            print('PASS admin password feedback, change, reset and disable')
            print('PASS admin setup, stats, report handling, read-only role refused')
            attempts=[request('/login','',{'name':'seller','password':'wrong'})[0] for _ in range(6)]
            assert attempts[:5]==[401]*5 and attempts[5]==429,attempts
            code,limit=request('/login','',{'name':'seller','password':'Campus123'})
            assert code==429 and limit['code']=='too_many_attempts',(code,limit)
            print('PASS five bad passwords throttle the account for a window')
        finally:proc.terminate();proc.wait()
if __name__=='__main__':main()
