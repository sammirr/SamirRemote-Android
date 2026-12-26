import hashlib,hmac,os
_a=sys.argv; sys.argv=['x','127.0.0.1','5911','test-pass-123','/tmp/inb']; import ct as R; sys.argv=_a
PW='test-pass-123'; salt=bytes(range(16)); KEY=hashlib.pbkdf2_hmac('sha256',PW.encode(),salt,200000)
K1,K2,K3=R.EcKey(),R.EcKey(),R.EcKey(); SP=f'/data/data/{PK}/shared_prefs'
def put(name,d):
    x="<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n"+''.join(f'<boolean name="{k}" value="{str(v).lower()}" />\n' if isinstance(v,bool) else f'<string name="{k}">{v}</string>\n' for k,v in d.items())+'</map>'
    open('/tmp/p.xml','w').write(x); subprocess.run(f'adb push /tmp/p.xml /data/local/tmp/p.xml',shell=True,capture_output=True)
    sh(f'mkdir -p {SP}; cp /data/local/tmp/p.xml {SP}/{name}.xml; U=\\$(stat -c %u /data/data/{PK}); chown -R \\$U:\\$U {SP}; chmod 660 {SP}/{name}.xml; restorecon -R {SP}')
def hosting(name='hosting'):
    sh(f'am force-stop {PK}'); time.sleep(1); sh('input keyevent 224'); sh('am start -n az.samir.remote/.MainActivity --ez autostart true'); time.sleep(9)
    for t in ('Start now','Start','Entire screen'):
        if text(t) and 'MediaProjection' in focus(): tapt(t,3)
    f=sh('dumpsys activity services az.samir.remote | grep -c HostService'); img(name); P('host service',f,focus())
def visit(key=None,pw=PW,again=False,name='Samir Computer',relay=None,kind='pc',wait=45,during=None,keep=False):
    """a visitor like the Windows program; during() runs while the phone asks. -> (asked, kind, answer, channel)"""
    if relay:
        s=socket.create_connection(('31.57.156.77',443),timeout=15); s.sendall(f'SBEAM1 JOIN {relay}\n'.encode()); l=b''
        while not l.endswith(b'\n'): l+=s.recv(1)
        if not l.startswith(b'OK'): return False,l,{},None
        import ssl; ctx=ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT); ctx.check_hostname=False; ctx.verify_mode=ssl.CERT_NONE; ch=R.Ch.__new__(R.Ch); ch.s=ctx.wrap_socket(s,server_hostname='port2port'); ch.tls_fp=None
    else:
        subprocess.run('adb forward tcp:5911 tcp:5900',shell=True,capture_output=True); ch=R.Ch(True)
    k,d=ch.recv(15); h=R.jl(d); mac=''
    if pw and h.get('need_pw'): kk=hashlib.pbkdf2_hmac('sha256',pw.encode(),bytes.fromhex(h['salt']),200000); mac=hmac.new(kk,bytes.fromhex(h['nonce']),hashlib.sha256).hexdigest()
    a=dict(mac=mac,name=name,v=3,dec=['jpeg'])
    if key: a.update(dpub=key.spki.hex(),dsig=key.sign(R.trust_msg(h['nonce'],h.get('hid',''))).hex(),dkind=kind)
    if again: a['again']=True
    ch.send(b'A',a); k,d=ch.recv(20); q=k==b'Q'
    if q:
        if during: threading.Thread(target=during,daemon=True).start()
        k,d=ch.recv(wait)
    if not keep: ch.close(); time.sleep(1.5)
    return q,k,R.jl(d),ch
TR='Bu cihaza etibar et'
def ans(tag,trust=False,what='İcazə ver',w=2.5):
    def f():
        try:
            time.sleep(w); ns=nodes(); P(tag,'window',focus(),'texts',[n[0] for n in ns if n[4]==PK and n[0]][:9]); img(tag); tb=text(TR,ns); st[tag]=(bool(tb),text('icazə ver',ns) or text(what,ns))
            if trust and tb: sh(f'input tap {tb[0]+45} {(tb[1]+tb[3])//2}'); time.sleep(.7); img(tag+'_ticked')
            ns=nodes(); b=[n for n in ns if n[0].strip().lstrip('✓✕ ').strip()==what]
            if b: b=b[-1][2]; sh(f'input tap {(b[0]+b[2])//2} {(b[1]+b[3])//2}')
            else: P('no button',what)
        except Exception as e: P('ans',repr(e))
    return f
