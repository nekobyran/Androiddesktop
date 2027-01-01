import json, asyncio
from pathlib import Path
from aiohttp import web, ClientSession
base=Path(__file__).resolve().parent
assets=base.parents[1]/'app/src/main/assets/neko-agent'
port=39199
host=f'127.0.0.1:{port}'
origin='http://'+host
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
 const clone=document.body.cloneNode(true)
 const all=clone.querySelectorAll('*')
 const values={}
 document.body.querySelectorAll('*').forEach((e,i)=>{
   const n=all[i]
   if(e.matches('script,iframe,object,embed,link,meta,base,style')){n.remove();return}
   for(const a of [...n.attributes]){
     if(/^on|^srcdoc|^action|^formaction/i.test(a.name)||(/href|src/i.test(a.name)&&!a.value.startsWith('#')))n.removeAttribute(a.name)
   }
   const id=r.id(e)
   n.setAttribute('data-phone',id)
   r.nodes.set(id,e)
   if(e.matches('input,textarea,select')){
     n.removeAttribute('value')
     if(e.type==='password'||e.type==='file'){n.disabled=true;return}
     values[id]=[e.value,!!e.checked]
   }
 })
 return {html:clone.innerHTML,root:{...document.documentElement.dataset},body:document.body.className,values,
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
   }else e.click()
 }else if(a.kind==='input'&&e.matches('textarea,input,select')){
   e.value=a.value
   e.dispatchEvent(new Event('input',{bubbles:true}))
   if(e.tagName==='SELECT')e.dispatchEvent(new Event('change',{bubbles:true}))
 }else if(a.kind==='key'){
   e.dispatchEvent(new KeyboardEvent('keydown',{key:a.key,bubbles:true,cancelable:true}))
 }
})"""
async def mirror(request):
    if request.headers.get('Origin')!=origin: raise web.HTTPForbidden()
    ws=web.WebSocketResponse(max_msg_size=100000)
    await ws.prepare(request)
    async with ClientSession() as client:
        async with client.get('http://127.0.0.1:19099/json/list') as pages:
            page=next((p for p in await pages.json(content_type=None) if p['title']=='hegimi' and p['url']=='https://appassets.androidplatform.net/agent/index.html'),None)
        if not page:return ws
        async with client.ws_connect(page['webSocketDebuggerUrl'],max_msg_size=16000000) as phone:
            async def run(code):
                await phone.send_json({'id':1,'method':'Runtime.evaluate','params':{'expression':code,'returnByValue':True}})
                while True:
                    msg=await phone.receive_json(timeout=6)
                    if msg.get('id')==1:
                        if 'exceptionDetails' in msg['result']:raise RuntimeError('phone script failed')
                        return msg['result']['result'].get('value')
            previous=None
            while not ws.closed:
                state=await run(snapshot)
                if state!=previous:
                    await ws.send_json(state)
                    previous=state
                try:
                    incoming=await ws.receive(timeout=.45)
                except asyncio.TimeoutError:
                    continue
                if incoming.type!=web.WSMsgType.TEXT:break
                await run(action+'('+json.dumps(incoming.json(),ensure_ascii=True)+')')
    return ws
async def serve(req):
    if req.host!=host:raise web.HTTPForbidden()
    name=req.match_info.get('name','')
    if name=='live':return await mirror(req)
    headers={'Content-Security-Policy':"default-src 'none';style-src 'self' 'unsafe-inline';script-src 'self';connect-src ws://"+host+";img-src data:;frame-ancestors 'none';base-uri 'none';form-action 'none'",'Cache-Control':'no-store','Cross-Origin-Resource-Policy':'same-origin'}
    if name=='':return web.Response(text='<!doctype html><html lang="zh-CN"><meta charset="utf-8"><title>hegimi · 手机实时批注</title><script defer src="/phone.js"></script><body>正在连接手机…</body></html>',content_type='text/html',headers=headers)
    if name=='phone.js':return web.FileResponse(base/'HegimiReview.js',headers=headers)
    if name.endswith('.css') and name in {f.name for f in assets.glob('*.css')}:return web.FileResponse(assets/name,headers=headers)
    raise web.HTTPNotFound()
app=web.Application()
app.router.add_get('/',serve)
app.router.add_get('/{name}',serve)
web.run_app(app,host='127.0.0.1',port=port,access_log=None)