import json, asyncio, re, shlex
from pathlib import Path
from aiohttp import web, ClientSession
base=Path(__file__).resolve().parent
assets=base.parents[1]/'app/src/main/assets/neko-agent'
port=39199
host=f'127.0.0.1:{port}'
origin='http://'+host
# Only the native backdrop preference can select a file. The browser supplies a
# revision, never a filename, device, package or command.
active_videos = {}
adb = 'D:/vibecoding/sdk/android/platform-tools/adb.exe'
video_reader = r"""
set -eu
prefs=shared_prefs/hegimi_backdrop.xml
[ ! -L shared_prefs ] && [ ! -L files ] && [ ! -L "$prefs" ] && [ -f "$prefs" ] || exit 1
# One XML read. Only the three documented wallpaper fields enter shell variables.
fields=$(sed -nE '
s@^[[:space:]]*<string name="source">video</string>[[:space:]]*$@video@p
s@^[[:space:]]*<string name="file">(hegimi-wallpaper-[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}\.mp4)</string>[[:space:]]*$@\1@p
s@^[[:space:]]*<long name="revision" value="([0-9]+)" ?/>[[:space:]]*$@\1@p
' "$prefs")
video= file= revision=
for field in $fields
do
    case "$field" in
        video) video=yes ;;
        hegimi-wallpaper-*) file=files/$field ;;
        *) revision=$field ;;
    esac
done
[ "$video" = yes ] && [ "$revision" = "$1" ] && [ -f "$file" ] && [ ! -L "$file" ] || exit 1
exec 3< "$file"
info=$(stat -Lc '%s %h' /proc/self/fd/0 <&3)
echo "$info"
size=${info% *}
start=$2
[ "$start" -ge 0 ] || start=$((size+start))
[ "$start" -ge 0 ] || start=0
exec dd bs=65536 skip="$((start/65536))" <&3 2>/dev/null
"""

def video_range(header, size):
    if header is None:
        return 0, size-1
    match = re.fullmatch(r'bytes=([0-9]{0,19})-([0-9]{0,19})', header.strip(), re.I)
    if match and any(match.groups()):
        left, right = match.groups()
        if left:
            start = int(left)
            end = min(int(right), size-1) if right else size-1
        else:
            start, end = max(0, size-int(right)), size-1
        if start <= end:
            return start, end
    raise web.HTTPRequestRangeNotSatisfiable(headers={'Content-Range':f'bytes */{size}'})

async def wallpaper_video(req):
    if req.headers.get('Sec-Fetch-Site') != 'same-origin' or req.headers.get('Sec-Fetch-Dest') != 'video':
        raise web.HTTPForbidden()
    revision = req.query.get('v', '')
    if not re.fullmatch('[0-9]{1,19}', revision) or revision not in active_videos.values():
        raise web.HTTPNotFound()
    header = req.headers.get('Range')
    offset = 0
    if header:
        match = re.fullmatch(r'bytes=([0-9]{0,18})-([0-9]{0,18})',header)
        if not match or not any(match.groups()):
            raise web.HTTPRequestRangeNotSatisfiable()
        offset = int(match[1]) if match[1] else -int(match[2])
    command = 'run-as io.github.androiddesktop.qa099 sh -c ' + shlex.quote(video_reader) + ' sh ' + revision + ' ' + str(offset)
    proc = await asyncio.create_subprocess_exec(
        adb, '-s', 'JXB0221819006346', 'exec-out', command,
        stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.DEVNULL)
    try:
        info = await asyncio.wait_for(proc.stdout.readline(), 8)
        meta = re.fullmatch(rb'([1-9][0-9]*) 1', info.strip())
        if not meta or revision not in active_videos.values():
            raise web.HTTPNotFound()
        size = int(meta[1])
        header = req.headers.get('Range')
        start, end = video_range(header, size)
        headers = {'Accept-Ranges':'bytes', 'Content-Type':'video/mp4', 'Cache-Control':'no-store',
                   'Content-Length':str(end-start+1), 'Cross-Origin-Resource-Policy':'same-origin',
                   'X-Content-Type-Options':'nosniff'}
        if header:
            headers['Content-Range'] = f'bytes {start}-{end}/{size}'
        response = web.StreamResponse(status=206 if header else 200, headers=headers)
        await response.prepare(req)
        if req.method != 'HEAD':
            trim = start % 65536
            if trim:
                await asyncio.wait_for(proc.stdout.readexactly(trim), 12)
            remaining = end-start+1
            while remaining:
                chunk = await asyncio.wait_for(proc.stdout.read(min(65536,remaining)), 12)
                if not chunk or revision not in active_videos.values():
                    raise ConnectionResetError('视频已切换或读取中断')
                await response.write(chunk)
                remaining -= len(chunk)
        await response.write_eof()
        return response
    finally:
        proc.stdin.close()
        if proc.returncode is None:
            proc.kill()
        await proc.communicate()

