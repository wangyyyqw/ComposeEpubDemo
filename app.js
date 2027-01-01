const lines = document.querySelector(".lines")
for (let i = 0; i < 32; i++) {
  const line = document.createElementNS(lines.namespaceURI, "path")
  line.setAttribute("d", `M-10 ${44 + i * 10} C360 ${20 + i * 3} 450 ${640 - i * 8} 860 ${382 - i * 4} S1320 ${-68 + i * 16} 1510 ${112 + i * 6}`)
  lines.append(line)
}

const shots = Array.from(document.querySelectorAll(".phone"))
const spread = document.querySelector(".spread")
const dialog = document.querySelector("dialog")
const full = document.querySelector("#full")
const note = document.querySelector("#note")
const [previous, next] = document.querySelectorAll(".controls button")
let current = 0

function showImage(src, alt) {
  full.src = src
  full.alt = alt
  document.querySelector("#original").href = src
  document.querySelector("#source").href = src
}

function display(index) {
  current = (index + shots.length) % shots.length
  const shot = shots[current]
  const image = shot.querySelector("img")
  showImage(shot.dataset.original || image.src, image.alt)
  document.querySelector("#caption").textContent = shot.dataset.caption
  document.querySelector("#description").textContent = shot.dataset.description
  const label = shot.querySelector("span")?.textContent || "书架"
  document.querySelector("#counter").textContent = `${current + 1} / ${shots.length}　${label}`
  note.hidden = !shot.dataset.note
  note.textContent = "查看脚注弹窗"
  if (!dialog.open) dialog.showModal()
}

shots.forEach((shot, index) => shot.onclick = () => display(index))
note.onclick = () => {
  const shot = shots[current]
  if (full.getAttribute("src") === shot.dataset.note) return display(current)
  showImage(shot.dataset.note, "点击第一处注号后，原文上方弹出脚注释义")
  note.textContent = "返回原文截图"
}
previous.onclick = () => display(current - 1)
next.onclick = () => display(current + 1)
dialog.querySelector(".close").onclick = () => dialog.close()
dialog.onclick = event => {
  if (event.target === dialog) dialog.close()
}
dialog.onkeydown = event => {
  if (event.key === "ArrowRight") next.click()
  if (event.key === "ArrowLeft") previous.click()
}

let startX
full.ontouchstart = event => startX = event.touches[0].clientX
full.ontouchend = event => {
  const distance = event.changedTouches[0].clientX - startX
  if (Math.abs(distance) > 45 && window.visualViewport.scale === 1) {
    display(current - Math.sign(distance))
  }
}

spread.scrollTo({ left: (spread.scrollWidth - spread.clientWidth) / 2, behavior: "instant" })
document.querySelector(".enlarge").onclick = () => {
  const center = window.innerWidth / 2
  const distance = shot => Math.abs(shot.getBoundingClientRect().left + shot.offsetWidth / 2 - center)
  const nearest = [...spread.children].reduce((a, b) => distance(a) < distance(b) ? a : b)
  nearest.click()
}

const pages = document.querySelector("#pages")
const [back, forward] = document.querySelectorAll(".browse button")

function updateBrowse() {
  back.disabled = pages.scrollLeft <= 1
  forward.disabled = pages.scrollLeft + pages.clientWidth >= pages.scrollWidth - 1
}

back.onclick = () => pages.scrollBy({ left: -pages.clientWidth })
forward.onclick = () => pages.scrollBy({ left: pages.clientWidth })
pages.addEventListener("scroll", updateBrowse)
new ResizeObserver(updateBrowse).observe(pages)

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
