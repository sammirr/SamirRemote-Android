import socket,struct,json,threading
exec(open('smoke.py').read().split("api=sh('getprop")[0])
def rd(c,n):
    b=b''
    while len(b)<n:
        x=c.recv(n-len(b))
        if not x: raise OSError
        b+=x
    return b
def m(c,k,o): b=o if isinstance(o,bytes) else json.dumps(o).encode(); c.sendall(k+struct.pack('>I',len(b))+b)
def focus(): return sh('dumpsys activity activities | grep -m1 -E "topResumedActivity|mResumedActivity"')
subprocess.run(['adb','root'],capture_output=True); time.sleep(4); subprocess.run(['adb','wait-for-device'])
sh(f'pm grant {PK} android.permission.POST_NOTIFICATIONS; pm grant {PK} android.permission.RECORD_AUDIO; appops set {PK} PROJECT_MEDIA allow; echo old > /sdcard/Download/zz_pick.txt; echo secret > /sdcard/Download/other.txt; content call --uri content://media --method scan_volume --arg external_primary')
sh(f'settings put secure enabled_accessibility_services {PK}/{PK}.RemoteInputService; settings put secure accessibility_enabled 1')
sh(f'am start -n {PK}/.MainActivity --ez autostart true'); time.sleep(7); img('20_start'); P(focus())
for t in('Start now','Share screen','Next','Start'):
    if 'MediaProjection' in focus() or 'systemui' in focus(): tap(t,3)
time.sleep(3); img('21_sharing'); P('service',sh(f'dumpsys activity services {PK} | grep -E "HostService|isForeground|types" | head -5')); subprocess.run(['adb','forward','tcp:5900','tcp:5900'],capture_output=True)
c=socket.create_connection(('127.0.0.1',5900)); got={}
def rx():
    try:
        while True: k=rd(c,1); d=rd(c,struct.unpack('>I',rd(c,4))[0]); got.setdefault(k,[]).append(d); k==b'F' and m(c,b'a',struct.pack('>I',struct.unpack('>I',d[:4])[0]))
    except Exception: got['end']=1
threading.Thread(target=rx,daemon=True).start(); time.sleep(6); ok('the phone answers',b'N' in got,got); m(c,b'A',dict(v=3,name='Test PC')); time.sleep(5); img('22_allow'); tap('✓  Allow',6); ok('connected',b'H' in got,list(got)); 
def ls(p,q): got.pop(b'l',None); m(c,b'L',dict(req=q,path=p)); time.sleep(2.5); return json.loads((got.get(b'l') or [b'{}'])[-1])
sh('input keyevent HOME'); time.sleep(4); n=len(got.get(b'F',[])); ok('pictures arrive',n>1,n); P('pictures',n)
sh('am start -a android.settings.SETTINGS'); time.sleep(3); m(c,b'E',dict(t='phone',a='home')); time.sleep(3); ok('control: Home',"launcher" in focus().lower(),focus())
d=b'new file \xc9'; m(c,b'U',dict(fid=1,rel='got.txt',size=len(d))); m(c,b'u',struct.pack('>I',1)+d); m(c,b'V',dict(fid=1)); m(c,b'U',dict(fid=2,rel='album/a.txt',size=3)); m(c,b'u',struct.pack('>I',2)+b'abc'); m(c,b'V',dict(fid=2)); m(c,b'B',dict(batch=1)); time.sleep(4)
P('answer',[x.decode() for x in got.get(b'Y',[])]); ok('computer -> phone file',sh('cat /sdcard/Download/port2port/album/a.txt')=='abc' and 'new file' in sh('cat /sdcard/Download/port2port/got.txt'),sh('ls -R /sdcard/Download'))
r=ls('',1); P('folders',[(e['n'],e['p']) for e in r.get('entries',[])],r.get('err')); api=int(sh('getprop ro.build.version.sdk')); ok('only the own folder is offered',len(r.get('entries',[]))==1 if api>=30 else 1,r)
r=ls('/sdcard/Download',2); ok('other folders are refused',bool(r.get('err')) or api<30,r)
sh(f'am start -n {PK}/.MainActivity'); time.sleep(4); g=[b for a,b,p in nodes() if a.strip() in('Settings','⚙')]; g and (sh(f'input tap {(g[0][0]+g[0][2])//2} {(g[0][1]+g[0][3])//2}'),time.sleep(3))
for _ in range(5):
    if find('Choose files for the computer'): break
    sh('input swipe 540 1800 540 900 400'); time.sleep(1.5)
img('23_row'); tap('Choose files for the computer',5); img('24_picker'); P(focus())
if not find('zz_pick'): sh('input swipe 540 700 540 1700 300')
tap('zz_pick',6); img('25_copied'); ok('chosen file is in the own folder',sh('cat /sdcard/Download/port2port/zz_pick.txt')=='old',sh('ls -la /sdcard/Download/port2port'))
r=ls('/storage/emulated/0/Download/port2port',3); P([e['n'] for e in r.get('entries',[])],r.get('err')); ok('the computer sees it','zz_pick.txt' in [e['n'] for e in r.get('entries',[])],r)
for k in list(got):
    if k not in(b'F',): got.pop(k)
m(c,b'G',dict(req=9,paths=['/storage/emulated/0/Download/port2port/zz_pick.txt'])); time.sleep(4); ok('phone -> computer file',any(b'old\n' in x for v in got.values() if isinstance(v,list) for x in v),{str(k):len(v) if isinstance(v,list) else v for k,v in got.items()})
m(c,b'G',dict(req=10,paths=['/storage/emulated/0/Download/other.txt'])); time.sleep(3); ok('a file outside is not given',not any(b'secret' in x for v in got.values() if isinstance(v,list) for x in v) or api<30,'')
sh('settings put system accelerometer_rotation 0; settings put system user_rotation 1'); time.sleep(5); x=got.get(b'F',[b''])[-1]; P('sideways picture',struct.unpack('>IHH',x[:8]) if len(x)>8 else ''); sh('settings put system user_rotation 0'); time.sleep(3)
sh('cmd statusbar expand-notifications'); time.sleep(2); img('26_notifications'); sh('cmd statusbar collapse'); c.close()
x=sh('logcat -d -b crash'); ok('no crash',PK not in x,x[:1500]); P(sh(f'logcat -d *:W | grep -iE "port2port|ForegroundService" | tail -12')); P('FAILS',F); sys.exit(1 if F else 0)
