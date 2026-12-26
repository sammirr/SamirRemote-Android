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

PK='az.samir.remote'; APK='/tmp/x/app/build/outputs/apk/release/app-release.apk'; ACC=PK+'/.RemoteInputService'
api=int(sh('getprop ro.build.version.sdk') or 34)
START=f'am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n {PK}/.SplashActivity -f 0x10200000'
def events():
    """[(time, what, class)] of our own pages, from the system's event log"""
    o=[]
    for l in sh('logcat -d -b events -v epoch').splitlines():
        m=re.search(r'^\s*([\d.]+).*?[aw]m_(create_activity|on_resume_called|on_create_called|finish_activity|on_destroy_called)\s*:\s*\[(.*)',l)
        if m and PK in m[3]:
            c=re.search(r'\.(\w+Activity)\b',m[3].replace(PK+'/',''));  o.append((float(m[1]),m[2],c[1] if c else '?'))
    return o
def pid(): return sh(f'pidof {PK}')
def focus():
    x=sh('dumpsys activity activities'); m=re.search(r'(?:topResumedActivity|mResumedActivity|ResumedActivity)[=:]\s*ActivityRecord\{\S+ \S+ (\S+)',x); return m[1] if m else 'none'
def tasks():
    x=sh('am stack list'); return [int(i) for i in re.findall(r'taskId=(\d+): '+re.escape(PK)+'/',x)]
def hist(): return [re.sub(r'.*/\.?','',a) for a in re.findall(r'Hist\s+#\d+: ActivityRecord\{\S+ \S+ (\S+)',sh('dumpsys activity activities')) if a.startswith(PK)]
def remove():
    """what the recent-apps screen calls"""
    x=sh('am stack list'); n=0
    if api>=30:
        for t in tasks(): sh(f'am stack remove {t}'); n+=1
    else:
        s=None
        for l in x.splitlines():
            q=re.search(r'Stack id=(\d+)',l); s=q[1] if q else s
            if re.search(r'taskId=\d+: '+re.escape(PK)+'/',l): sh(f'am stack remove {s}'); n+=1
    time.sleep(2.5); return n
def home(): sh('input keyevent 3'); time.sleep(1.8)
def openit(name,want,cmd=START,wait=8,shot=None,mains=None,keep=None,top=None):
    """want: film | still | no"""
    p0=pid(); sh('logcat -b events -c; logcat -c')
    if callable(cmd): cmd()
    else: sh(cmd)
    if shot: time.sleep(shot[1]); img(shot[0]); time.sleep(max(0,wait-shot[1]-2))
    else: time.sleep(wait)
    e=events(); a=[t for t,w,c in e if w=='on_resume_called' and c=='SplashActivity']; z=[t for t,w,c in e if w=='on_resume_called' and c!='SplashActivity' and a and t>a[0]]
    secs=round(z[0]-a[0],2) if a and z else (99 if a else 0); got='no' if not a else 'film' if secs>3.5 else 'still' if secs>.9 else 'short'
    f=focus(); h=hist(); p1=pid(); same=bool(p0) and p0==p1
    good=got==want and PK in f and (mains is None or h.count('MainActivity')==mains) and (keep is None or same==keep) and (top is None or top in f)
    ok(name,good,f'opening={got} {secs}s wanted={want} | top={f} pages={h} same process={same} ({p0}->{p1}) | '+' '.join(l.split('SBTEST',1)[1][:50] for l in sh('logcat -d -s SBTEST').splitlines() if 'SBTEST' in l)[-260:])
    if not good: P('events',[(round(t-e[0][0],2),w,c) for t,w,c in e])
    return got
def settle():
    for _ in range(3):
        if 'Setup' in focus(): sh('input keyevent 4'); time.sleep(1.5)
def install(f):
    sh('settings put secure enabled_accessibility_services null; settings put secure accessibility_enabled 0'); sh(f'am force-stop {PK}'); time.sleep(1); sh(f'pm uninstall {PK}'); P('install',f,subprocess.run('adb install -r '+f,shell=True,capture_output=True).stdout.decode()[-60:]); sh(f'appops set {PK} PROJECT_MEDIA allow; pm grant {PK} android.permission.POST_NOTIFICATIONS; pm grant {PK} android.permission.RECORD_AUDIO')
    sh(START); time.sleep(13); img('first'); settle(); P('after first start',focus(),hist())
def acc(on):
    sh('settings put secure enabled_accessibility_services '+(ACC if on else 'null')+f'; settings put secure accessibility_enabled {int(on)}'); time.sleep(3)
    if on: P('accessibility bound',len(re.findall('RemoteInputService',sh('dumpsys activity services '+PK)))>0)
AUTO=f'am start -a autostart -n {PK}/.MainActivity --ez autostart true -f 0x14000000'
def host(on):
    if on:
        if PK not in focus(): sh(START); time.sleep(8)
        sh(AUTO); time.sleep(6); img('hosting')
        for t in ('Start now','Start','START NOW'):
            b=find(t)
            if b: sh(f'input tap {(b[0]+b[2])//2} {(b[1]+b[3])//2}'); time.sleep(4); break
        r=sh('dumpsys activity services '+PK); ok('sharing runs (foreground service)','HostService' in r and 'isForeground=true' in r,focus())