st={}
def hp(): return prefs().get('p2p_host.xml',{})
def diag(): return re.sub('&#10;',' / ',sh(f'grep diag_log {SP}/p2p_app.xml'))[:900]
def upd_mode():
    """18.2 with a password -> the bug; then the update"""
    P(sh(f'dumpsys package {PK} | grep versionName')); sh(START); time.sleep(10); sh(f'am force-stop {PK}'); time.sleep(1)
    put('p2p_host',dict(mode='password',salt=salt.hex(),key=KEY.hex(),lang='az')); put('p2p_app',dict(wizard_auto=False,tp_hint=True)); put('p2p_fx',dict(sounds=False,anim=False))
    sh('pm grant az.samir.remote android.permission.POST_NOTIFICATIONS; pm grant az.samir.remote android.permission.RECORD_AUDIO')
    hosting('old_hosting'); q,k,d,ch=visit(K1,keep=True); time.sleep(3); img('old_connected'); ok('18.2: BUG reproduced: right password = connected, nobody asked',not q and k==b'H',(q,k)); ch.close(); time.sleep(2)
    sh(f'am force-stop {PK}'); P(subprocess.run('adb install -r '+APK,shell=True,capture_output=True).stdout.decode()[-100:]); 
def ask():
    if not hp().get('key'):
        sh(START); time.sleep(10); sh(f'am force-stop {PK}'); put('p2p_host',dict(mode='password',salt=salt.hex(),key=KEY.hex(),lang='az')); put('p2p_app',dict(wizard_auto=False,tp_hint=True)); put('p2p_fx',dict(sounds=False,anim=False)); sh('pm grant az.samir.remote android.permission.POST_NOTIFICATIONS; pm grant az.samir.remote android.permission.RECORD_AUDIO')
    hosting(); P('host prefs',{a:b for a,b in hp().items() if a not in('key','salt')}); ok('the update changed the mode once','both' in hp().get('mode',''),hp().get('mode'))
    q,k,d,_=visit(K1,during=ans('deny',what='Rədd et')); ok('asked, trust box offered',q and st.get('deny',(0,))[0],st); ok('denied: rejected',k==b'X' and d.get('code')=='rejected',d)
    q,k,d,_=visit(K1,pw='wrong-one'); ok('wrong password never asks',not q and d.get('code')=='bad_pw' and 'Approve' not in focus(),d)
    q,k,d,_=visit(K1,during=ans('once')); ok('allowed once: not trusted',q and k==b'H' and d.get('trusted') is False,d.get('trusted'))
    q,k,d,_=visit(K1,again=True); ok('line broke, comes back: not asked',not q and k==b'H'); 
    t=time.time(); q,k,d,_=visit(K1); t=time.time()-t; ok('next time asked again; no answer for 30 s = not connected',q and k==b'X' and 28<t<40,(d,t)); time.sleep(1); ok('window went away by itself','Approve' not in focus(),focus())
    home(); q,k,d,_=visit(K1,during=ans('trust_home',True,w=4)); ok('over the home screen; trust ticked: trusted',q and k==b'H' and d.get('trusted') is True,(k,d.get('trusted'),focus())); P(diag())
    q,k,d,_=visit(K1,pw=None); ok('next time: no password, not asked',not q and k==b'H' and d.get('trusted') is True,(q,k,d if k==b'X' else ''))
    q,k,d,_=visit(K1,pw='old-password'); ok('... also with an old password',not q and k==b'H')
    hosting('hosting2'); q,k,d,_=visit(K1,pw=None); ok('... after the app was started again',not q and k==b'H'); ok('mode still both','both' in hp().get('mode',''))
    # other ways to be asked
    svc=PK+'/az.samir.remote.RemoteInputService'
    sh('appops set az.samir.remote USE_FULL_SCREEN_INTENT deny'); home()
    q,k,d,_=visit(K2,name='Telefon 2',kind='phone',during=ans('noscreen',w=4)); P('no full screen, no control:',q,k,focus()); P(diag())
    def shade():
        time.sleep(3); img('n_headsup'); sh('cmd statusbar expand-notifications'); time.sleep(2); img('n_shade'); ns=nodes(); b=text('etibar etmək',ns) or text('qoşulmaq istəyir',ns); P('shade',[n[0] for n in ns if n[0]][:20]); st['n']=b
        if b: sh(f'input tap {(b[0]+b[2])//2} {(b[1]+b[3])//2}'); time.sleep(1.5); ans('n_opened',True)()
        else: sh('cmd statusbar collapse'); time.sleep(1); ans('n_opened',True,w=0)()
    home(); q,k,d,_=visit(K2,name='Telefon 2',kind='phone',during=shade); ok('through the notification: opened, ticked, trusted',q and k==b'H' and d.get('trusted') is True,(q,k,d.get('code'),d.get('trusted'))); sh('cmd statusbar collapse')
    sh('settings put secure enabled_accessibility_services '+svc+'; settings put secure accessibility_enabled 1'); time.sleep(8); home()
    q,k,d,_=visit(K3,name='Noutbuk',during=ans('panel',True,w=5)); ok('control on: asked and trusted',q and k==b'H' and d.get('trusted') is True,(q,k,d.get('trusted'))); P(diag())
    # locked
    sh('appops set az.samir.remote USE_FULL_SCREEN_INTENT allow'); sh('locksettings set-pin 1234'); K=R.EcKey(); sh('input keyevent 26'); time.sleep(3); P('screen',sh('dumpsys power | grep mWakefulness='),sh('dumpsys activity services az.samir.remote | grep -c HostService'))
    def locked():
        time.sleep(4); P('locked',sh('dumpsys power | grep mWakefulness='),focus()); img('locked'); ns=nodes(); st['lock']=bool(text(TR,ns)); b=text('✓',ns)
        if b: sh(f'input tap {(b[0]+b[2])//2} {(b[1]+b[3])//2}')
    q,k,d,_=visit(K,name='Kilidli',during=locked); ok('screen off and locked: asked, allowed, no trust box',q and k==b'H' and not st.get('lock') and d.get('trusted') is False,(q,k,st.get('lock'),d.get('trusted')))
    sh('input keyevent 224; input keyevent 82'); time.sleep(1.5); sh('input text 1234; input keyevent 66'); time.sleep(2); sh('locksettings clear --old 1234'); time.sleep(1); sh('input keyevent 82; wm dismiss-keyguard'); time.sleep(2)
    # relay
    sh('input keyevent 3; wm dismiss-keyguard; am start -n az.samir.remote/.MainActivity'); time.sleep(4); later(); img('for_id'); n=[x[0] for x in nodes() if re.fullmatch(r'\d{3} \d{3} \d{3}',x[0])]; ID=n and n[0].replace(' ',''); KR=R.EcKey()
    ok('ID read',bool(ID))
    if ID:
        q,k,d,_=visit(KR,relay=ID,during=ans('relay',True)); ok('by ID through the relay: asked, trusted',q and k==b'H' and d.get('trusted') is True,(q,k,d.get('code'))); time.sleep(2)
        q,k,d,_=visit(KR,pw=None,relay=ID); ok('by ID: no password, not asked',not q and k==b'H',(q,k,d.get('code'))); time.sleep(1); q,k,d,_=visit(KR,pw=None); ok('the same device by IP too',not q and k==b'H')