snapshot="""(()=>{
 if(!window.hegimiReview){
   const ids=new WeakMap()
   let next=0
   window.hegimiReview={nodes:new Map(),id:e=>{
     if(!ids.has(e))ids.set(e,++next)
     return ids.get(e)
   }}
 }
 const r=window.hegimiReview
 r.nodes.clear()
 const wallpaper=document.querySelector("body > video.hegimi-video-wallpaper")
 const videoRevision=document.documentElement.dataset.windowBackdrop==='video'
   ? wallpaper?.getAttribute('src')?.match(/^window-background[.]mp4[?]v=([0-9]{1,19})$/)?.[1]||null : null
 const clone=document.body.cloneNode(true)
 const all=clone.querySelectorAll('*')
 const values={}
 const scroll={}
 const top=document.elementFromPoint(innerWidth/2,innerHeight/2)?.closest('dialog:modal')
 document.body.querySelectorAll('*').forEach((e,i)=>{
   const n=all[i]
   if(e===wallpaper){n.remove();return}
   if(e.matches('.private-device-code')){n.textContent='请在手机上查看验证码';return}
   if(e.matches('script,iframe,object,embed,link,meta,base,style')){n.remove();return}
   if(e.matches('canvas.sketch-pad'))n.setAttribute('data-drawing',e.toDataURL('image/png'))
   for(const a of [...n.attributes]){
     if(a.name==='src'&&n.matches('img')&&a.value.startsWith('data:image/'))continue
     if(/^on|^srcdoc|^action|^formaction/i.test(a.name)||(/href|src/i.test(a.name)&&!a.value.startsWith('#')))n.removeAttribute(a.name)
   }
   const id=r.id(e)
   n.setAttribute('data-phone',id)
   r.nodes.set(id,e)
   if(e.scrollTop||e.scrollLeft)scroll[id]=[e.scrollLeft/Math.max(1,e.scrollWidth-e.clientWidth),e.scrollTop/Math.max(1,e.scrollHeight-e.clientHeight)]
   if(e.matches('input,textarea,select')){
     n.removeAttribute('value')
     if(e.type==='password'||e.type==='file'){n.disabled=true;return}
     values[id]=[e.value,!!e.checked]
   }
 })
 return {videoRevision,session:document.querySelector('#session-list')?.dataset.active,html:clone.innerHTML,root:{...document.documentElement.dataset},body:document.body.className,values,scroll,top:top?r.id(top):null,
 style:document.documentElement.style.cssText,css:[...document.styleSheets].filter(x=>x.href).map(x=>new URL(x.href).pathname.split('/').pop())}
})()"""
action="""(a=>{
 const e=window.hegimiReview?.nodes.get(a.id)
 if(!e||!e.isConnected||e.disabled||e.type==='password'||e.type==='file')return
 if(a.kind==='click'){
   const slider=e.closest('[role=slider]')
   if(slider){
     const b=slider.getBoundingClientRect()
     const x=b.left+b.width*a.ratio
     for(const type of ['pointerdown','pointerup'])slider.dispatchEvent(new PointerEvent(type,{bubbles:true,isPrimary:true,pointerId:1,clientX:x,clientY:b.top+5,button:0}))
   }else if(e instanceof HTMLElement){
     if(e.matches('button,summary'))e.focus({preventScroll:true})
     e.click()
   }
 }else if(a.kind==='sketch'&&e.matches('canvas.sketch-pad')){
   const b=e.getBoundingClientRect()
   for(const [type,x,y] of a.points) e.dispatchEvent(new PointerEvent(type,{clientX:b.left+x*b.width,clientY:b.top+y*b.height}))
 }else if(a.kind==='scroll'){
   e.scrollLeft=Math.round(a.x*(e.scrollWidth-e.clientWidth))
   e.scrollTop=Math.round(a.y*(e.scrollHeight-e.clientHeight))
 }else if(a.kind==='cancel'&&e.matches('dialog:modal')){
   if(e.dispatchEvent(new Event('cancel',{cancelable:true})))e.close()
 }else if(a.kind==='input'&&e.matches('textarea,input,select')){
   e.value=a.value
   e.dispatchEvent(new Event('input',{bubbles:true}))
   if(e.matches('select,input[type=range]'))e.dispatchEvent(new Event('change',{bubbles:true}))
 }else if(a.kind==='key'){
   e.dispatchEvent(new KeyboardEvent('keydown',{key:a.key,ctrlKey:!!a.ctrl,bubbles:true,cancelable:true}))
 }
})"""
watch="""(()=>{
 const watchers=window.hegimiWatchers??=new Map()
 const binding='BINDING'
 const signal=()=>window[binding]?.('')
 const observer=new MutationObserver(signal)
 observer.observe(document.documentElement,{childList:true,attributes:true,subtree:true,characterData:true})
 const events=['input','change','scroll','toggle']
 for(const event of events)document.addEventListener(event,signal,true)
 watchers.set(binding,()=>{
   observer.disconnect()
   for(const event of events)document.removeEventListener(event,signal,true)
   watchers.delete(binding)
 })
})()"""
async def mirror(request):
    if request.headers.get('Origin')!=origin: raise web.HTTPForbidden()
    ws=web.WebSocketResponse(max_msg_size=100000,heartbeat=20)
    await ws.prepare(request)
    async with ClientSession() as client:
        async with client.get('http://127.0.0.1:19099/json/list') as pages:
            page=next((p for p in await pages.json(content_type=None) if p['title']=='hegimi' and p['url']=='https://appassets.androidplatform.net/agent/index.html'),None)
        if not page:return ws
        async with client.ws_connect(page['webSocketDebuggerUrl'],max_msg_size=32000000,heartbeat=20) as phone:
            # One reader owns the DevTools stream. Actions never wait behind snapshot polling.
            dirty=asyncio.Event()
            dirty.set()
            pending={}
            serial=0
            binding='hegimiChanged'+str(id(ws))
            async def receive():
                async for frame in phone:
                    if frame.type!=web.WSMsgType.TEXT:break
                    msg=frame.json()
                    # A navigation destroys the observer. Let the viewer reconnect and resnapshot.
                    if msg.get('method')=='Runtime.executionContextsCleared':
                        return
                    if msg.get('method')=='Runtime.bindingCalled' and msg['params']['name']==binding:
                        dirty.set()
                    future=pending.pop(msg.get('id'),None)
                    if future and not future.done():
                        future.set_result(msg)
            async def call(method,params):
                nonlocal serial
                serial+=1
                ident=serial
                future=asyncio.get_running_loop().create_future()
                pending[ident]=future
                try:
                    await phone.send_json(dict(id=ident,method=method,params=params))
                    msg=await asyncio.wait_for(future,6)
                    if 'error' in msg or 'exceptionDetails' in msg.get('result',{}):
                        raise RuntimeError('手机网页同步失败')
                    return msg.get('result',{}).get('result',{}).get('value')
                finally:
                    pending.pop(ident,None)
            async def run(code):
                return await call('Runtime.evaluate',dict(expression=code,returnByValue=True))
            async def publish():
                await call('Runtime.enable',{})
                await call('Runtime.addBinding',dict(name=binding))
                await run(watch.replace('BINDING',binding))
                previous=None
                loop=asyncio.get_running_loop()
                next_snapshot=0
                while not ws.closed:
                    await dirty.wait()
                    # Coalesce only notifications, never commands. An idle session updates immediately.
                    delay=next_snapshot-loop.time()
                    if delay>0:
                        await asyncio.sleep(delay)
                    dirty.clear()
                    started=loop.time()
                    state=await run(snapshot)
                    if state!=previous:
                        active_videos[binding]=state.get('videoRevision')
                        payload=json.dumps(state,ensure_ascii=False,separators=(',',':'))
                        try:
                            await ws.send_str(payload)
                        except UnicodeEncodeError:
                            await ws.send_json(state)
                        next_snapshot=started+(.05 if len(payload)>=256_000 else .016)
                        previous=state
                    else:
                        next_snapshot=started+.016
            async def commands():
                async for incoming in ws:
                    if incoming.type!=web.WSMsgType.TEXT:break
                    data=incoming.json()
                    await run(action+'('+json.dumps(data,ensure_ascii=True)+')')
                    if data.get('kind') in ('input','key','sketch'):dirty.set()
            jobs=[asyncio.create_task(fn()) for fn in (receive,publish,commands)]
            try:
                done,_=await asyncio.wait(jobs,return_when=asyncio.FIRST_COMPLETED)
                for job in done:job.result()
            finally:
                active_videos.pop(binding,None)
                cleanup=not jobs[0].done() and not phone.closed
                for job in jobs:job.cancel()
                await asyncio.gather(*jobs,return_exceptions=True)
                if cleanup:
                    await phone.send_json(dict(id=serial+1,method='Runtime.evaluate',
                        params=dict(expression="window.hegimiWatchers?.get('"+binding+"')?.()")))
    return ws