def basic(k,keep):
    P('--- process kept by',k); sh(f'am force-stop {PK}') if k=='nothing' else None
    if k!='nothing': home(); remove()
    openit(k+': opened, no task','film',shot=(re.sub(r'\W','',k)+'_film',1.8) ,mains=1,keep=None if k=='nothing' else keep)
    home(); openit(k+': home, icon','no',mains=1,wait=4)
    home(); openit(k+': home, recent apps','no',cmd='input keyevent 187; sleep 2; input keyevent 187',mains=1,wait=4)
    home(); n=remove(); ok('task removed',n==1 and not tasks(),(n,tasks())); openit(k+': removed from recents, icon','film',mains=1,keep=keep)
    home(); remove(); openit(k+': removed again, icon','film',mains=1,keep=keep)
    sh('input keyevent 4'); time.sleep(2.5); ok('back closes the last page',PK not in focus(),(focus(),hist())); openit(k+': back, icon','film',mains=1)
def old():
    install('/tmp/old.apk'); basic('nothing',None); acc(True); sh(START); time.sleep(7); basic('accessibility',True)
def new(): install(APK)
def keep():
    basic('nothing',None); acc(True); home(); remove(); sh(START); time.sleep(8); basic('accessibility',True); acc(False)
    sh(f'am force-stop {PK}'); host(True); basic('sharing',True)
def ui():
    """by hand: swipe away in the recent apps, tap the real icon"""
    acc(True); sh(START); time.sleep(8); home(); sh('input keyevent 187'); time.sleep(3.5); img('recents')
    for v in ('input swipe 540 1200 540 100 120','input swipe 540 1300 540 200 400','input motionevent DOWN 540 1300; input motionevent MOVE 540 1150; input motionevent MOVE 540 900; input motionevent MOVE 540 500; input motionevent MOVE 540 200; input motionevent UP 540 100','input swipe 540 1000 540 10 60'):
        if tasks(): sh(v); time.sleep(3); P('swipe',v[:40],tasks())
    time.sleep(.1); img('recents_swiped'); ok('swiped away',not tasks(),tasks()); home(); sh('input swipe 540 1900 540 500 300'); time.sleep(3); b=find('port2port'); img('drawer'); ok('icon found',bool(b),b)
    if b: time.sleep(3); openit('swiped away by finger, real icon tapped','film',cmd=f'input tap {(b[0]+b[2])//2} {(b[1]+b[3])//2-60 if b[3]-b[1]<120 else (b[1]+b[3])//2}',shot=('icon_film',2.2),mains=1)
def never():
    acc(True); home(); remove(); sh(START); time.sleep(8); LAND='wm user-rotation lock 1; wm set-user-rotation lock 1; settings put system user_rotation 1'; PORT=LAND.replace('lock 1','lock 0').replace('rotation 1','rotation 0')
    openit('turned','no',cmd=LAND,wait=4,mains=1); sh(PORT); time.sleep(3)
    # another page of our own on top, then home and icon
    sh(f'am start -n {PK}/.ViewerActivity --es host 10.0.2.2 --ei port 9 -f 0x10000000'); time.sleep(4); P(hist()); home(); openit('remote session page open: home, icon','no',wait=4,mains=1,top='ViewerActivity'); 
    openit('remote session page open: icon with another intent','no',cmd=f'am start -n {PK}/.SplashActivity -f 0x10000000',wait=4,mains=1,top='ViewerActivity'); img('viewer_back')
    home(); remove(); sh(START); time.sleep(8); sh('am start -a android.settings.ACCESSIBILITY_SETTINGS'); time.sleep(3); openit('back from a permission page','no',cmd='input keyevent 4',wait=3) if 'none' not in focus() else None; P(focus()); openit('icon after the permission page','no',wait=4,mains=1)
    # a notification opens the main screen without a task, then the icon
    home(); remove(); openit('notification, no task: main screen at once','no',cmd=f'am start -n {PK}/.MainActivity -f 0x10000000',wait=4,mains=1); home(); openit('... home, icon: the same page','no',wait=4,mains=1); img('after_notif'); sh('input keyevent 4'); time.sleep(2.5); openit('... back, icon','film',mains=1)
    # wizard brought back by the service without the main screen
    home(); remove(); sh(f'am start -n {PK}/.SetupActivity -f 0x34000000'); time.sleep(3); P(hist()); home(); openit('only the setup page open: main screen, no opening','no',wait=4,mains=1,top='MainActivity')
    home(); remove(); sh(START+'; sleep 1.4; input keyevent 3'); time.sleep(6); ok('home during the opening: stays away',PK not in focus(),focus()); r=openit('... return: the program without a second opening','no',wait=5,mains=1)
    home(); remove(); openit('skipped by a touch','still',cmd=START+'; sleep 1.5; input tap 500 900',wait=5,mains=1); home(); remove(); openit('... removed, icon: plays again','film',mains=1)
    home(); remove(); openit('icon tapped twice','film',cmd=START+'; sleep 0.4; '+START,mains=1)
    # the system throws our pages away in the background, the task stays
    sh('settings put global always_finish_activities 1'); home(); openit('pages thrown away, icon','no',wait=5,mains=1); home(); remove(); sh(START+'; sleep 1.4; input keyevent 3'); time.sleep(4); openit('opening left and thrown away, return','no',wait=5,mains=1); sh('settings put global always_finish_activities 0')
    acc(False); sh('input keyevent 3'); time.sleep(8); p=pid(); sh(f'am kill {PK}'); time.sleep(2); P('killed in the background',p,'->',pid(),'task',tasks()); openit('process killed, task still open, icon','no',mains=1); img('restored')
    sh(f'am force-stop {PK}'); time.sleep(1); openit('force stop, icon','film',mains=1)