def shot_scroll(tag): img(tag); sh('input swipe 540 1700 540 700 300'); time.sleep(1.2); img(tag+'_2')
def later():
    if text('Sonra') : tapt('Sonra',1.5)
def gear():
    later(); b=text('⚙'); sh(f'input tap {(b[0]+b[2])//2} {(b[1]+b[3])//2}' if b else 'input tap 962 222'); time.sleep(2.5)
def openset():
    sh('am force-stop az.samir.remote') if not sh('dumpsys activity services az.samir.remote | grep HostService') else None
    sh('input keyevent 3; am start -n az.samir.remote/.MainActivity'); time.sleep(3.5); later()
    if not find('Qəbul rejimi') and not text('SƏS VƏ'): gear()
def row(t):
    for _ in range(5):
        if find(t): return tapt(t,2)
        sh('input swipe 540 1700 540 900 300'); time.sleep(1)
    ok('row '+t,False); img('norow')
def ui():
    openset(); 
    for _ in range(3):
        if find('Qəbul rejimi'): break
        sh('input swipe 540 1700 540 900 300'); time.sleep(1)
    img('set_row'); row('Qəbul rejimi'); img('set_modes'); ok('three modes',all(find(x) for x in ('Soruş','Şifrə + icazə','Yalnız şifrə'))); tap('Yalnız şifrə',2); img('set_only'); ok('password only is chosen','>password<' in hp().get('mode',''),hp().get('mode'))
    sh('cmd statusbar expand-notifications'); time.sleep(2); img('only_notif'); sh('cmd statusbar collapse'); time.sleep(1)
    K=R.EcKey(); q,k,d,_=visit(K); ok('password only: connected without a question',not q and k==b'H'); hosting('h3'); ok('the choice stays after a restart','>password<' in hp().get('mode',''),hp().get('mode')); q,k,d,_=visit(K); ok('... and works',not q and k==b'H')
    openset(); row('Etibarlı cihazlar'); shot_scroll('trusted'); b=[n for n in nodes() if n[0]=='Sil']; P('remove buttons',len(b))
    q,k,d,ch=visit(K1,pw=None,keep=True); ok('trusted is in',k==b'H'); 
    openset(); row('Etibarlı cihazlar'); sh('input swipe 540 1700 540 700 300'); time.sleep(1); ns=nodes(); y=text('Samir Computer',ns); b=[n[2] for n in ns if n[0]=='Sil' and y and abs((n[2][1]+n[2][3])/2-(y[1]+y[3])/2)<110]
    if b: b=b[0]; sh(f'input tap {(b[0]+b[2])//2} {(b[1]+b[3])//2}'); time.sleep(1.5); img('remove'); b=[n[2] for n in nodes() if n[0] in('Sil','SİL','SIL')]; b=b[-1]; sh(f'input tap {(b[0]+b[2])//2} {(b[1]+b[3])//2}'); time.sleep(1.5)
    else: ok('remove button',False,y)
    got=b''; e=time.time()+12
    try:
        while got!=b'X' and time.time()<e: got,dd=ch.recv(5)
    except Exception as e: P(repr(e))
    ok('removed: thrown out at once',got==b'X'); ch.close(); time.sleep(1); sh('input keyevent 4'); time.sleep(1); row('Qəbul rejimi'); tap('Şifrə + icazə',2); ok('back to both','>both<' in hp().get('mode',''),hp().get('mode')); q,k,d,_=visit(K1,pw=None); ok('removed device without password: refused',d.get('code')=='trust_revoked',d); q,k,d,_=visit(K1,during=ans('removed',what='Rədd et')); ok('... with password: asked again',q and k==b'X')
    openset(); row('Qəbul rejimi'); tapt('Şifrəni dəyiş',2.5); img('set_pw')
    for l in ('tr','ru','en'):
        sh('input keyevent 4;input keyevent 4;input keyevent 4;input keyevent 4'); test(f'--es open main --es lang {l}'); time.sleep(4); gear(); t={'tr':'Kabul modu','ru':'Режим приёма','en':'Accept mode'}[l]; row(t); img('modes_'+l)
    test('--es open none --es lang az'); time.sleep(1); home()
