const lines = document.querySelector(".lines")
for (let i = 0; i < 32; i++) {
  const line = document.createElementNS(lines.namespaceURI, "path")
  line.setAttribute("d", `M-10 ${44 + i * 10} C360 ${20 + i * 3} 450 ${640 - i * 8} 860 ${382 - i * 4} S1320 ${-68 + i * 16} 1510 ${112 + i * 6}`)
  lines.append(line)
}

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
  full.src = shot.dataset.original || image.src
  full.alt = image.alt
  document.querySelector("#original").href = full.src
  document.querySelector("#source").href = full.src
  document.querySelector("#caption").textContent = shot.dataset.caption
  document.querySelector("#description").textContent = shot.dataset.description
  document.querySelector("#counter").textContent = shot === shelf
    ? "书架"
    : `${index + 1} / ${samples.length}　${shot.querySelector("span").textContent}`
  previous.hidden = next.hidden = shot === shelf
  if (!dialog.open) dialog.showModal()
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
const groupSize = 5
let center = 2

function renderSpread() {
  const group = Math.floor(center / groupSize)
  if (!mobile.matches) center = group * groupSize + 2
  samples.forEach((shot, index) => {
    const slot = (index - center + 2 + samples.length) % samples.length
    shot.hidden = mobile.matches ? slot < 1 || slot > 3 : slot >= groupSize
    shot.dataset.slot = slot
    shot.style.order = slot
  })
  position.textContent = mobile.matches
    ? `${samples[center].querySelector("span").textContent}　${center + 1} / ${samples.length}`
    : `第 ${group + 1} / ${Math.ceil(samples.length / groupSize)} 组`
}

function moveSpread(direction) {
  const step = mobile.matches ? 1 : groupSize
  center = (center + direction * step + samples.length) % samples.length
  renderSpread()
  if (!matchMedia("(prefers-reduced-motion: reduce)").matches) {
    spread.animate([
      { transform: `translateX(${direction * 22}px)`, opacity: 0.6 },
      { transform: "translateX(0)", opacity: 1 }
    ], { duration: 240, easing: "ease-out" })
  }
}

document.querySelector(".back").onclick = () => moveSpread(-1)
document.querySelector(".forward").onclick = () => moveSpread(1)
document.querySelector(".enlarge").onclick = () => samples[center].click()
document.querySelector("#gallery").onkeydown = event => {
  if (event.key !== "ArrowLeft" && event.key !== "ArrowRight") return
  moveSpread(event.key === "ArrowLeft" ? -1 : 1)
  if (spread.contains(event.target)) samples[center].focus({ preventScroll: true })
}
onSwipe(spread, moveSpread)
onSwipe(full, moveViewer)
mobile.addEventListener("change", renderSpread)
renderSpread()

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
