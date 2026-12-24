import sys,time,struct,json,subprocess,os,io,base64,threading,traceback
import rc
T0=time.time()
def P(*a): print('RATE',f'{time.time()-T0:.1f}',*[str(x).encode('ascii','replace').decode() for x in a],flush=True)
def sh(c): return subprocess.run('adb shell "'+c+'"',shell=True,capture_output=True,text=True).stdout.strip()
def img(tag,im):
    b=io.BytesIO(); im=im.convert('RGB'); im.thumbnail((700,700)); im.save(b,'JPEG',quality=80); s=base64.b64encode(b.getvalue()).decode()
    for k in range(0,len(s),3000): print(f'\nIMG|{tag}|{s[k:k+3000]}|')
from PIL import Image
def shot(): return Image.open(io.BytesIO(subprocess.run('adb exec-out screencap -p',shell=True,capture_output=True).stdout)).convert('RGB')
class V:
    def __init__(s,dec=('jpeg','h264')):
        s.ch,s.hello,k,d=rc.login(True,dec=list(dec)); s.H=rc.jl(d); s.M=[]; s.F=[]; s.S=[]; s.R=[]; s.dead=None; s.ackdelay=0; s.t0=time.time()
        P('login',k,'h264v',s.hello.get('h264v'),'codec',s.H.get('codec'),'size',s.H.get('w'),s.H.get('h')); threading.Thread(target=s.rx,daemon=True).start(); threading.Thread(target=s.ping,daemon=True).start()
    def ping(s):
        try:
            while not s.dead: s.ch.send(b'E',{'t':'ping'}); time.sleep(3)
        except Exception: pass
    def rx(s):
        try:
            while True:
                k,d=s.ch.recv(15); t=time.time()
                if k==b'M': q,key,w,h=struct.unpack('>IBHH',d[:9]); s.M.append((t,key,w,h,d[9:])); s.ch.send(b'a',d[:4])
                elif k==b'F': s.F.append((t,struct.unpack('>HH',d[4:8]),d)); s.ch.send(b'a',d[:4])
                elif k==b'S': s.S.append(rc.jl(d))
                elif k==b'R': s.R.append(rc.jl(d)); P('R',s.R[-1])
        except Exception as e: s.dead=repr(e)
    def E(s,**k): s.ch.send(b'E',k)
    def span(s,sec,what):
        a=len(s.M); f=len(s.F); time.sleep(sec); m=s.M[a:]; ts=[x[0] for x in m]; g=max([y-x for x,y in zip(ts,ts[1:])] or [0]); st=s.S[-1] if s.S else {}
        P(what,f'H.264 {len(m)/sec:.1f}/s keys {sum(x[1] for x in m)} JPEG {(len(s.F)-f)/sec:.1f}/s {sum(len(x[4]) for x in m)*8/sec/1e6:.2f} Mbit/s sizes {sorted(set((x[2],x[3]) for x in m))} longest gap {g*1000:.0f} ms','stats',{k:st.get(k) for k in('fps','rtt','lvl','codec')},'dead',s.dead); return m
    def last(s):   # decode from the last key picture on
        s.M,M0=s.M,list(s.M); i=max(i for i,x in enumerate(M0) if x[1]); w,h=s.M[i][2:4]; open('/tmp/l.h264','wb').write(b''.join(x[4] for x in M0[i:])); 
        r=subprocess.run('ffmpeg -v error -y -i /tmp/l.h264 -vsync 0 -f rawvideo -pix_fmt rgb24 /tmp/l.rgb',shell=True,capture_output=True,text=True); d=open('/tmp/l.rgb','rb').read(); n=len(d)//(w*h*3)
        if r.stderr or n!=len(M0)-i: P('DECODE: pictures',n,'of',len(M0)-i,r.stderr[:300])
        return Image.frombytes('RGB',(w,h),d[(n-1)*w*h*3:n*w*h*3])
def corners(im): w,h=im.size; q=min(w,h)//8; return [im.getpixel(p) for p in((q,q),(w-q,q),(q,h-q),(w-q,h-q),(w//2,h//4))]
def compare(v,tag):
    time.sleep(1.5); a=v.last(); b=shot().resize(a.size); pa,pb=a.tobytes(),b.tobytes(); d=sum(abs(x-y) for x,y in zip(pa[::7],pb[::7]))/len(pa[::7]); P(tag,'size',a.size,'difference to the real screen (0-255)',round(d,2),'corners',corners(a),'real',corners(b)); img(tag,a)
def act(**k): sh('am start -n az.samir.remote/.TestActivity '+' '.join(f'--ez {a} {str(b).lower()}' for a,b in k.items())); time.sleep(.6)
for q in range(40):
    try: rc.Ch(True).close(); P('reachable after',q); break
    except Exception as e: time.sleep(2)
time.sleep(3)
try:
    v=V(); v.span(3,'start'); P('first picture after',round((v.M or v.F)[0][0]-v.t0,2),'s'); v.span(8,'moving')
    act(moving=False); compare(v,'still'); v.span(4,'still screen')
    act(moving=False,one=True); compare(v,'one_change')
    act(moving=False,small=True) if 0 else None
    v.E(t='cfg',preset='auto'); m=v.span(1,'whole picture asked for')
    act(moving=True); v.E(t='cfg',view=[480,1000]); v.span(4,'small window'); v.E(t='cfg',view=[1600,1600])
    v.E(t='cfg',preset='low'); v.span(4,'low'); v.E(t='cfg',preset='auto'); v.span(3,'auto')
    sh('wm user-rotation lock 1; settings put system user_rotation 1'); v.span(5,'turned'); act(moving=False); compare(v,'turned'); act(moving=True); sh('wm user-rotation lock 0; settings put system user_rotation 0'); v.span(5,'turned back'); act(moving=False); compare(v,'back'); act(moving=True)
    v.E(t='video',ok=False); v.span(5,'viewer refuses H.264'); f=v.F[-1]; j=f[2]; img('jpeg',Image.open(io.BytesIO(j[18:18+struct.unpack('>I',j[14:18])[0]])) if j else None)
    v.ch.close(); time.sleep(2)
    for i in range(3): v=V(); v.span(4,f'connection {i+2}'); v.ch.close(); time.sleep(.3 if i else 1)
    time.sleep(1.5); v=V(dec=('jpeg',)); v.span(4,'older viewer, JPEG only'); v.ch.close(); time.sleep(2)
    v=V(); v.span(3,'again H.264'); sh('input keyevent HOME'); v.span(3,'home screen'); compare(v,'home'); v.ch.close(); time.sleep(1.5)
    P('threads',sh('ps -T -p \\$(pidof az.samir.remote) | wc -l'),'mem',sh('dumpsys meminfo az.samir.remote | grep TOTAL'))
    P('app log',sh('dumpsys activity services az.samir.remote | grep -c ServiceRecord'))
except Exception: P('FAILED',traceback.format_exc()[-1500:])