def wiz():
    test('--es open setup --es lang az'); time.sleep(5); shot_scroll('wiz')
fake=dict(trusted=set(),mode='ask',log=[]); HID='ab'*16; FS=bytes(16); FK=hashlib.pbkdf2_hmac('sha256',b'right-pass-1',FS,200000)
def fserve(port,name):
    s=socket.socket(); s.setsockopt(socket.SOL_SOCKET,socket.SO_REUSEADDR,1); s.bind(('0.0.0.0',port)); s.listen(9)
    def one(c):
        try:
            c.settimeout(.8)
            try:
                if c.recv(1,socket.MSG_PEEK)==b'\x16': c.close(); return
            except socket.timeout: pass
            c.settimeout(None); nonce=os.urandom(32); m(c,b'N',dict(v=3,nonce=nonce.hex(),salt=FS.hex(),need_pw=True,ask=True,name=name,phone=True,trust=True,hid=HID,sig=2,h264v=2)); k=rd(c,1); d=rd(c,struct.unpack('>I',rd(c,4))[0])
            if k==b'P': m(c,b'p',dict(name=name,busy=False)); c.close(); return
            a=json.loads(d); good=hmac.new(FK,nonce,hashlib.sha256).hexdigest()==a.get('mac'); e=dict(port=port,good=good,nopw=a.get('mac')=='',again=a.get('again'),key=bool(a.get('dpub')),q=False); fake['log'].append(e); tr=a.get('dpub') in fake['trusted']
            if not tr:
                if a.get('mac')=='': m(c,b'X',dict(code='trust_revoked',msg='')); c.close(); return
                if not good: m(c,b'X',dict(code='bad_pw',msg='')); c.close(); return
                if not a.get('again') or fake['mode']=='deny':
                    e['q']=True; m(c,b'Q',{}); time.sleep(fake.get('wait',6))
                    if fake['mode']=='deny': m(c,b'X',dict(code='rejected',msg='')); c.close(); return
                    if fake['mode']=='trust': fake['trusted'].add(a['dpub']); tr=True
            im=Image.open('t_phone.jpg'); w,h=im.size; b=io.BytesIO(); im.save(b,'JPEG'); m(c,b'H',dict(monitors=[dict(w=w,h=h)],monitor=0,w=w,h=h,name=name,phone=True,codec='jpeg',trusted=tr)); fake['cur']=c; q=0
            while True: q+=1; pic(c,q,b.getvalue(),w,h) if q%4==1 else None; m(c,b'S',dict(rtt=20,fps=9,kbps=99,lvl=5,lvls=5,codec='jpeg')); time.sleep(.5)
        except Exception: pass
    while True: c,_=s.accept(); threading.Thread(target=one,args=(c,),daemon=True).start()