async def serve(req):
    if req.host!=host:raise web.HTTPForbidden()
    name=req.match_info.get('name','')
    if name=='live':return await mirror(req)
    if name=='window-background.mp4':return await wallpaper_video(req)
    headers={'Content-Security-Policy':"default-src 'none';style-src 'self' 'unsafe-inline';script-src 'self';connect-src ws://"+host+";img-src 'self' data:;media-src 'self';font-src 'self';frame-ancestors 'none';base-uri 'none';form-action 'none'",'Cache-Control':'no-store','Cross-Origin-Resource-Policy':'same-origin'}
    if name=='':return web.Response(text='<!doctype html><html lang="zh-CN"><meta charset="utf-8"><title>hegimi · 手机实时批注</title><script defer src="/phone.js"></script><body>正在连接手机…</body></html>',content_type='text/html',headers=headers)
    if name=='hegimi-wallpaper.jpg':return web.FileResponse(assets/name,headers=headers)
    if name=='InterVariable.ttf':return web.FileResponse(assets.parent/'dms'/name,headers=headers)
    if name=='phone.js':return web.FileResponse(base/'HegimiReview.js',headers=headers)
    if name.endswith('.css') and name in {f.name for f in assets.glob('*.css')}:return web.FileResponse(assets/name,headers=headers)
    raise web.HTTPNotFound()
app=web.Application()
app.router.add_get('/',serve)
app.router.add_get('/{name}',serve)
web.run_app(app,host='127.0.0.1',port=port,access_log=None)