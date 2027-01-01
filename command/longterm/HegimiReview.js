const root = document.documentElement
const backdropStyle=document.createElement('style')
backdropStyle.textContent=`
  html[data-window-backdrop] body::before {content:"";position:fixed;inset:-18px;pointer-events:none;
    background:var(--review-image) center/cover no-repeat;filter:none}
  html[data-window-backdrop=video] body::before {content:none}
  html[data-window-effect=off] body::before {filter:none}
  html[data-window-effect=glass] body::before {filter:blur(10px) saturate(1.25)}
  html[data-window-backdrop] .workbench {position:relative}
  .aw-browser-surface {display:grid;place-items:center;overflow:auto}
  .aw-browser-surface:empty::before {content:"点击下方「同步画面」查看手机网页";font-size:13px}
  .aw-browser-surface img {max-width:100%;height:auto}
`
document.head.append(backdropStyle)
let lastTab
let activeSession
let transition
function motionAllowed(){
  return root.dataset.prefMotion!=='reduce' && !root.hasAttribute('data-reduced-motion') &&
    !matchMedia('(prefers-reduced-motion:reduce)').matches
}
// Keep the player outside the mirrored child list, even when phone node IDs change.
let wallpaper
function syncWallpaper(data) {
  const revision = data.root.windowBackdrop === 'video' && /^[0-9]{1,19}$/.test(data.videoRevision)
    ? data.videoRevision : null
  if (wallpaper && wallpaper.dataset.revision === revision) return
  if (wallpaper) {
    wallpaper.pause()
    wallpaper.removeAttribute('src')
    wallpaper.load()
    wallpaper.remove()
    wallpaper = null
  }
  if (!revision) return
  const video = document.createElement('video')
  video.className = 'hegimi-video-wallpaper'
  video.dataset.revision = revision
  video.setAttribute('aria-hidden','true')
  video.muted = video.defaultMuted = true
  video.autoplay = video.loop = video.playsInline = true
  video.disablePictureInPicture = true
  // SharedPreferences.apply can publish the revision before its XML reaches disk.
  let retried = false
  video.onerror = () => {
    if (wallpaper !== video || socket.readyState !== WebSocket.OPEN) return
    if (retried) {
      console.warn('当前视频壁纸无法播放')
      return
    }
    retried = true
    setTimeout(() => {
      if (wallpaper === video && video.error && socket.readyState === WebSocket.OPEN) video.load()
    }, 500)
  }
  wallpaper = video
  document.body.prepend(video)
  video.src = '/window-background.mp4?v=' + revision
}

function applySnapshot(data) {
    const template = document.createElement('template')
    draw(data,template)
}
function draw(data,template) {
    for (const name of Object.keys(root.dataset)) if (!(name in data.root)) delete root.dataset[name]
    Object.assign(root.dataset,data.root)
    root.style.cssText = data.style
    document.body.className = data.body
    template.innerHTML = data.html
    const custom=template.content.querySelector('#window-preview')?.getAttribute('src')
    const image=data.root.windowBackdrop==='builtin'?'hegimi-wallpaper.jpg':custom
    if (image) root.style.setProperty('--review-image','url("'+image+'")')
    layout(template.content)
    syncWallpaper(data)
    syncBody(data,template)
}
let socket
let loaded = false
let lastScroll = {}
function positionMenu() {
  const menu = document.querySelector('#model-picker:not([hidden])')
  if (!menu) return
  const rect = document.querySelector('#model-picker-trigger').getBoundingClientRect()
  menu.style.maxHeight = Math.max(0,innerHeight-16)+'px'
  menu.style.left = Math.max(8,Math.min(rect.right-menu.offsetWidth,innerWidth-menu.offsetWidth-8))+'px'
  menu.style.top = Math.max(8,rect.top-8-menu.offsetHeight)+'px'
}
window.addEventListener('resize',positionMenu)
const compact = matchMedia('(max-width: 767px)')
let pinned = true
let drawerOpen = false
function layout(scope) {
  const bench = scope.querySelector('#workbench')
  const sidebar = scope.querySelector('#sidebar')
  const rail = scope.querySelector('.rail')
  if (!bench || !sidebar || !rail) return
  const narrow = compact.matches
  const expanded = narrow ? drawerOpen : pinned
  bench.style.width = '100%'
  bench.style.height = '100%'
  bench.dataset.chatLayout = 'desktop'
  bench.toggleAttribute('data-chat-drawer',narrow)
  bench.style.setProperty('--sidebar-width',narrow ? '18rem' : '16rem')
  if (rail.parentNode !== bench) bench.insertBefore(rail,sidebar)
  sidebar.hidden = !expanded
  scope.querySelector('#sidebar-scrim').hidden = !narrow || !expanded
  for (const toggle of scope.querySelectorAll('#history-button,.aw-chat-toggle')) {
    toggle.setAttribute('aria-expanded',String(expanded))
  }
  scope.querySelector('#history-button').setAttribute('aria-pressed',String(expanded))
}
compact.addEventListener('change',()=>{
  drawerOpen = false
  layout(document)
})
function toggleSidebar() {
  if (compact.matches) drawerOpen = !drawerOpen
  else pinned = !pinned
  layout(document)
}