def view(port,w=9,host='10.0.2.2'): fake['log'].clear(); test(f'--es open viewer --ei port {port} --es host {host}'); time.sleep(w)
def leave(): sh(f'am force-stop {PK}'); time.sleep(1.5)
def pwbox(): ns=nodes(); return bool(text('Şifrəni yadda saxla',ns))
def typepw(p,w=3): [sh('input text '+x) for x in p]; time.sleep(2); sh('input keyevent 66'); time.sleep(w)
def viewer():
    """this phone as the visitor"""
    for p,n in((56041,'POCO C71'),(56042,'POCO C71')): threading.Thread(target=fserve,args=(p,n),daemon=True).start()
    fake['mode']='deny'; view(56041); img('v_box'); ok('unknown there: password box',pwbox()); typepw('right-pass-1',4); img('v_waiting'); ok('waiting for "Allow" is said',bool(text('İcazə ver')) and bool(text('gözləyirik'))); time.sleep(6); img('v_denied'); ok('not allowed is said',bool(text('icazə vermədi')))
    fake['mode']='allow'; fake['log'].clear(); tapt('Yenidən cəhd et',5); ok('try again: the password is not asked again',not pwbox(),fake['log']); time.sleep(7); img('v_in'); ok('connected',fake['log'] and fake['log'][-1]['good'],fake['log'])
    fake['log'].clear(); c=fake['cur']; c.shutdown(2); time.sleep(12); img('v_back'); ok('line broke: comes back by itself and says so',fake['log'] and fake['log'][-1]['again'] is True and not fake['log'][-1]['q'],fake['log']); leave()
    fake['mode']='trust'; view(56041,16); ok('new start: says nothing about "again"',fake['log'] and not fake['log'][-1]['again'] and fake['log'][-1]['q'],fake['log']); ok('trusted now',len(fake['trusted'])==1); leave()
    view(56041); ok('trusted: no box, no question',not pwbox() and fake['log'] and fake['log'][-1]['nopw'] and not fake['log'][-1]['q'],fake['log']); img('v_trusted'); leave()
    view(56042); ok('the same phone by another address: no box either',not pwbox() and fake['log'] and fake['log'][-1]['nopw'],fake['log']); img('v_other'); leave()
    fake['trusted'].clear(); view(56042); img('v_revoked'); ok('trust removed there: password box',pwbox() and fake['log'][0]['nopw'],fake['log']); fake['mode']='allow'; typepw('right-pass-1',12); ok('... and in',fake['log'][-1]['good'],fake['log']); leave()
    view(56041,14); ok('no trust any more: not tried without a password in vain more than once',sum(x['nopw'] for x in fake['log'])<=1,fake['log']); leave()
def base():
    sh(START); time.sleep(10); sh(f'am force-stop {PK}'); put('p2p_host',dict(mode='password',salt=salt.hex(),key=KEY.hex(),lang='az')); put('p2p_app',dict(wizard_auto=False,tp_hint=True)); put('p2p_fx',dict(sounds=False,anim=False)); sh('pm grant az.samir.remote android.permission.POST_NOTIFICATIONS; pm grant az.samir.remote android.permission.RECORD_AUDIO'); hosting()
