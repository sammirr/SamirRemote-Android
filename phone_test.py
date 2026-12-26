import sys,time,struct,json,subprocess,io,base64,threading,socket,re
from PIL import Image
T0=time.time()
def P(*a): print('RATE',f'{time.time()-T0:.1f}',*[str(x).encode('ascii','replace').decode() for x in a],flush=True)
bad=[0]
def ok(n,c,x=''):
    if not c: bad[0]+=1
    P('ok  ' if c else 'FAIL ',n,x)
def sh(c,t=40):
    try: return subprocess.run('adb shell "'+c+'"',shell=True,capture_output=True,timeout=t).stdout.decode('utf-8','replace').strip()
    except subprocess.TimeoutExpired: return ''
def grab(): return Image.open(io.BytesIO(subprocess.run('adb exec-out screencap -p',shell=True,capture_output=True,timeout=40).stdout)).convert('RGB')
seen={}
def img(tag):
    seen[tag]=seen.get(tag,0)+1
    if seen[tag]>1: tag+=str(seen[tag])
    im=grab(); im.thumbnail((1170,1170)); b=io.BytesIO(); im.save(b,'JPEG',quality=78); s=base64.b64encode(b.getvalue()).decode()
    for k in range(0,len(s),3000): print(f'\nIMG|{tag}|{s[k:k+3000]}|')
def rd(c,n):
    b=b''
    while len(b)<n:
        x=c.recv(n-len(b))
        if not x: raise OSError
        b+=x
    return b
def m(c,k,o): b=o if isinstance(o,bytes) else json.dumps(o).encode(); c.sendall(k+struct.pack('>I',len(b))+b)
ev=[]; ctl={'warn':False,'land':False,'kick':False}; cur=[None]
def pic(c,q,j,w,h): m(c,b'F',struct.pack('>IHHH',q,w,h,1)+struct.pack('>HHI',0,0,len(j))+j)
def one(c,port):
    ph=port==56032
    try:
        c.settimeout(.7)
        try:
            if c.recv(1,socket.MSG_PEEK)==b'\x16': c.close(); return
        except socket.timeout: pass
        c.settimeout(None); m(c,b'N',dict(v=3,nonce='00'*32,salt='',need_pw=False,ask=False,name='POCO C71' if ph else 'Samir Computer',phone=ph)); k=rd(c,1); rd(c,struct.unpack('>I',rd(c,4))[0])
        if k==b'P': m(c,b'p',dict(name='Fake',busy=False)); c.close(); return
        im=Image.open('t_phone.jpg' if ph else 't_pc.jpg'); w,h=im.size; b=io.BytesIO(); im.save(b,'JPEG'); j=b.getvalue(); im2=im.rotate(90,expand=True); b=io.BytesIO(); im2.save(b,'JPEG'); j2=b.getvalue()
        m(c,b'H',dict(monitors=[dict(w=w,h=h)] if ph else [dict(w=3840,h=1080),dict(w=1920,h=1080),dict(w=1920,h=1080)],monitor=0,w=w,h=h,name='POCO C71' if ph else 'Samir Computer',phone=ph,codec='jpeg')); cur[0]=c
        def send():
            q=0; last=None
            try:
                while True:
                    q+=1; l=ctl['land'] and ph
                    if l!=last or q%8==0: pic(c,q,j2 if l else j,h if l else w,w if l else h); last=l
                    if q%4==0: m(c,b'S',dict(rtt=253,fps=37,kbps=401,lvl=5,lvls=5,codec='jpeg',fg_admin=ctl['warn']))
                    if ctl['kick']: m(c,b'X',dict(code='kicked',msg='')); time.sleep(.3); c.close(); return
                    time.sleep(.25)
            except OSError: pass
        threading.Thread(target=send,daemon=True).start()
        while True:
            k=rd(c,1); d=rd(c,struct.unpack('>I',rd(c,4))[0])
            if k==b'E':
                e=json.loads(d)
                if e.get('t') not in('ping',): ev.append(e)
            elif k not in(b'a',): ev.append(dict(t='kind '+k.decode('latin1'),d=d[:40].decode('utf-8','replace')))
    except Exception: pass
def serve(p):
    s=socket.socket(); s.setsockopt(socket.SOL_SOCKET,socket.SO_REUSEADDR,1); s.bind(('0.0.0.0',p)); s.listen(5)
    while True: c,_=s.accept(); threading.Thread(target=one,args=(c,p),daemon=True).start()
for p in (56031,56032): threading.Thread(target=serve,args=(p,),daemon=True).start()
def go(port,x='',reset=True):
    ctl.update(warn=False,land=False,kick=False); sh('am force-stop az.samir.remote'); sh(f'am start -n az.samir.remote/.TestActivity --ei port {port} --ez reset {str(reset).lower()} '+x); time.sleep(13)
def dump():
    for _ in range(9):
        sh('rm -f /sdcard/u.xml; uiautomator dump /sdcard/u.xml'); x=sh('cat /sdcard/u.xml')
        if '<node' in x: return x
        time.sleep(.5)
    P('no dump'); return ''
def nodes():
    o=[]
    for n in re.findall(r'<node [^>]*>',dump()):
        g=lambda k: (re.search(k+r'="([^"]*)"',n) or [0,''])[1]; b=list(map(int,re.findall(r'\d+',g('bounds')))); o.append((g('text'),g('content-desc'),b,g('selected')=='true',g('package')))
    return o
def find(t,ns=None):
    for a in (ns or nodes()):
        if t in(a[0],a[1]): return a[2]