def modes():
    acc(True); T=f'am start -n {PK}/.TestActivity -f 0x10000000 --es open none '
    def again(): home(); remove()
    sh('settings put global animator_duration_scale 0; settings put global transition_animation_scale 0; settings put global window_animation_scale 0; dumpsys battery unplug; settings put global low_power 1'); time.sleep(2); again(); openit('system animations 0 + battery saver','film',shot=('saver',2.5),mains=1); sh('settings put global animator_duration_scale 1; settings put global transition_animation_scale 1; settings put global window_animation_scale 1; settings put global low_power 0; dumpsys battery reset')
    sh(T+'--ez anim false'); time.sleep(3); again(); openit('switch Animations off: still picture','still',cmd=START+'; sleep 0.7; screencap -p /sdcard/a.png',mains=1); again(); openit('... again','still',mains=1)
    sh(T+'--ez broken true'); time.sleep(3); again(); openit('film cannot be played: still picture','still',shot=('broken',.6),mains=1); again(); openit('... again','still',mains=1)
    sh(T+'--ez slow true'); time.sleep(3); again(); openit('film never ready: still picture','still',shot=('slow',1.4),mains=1)
    sh(T); time.sleep(3); again(); openit('normal again','film',mains=1); home(); openit('... home, icon','no',wait=4,mains=1)
    P('memory',sh('getprop ro.config.low_ram'),sh('dumpsys activity | grep -i -m2 lowram'))
def below():
    """the icon starts a new opening page on top of a task that is still open (another start intent: an installer's Open, another launcher)"""
    X=f'am start -n {PK}/.SplashActivity -f 0x10000000'; acc(True); global P
    def ev(): P('   created:',[c for t,w,c in events() if w=='create_activity'])
    home(); remove(); openit('Open from an installer, no task','film',cmd=X,mains=1); ev(); home(); openit('then the icon','no',wait=4,mains=1); ev()
    home(); remove(); sh(START); time.sleep(8); home(); openit('icon, then Open: main screen once','no',cmd=X,wait=4,mains=1); ev()
    home(); remove(); sh(f'am start -n {PK}/.MainActivity -f 0x10000000'); time.sleep(3); home(); openit('from a notification, then Open: main screen once','no',cmd=X,wait=4,mains=1); ev()
    sh(f'am start -n {PK}/.ViewerActivity --es host 10.0.2.2 --ei port 9 -f 0x10000000'); time.sleep(3); home(); openit('session page, then Open: session page stays','no',cmd=X,wait=4,mains=1,top='ViewerActivity'); ev()
    home(); remove(); sh(f'am start -n {PK}/.SetupActivity -f 0x34000000'); time.sleep(3); home(); openit('only the setup page, then Open: main screen','no',cmd=X,wait=4,mains=1,top='MainActivity'); ev()
    home(); remove(); sh(f'am start -n {PK}/.SetupActivity -f 0x34000000'); time.sleep(3); sh(f'am start -n {PK}/.MainActivity -f 0x10000000'); time.sleep(3); sh(f'am start -n {PK}/.ViewerActivity --es host 10.0.2.2 --ei port 9 -f 0x10000000'); time.sleep(3); P('stack',hist()); home(); openit('setup, main, session page, then Open: session page stays','no',cmd=X,wait=4,mains=1,top='ViewerActivity'); ev(); P('stack',hist())
    home(); remove(); sh(START+'; sleep 1; '+X); time.sleep(8); h=hist(); ok('Open during the opening: one main screen',h.count('MainActivity')==1 and 'Main' in focus(),h); ev()
for f in [globals()[x] for x in open('parts.txt').read().split()]:
    P('=====',f.__name__)
    try: f()
    except Exception:
        import traceback; bad[0]+=1; P('PART FAILED',f.__name__,traceback.format_exc()[-700:]); img('failed_'+f.__name__)
P('crashes',sh('logcat -d -b crash')[-900:]); P('bad',bad[0])
