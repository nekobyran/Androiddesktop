const root = document.documentElement
const template = document.createElement('template')
let socket
let loaded = false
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
  for (const toggle of scope.querySelectorAll('#sidebar-toggle,#history-button,.aw-chat-toggle')) {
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
  let current = parent.firstChild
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
  socket.onmessage = event => {
    const data = JSON.parse(event.data)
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
    Object.assign(root.dataset,data.root)
    root.style.cssText = data.style
    document.body.className = data.body
    template.innerHTML = data.html
    layout(template.content)
    const initial = !document.querySelector('[data-phone]')
    patch(document.body,template.content)
    for (const [id,[value,checked]] of Object.entries(data.values)) {
      const field = document.querySelector('[data-phone="'+id+'"]')
      if (!field || field === document.activeElement && field.type !== 'checkbox' && value) continue
      field.value = value
      field.checked = checked
    }
    if (initial) requestAnimationFrame(() => document.querySelector('.message:last-child')?.scrollIntoView())
  }
}
connect()
function send(e,kind,extra) {
  if (!e.isTrusted || !e.target.dataset.phone || socket.readyState !== WebSocket.OPEN) return
  socket.send(JSON.stringify({kind,id:Number(e.target.dataset.phone),...extra}))
}
document.addEventListener('click',e=>{
  if (e.target.closest('#sidebar-toggle,#history-button,#sidebar-scrim,.aw-chat-toggle')) {
    toggleSidebar()
    return
  }
  if (drawerOpen && e.target.closest('#sidebar button,.rail button')) toggleSidebar()
  if (e.target.closest('a,label,input,textarea,select,option')) {
    if (e.target.closest('a')) e.preventDefault()
    if (!e.target.matches('input[type=checkbox],input[type=radio]')) return
  }
  e.preventDefault()
  const rect = e.target.closest('[role=slider]')?.getBoundingClientRect()
  send(e,'click',{ratio:rect ? (e.clientX-rect.left)/rect.width : 0})
})
document.addEventListener('input',e=>{
  if (!['checkbox','radio','file','password'].includes(e.target.type)) send(e,'input',{value:e.target.value})
})
document.addEventListener('keydown',e=>{
  if (e.isComposing || e.shiftKey) return
  if ((e.key === 'Escape' && drawerOpen) || ((e.ctrlKey || e.metaKey) && e.key === 'b')) {
    e.preventDefault()
    toggleSidebar()
    return
  }
  if ((e.key === 'Enter' && e.target.id === 'input') || e.key === 'Escape' || e.target.matches('[role=slider]')) {
    e.preventDefault()
    send(e,'key',{key:e.key})
  }
})