def tap(t,w=1.2):
    b=find(t)
    if not b: ok('control '+t,False); img('missing_'+re.sub(r'\W','',t.encode('ascii','ignore').decode())); return None
    sh(f'input tap {(b[0]+b[2])//2} {(b[1]+b[3])//2}'); time.sleep(w); return b
def did(t,want,w=1.2,name=None):
    ev.clear(); tap(t,w); got=[e for e in ev if e.get('t')!='cfg' or 'cfg' in str(want)]; ok((name or t),got==want or (callable(want) and want(got)),got)
K=lambda *s:[dict(t='kd' if x[0]=='+' else 'ku',special=x[1:]) if len(x)>2 else dict(t='kd' if x[0]=='+' else 'ku',ch=x[1:]) for x in s]
ph=lambda a:[dict(t='phone',a=a)]
def inside(W,H,ns): 
    out=[(n[0] or n[1],n[2]) for n in ns if n[4]=='az.samir.remote' and (n[0] or n[1]) and (n[2][0]<0 or n[2][1]<0 or n[2][2]>W or n[2][3]>H or n[2][2]-n[2][0]<8 or n[2][3]-n[2][1]<8)]; return out
api=int(sh('getprop ro.build.version.sdk') or 34)
part=sys.argv[1] if len(sys.argv)>1 else ''
def rootsh(c,t=40): return sh(c,t)
def text(sub,ns=None):
    for a in (ns or nodes()):
        if sub in a[0] or sub in a[1]: return a[2]
def tapt(sub,w=1.5):
    b=text(sub)
    if not b: ok('text '+sub,False); img('missing'); return
    sh(f'input tap {(b[0]+b[2])//2} {(b[1]+b[3])//2}'); time.sleep(w); return True
PK='az.samir.remote'; START='am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n az.samir.remote/.SplashActivity'
def focus(): return sh('dumpsys window | grep -m1 mCurrentFocus')
def prefs():
    o={}
    for f in sh(f'ls /data/data/{PK}/shared_prefs').split():
        x=sh(f'cat /data/data/{PK}/shared_prefs/{f}'); o[f]=dict((m[1],m[0]) for m in re.findall(r'(<\w+ name="([^"]+)"[^>]*(?:/>|>[^<]*</string>))',x))
    return o
def film(tag,cmd=START,secs=8,land=False,pre='am force-stop az.samir.remote',fps=4,during=None):
    """films the screen while the program starts"""
    if pre: sh(pre); time.sleep(2)
    sh('logcat -c'); sh('rm -f /sdcard/r.mp4'); size='1560x720' if land else '720x1560'
    p=subprocess.Popen(f'adb shell screenrecord --time-limit {secs} --size {size} --bit-rate 12000000 /sdcard/r.mp4',shell=True); time.sleep(1.5); sh(cmd)
    if during: during()
    p.wait(); time.sleep(1); subprocess.run('adb pull /sdcard/r.mp4 /tmp/r.mp4 >/dev/null; rm -rf /tmp/fr; mkdir /tmp/fr; ffmpeg -v error -i /tmp/r.mp4 -vf fps=%s /tmp/fr/%%03d.png'%fps,shell=True)
    fs=sorted(__import__('glob').glob('/tmp/fr/*.png')); P(tag,'frames',len(fs)); ims=[Image.open(f).convert('RGB') for f in fs]
    if not ims: ok(tag+' film',False); return
    w,h=(156,338) if not land else (338,156); cols=8 if not land else 4; rows=-(-len(ims)//cols); sheet=Image.new('RGB',(cols*(w+4),rows*(h+4)),(120,0,120))
    for k,m2 in enumerate(ims): sheet.paste(m2.resize((w,h)),((k%cols)*(w+4),(k//cols)*(h+4)))
    send(tag,sheet); P(tag,'log',*[l[l.find('SBTEST')+6:] for l in sh('logcat -d -v epoch -s SBTEST').splitlines() if 'SBTEST' in l])
    # brightness of each picture taken 30 times a second
    subprocess.run('rm -rf /tmp/fr; mkdir /tmp/fr; ffmpeg -v error -i /tmp/r.mp4 -vf fps=30,scale=36:78 /tmp/fr/%04d.png',shell=True); b=[]
    for f in sorted(__import__('glob').glob('/tmp/fr/*.png')): q=Image.open(f).convert('L'); d=list(q.getdata()); b.append(sum(d)//len(d))
    P(tag,'brightness',b)
def send(tag,im):
    b=io.BytesIO(); im.save(b,'JPEG',quality=82); s=base64.b64encode(b.getvalue()).decode()
    for k in range(0,len(s),3000): print(f'\nIMG|{tag}|{s[k:k+3000]}|')
LAND='wm user-rotation lock 1; wm set-user-rotation lock 1; settings put system user_rotation 1'; PORT='wm user-rotation lock 0; wm set-user-rotation lock 0; settings put system user_rotation 0'
def home(): sh('input keyevent 3'); time.sleep(1.5)
def test(x): sh('am start -n az.samir.remote/.TestActivity '+x)


exec(open('parts_approve.py',encoding='utf-8').read())
APK='/tmp/x/app/build/outputs/apk/release/app-release.apk'
import os
parts=open('parts.txt').read().split() if os.path.exists('parts.txt') else ['update','splash','names','pointer','host','pc','phone','looks']
for f in [globals()[x] for x in parts]:
    P('=====',f.__name__)
    try: f()
    except Exception:
        import traceback; bad[0]+=1; P('PART FAILED',f.__name__,traceback.format_exc()[-700:]); img('failed_'+f.__name__)
P('crashes',sh('logcat -d -b crash')[-900:]); P('bad',bad[0])
