const lines = document.querySelector(".lines")
for (let i = 0; i < 32; i++) {
  const line = document.createElementNS(lines.namespaceURI, "path")
  line.setAttribute("d", `M-10 ${44 + i * 10} C360 ${20 + i * 3} 450 ${640 - i * 8} 860 ${382 - i * 4} S1320 ${-68 + i * 16} 1510 ${112 + i * 6}`)
  lines.append(line)
}

const gallery = document.querySelector("#gallery")
const spread = document.querySelector(".spread")
const samples = Array.from(spread.children)
const shelf = document.querySelector(".reader .phone")
const dialog = document.querySelector("dialog")
const full = document.querySelector("#full")
const [previous, next] = document.querySelectorAll(".controls button")
let current

function display(shot, index) {
  current = index
  const image = shot.querySelector("img")
  full.src = shot.dataset.original
  full.alt = image.alt
  document.querySelector("#original").href = full.src
  document.querySelector("#source").href = full.src
  document.querySelector("#caption").textContent = shot.dataset.caption
  document.querySelector("#description").textContent = shot.dataset.description
  document.querySelector("#counter").textContent = shot === shelf
    ? "书架"
    : `${index + 1} / ${samples.length}　${shot.querySelector("span").textContent}`
  previous.hidden = next.hidden = shot === shelf
  if (!dialog.open) {
    dialog.showModal()
    scheduleSlide()
  }
}

function moveViewer(direction) {
  if (current === undefined) return
  const index = (current + direction + samples.length) % samples.length
  display(samples[index], index)
}

samples.forEach((shot, index) => shot.onclick = () => display(shot, index))
shelf.onclick = () => display(shelf)
previous.onclick = () => moveViewer(-1)
next.onclick = () => moveViewer(1)
dialog.querySelector(".close").onclick = () => dialog.close()
dialog.onclick = event => {
  if (event.target === dialog) dialog.close()
}
dialog.onkeydown = event => {
  if (event.key === "ArrowRight") next.click()
  if (event.key === "ArrowLeft") previous.click()
}

function onSwipe(element, move) {
  let start
  element.ontouchstart = event => {
    start = event.touches.length === 1 ? event.touches[0] : null
  }
  element.ontouchend = event => {
    if (!start || window.visualViewport.scale !== 1) return
    const dx = event.changedTouches[0].clientX - start.clientX
    const dy = event.changedTouches[0].clientY - start.clientY
    if (Math.abs(dx) > Math.max(45, Math.abs(dy))) move(-Math.sign(dx))
  }
}

const mobile = matchMedia("(max-width: 760px)")
const position = document.querySelector("#position")
let center = 2
let timer
let hovering = false

function scheduleSlide() {
  clearTimeout(timer)
  const paused = hovering || document.hidden || dialog.open
  position.setAttribute("aria-live", paused ? "polite" : "off")
  if (!paused) timer = setTimeout(() => moveSpread(1), 3000)
}

gallery.onpointerenter = () => {
  hovering = true
  scheduleSlide()
}
gallery.onpointerleave = () => {
  hovering = false
  scheduleSlide()
}
gallery.addEventListener("focusin", event => {
  if (event.target.matches(":focus-visible")) clearTimeout(timer)
})
gallery.addEventListener("focusout", scheduleSlide)
document.addEventListener("visibilitychange", scheduleSlide)
dialog.addEventListener("close", scheduleSlide)

function renderSpread() {
  const count = samples.length
  const half = Math.floor(count / 2)
  const radius = mobile.matches ? 1 : 2
  samples.forEach((shot, index) => {
    // 取环上最短距离，让首尾两张始终相邻。
    const offset = (index - center + count + half) % count - half
    shot.dataset.slot = Math.max(-1, Math.min(5, offset + 2))
    shot.inert = Math.abs(offset) > radius
    // 提前加载两侧各一张，切换时无需等待整组图片。
    const preview = shot.querySelector("img[data-preview]")
    if (preview && Math.abs(offset) <= radius + 1) {
      preview.src = preview.dataset.preview
      delete preview.dataset.preview
    }
  })
  const label = samples[center].querySelector("span").textContent
  position.textContent = mobile.matches
    ? `${label}　${center + 1} / ${count}`
    : `第 ${center + 1} / ${count} 张`
}

function moveSpread(direction) {
  center = (center + direction + samples.length) % samples.length
  spread.classList.add("sliding")
  renderSpread()
  scheduleSlide()
}

document.querySelector(".back").onclick = () => moveSpread(-1)
document.querySelector(".forward").onclick = () => moveSpread(1)
document.querySelector(".enlarge").onclick = () => samples[center].click()
gallery.onkeydown = event => {
  if (event.key !== "ArrowLeft" && event.key !== "ArrowRight") return
  moveSpread(event.key === "ArrowLeft" ? -1 : 1)
  if (spread.contains(event.target)) samples[center].focus({ preventScroll: true })
}
onSwipe(spread, moveSpread)
onSwipe(full, moveViewer)
mobile.addEventListener("change", renderSpread)
renderSpread()
scheduleSlide()

const copy = document.querySelector("#copy")
copy.onclick = async () => {
  const snippet = document.querySelector("#snippet")
  const label = copy.querySelector("span")
  try {
    await navigator.clipboard.writeText(snippet.textContent)
    label.textContent = "已复制"
  } catch {
    window.getSelection().selectAllChildren(snippet)
    label.textContent = "已选中，请手动复制"
  }
  setTimeout(() => label.textContent = "复制代码", 2500)
}
