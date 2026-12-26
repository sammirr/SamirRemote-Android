import subprocess,time,re,base64,io,sys
from PIL import Image
import xml.etree.ElementTree as ET
PK='nxy.io.port2port'; F=[]
def sh(c): return subprocess.run(['adb','shell',c],capture_output=True,text=True,errors='replace').stdout.strip()
def P(*a): print('RATE',*a,flush=True)
def ok(n,c,x=''): P('ok  ' if c else 'FAIL',n,'' if c else str(x)[:300]); c or F.append(n)
def img(t):
    try: im=Image.open(io.BytesIO(subprocess.run(['adb','exec-out','screencap','-p'],capture_output=True).stdout)).convert('RGB')
    except Exception as e: P('bad picture',t,e); return
    im.thumbnail((900,900)); b=io.BytesIO(); im.save(b,'JPEG',quality=75); s=base64.b64encode(b.getvalue()).decode()
    for k in range(0,len(s),3000): print(f'\nIMG|{t}|{s[k:k+3000]}|',flush=True)
def nodes():
    for _ in range(4):
        sh('uiautomator dump /sdcard/u.xml'); x=sh('cat /sdcard/u.xml')
        try: return [(n.get('text') or n.get('content-desc') or '',[int(v) for v in re.findall(r'\d+',n.get('bounds'))],n.get('package')) for n in ET.fromstring(x[x.index('<?xml'):]).iter('node')]
        except Exception: time.sleep(1.5)
    return []
def find(t): 
    return next((b for a,b,p in nodes() if t.lower() in a.lower()),None)
def tap(t,w=2.5):
    b=find(t); ok('tap '+t,b,[a for a,_,_ in nodes() if a][:25])
    if b: sh(f'input tap {(b[0]+b[2])//2} {(b[1]+b[3])//2}'); time.sleep(w)
    return b
def focus(): return sh('dumpsys activity activities | grep -m1 -E "topResumedActivity|mResumedActivity"')
def inside(t):
    size=[int(v) for v in re.findall(r'\d+',sh('wm size').splitlines()[-1])]; st=re.search(r'statusBars[^\n]*?\[0,0\]\[\d+,(\d+)\]',sh('dumpsys window | grep -i statusBars')); top=int(st[1]) if st else 0
    bad=[(a,b) for a,b,p in nodes() if p==PK and a and (b[1]<top-2 or b[3]>size[1])]; ok(f'{t}: no text under the bars (top {top})',not bad,bad)
api=sh('getprop ro.build.version.sdk'); P('api',api,sh('dumpsys package '+PK+' | grep -m2 -E "targetSdk|versionName"'))
for s in('window_animation_scale','transition_animation_scale'): sh('settings put global '+s+' 0')
subprocess.Popen('adb logcat -v brief "*:W" > /tmp/lc.txt',shell=True); sh('logcat -c'); START=f'am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n {PK}/.SplashActivity'
sh(START); time.sleep(2); img('1_opening'); time.sleep(7); P(focus()); img('2_first'); inside('first page')
if 'SetupActivity' not in focus(): 
    ok('main screen','MainActivity' in focus(),focus())
P([a for a,_,_ in nodes() if a][:60])
b=find('Setup') or find('complete the setup')
if 'SetupActivity' not in focus() and b: sh(f'input tap {(b[0]+b[2])//2} {(b[1]+b[3])//2}'); time.sleep(3)
img('3_setup'); inside('setup'); txt=[a for a,_,_ in nodes() if a]; P('setup',txt); ok('no "set everything up" button',not any('Set everything up' in a for a in txt))
tap('Open: '); img('4_disclosure'); t=' '.join(a for a,_,_ in nodes()); ok('the explanation is shown, not Settings','AccessibilityService API' in t and 'I agree' in t,t[:200]); inside('disclosure')
tap('Not now'); ok('"Not now" stays in the program',PK in focus(),focus()); ok('nothing was opened','I agree' not in ' '.join(a for a,_,_ in nodes()))
tap('Open: '); sh('input keyevent BACK'); time.sleep(2); tap('Open: '); ok('"Back" is no yes','I agree' in ' '.join(a for a,_,_ in nodes()))
tap('I agree',4); ok('Settings opened','settings' in focus().lower(),focus()); img('5_settings')
sh(f'settings put secure enabled_accessibility_services {PK}/{PK}.RemoteInputService; settings put secure accessibility_enabled 1'); time.sleep(4); ok('service runs',PK in sh('dumpsys accessibility | grep -A6 "Bound services"'),sh('dumpsys accessibility | grep -A6 "Bound services"')); img('6_back'); P(focus())
for _ in range(4):
    if 'MainActivity' in focus(): break
    sh('input keyevent BACK'); time.sleep(2)
if 'MainActivity' not in focus(): sh(START); time.sleep(8)
P('LAST',sh('wm size')); 
if not sh('echo x'): P('ADB GONE',open('/tmp/lc.txt',errors='replace').read()[-3500:])
ok('main screen',f'{PK}.MainActivity' in focus() or '.MainActivity' in focus(),focus()); img('7_main'); inside('main')
g=[b for a,b,p in nodes() if a.strip() in('⚙','Settings')]; P('gear',g)
if g: b=g[0]; sh(f'input tap {(b[0]+b[2])//2} {(b[1]+b[3])//2}'); time.sleep(3)
img('8_app_settings'); inside('app settings'); sh('input keyevent BACK'); time.sleep(2); ok('"Back" goes from the settings to the main screen','MainActivity' in focus(),focus()); 
b=find('192.168') 
if b: sh(f'input tap {(b[0]+b[2])//2} {(b[1]+b[3])//2}'); time.sleep(3); img('9_keyboard'); sh('input keyevent BACK'); time.sleep(1)
sh('settings put system accelerometer_rotation 0; settings put system user_rotation 1'); time.sleep(3); img('10_sideways'); sh('settings put system user_rotation 0'); time.sleep(2)
c=sh('logcat -d -b crash'); ok('no crash',PK not in c,c[:1500]); P(sh('logcat -d *:E | grep -i port2port | head -8')); P('FAILS',F); sys.exit(1 if F else 0)
