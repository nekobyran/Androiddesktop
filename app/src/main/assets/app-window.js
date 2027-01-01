// Only app-owned forms use this host. External sites never load this script.
(() => {
  let order = 1000
  const minimized = new Set()
  function dock() {
    let y = 8
    for (const button of minimized) {
      button.style.bottom = y + "px"
      y += button.offsetHeight + 4
    }
  }
  window.showAppWindow = dialog => {
    if (document.documentElement.dataset.displayMode !== "Desktop") return dialog.showModal()
    if (dialog.open) return
    const previous = document.activeElement
    const bar = document.createElement("div")
    bar.className = "app-window-bar"
    const caption = document.createElement("span")
    caption.textContent = dialog.querySelector("h1,h2,h3,legend,strong")?.textContent || dialog.getAttribute("aria-label") || "窗口"
    function button(text, label) {
      const view = document.createElement("button")
      view.type = "button"
      view.textContent = text
      view.setAttribute("aria-label",label)
      return view
    }
    const minimize = button("−", "最小化")
    const exit = button("×", "关闭")
    const restore = button("恢复 · " + caption.textContent, "恢复窗口")
    restore.className = "app-window-restore"
    bar.append(caption, minimize, exit)
    const original = ["left","top","z-index","visibility"].map(k => [k, dialog.style.getPropertyValue(k)])
    dialog.prepend(bar)
    dialog.classList.add("app-window-frame")
    const events = new AbortController()
    const options = {signal:events.signal}
    const front = () => { dialog.style.zIndex = String(++order) }
    function place(x, y) {
      dialog.style.left = Math.max(0, Math.min(innerWidth - dialog.offsetWidth, x)) + "px"
      dialog.style.top = Math.max(0, Math.min(innerHeight - dialog.offsetHeight, y)) + "px"
    }
    function close() {
      if (dialog.dispatchEvent(new Event("cancel", {cancelable:true})) && dialog.open) dialog.close()
    }
    function undock() {
      minimized.delete(restore)
      restore.remove()
      dock()
    }
    dialog.addEventListener("pointerdown", front, options)
    exit.onclick = close
    minimize.onclick = () => {
      minimized.add(restore)
      document.body.append(restore)
      dialog.style.visibility = "hidden"
      dock()
      restore.focus()
    }
    restore.onclick = () => {
      undock()
      dialog.style.visibility = "visible"
      front()
      minimize.focus()
    }
    bar.onpointerdown = e => {
      if (e.button !== 0 || e.target.closest("button")) return
      const dx = e.clientX - dialog.offsetLeft
      const dy = e.clientY - dialog.offsetTop
      bar.setPointerCapture(e.pointerId)
      bar.onpointermove = move => place(move.clientX - dx, move.clientY - dy)
      bar.onlostpointercapture = () => { bar.onpointermove = null }
    }
    dialog.addEventListener("keydown", e => {
      if (e.key !== "Escape" || e.defaultPrevented) return
      e.preventDefault()
      close()
    }, options)
    window.addEventListener("resize", () => place(dialog.offsetLeft, dialog.offsetTop), options)
    dialog.addEventListener("close", () => {
      events.abort()
      undock()
      bar.remove()
      dialog.classList.remove("app-window-frame")
      for (const [key,value] of original) dialog.style.setProperty(key,value)
      if (previous?.isConnected && document.activeElement === document.body) previous.focus()
    }, {once:true})
    dialog.show()
    front()
    place((innerWidth - dialog.offsetWidth) / 2, (innerHeight - dialog.offsetHeight) / 2)
  }
})()
