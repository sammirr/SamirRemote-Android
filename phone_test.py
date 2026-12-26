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
def pc():
    sh('wm density 480; settings put system font_scale 1.0')
    go(56031); img('pc'); ns=nodes(); o=[find(x,ns) for x in ('Touchpad','Klaviatura','Düymələr','Mətn','Daha çox')]; ok('order Touchpad, Klaviatura, Keys, Text, More',all(o) and [b[0] for b in o]==sorted(b[0] for b in o),o); ok('all inside',not inside(1080,2340,ns),inside(1080,2340,ns)); w=[b[2]-b[0] for b in o]; ok('same width',max(w)-min(w)<4,w)
    tap('Touchpad'); ok('touchpad on',any(n[3] and n[1]=='Touchpad' for n in nodes())); ev.clear(); sh('input tap 540 400'); time.sleep(.6); ok('touchpad click at the cursor',[e.get('t') for e in ev][-3:]==['move','down','up'] and abs(ev[-1]['x']-.5)<.01,ev[-3:]); tap('Touchpad'); ok('touchpad off',not any(n[3] and n[1]=='Touchpad' for n in nodes()))
    tap('Düymələr'); img('pc_keys'); did('Esc',K('+esc','-esc')); did('Enter',K('+enter','-enter')); did('⌫',K('+backspace','-backspace')); did('PgDn',K('+page_down','-page_down')); did('PrtSc',K('+print_screen','-print_screen')); did('←',K('+left','-left'))
    did('Ctrl',[]); img('pc_ctrl'); did('Tab',K('+ctrl_l','+tab','-tab','-ctrl_l'),name='Ctrl then Tab'); did('Tab',K('+tab','-tab'),name='Ctrl is released')
    tap('F1–F12'); img('pc_f'); did('F5',K('+f5','-f5')); tap('Qısayollar'); img('pc_short'); did('Ctrl + C',K('+ctrl_l','+c','-c','-ctrl_l')); did('Alt + Tab',K('+alt_l','+tab','-tab','-alt_l')); did('Win + D',K('+cmd','+d','-d','-cmd')); tap('Əsas'); tap('Ctrl'); tap('Düymələr'); did('Mətn',lambda g:any('Salam' in str(e) for e in g),name='send text'); ev.clear(); sh('input tap 540 1000'); time.sleep(.8); ok('Ctrl forgotten when the keys close',not any('ctrl' in str(e) for e in ev),ev)
    tap('Klaviatura',2.5); img('pc_kb'); n=nodes(); ok('keyboard mark on',any(x[3] and x[1]=='Klaviatura' for x in n)); tap('Düymələr',1.5); img('pc_kb_keys'); did('Ctrl',[],name='Ctrl with keyboard'); ev.clear(); sh('input text a'); time.sleep(1); ok('Ctrl + a from the keyboard',ev==K('+ctrl_l','+a','-a','-ctrl_l'),ev); tap('Bağla'); tap('Klaviatura',2); img('pc_kb_closed'); ok('keyboard closed',not any(x[3] and x[1]=='Klaviatura' for x in nodes()))
    tap('Daha çox'); img('pc_more'); tap('Monitor'); img('pc_monitor'); ev.clear(); b=[n for n in nodes() if n[0].startswith('Monitor 2')]; ok('monitor list',len(b)==1); q=b[0][2]; sh(f'input tap {q[0]+100} {(q[1]+q[3])//2}'); time.sleep(1); ok('monitor 2 chosen',dict(t='cfg',monitor=2) in ev,ev)
    tap('Daha çox'); tap('Tapşırıqlar'); did('Aç',K('+ctrl_l','+shift','+esc','-esc','-shift','-ctrl_l'),name='task manager'); tap('Daha çox'); tap('Keyfiyyət'); ev.clear(); tap('Yüksək'); ok('quality',dict(t='cfg',preset='high') in ev,ev); tap('Daha çox'); ok('quality shown',bool(find('Yüksək'))); tap('Sığdır'); ok('sheet closed',not find('Tapşırıqlar')); tap('Daha çox'); sh('input keyevent 4'); time.sleep(1); ok('back closes the sheet only',not find('Tapşırıqlar') and bool(find('Touchpad')))
    tap('Bağlantı haqqında'); img('pc_details'); ok('details',bool(find('401 KB/s')) and bool(find('5 / 5'))); tap('Bağlantı haqqında'); ctl['warn']=True; time.sleep(2.5); img('pc_warn'); ctl['warn']=False
    sh('true'); a,b=find('Touchpad'),find('Düymələr'); y=(a[1]+a[3])//2; x0,x1=(a[0]+a[2])//2,(b[0]+b[2])//2+30; sh(f'input motionevent DOWN {x0} {y}; sleep 2.3; input motionevent MOVE {x0+60} {y}; input motionevent MOVE {x0+150} {y}; input motionevent MOVE {x0+250} {y}; input motionevent MOVE {x1} {y}; input motionevent UP {x1} {y}'); time.sleep(1); n=nodes(); o=sorted(('Touchpad','Klaviatura','Düymələr','Mətn','Daha çox'),key=lambda t:find(t,n)[0]); ok('hold and drag moves a button',o[2]=='Touchpad',o); img('pc_moved'); go(56031,reset=False); n=nodes(); ok('... and stays there',sorted(('Touchpad','Klaviatura','Düymələr','Mətn','Daha çox'),key=lambda t:find(t,n)[0])==o)
    tap('Bağlantını kəs'); img('pc_close'); ok('asks before it disconnects',bool(find('Bəli, kəs'))); tap('Xeyr'); ctl['kick']=True; time.sleep(4); img('pc_lost'); ok('no buttons on the red screen',not find('Touchpad')); ctl['kick']=False; tap('Yenidən qoşul',7); ok('back after reconnect',bool(find('Touchpad')))
    sh('settings put system accelerometer_rotation 0; wm user-rotation lock 1; wm set-user-rotation lock 1; settings put system user_rotation 1'); time.sleep(3); P('rotation',sh('dumpsys window displays | grep -m3 -i rotation')); img('pc_land'); ns=nodes(); ok('sideways all inside',not inside(2340,1080,ns) and all(find(x,ns) for x in ('Touchpad','Klaviatura','Düymələr','Mətn','Daha çox','Bağlantını kəs')),inside(2340,1080,ns)); tap('Düymələr'); img('pc_land_keys'); did('End',K('+end','-end')); tap('Düymələr'); tap('Daha çox'); img('pc_land_more'); sh('input keyevent 4'); time.sleep(1); tap('Klaviatura',2.5); img('pc_land_kb'); did('Mətn',lambda g:any('Salam' in str(e) for e in g),name='text sideways with keyboard'); tap('Düymələr'); img('pc_land_kb_keys'); did('Tab',K('+tab','-tab'),name='Tab sideways with keyboard'); tap('Düymələr'); tap('Klaviatura',2); tap('Bağlantı haqqında'); img('pc_land_details'); sh('wm user-rotation lock 0; wm set-user-rotation lock 0; settings put system user_rotation 0'); time.sleep(3); img('pc_back')