function patch(parent, source) {
  let current = parent === document.body && wallpaper ? wallpaper.nextSibling : parent.firstChild
  for (const next of [...source.childNodes]) {
    if (!current || next.nodeName !== current.nodeName ||
        next.getAttribute?.('data-phone') !== current.getAttribute?.('data-phone')) {
      parent.insertBefore(next, current)
      continue
    }
    if (next.nodeType === 1) {
      for (const a of [...current.attributes]) if (!next.hasAttribute(a.name)) current.removeAttribute(a.name)
      for (const a of next.attributes) if (current.getAttribute(a.name) !== a.value) current.setAttribute(a.name,a.value)
      patch(current,next)
    } else if (next.nodeValue !== current.nodeValue) current.nodeValue = next.nodeValue
    current = current.nextSibling
  }
  while (current) {
    const old = current
    current = old.nextSibling
    old.remove()
  }
}
function connect() {
  socket = new WebSocket('ws://' + location.host + '/live')
  socket.onclose = () => {
    document.title = 'hegimi · 正在重连手机'
    document.body.inert = true
    setTimeout(connect,2000)
  }
  let firstSnapshot = true
  socket.onmessage = event => {
    const data = JSON.parse(event.data)
    if (firstSnapshot && wallpaper?.error && wallpaper.dataset.revision === data.videoRevision) wallpaper.load()
    firstSnapshot = false
    document.title = 'hegimi · 手机实时批注'
    document.body.inert = false
    if (!loaded) {
      for (const href of data.css) {
        const sheet = document.createElement('link')
        sheet.rel = 'stylesheet'
        sheet.href = href
        document.head.append(sheet)
      }
      loaded = true
    }
    if (!loaded || !document.querySelector('link[href="official-library.css"]')) {
      const style=document.createElement('link')
      style.rel='stylesheet'
      style.href='official-library.css'
      document.head.append(style)
    }
    const changed = activeSession && data.session && data.session!==activeSession
    activeSession=data.session
    applySnapshot(data)
    if (changed && motionAllowed()) {
      transition?.cancel()
      transition=document.querySelector('#message-column')?.animate([{opacity:0},{opacity:1}],{duration:115,easing:'ease-out'})
    }
  }
}
function syncBody(data,template) {
    const initial = !document.querySelector('[data-phone]')
    for (const modal of document.querySelectorAll('dialog:modal')) {
      if (!template.content.querySelector('dialog[open][data-phone="'+modal.dataset.phone+'"]')) modal.close()
    }
    patch(document.body,template.content)
    const dialogs = [...document.querySelectorAll('dialog[open]:not(:modal)')]
    dialogs.sort((a,b)=>Number(+a.dataset.phone===data.top)-Number(+b.dataset.phone===data.top))
    for (const modal of dialogs) {
      modal.removeAttribute('open')
      modal.showModal()
    }
    for (const canvas of document.querySelectorAll("canvas[data-drawing]")) {
      canvas.style.backgroundImage='url("'+canvas.dataset.drawing+'")'
      canvas.style.backgroundSize='100% 100%'
    }
    for (const [id,[value,checked]] of Object.entries(data.values)) {
      const field = document.querySelector('[data-phone="'+id+'"]')
      if (!field || field === document.activeElement && field.matches('input[type=text],textarea,input[type=search]') && value) continue
      field.value = value
      field.checked = checked
    }
    requestAnimationFrame(()=>{
      positionMenu()
      const scroll = data.scroll || {}
      for (const id of new Set([...Object.keys(lastScroll),...Object.keys(scroll)])) {
        const el = document.querySelector('[data-phone="'+id+'"]')
        if (!el || scrolling.has(el)) continue
        const [x,y] = scroll[id] || [0,0]
        const [oldX,oldY] = lastScroll[id] || [0,0]
        if (!initial && x===oldX && y===oldY) continue
        scrolling.set(el,requestAnimationFrame(()=>scrolling.delete(el)))
        el.scrollTo(Math.round(x*(el.scrollWidth-el.clientWidth)),Math.round(y*(el.scrollHeight-el.clientHeight)))
      }
      const current = document.querySelector(".ins-tab.selected")
      if (current && current.dataset.phone!==lastTab) {
        lastTab=current.dataset.phone
        current.scrollIntoView({block:"nearest",inline:"nearest"})
      }
      lastScroll = scroll
    })
}
connect()
function send(e,kind,extra,target=e.target) {
  if (!e.isTrusted || !target.dataset?.phone || socket.readyState !== WebSocket.OPEN) return
  socket.send(JSON.stringify({kind,id:Number(target.dataset.phone),...extra}))
}
let stroke=null
function sketch(e) {
  const pad=e.target
  if(!pad.matches('canvas.sketch-pad') || !e.isTrusted)return
  const box=pad.getBoundingClientRect()
  const x=(e.clientX-box.left)/box.width
  const y=(e.clientY-box.top)/box.height
  const ctx=pad.getContext('2d')
  if(e.type==='pointerdown'){
    stroke=[]
    pad.setPointerCapture(e.pointerId)
    ctx.strokeStyle='#1c2638'
    ctx.lineWidth=4
    ctx.lineCap='round'
    ctx.beginPath()
    ctx.moveTo(x*pad.width,y*pad.height)
  }
  if(!stroke)return
  ctx.lineTo(x*pad.width,y*pad.height)
  ctx.stroke()
  stroke.push([e.type,x,y])
  if(e.type==='pointerup'||e.type==='pointercancel'){
    send(e,'sketch',{points:stroke})
    stroke=null
    ctx.clearRect(0,0,pad.width,pad.height)
  }
}
for(const type of ['pointerdown','pointermove','pointerup','pointercancel'])document.addEventListener(type,sketch)
document.addEventListener('click',e=>{
  const control = e.target.closest('button,summary,[role=button],[role=slider],input,textarea,select,a')
  if (control?.matches('#history-button,#sidebar-scrim,.aw-chat-toggle,#title')) {
    toggleSidebar()
    return
  }
  if (control?.matches('.session-row:not([aria-current=true])') && motionAllowed()) {
    transition?.cancel()
    transition=document.querySelector('#message-column')?.animate([{opacity:1},{opacity:.14,offset:.40},{opacity:1}],{duration:300})
  }
  if (drawerOpen && control?.closest('#sidebar,.rail')) toggleSidebar()
  if (control?.matches('input:not([type=checkbox],[type=radio]),textarea,select') || e.target.matches('option')) return
  if (!control && e.target.closest('label')) return
  e.preventDefault()
  const rect = e.target.closest('[role=slider]')?.getBoundingClientRect()
  send(e,'click',{ratio:rect ? (e.clientX-rect.left)/rect.width : 0},control || e.target)
})
document.addEventListener('cancel',e=>{
  e.preventDefault()
  send(e,'cancel',{})
},true)
const scrolling = new WeakMap()
document.addEventListener('scroll',e=>{
  const el = e.target
  if (!el.dataset?.phone || scrolling.has(el)) return
  scrolling.set(el,requestAnimationFrame(()=>{
    scrolling.delete(el)
    send(e,'scroll',{
      x:el.scrollLeft/Math.max(1,el.scrollWidth-el.clientWidth),
      y:el.scrollTop/Math.max(1,el.scrollHeight-el.clientHeight)
    })
  }))
},true)
document.addEventListener('input',e=>{
  if (!['checkbox','radio','file','password'].includes(e.target.type)) send(e,'input',{value:e.target.value})
})
document.addEventListener('keydown',e=>{
  if (e.isComposing || e.shiftKey) return
  if((e.ctrlKey||e.metaKey)&&e.key.toLowerCase()==='u'&&!document.querySelector('dialog[open],.settings-page')){
    e.preventDefault()
    send(e,'key',{key:'u',ctrl:true},document.getElementById('quick-actions'))
    return
  }
  if(e.key==='Escape' && !document.querySelector('dialog:modal') && document.querySelector('.settings-page')){
    e.preventDefault()
    send(e,'key',{key:e.key},document.querySelector('.settings-page'))
    return
  }
  if (e.key === 'Escape' && document.querySelector('dialog:modal')) return
  if ((e.key === 'Escape' && drawerOpen) || ((e.ctrlKey || e.metaKey) && e.key === 'b')) {
    e.preventDefault()
    toggleSidebar()
    return
  }
  if ((e.key === 'Enter' && (e.target.id === 'input' || e.target.matches('.ins-search input'))) || e.key === 'Escape' || e.target.matches('[role=slider]')) {
    e.preventDefault()
    send(e,'key',{key:e.key})
  }
})