def left():
    """the window is left without an answer: the notification is back, a tap opens the window again"""
    def f():
        time.sleep(5); img('w_open'); sh('input keyevent 3'); time.sleep(2.5); img('w_left'); sh('cmd statusbar expand-notifications'); time.sleep(2); ns=nodes(); b=text('qoşulmaq istəyir',ns); st['back']=bool(b); sh(f'input tap {(b[0]+b[2])//2} {(b[1]+b[3])//2}'); ans('w_again',True,w=2)()
    q,k,d,_=visit(K1,during=f); ok('left the window: the notification is back, a tap opens it, trusted',q and k==b'H' and st.get('back') and d.get('trusted') is True,(k,d.get('code'),st.get('back'),d.get('trusted'))); sh('cmd statusbar collapse')
def self_():
    """phone to phone for real: this phone calls itself by its ID through the relay, then by IP"""
    hosting('self'); later(); n=[x[0] for x in nodes() if re.fullmatch(r'\d{3} \d{3} \d{3}',x[0])]; ID=n[0].replace(' ',''); sh(f'rm -f {SP}/p2p_trust.xml'); sh('cat /dev/null')
    test(f'--es open viewer --ei port 5900 --es host {ID}'); time.sleep(9); img('s_box'); ok('password box',pwbox()); typepw(PW,3); ok('this phone asks',bool(text(TR))); ans('s_allow',True,w=0)(); time.sleep(9); img('s_in'); P('viewer',focus()); P(diag())
    sh('input keyevent 4'); time.sleep(1.5); img('s_leave'); b=text('Bəli'); b and tapt('Bəli',4); time.sleep(3)
    for h in (ID,'127.0.0.1'): test(f'--es open viewer --ei port 5900 --es host {h}'); time.sleep(10); img('s_again'); ns=nodes(); ok('again by '+('ID' if h==ID else 'IP')+': no box, no question',not text('Şifrəni yadda',ns) and not text(TR,ns) and bool(text('Ana ekran',ns)),[n[0] or n[1] for n in ns][:8]); P(diag()[:420]); sh('input keyevent 4'); time.sleep(1.5); b=text('Bəli'); b and tapt('Bəli',4); time.sleep(3)

def together():
    """somebody connects while the opening plays; the phone turns while it asks; closed and opened again after the answer"""
    sh(f'input keyevent 3'); K=R.EcKey(); r=[None]
    t=threading.Thread(target=lambda:r.__setitem__(0,visit(K,during=ans('t_film',w=4))),daemon=True); sh('am kill az.samir.remote'); t.start(); time.sleep(.3); sh(START); t.join(60); q,k,d,_=r[0]; ok('asked during the opening, allowed',q and k==b'H',(q,k,d.get('code'))); time.sleep(3); img('t_after'); ok('then the program, not a hanging film',bool(text('BU TELEFON')) or bool(text('İdarə icazəsi')),focus())
    def turn():
        time.sleep(3); sh('settings put system accelerometer_rotation 0; settings put system user_rotation 1'); time.sleep(3); ans('t_land',w=0)()
    q,k,d,_=visit(K,during=turn); ok('turned while it asks: allowed',q and k==b'H',(q,k,d.get('code'))); sh('settings put system user_rotation 0'); time.sleep(2)
    # two at once: the second takes the screen, the first is refused; the answer counts for the second only
    K9=R.EcKey(); a=[None]; b=[None]
    t1=threading.Thread(target=lambda:a.__setitem__(0,visit(K,name='Birinci')),daemon=True); t2=threading.Thread(target=lambda:b.__setitem__(0,visit(K9,name='Ikinci',during=ans('t_two',w=3))),daemon=True); t1.start(); time.sleep(3); t2.start(); t1.join(60); t2.join(60); ok('two at once: first refused, second in',a[0][1]==b'X' and b[0][1]==b'H',(a[0][1],a[0][2].get('code'),b[0][1]))
    # the notification must be back when another window takes the front
    p=prefs(); P('grant list unchanged',p.get('p2p_trust.xml',{}).get('list','')[:80])
def updkeep():
    p=hp(); ok('update: password kept, mode both',salt.hex() in p.get('salt','') and KEY.hex() in p.get('key','') and 'both' in p.get('mode',''),p.get('mode'))