def phone():
    go(56032); img('ph'); ns=nodes(); o=[find(x,ns) for x in ('Geri','Ana ekran','Tətbiqlər','Klaviatura','Daha çox')]; ok('phone order',all(o) and [b[0] for b in o]==sorted(b[0] for b in o),o); ok('all inside',not inside(1080,2340,ns),inside(1080,2340,ns))
    did('Geri',ph('back')); did('Ana ekran',ph('home')); did('Tətbiqlər',ph('recents'))
    tap('Daha çox'); img('ph_more'); ok('no touchpad, monitor, tasks',not any(find(x) for x in('Monitor','Tapşırıqlar','Touchpad'))); did('Səsi artır',ph('vol_up')); did('Səsi azalt',ph('vol_down')); did('Telefonun səsi',[dict(t='audio',on=False)]); img('ph_sound'); did('Telefonun səsi',[dict(t='audio',on=True)]); sh('input keyevent 4'); time.sleep(1)
    for t,a in (('Ekranı yandır','wake'),('Bildirişlər','notifications'),('Kilidlə','lock'),('Ekran şəkli','screenshot'),('Söndürmə','power')): tap('Daha çox'); did(t,ph(a))
    tap('Daha çox'); did('Mətni göndər',lambda g:any('Salam' in str(e) for e in g)); tap('Daha çox'); tap('Düymələr'); img('ph_keys'); did('Enter',K('+enter','-enter')); tap('Bağla'); ok('keys closed',not find('PgUp'))
    ev.clear(); sh('input tap 540 1000'); time.sleep(1); ok('touch reaches the picture',[e.get('t') for e in ev]==['move','down','up'],ev)
    H='Paneli bağla'; O='Paneli aç'; X='Bağlantını kəs'; D='Ana ekran'; ctr=lambda b:((b[0]+b[2])//2,(b[1]+b[3])//2)
    ns=nodes(); h,x=find(H,ns),find(X,ns); ok('button beside the cross',h and x and h[1]==x[1] and h[3]-h[1]==x[3]-x[1] and 0<x[0]-h[2]<50,(h,x)); p=find('Bağlantı haqqında',ns); ok('name does not touch the button',p[2]<h[0],p)
    ev.clear(); tap(H); img('ph_hidden'); ns=nodes(); ok('bar and name are gone, cross and button stay',not find(D,ns) and not find('Bağlantı haqqında',ns) and find(O,ns)==h and find(X,ns)==x,(find(O,ns),find(X,ns))); ok('nothing was sent to the other phone',ev==[],ev)
    ev.clear(); sh('input tap 200 2160'); time.sleep(1); ok('app at the bottom gets the touch',len(ev)==3 and ev[1].get('y',0)>.9,ev); ev.clear(); sh('input tap 540 2200'); time.sleep(1); ok('no line in the way any more',len(ev)==3 or api<30,ev)
    tap(X); ok('cross asks',bool(find('Bəli, kəs'))); tap('Xeyr'); go(56032,reset=False); ok('stays closed next time',not find(D) and bool(find(O))); tap(O); img('ph_open_again'); ok('opened with the same button',bool(find(D)) and bool(find('Bağlantı haqqında')))
    c=ctr(h); sh(f'input tap {c[0]} {c[1]}; input tap {c[0]} {c[1]}'); time.sleep(1.5); ok('two quick taps: open',bool(find(D))); sh(f'input tap {c[0]} {c[1]}; input tap {c[0]} {c[1]}; input tap {c[0]} {c[1]}'); time.sleep(1.5); ok('three quick taps: closed',not find(D)); tap(O)
    b=find(D); q=ctr(b); sh(f'input swipe {q[0]} {q[1]} {q[0]} {b[3]+90} 250'); time.sleep(1.5); ok('swipe closes too',not find(D)); tap(O)
    tap('Daha çox'); tap('Düymələr'); tap(H); ok('keys close with the bar',not find('PgUp')); tap(O); ok('... and do not come back',not find('PgUp') and bool(find(D)))
    tap('Klaviatura',2.5); img('ph_kb'); ok('phone: keyboard mark on',any(z[3] and z[1]=='Klaviatura' for z in nodes())); tap(H,1.5); img('ph_kb_hidden'); ok('closed over the keyboard',not find(D)); tap(O); tap('Klaviatura',2); ok('phone: keyboard closed',not any(z[3] and z[1]=='Klaviatura' for z in nodes()))
    ctl['land']=True; time.sleep(4); img('ph_land'); ns=nodes(); ok('sideways all inside',not inside(2340,1080,ns) and all(find(z,ns) for z in ('Geri',D,'Tətbiqlər','Klaviatura','Daha çox',H,X)),inside(2340,1080,ns)); did(D,ph('home'),name='home sideways'); h,x=find(H),find(X); ev.clear(); tap(H); img('ph_land_hidden'); ns=nodes(); ok('sideways closed, both stay in place',not find(D,ns) and find(O,ns)==h and find(X,ns)==x and ev==[],(h,find(O,ns),x,find(X,ns)))
    ctl['land']=False; time.sleep(4); img('ph_turned_hidden'); ok('turned while closed',not find(D) and bool(find(O))); ctl['land']=True; time.sleep(4); tap(O); ok('sideways opened',bool(find(D))); b=find(D); q=ctr(b); sh(f'input swipe {q[0]} {q[1]} {min(q[0]+230,2335)} {q[1]} 250'); time.sleep(1.5); ok('sideways swipe closes',not find(D)); tap(O)
    tap('Klaviatura',2.5); img('ph_land_kb'); ns=nodes(); ok('sideways + keyboard all inside',not inside(2340,1080,ns) and all(find(z,ns) for z in ('Geri',D,'Tətbiqlər','Klaviatura','Daha çox',H,X)),inside(2340,1080,ns)); did('Geri',ph('back'),name='back sideways with keyboard'); tap(H,1.5); img('ph_land_kb_hidden'); ok('... closed',not find(D) and bool(find(O))); tap(O); ok('... opened',bool(find(D))); tap('Klaviatura',2); ctl['land']=False; time.sleep(4); img('ph_back'); tap(H)
    ctl['kick']=True; time.sleep(4); img('ph_lost'); ns=nodes(); ok('no button on the red screen',not find(O,ns) and not find(X,ns)); ctl['kick']=False; tap('Yenidən qoşul',9); ok('closed after reconnect',not find(D) and bool(find(O))); tap(O)
def looks():
    for tag,x in (('light','--ei mode 2 --ei acc 1'),('grey_ru','--ei mode 1 --ei acc 3 --es lang ru')):
        go(56031,x); img('pc_'+tag); T='Клавиши' if 'ru' in x else 'Düymələr'; M='Ещё' if 'ru' in x else 'Daha çox'; tap(T); img('pc_keys_'+tag); go(56032,x); tap(M); img('ph_more_'+tag); sh('input keyevent 4'); time.sleep(1); img('ph_'+tag); tap('Закрыть панель' if 'ru' in x else 'Paneli bağla'); img('ph_hidden_'+tag)
    sh('wm density 600'); sh('settings put system font_scale 1.3'); go(56031); ns=nodes(); img('pc_big'); ok('288 dp, big letters: all inside',not inside(1080,2340,ns) and all(find(x,ns) for x in ('Touchpad','Klaviatura','Düymələr','Mətn','Daha çox')),inside(1080,2340,ns)); tap('Düymələr'); img('pc_keys_big'); go(56032); ns=nodes(); img('ph_big'); ok('288 dp phone: name, button, cross apart',not inside(1080,2340,ns) and find('Bağlantı haqqında',ns)[2]<find('Paneli bağla',ns)[0],find('Bağlantı haqqında',ns)); tap('Daha çox'); img('ph_more_big'); go(56031,'--ez anim false'); tap('Daha çox'); img('no_anim'); ok('without animations',bool(find('Tapşırıqlar'))); tap('Sığdır')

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

def update():
    P('installed',sh(f'dumpsys package {PK} | grep versionName')); sh(START); time.sleep(12); img('old_first')
    if 'Setup' in focus(): sh('input keyevent 4'); time.sleep(2)
    if 'Setup' in focus(): sh('input keyevent 4'); time.sleep(2)
    P('focus',focus()); b=text('⚙'); tapt('⚙'); img('old_settings'); tapt('Light',3); img('old_light'); sh('input keyevent 4'); time.sleep(1.5); sh('input keyevent 4') if 'Main' not in focus() else None; img('old_main')
    ed=[n for n in re.findall(r'<node [^>]*>',dump()) if 'EditText' in n]
    if ed:
        b=list(map(int,re.findall(r'\d+',re.search(r'bounds="([^"]*)"',ed[0])[1]))); sh(f'input tap {(b[0]+b[2])//2} {(b[1]+b[3])//2}'); time.sleep(1.5); sh('input text 10.0.2.2:56031'); time.sleep(1); sh('input keyevent 66'); time.sleep(3); img('old_typed')
        if 'Viewer' not in focus(): sh('input keyevent 111'); time.sleep(1); tapt('Connect',4)
        time.sleep(8); img('old_connected'); P(focus()); sh('input keyevent 4'); time.sleep(1); 
    sh(f'am force-stop {PK}'); time.sleep(1); sh(START); time.sleep(12); img('old_again'); n0=[n[0] for n in nodes() if re.fullmatch(r'[\d ]{9,13}',n[0])]; a=prefs(); P('old id on screen',n0,'pref files',{k:len(v) for k,v in a.items()})
    sh('mkdir -p /sdcard/Download/port2port/album; echo hello > /sdcard/Download/port2port/old.txt; echo x > /sdcard/Download/port2port/album/in.txt'); sh(f'am force-stop {PK}')
    P('install',subprocess.run('adb install -r '+APK,shell=True,capture_output=True).stdout.decode()[-200:]); P('now',sh(f'dumpsys package {PK} | grep versionName')); sh('appops set az.samir.remote PROJECT_MEDIA allow'); sh('pm grant az.samir.remote android.permission.POST_NOTIFICATIONS')
    film('upd_first'); time.sleep(5); img('upd_main'); n1=[n[0] for n in nodes() if re.fullmatch(r'[\d ]{9,13}',n[0])]; b=prefs(); M={'samir_remote':'p2p_app','samir_host':'p2p_host','samir_trust':'p2p_trust','samir_fx':'p2p_fx','samir_wizard':'p2p_wizard','samirbeam_devkey':'p2p_devkey'}; P('files now',sorted(b),'before',sorted(a)); ok('no settings file with the old name',not [f for f in b if 'samir' in f],sorted(b)); a={M.get(f[:-4],f[:-4])+'.xml':v for f,v in a.items()}; P('left in the app folder',sh('find /data/data/az.samir.remote /sdcard -iname *samir* 2>/dev/null')); ok('same id on the screen',n0 and n0==n1,(n0,n1))
    lost=[(f,k,v,b.get(f,{}).get(k)) for f in a for k,v in a[f].items() if b.get(f,{}).get(k)!=v]; ok('all settings, id, keys, devices the same',not lost and a,lost if len(str(lost))<600 else [x[:2] for x in lost]); P('new prefs',[(f,k) for f in b for k in b[f] if k not in a.get(f,{})])

def splash():
    test('--es open none --es lang en --ei mode 0'); time.sleep(2); sh('settings put system user_rotation 0')
    film('sp_dark'); img('sp_dark_main')
    test('--es open none --ei mode 2'); time.sleep(2); film('sp_light')
    sh(f'am force-stop {PK}'); time.sleep(1.5); sh(START)
    for k in range(7): img('spshot%d'%k)
    # skip by a touch
    sh(f'am force-stop {PK}'); time.sleep(2); sh('logcat -c'); sh(START+'; sleep 1.6; input tap 500 900; sleep 1.2'); time.sleep(1); f=focus(); P('skip log',*[l[-60:] for l in sh('logcat -d -v epoch -s SBTEST').splitlines()]); ok('a touch skips',('Main' in f or 'Setup' in f),f); img('sp_skipped')
    sh(f'am force-stop {PK}'); time.sleep(2); sh('logcat -c'); sh(START+'; sleep 1.6; input keyevent 62; sleep 1.2'); f=focus(); P(f,*[l[-60:] for l in sh('logcat -d -v epoch -s SBTEST').splitlines()]); time.sleep(.7); f=focus(); ok('a key skips',('Main' in f or 'Setup' in f),f)
    sh(f'am force-stop {PK}'); time.sleep(2); sh(START+'; sleep 1.6; input keyevent 4; sleep 2.5'); f=focus(); ok('back closes it',PK not in f,f); time.sleep(4); ok('... and nothing opens later',PK not in focus(),focus())
    sh(f'am force-stop {PK}'); time.sleep(2); sh(START+'; sleep 1.3; input keyevent 3; sleep 7'); f=focus(); ok('home during it: stays away',PK not in f,f); sh(START); time.sleep(3); f=focus(); ok('... and comes back with the program',('Main' in f),f); img('sp_back')
    sh(f'am force-stop {PK}'); time.sleep(2); sh(START+'; '+START+' -f 0x10000000; sleep 9'); f=focus(); ok('two starts',('Main' in f),f); P(sh(f'dumpsys activity activities | grep -c \'Hist.*{PK}\''))
    test('--es open none --ez anim false'); time.sleep(2); film('sp_noanim',secs=6)
    sh(f'am force-stop {PK}'); time.sleep(1); test('--es open none --ez broken true'); time.sleep(1); film('sp_broken',secs=7,pre=''); f=focus(); ok('broken film: goes on','Main' in f,f)
    sh(f'am force-stop {PK}'); test('--es open none --ez slow true'); time.sleep(1); film('sp_slow',secs=7,pre=''); f=focus(); ok('slow film: goes on','Main' in f,f)
    def turn(): time.sleep(1.8); sh(LAND)
    film('sp_turn',during=turn,secs=8); ok('turned during it: goes on','Main' in focus(),focus())
    for tag,x,w in (('film','true',4.6),('mid','true',2.6),('still','false',2.2)):
        sh(f'am force-stop {PK}'); test('--es open none --ez anim '+x); time.sleep(1.5); sh(f'am force-stop {PK}'); time.sleep(1); sh(START+'; '+LAND+f'; sleep {w}'); img('land_'+tag); f=focus(); P(f)
    time.sleep(5); img('sp_land_main'); ok('sideways: goes on','Main' in focus(),focus()); test('--es open none'); time.sleep(1); sh(PORT); time.sleep(3)
    for tag,s,d in (('fold','1812x2176',420),('tablet','1600x2560',320),('small','480x800',240),('old169','1080x1920',480),('square','1080x1120',420)):
        sh(f'wm size {s}; wm density {d}'); time.sleep(5); sh(f'am force-stop {PK}'); time.sleep(1.5); sh(START+'; sleep 4.2'); img('sp_'+tag); time.sleep(4)
    sh('wm size reset; wm density 480'); time.sleep(4)

def names():
    sh(f'am force-stop {PK}'); home(); sh('input swipe 540 1900 540 500 300'); time.sleep(3); img('drawer'); ok('name in the app list',bool(find('port2port')),''); home()
    for md in (0,1,2):
        for l in ('az','en','tr','ru') if md==0 else (('ru',) if md==1 else ('az','en')):
            sh(f'am force-stop {PK}'); test(f'--es open main --es lang {l} --ei mode {md} --ei acc {(0,3,1)[md]}'); time.sleep(5); img(f'main_{md}_{l}'); ns=nodes(); ok(f'title {md} {l}',bool(find('port2port',ns)),find('port2port',ns)); old=[n for n in ns if re.search('samir ?(beam|remote)',(n[0]+n[1]).lower())]; ok('no old name',not old,old)
            im=grab().crop((0,0,1080,420)); send(f'head_{md}_{l}',im)
    for l in ('az','ru'):
        test(f'--es open setup --es lang {l} --ei mode {0 if l=="az" else 2}'); time.sleep(4); img('wiz_'+l); sh('input swipe 540 1800 540 500 300'); time.sleep(1.5); img('wiz2_'+l); ns=nodes(); old=[n for n in ns if re.search('samir ?(beam|remote)',(n[0]+n[1]).lower())]; ok('wizard: no old name',not old,old)
    test('--es open main --es lang az'); time.sleep(4); b=text('⚙'); tapt('⚙'); img('settings_az'); sh('input swipe 540 2000 540 400 300'); time.sleep(1.5); img('settings2_az'); sh('input keyevent 4'); time.sleep(1.5); tapt('?'); img('help_az'); sh('input keyevent 4')
    sh('am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT salam'); time.sleep(4); img('share'); ok('share target',bool(find('port2port')) or bool(text('port2port')),''); home()

NAME=open('name.txt').read().strip()
def pointer():
    """the real pointer on the real Settings pages"""
    svc=PK+'/az.samir.remote.RemoteInputService'; sh('settings put secure enabled_accessibility_services '+svc+'; settings put secure accessibility_enabled 1'); time.sleep(12); sh('appops set az.samir.remote SYSTEM_ALERT_WINDOW allow')
    sh('appops set az.samir.remote SYSTEM_ALERT_WINDOW deny; appops set az.samir.remote POST_NOTIFICATION ignore'+('; pm revoke az.samir.remote android.permission.POST_NOTIFICATIONS' if api>=33 else ''))
    for tag,p in (('acc','acc'),('info','info'),('notif','notif'),('apps','apps')):
        test(f'--es open pointer --es page {p} --es lang az --ei mode {2 if tag=="apps" else 0}'); time.sleep(11 if tag!='apps' else 45); img('ptr_'+tag); P('pointer log',sh('logcat -d -s SBTEST | tail -3'))
        l=sh('logcat -d -s SBTEST'); r=re.findall(r'SHOW Rect\((\d+), (\d+) - (\d+), (\d+)\)',l)
        ns=nodes(); got=r and list(map(int,r[-1])); hit=[n[0] for n in ns if got and n[4]!=PK and n[0] and (tag in('info','notif') and api<33 or NAME in n[0].lower()) and n[2][1]>=got[1]-4 and n[2][3]<=got[3]+4]; ok('pointer frames port2port on '+tag,bool(hit),(got,hit)); test('--es open stop'); time.sleep(1); sh('logcat -c'); home()
    P('wizard log',sh(f'cat /data/data/{PK}/shared_prefs/samir_wizard.xml')[-1500:]); sh('pm grant az.samir.remote android.permission.POST_NOTIFICATIONS; appops set az.samir.remote POST_NOTIFICATION allow; appops set az.samir.remote SYSTEM_ALERT_WINDOW allow')
    # the wizard's own way: guide window over the Accessibility page
    sh('settings delete secure enabled_accessibility_services'); time.sleep(1); test('--es open guide --es lang az'); time.sleep(5); img('guide'); ns=nodes(); ok('Settings shows the new name',any(NAME in n[0].lower() and n[4]!=PK for n in ns),[n[0] for n in ns if n[4]!=PK][:12]); test('--es open stop'); time.sleep(1); home(); sh('settings put secure enabled_accessibility_services '+svc+'; settings put secure accessibility_enabled 1'); time.sleep(2)

def client():
    subprocess.run('adb forward tcp:5911 tcp:5900',shell=True); c=socket.create_connection(('127.0.0.1',5911),timeout=20); c.sendall(b'A'+struct.pack('>I',0)[:0]) if False else None; return c
def host():
    global api
    sh('mkdir -p /sdcard/Download/port2port/album; echo hello > /sdcard/Download/port2port/old.txt; echo x > /sdcard/Download/port2port/album/in.txt')
    if api>=30: sh('appops set --uid az.samir.remote MANAGE_EXTERNAL_STORAGE allow')
    else: sh('pm grant az.samir.remote android.permission.WRITE_EXTERNAL_STORAGE; pm grant az.samir.remote android.permission.READ_EXTERNAL_STORAGE')
    sh('pm grant az.samir.remote android.permission.RECORD_AUDIO'); sh(f'am force-stop {PK}'); test('--es open none --es lang az'); time.sleep(2); sh('am start -n az.samir.remote/.MainActivity --ez autostart true'); time.sleep(8); img('hosting'); P(focus()); 
    if text('Start now'): tapt('Start now',4)
    sh('cmd statusbar expand-notifications'); time.sleep(2.5); img('notif'); ok('notification with the new name',bool(text('port2port')),''); sh('cmd statusbar collapse'); time.sleep(1); home()
    c=client(); got={}
    def rx():
        try:
            while True: k=rd(c,1); d=rd(c,struct.unpack('>I',rd(c,4))[0]); got.setdefault(k,[]).append(d)
        except OSError: got['end']=1
    c.settimeout(None); threading.Thread(target=rx,daemon=True).start(); time.sleep(2.5); P('hello',got.get(b'N')); m(c,b'A',dict(v=3,name='Test PC')); time.sleep(5); img('ask'); b=text('İcazə ver'); b and tapt('İcazə ver',4); P('kinds',[k for k in got]); ok('connected to this phone',b'H' in got,'')
    def ls(p,q): got.pop(b'l',None); m(c,b'L',dict(req=q,path=p)); time.sleep(2.5); r=json.loads((got.get(b'l') or [b'{}'])[-1]); return r
    r=ls('',1); P('roots',[(e['n'],e['p']) for e in r.get('entries',[])]); inb=[e for e in r.get('entries',[]) if e['p'].endswith('/port2port')]; ok('new folder in the file window',len(inb)==1,''); ok('old folder is not there twice',not [e for e in r.get('entries',[]) if 'SamirRemote' in e['p']],'')
    if inb: r=ls(inb[0]['p'],2); ok('old files are in it',sorted(e['n'] for e in r['entries'])==['album','old.txt'],r.get('entries'))
    d=b'new file'; m(c,b'U',dict(fid=1,rel='got.txt',size=len(d))); m(c,b'u',struct.pack('>I',1)+d); m(c,b'V',dict(fid=1)); m(c,b'B',dict(batch=1)); time.sleep(3); P('answer',got.get(b'Y')); ok('received file',sh('cat /sdcard/Download/port2port/got.txt')=='new file',sh('ls -R /sdcard/Download'))
    sh('cmd statusbar expand-notifications'); time.sleep(2.5); img('notif_file'); ok('says where',bool(text('Download/port2port')),''); sh('cmd statusbar collapse')
    c.close(); time.sleep(1); sh('rm -rf /sdcard/Download/port2port /sdcard/Download/port2port'); test('--es open stophost'); time.sleep(1)


LANDAPP='am start -n az.samir.remote/.GameActivity'
def connect(h264,view=(1600,1600)):
    c=client(); got=dict(r=[],f=[],au=[],kinds=set(),st=[],info=None,view=view); seq=[0]
    def rx():
        try:
            while True:
                k=rd(c,1); d=rd(c,struct.unpack('>I',rd(c,4))[0]); t=time.time(); got['kinds'].add(k)
                if k==b'R': got['r'].append((t,json.loads(d)))
                elif k==b'S': got['st'].append(json.loads(d))
                elif k==b'H': got['info']=json.loads(d)
                elif k==b'N': got['n']=json.loads(d)
                elif k==b'F':
                    q,w,h,n=struct.unpack('>IHHH',d[:10]); o=10; pt=[]
                    for _ in range(n): x,y,l=struct.unpack('>HHI',d[o:o+8]); o+=8; pt.append((x,y,d[o:o+l])); o+=l
                    got['f'].append((t,w,h,pt)); m(c,b'a',struct.pack('>I',q))
                elif k==b'M':
                    q,key,w,h=struct.unpack('>IBHH',d[:9]); got['f'].append((t,w,h,None)); got['au'].append((t,key,w,h,d[9:])); m(c,b'a',struct.pack('>I',q))
        except OSError: got['end']=1
    c.settimeout(None); threading.Thread(target=rx,daemon=True).start(); time.sleep(2.5); m(c,b'A',dict(v=3,name='Test PC',dec=['jpeg','h264'] if h264 else ['jpeg'])); time.sleep(4); b=text('İcazə ver'); b and tapt('İcazə ver',2); time.sleep(2)
    m(c,b'E',dict(t='cfg',view=list(view))); return c,got
def orient():
    r=sh('dumpsys window displays | grep -m1 -o "cur=[0-9x]*"'); return tuple(map(int,re.findall(r'\d+',r))) if r else None
def pictures(got,t0,h264):
    """every picture since t0 as (time, image)"""
    out=[]
    if h264:
        a=[x for x in got['au']]; g=[]
        for x in a:
            if not g or g[-1][0][2:4]!=x[2:4]: g.append([])
            g[-1].append(x)
        for n,s in enumerate(g):
            if s[-1][0]<t0: continue
            open(f'/tmp/s{n}.h264','wb').write(b''.join(x[4] for x in s)); subprocess.run(f'rm -f /tmp/fr*.png; ffmpeg -v error -y -f h264 -i /tmp/s{n}.h264 -fps_mode passthrough /tmp/fr%05d.png',shell=True)
            import glob; fr=sorted(glob.glob('/tmp/fr*.png'))
            for x,f in zip(s,fr):
                if x[0]>=t0: im=Image.open(f).convert('RGB'); im.load(); out.append((x[0],im))
    else:
        cur=None
        for t,w,h,pt in got['f']:
            if cur is None or cur.size!=(w,h): cur=Image.new('RGB',(w,h))
            for x,y,j in pt: cur.paste(Image.open(io.BytesIO(j)).convert('RGB'),(x,y))
            if t>=t0: out.append((t,cur.copy()))
    return out
def kind(im):
    """what the picture shows of the game: 'true' = wide and filled, 'box' = the game small inside a tall picture, 'squeezed' = the tall picture in a wide one"""
    w,h=im.size; px=im.load(); near=lambda p,q: all(abs(a-b)<60 for a,b in zip(p,q)); game=(40,110,200)
    if w>h:
        if near(px[w//2,int(h*.12)],game) and near(px[w//2,int(h*.88)],game) and near(px[int(w*.12),h//2],game) and near(px[int(w*.88),h//2],game): return 'true'
        if near(px[int(w*.25),h//2],game) and not near(px[w//2,int(h*.12)],game): return 'squeezed'
        return 'other wide'
    if near(px[int(w*.12),h//2],game): return 'box' if not near(px[w//2,int(h*.1)],game) else 'full tall'
    return 'tall'
def share():
    svc=PK+'/az.samir.remote.RemoteInputService'; sh('wm size 720x1560; wm density 320; settings put secure enabled_accessibility_services '+svc+'; settings put secure accessibility_enabled 1'); time.sleep(3)
    sh('settings put system accelerometer_rotation 0; settings put system user_rotation 0')
    sh('pm grant az.samir.remote android.permission.RECORD_AUDIO'); sh(f'am force-stop {PK}'); test('--es open none --es lang az --ez soft true'); time.sleep(2); sh('settings put secure enabled_accessibility_services '+svc+'; settings put secure accessibility_enabled 1'); time.sleep(2); sh('am start -n az.samir.remote/.MainActivity --ez autostart true'); time.sleep(8)
    if text('Start now'): tapt('Start now',4)
    home(); P('accessibility',sh('dumpsys accessibility | grep -i -m3 \'Bound services\\|Enabled services\\|Crashed\''))
def hostrot():
    share()
    for h264 in (False,True):
        t='h264' if h264 else 'jpeg'; home(); c,got=connect(h264); P(t,'kinds',got['kinds'],'info',{k:got['info'].get(k) for k in('w','h','codec')} if got['info'] else None); ok(t+': connected',bool(got['info'])); time.sleep(3)
        ok(t+': codec',got['info'] and got['info'].get('codec')==t,got['info'] and got['info'].get('codec')); delays=[]; lag=[]
        for i in range(3):
            sh('logcat -c'); f0=len(got['f']); t0=time.time(); sh(LANDAPP); time.sleep(7); P('display',orient())
            off=time.time()-float(sh('date +%s.%N') or 0); lg=sh('logcat -d -s SBTEST'); L=[(round(int(a[1])/1000+off-t0,2),a[0],a[2]) for a in re.findall(r'(GAME|ROTATED|OPEN|IMAGE|GAMEDRAW|REAL) (\d{13}) ?(.*)',lg)]; P(t,i,'game',[x for x in L if x[1]=='GAME'],'turned seen',[x for x in L if x[1] in('ROTATED','OPEN')][:8]); P(t,i,'images',len([x for x in L if x[1]=='IMAGE']),[x[0] for x in L if x[1]=='IMAGE'][-3:],'game draws',[x[0] for x in L if x[1]=='GAMEDRAW'][-3:]); re_=[x[0] for x in L if x[1]=='REAL']; ro=[x[0] for x in L if x[1]=='ROTATED' and 'real Point(1560' in x[2]]; lag.append(round(ro[0]-re_[0],2) if re_ and ro else None); P(t,i,'host says',re.findall(r'HOST (.*)',lg))
            r=[(round(x-t0,2),y['w'],y['h']) for x,y in got['r'] if x>t0]; ps=[(round(x-t0,3),kind(im),im.size) for x,im in pictures(got,t0,h264)]; seq=[]
            for x in ps:
                if not seq or seq[-1][1:]!=x[1:]: seq.append(x)
            P(t,i,'size messages',r); P(t,i,'pictures',seq); box=[x for x in ps if x[1]=='box']; tr=[x for x in ps if x[1]=='true']
            ok(t+f' {i}: one size message, wide',len(r)==1 and r[0][1]>r[0][2],r); ok(t+f' {i}: ends with a true wide picture',ps and ps[-1][1]=='true',ps[-1:]); ok(t+f' {i}: no squeezed picture',not any(x[1]=='squeezed' for x in ps),[x for x in ps if x[1]=='squeezed'][:3])
            if box and tr: delays.append(round(tr[0][0]-box[0][0],2))
            else: delays.append(0)
            if i==0 and ps: im=pictures(got,t0,h264)[-1][1]; send('host_'+t,im)
            # a touch in the wide picture arrives where it belongs
            sh('logcat -c'); m(c,b'E',dict(t='move',x=.25,y=.8)); m(c,b'E',dict(t='down',b='left',x=.25,y=.8)); time.sleep(.1); m(c,b'E',dict(t='up',b='left',x=.25,y=.8)); time.sleep(2); g=re.findall(r'touch 0 ([\d.]+) ([\d.]+)',sh('logcat -d -s SBTEST')); P(t,i,'touch',g); ok(t+f' {i}: a touch lands in the wide game',g and abs(float(g[-1][0])-.25)<.09 and abs(float(g[-1][1])-.8)<.09,g)
            t1=time.time(); home(); time.sleep(4); r=[(round(x-t1,2),y['w'],y['h']) for x,y in got['r'] if x>t1]; ok(t+f' {i}: back upright',len(r)==1 and r[0][1]<r[0][2] and got['f'][-1][1]<got['f'][-1][2],(r,got['f'][-1][1:3]))
        P(t,'SMALL PICTURE SHOWN FOR',delays); P(t,'TURN NOTICED AFTER (s)',lag)
        t0=time.time()
        for i in range(9): sh(f'settings put system user_rotation {1-i%2}'); time.sleep(.35)
        time.sleep(3); o=orient(); w,h=got['f'][-1][1:3]; ok(t+': 9 quick turns, the last size is right',o and (o[0]>o[1])==(w>h),(o,(w,h),[(round(x-t0,2),y['w'],y['h']) for x,y in got['r'] if x>t0])); ok(t+': still connected',not got.get('end')); sh('settings put system user_rotation 0'); time.sleep(3); ok(t+': still the same codec',(got['st'] or [{}])[-1].get('codec')==t,(got['st'] or [{}])[-1].get('codec')); c.close(); time.sleep(3)
        for i in range(4):      # somebody connects while the game already runs
            sh('logcat -c'); sh(LANDAPP); time.sleep(4); t0=time.time(); c,got=connect(h264); time.sleep(6); ps=[(round(x-t0,1),kind(im),im.size) for x,im in pictures(got,t0,h264)]; ok(t+f' connected while sideways {i}',ps and ps[-1][1]=='true',(ps[-1:],orient())); P('late log',re.findall(r'(?:LATE\? \d+ (?:true|false true).*|ROTATED.*|OPEN.*|REAL.*|HOST.*)',sh('logcat -d -s SBTEST'))[:16]); send('late_'+t,pictures(got,t0,h264)[-1][1]); home(); time.sleep(4); w,h=got['f'][-1][1:3]; ok(t+f' ... then upright {i}',w<h,(w,h)); c.close(); time.sleep(3)
    P('app log',sh('logcat -d | grep -i "samir.remote\|H.264" | tail -5')[-700:])

vid=dict(on=False,l=False,c=None,n=0)
AU={False:open('p.h264','rb').read(),True:open('l.h264','rb').read()}
def one2(c):
    try:
        c.settimeout(.7)
        try:
            if c.recv(1,socket.MSG_PEEK)==b'\x16': c.close(); return
        except socket.timeout: pass
        c.settimeout(None); m(c,b'N',dict(v=3,nonce='00'*32,salt='',need_pw=False,ask=False,name='V2352A',phone=True,h264v=2)); k=rd(c,1); d=rd(c,struct.unpack('>I',rd(c,4))[0])
        if k==b'P': m(c,b'p',dict(name='V2352A',busy=False)); c.close(); return
        P('viewer decodes',json.loads(d).get('dec')); m(c,b'H',dict(monitors=[dict(w=720,h=1600)],monitor=0,w=720,h=1600,name='V2352A',phone=True,codec='h264')); vid['c']=c
        def send():
            last=False; q=0
            try:
                while True:
                    l=vid['l']; w,h=(1600,720) if l else (720,1600); q+=1
                    if l!=last: m(c,b'R',dict(monitor=0,w=w,h=h)); last=l
                    m(c,b'M',struct.pack('>IBHH',q,1,w,h)+AU[l])
                    if q%10==0: m(c,b'S',dict(rtt=50,fps=10,kbps=100,lvl=5,lvls=5,codec='h264'))
                    time.sleep(.1)
            except OSError: pass
        threading.Thread(target=send,daemon=True).start()
        while True:
            k=rd(c,1); d=rd(c,struct.unpack('>I',rd(c,4))[0])
            if k==b'E':
                e=json.loads(d)
                if e.get('t') not in('ping',): ev.append(e)
    except Exception: pass
def serve2():
    s=socket.socket(); s.setsockopt(socket.SOL_SOCKET,socket.SO_REUSEADDR,1); s.bind(('0.0.0.0',56033)); s.listen(5)
    while True: c,_=s.accept(); threading.Thread(target=one2,args=(c,),daemon=True).start()
threading.Thread(target=serve2,daemon=True).start()
def viewrot():
    sh('wm size reset; wm density 480; settings put system accelerometer_rotation 0; settings put system user_rotation 0')
    def touches(n):
        W,H=grab().size; bad_=[]
        for x,y in((.3,.4),(.7,.6),(.4,.7)):
            ev.clear(); sh(f'input tap {int(W*x)} {int(H*y)}'); time.sleep(.8); g=[e for e in ev if e.get('t') in('down','up')]
            if not(len(g)==2 and abs(g[0]['x']-x)<.06 and abs(g[0]['y']-y)<.06): bad_.append((x,y,g))
        ok(n+': touches land',not bad_,bad_)
    for t,port in(('jpeg',56032),('h264',56033)):
        def land(v):
            if port==56032: ctl['land']=v
            else: vid['l']=v
        vid['l']=False; go(port); 
        for i in range(2):
            im=grab(); ok(f'{t} {i}: upright',im.size[0]<im.size[1],im.size); img(f'v_{t}_p'); land(True); t0=time.time(); e=wait2(lambda:grab().size[0]>grab().size[1],8); P(t,i,'wide after',round(time.time()-t0,1)); time.sleep(2); im=grab(); W,H=im.size; img(f'v_{t}_l'); ok(f'{t} {i}: the controlling phone is sideways',W>H,im.size)
            g=im.convert('L'); w=[x for x in range(0,W,8) if max(g.getpixel((x,int(H*f))) for f in(.3,.5,.7))>30]; ok(f'{t} {i}: large',w and (w[-1]-w[0])/W>.85,(w and (w[0],w[-1]),W)); touches(f'{t} {i} sideways'); land(False); time.sleep(4); ok(f'{t} {i}: back upright',grab().size[0]<grab().size[1]); touches(f'{t} {i} upright')
        for i in range(9): land(i%2==0); time.sleep(.4)
        time.sleep(4); im=grab(); ok(t+': 9 quick turns: sideways',im.size[0]>im.size[1],im.size); img(f'v_{t}_quick'); touches(t+' after quick turns'); land(False); time.sleep(3)
        # auto-rotate on, user holds it upright: still turns
    sh('am force-stop '+PK)
def wait2(f,t):
    e=time.time()+t
    while time.time()<e:
        if f(): return True
        time.sleep(.2)
APK='/tmp/x/app/build/outputs/apk/release/app-release.apk'
import os
parts=open('parts.txt').read().split() if os.path.exists('parts.txt') else ['update','splash','names','pointer','host','pc','phone','looks']
for f in [globals()[x] for x in parts]:
    P('=====',f.__name__)
    try: f()
    except Exception:
        import traceback; bad[0]+=1; P('PART FAILED',f.__name__,traceback.format_exc()[-700:]); img('failed_'+f.__name__)
P('crashes',sh('logcat -d -b crash')[-900:]); P('bad',bad[0])
