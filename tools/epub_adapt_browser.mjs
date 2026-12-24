#!/usr/bin/env node
// EPUB 适配流程的浏览器渲染助手：用 Chrome DevTools Protocol 精确设置内容视口、截图并输出 DOM 诊断。
// 不用 --window-size 是因为 Chrome headless 在 macOS 上会把布局宽度钳到 500px。
import { spawn } from 'node:child_process';
import { mkdtemp, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import process from 'node:process';

function option(name) {
  const index = process.argv.indexOf(`--${name}`);
  return index >= 0 ? process.argv[index + 1] : undefined;
}

const chromePath = option('chrome');
const url = option('url');
const out = option('out');
const infoPath = option('info');
const width = Number(option('width') || 364);
const height = Number(option('height') || 683);
const dpr = Number(option('dpr') || 1);
const cfi = option('cfi') || '';
const styleCss = option('style-css') || '';
const readerScale = Number(option('reader-scale') || 1);
const readerMode = process.argv.includes('--reader-scale');
const timeoutMs = Number(option('timeout-ms') || 30000);

if (!chromePath || !url || !out) {
  console.error('用法：node epub_adapt_browser.mjs --chrome PATH --url URL --out PATH [--width 364 --height 683 --dpr 1 --cfi CFI --style-css CSS --reader-scale 1.25 --info JSON]');
  process.exit(2);
}

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

// 多看宿主字体别名：浏览器不识别 DK-*，按宿主契约映射到平台等价字体（宋体/黑体/楷体等）。
const FONT_ALIAS_CSS = `
@font-face { font-family: "DK-SONGTI"; src: local("Songti SC"), local("Songti TC"), local("STSong"), local("SimSun"), local("Noto Serif CJK SC"), local("Source Han Serif SC"); }
@font-face { font-family: "DK-SERIF"; src: local("Songti SC"), local("Songti TC"), local("STSong"), local("SimSun"), local("Noto Serif CJK SC"), local("Source Han Serif SC"); }
@font-face { font-family: "DK-FANGSONG"; src: local("FangSong"), local("STFangsong"), local("SimSun"), local("Songti SC"); }
@font-face { font-family: "DK-XIAOBIAOSONG"; src: local("Songti SC"), local("STSong"), local("SimSun"); }
@font-face { font-family: "DK-HEITI"; src: local("PingFang SC"), local("Heiti SC"), local("STHeiti"), local("Noto Sans CJK SC"), local("Microsoft YaHei"); }
@font-face { font-family: "DK-XIHEITI"; src: local("PingFang SC"), local("Heiti SC"), local("STHeiti"), local("Noto Sans CJK SC"); }
@font-face { font-family: "DK-KAITI"; src: local("Kaiti SC"), local("STKaiti"), local("KaiTi"), local("Noto Serif CJK SC"); }
@font-face { font-family: "DK-CODE"; src: local("Menlo"), local("Consolas"), local("Courier New"); }
@font-face { font-family: "DK-SYMBOL"; src: local("Apple Symbols"), local("Segoe UI Symbol"); }
`;

// 在页面内运行：按引擎阅读样式的规则改写作者 CSS 的固定 px 字号/间距；块级定宽定高框同步缩放高度。
function applyReaderScale(scale) {
  const PROPS = /^(font-size|line-height|text-indent|letter-spacing|word-spacing|vertical-align|row-gap|column-gap|gap|margin|margin-(top|right|bottom|left|block|block-start|block-end|inline|inline-start|inline-end)|padding|padding-(top|right|bottom|left|block|block-start|block-end|inline|inline-start|inline-end)|border-spacing)$/;
  const REPLACED = new Set(['IMG', 'SVG', 'IMAGE', 'OBJECT', 'VIDEO', 'CANVAS', 'IFRAME']);
  const scalePx = (value) => String(value).replace(/(-?(?:\d+\.?\d*|\.\d+))px\b/g, (_, number) => {
    const scaled = Number(number) * scale;
    return `${Number(scaled.toFixed(4))}px`;
  });
  const scaleStyle = (style) => {
    const names = [];
    for (let i = 0; i < style.length; i++) names.push(style[i]);
    for (const name of names) {
      if (!PROPS.test(name)) continue;
      const value = style.getPropertyValue(name);
      if (value && /px\b/.test(value)) style.setProperty(name, scalePx(value), style.getPropertyPriority(name));
    }
  };
  const fixedBoxes = [];
  const scaleFixedHeight = (style, selector) => {
    const rawWidth = style.width;
    const rawHeight = style.height;
    if (!/^[0-9.]+px$/.test(rawWidth) || !/^[0-9.]+px$/.test(rawHeight)) return;
    let elements = [];
    try { elements = Array.from(document.querySelectorAll(selector)); } catch { return; }
    const block = elements.find((el) => !REPLACED.has(el.tagName.toUpperCase()) && getComputedStyle(el).display === 'block');
    if (!block) return;
    style.setProperty('height', scalePx(rawHeight), style.getPropertyPriority('height'));
    fixedBoxes.push({ selector, tag: block.tagName, width: rawWidth, height: scalePx(rawHeight) });
  };
  const walkRules = (rules, visit) => {
    for (const rule of Array.from(rules || [])) {
      if (rule.cssRules) walkRules(rule.cssRules, visit);
      if (rule.style) visit(rule);
    }
  };
  for (const sheet of Array.from(document.styleSheets)) {
    let rules;
    try { rules = sheet.cssRules; } catch { continue; }
    walkRules(rules, (rule) => {
      if (!rule.style) return;
      const rawWidth = rule.style.width;
      const rawHeight = rule.style.height;
      scaleStyle(rule.style);
      if (rawWidth && rawHeight && rule.selectorText) scaleFixedHeight(rule.style, rule.selectorText);
    });
  }
  for (const element of Array.from(document.querySelectorAll('[style]'))) {
    if (!element.style) continue;
    const rawWidth = element.style.width;
    const rawHeight = element.style.height;
    scaleStyle(element.style);
    if (rawWidth && rawHeight && /^[0-9.]+px$/.test(rawWidth) && /^[0-9.]+px$/.test(rawHeight) &&
        !REPLACED.has(element.tagName.toUpperCase()) && getComputedStyle(element).display === 'block') {
      element.style.setProperty('height', scalePx(rawHeight), element.style.getPropertyPriority('height'));
      fixedBoxes.push({ selector: element.tagName + (element.id ? `#${element.id}` : ''), tag: element.tagName, width: rawWidth, height: scalePx(rawHeight) });
    }
  }
  // 正文段落：引擎只对非居中、非标题的普通流应用阅读行高；给它们加标记，供注入 CSS 使用。
  for (const element of Array.from(document.querySelectorAll('p'))) {
    if (element.closest('h1,h2,h3,h4,h5,h6,table')) continue;
    const text = element.textContent || '';
    const style = getComputedStyle(element);
    if (style.textAlign === 'center' || text.trim().length <= 8) continue;
    element.classList.add('__epub_adapt_prose');
    if (text.replace(/\s+/g, '').length > 0) element.classList.add('__epub_adapt_para');
  }
  window.__epubAdaptFixedBoxes = fixedBoxes;
  return fixedBoxes;
}

// 在页面内运行：收集分析所需的 DOM 几何、命中 CSS、行内背景跨行重叠与固定框信息。
function collectDomInfo() {
  const round = (value) => Math.round(value * 100) / 100;
  const rectArray = (rect) => [round(rect.left), round(rect.top), round(rect.width), round(rect.height)];
  const css = (element) => getComputedStyle(element);
  const textOf = (element) => (element.textContent || '').trim().replace(/\s+/g, ' ').slice(0, 100);
  const borderInfo = (style) => ({
    top: style.borderTopWidth, right: style.borderRightWidth, bottom: style.borderBottomWidth, left: style.borderLeftWidth,
    color: style.borderTopColor, style: style.borderTopStyle,
  });

  const elements = [];
  for (const element of Array.from(document.querySelectorAll('body, h1, h2, h3, h4, h5, h6, table, div, p, span, img, td'))) {
    const style = css(element);
    const bounds = element.getBoundingClientRect();
    const tag = String(element.tagName).toUpperCase();
    const near = bounds.bottom > -80 && bounds.top < window.innerHeight + 160;
    if (tag !== 'BODY' && !near) continue;
    const hasBackground = (style.backgroundColor !== 'rgba(0, 0, 0, 0)' && style.backgroundColor !== 'transparent') || style.backgroundImage !== 'none';
    const hasBorder = ['Top', 'Right', 'Bottom', 'Left'].some((side) => parseFloat(style[`border${side}Width`]) > 0 && style[`border${side}Style`] !== 'none');
    const keyTag = ['BODY', 'H1', 'H2', 'H3', 'H4', 'H5', 'H6', 'TABLE', 'IMG'].includes(tag);
    const text = textOf(element);
    if (!keyTag && tag !== 'P' && !hasBackground && !hasBorder && style.boxShadow === 'none') continue;
    if (tag === 'P' && !text) continue;
    if (elements.length >= 80) break;
    elements.push({
      tag: element.tagName, id: element.id || '', class: String(element.className || ''), rect: rectArray(bounds),
      text, display: style.display, fontFamily: style.fontFamily, fontSize: style.fontSize, lineHeight: style.lineHeight, color: style.color,
      backgroundColor: style.backgroundColor, backgroundImage: style.backgroundImage, boxShadow: style.boxShadow,
      margin: style.margin, padding: style.padding, border: borderInfo(style),
    });
  }

  // 当前视口内的视觉文本行（逐字符 Range 归行），便于与 engine.json 的 lines 逐行对照。
  const visibleLines = [];
  const textWalker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
  let textNode;
  while ((textNode = textWalker.nextNode())) {
    const value = textNode.nodeValue || '';
    if (!value.trim()) continue;
    let line = null;
    for (let index = 0; index < value.length; index++) {
      const charRange = document.createRange();
      charRange.setStart(textNode, index);
      charRange.setEnd(textNode, index + 1);
      const rect = Array.from(charRange.getClientRects()).find((r) => r.width > 0 && r.height > 0);
      if (!rect || rect.bottom < -20 || rect.top > window.innerHeight + 20) { line = null; continue; }
      if (!line || Math.abs(line.top - round(rect.top)) > 2) {
        line = { top: round(rect.top), bottom: round(rect.bottom), left: round(rect.left), right: round(rect.right), text: '' };
        visibleLines.push(line);
      }
      line.left = Math.min(line.left, round(rect.left));
      line.right = Math.max(line.right, round(rect.right));
      line.text += value[index];
    }
  }
  visibleLines.sort((a, b) => a.top - b.top || a.left - b.left);

  const matchedCss = [];
  const seenCss = new Set();
  const cssFiles = [];
  const walkRules = (rules) => {
    for (const rule of Array.from(rules || [])) {
      if (rule.cssRules) walkRules(rule.cssRules);
      if (!rule.selectorText) continue;
      let matched = false;
      try { matched = !!document.querySelector(rule.selectorText); } catch { /* 选择器 Chrome 不支持 */ }
      if (!matched) continue;
      const text = rule.cssText;
      if (!seenCss.has(text) && matchedCss.length < 200) { seenCss.add(text); matchedCss.push(text); }
    }
  };
  for (const sheet of Array.from(document.styleSheets)) {
    const href = sheet.href || '';
    if (href && !cssFiles.includes(href)) cssFiles.push(href);
    try { walkRules(sheet.cssRules); } catch { /* 跨域或不可读样式表 */ }
  }

  // 找出“行内背景/底边与它之前的文字矩形重叠”：Chrome 会按文档序把后一行背景画在上一行文字之上。
  const inlineOverlaps = [];
  for (const element of Array.from(document.querySelectorAll('span, a, em, strong, code, b, i, mark'))) {
    const style = css(element);
    if (style.display !== 'inline') continue;
    const hasBackground = style.backgroundColor && style.backgroundColor !== 'rgba(0, 0, 0, 0)' && style.backgroundColor !== 'transparent';
    const hasBorder = ['Top', 'Right', 'Bottom', 'Left'].some((side) => parseFloat(style[`border${side}Width`]) > 0 && style[`border${side}Style`] !== 'none');
    if (!hasBackground && !hasBorder) continue;
    const block = element.closest('h1,h2,h3,h4,h5,h6,p,div,li,blockquote') || document.body;
    const earlierText = [];
    const walker = document.createTreeWalker(block, NodeFilter.SHOW_TEXT);
    let node;
    while ((node = walker.nextNode())) {
      if (element.contains(node) || !node.nodeValue || !node.nodeValue.trim()) continue;
      const range = document.createRange();
      range.selectNodeContents(node);
      for (const rect of Array.from(range.getClientRects())) {
        if (rect.width > 0 && rect.height > 0) earlierText.push({ rect, text: node.nodeValue.trim().slice(0, 20) });
      }
    }
    for (const rect of Array.from(element.getClientRects())) {
      if (rect.width <= 0 || rect.height <= 0) continue;
      const previous = earlierText.filter((item) => item.rect.bottom > rect.top + 0.5 && item.rect.top < rect.top &&
        Math.min(item.rect.right, rect.right) - Math.max(item.rect.left, rect.left) > 0.5).sort((a, b) => b.rect.bottom - a.rect.bottom)[0];
      if (!previous) continue;
      const overlapY = previous.rect.bottom - rect.top;
      const overlapX = Math.min(previous.rect.right, rect.right) - Math.max(previous.rect.left, rect.left);
      inlineOverlaps.push({
        tag: element.tagName, class: String(element.className || ''), text: textOf(element).slice(0, 40),
        backgroundColor: style.backgroundColor, rect: rectArray(rect),
        previousLine: rectArray({ left: previous.rect.left, top: previous.rect.top, width: previous.rect.width, height: previous.rect.height }),
        previousText: previous.text, overlap: [round(overlapX), round(overlapY)],
      });
    }
  }

  const bodyStyle = css(document.body);
  const fixedBoxes = (window.__epubAdaptFixedBoxes || []).map((item) => {
    let rect = null;
    try { const element = document.querySelector(item.selector); if (element) rect = rectArray(element.getBoundingClientRect()); } catch { /* 复杂选择器 */ }
    return { ...item, rect };
  });
  return {
    bodyBackground: {
      image: bodyStyle.backgroundImage, color: bodyStyle.backgroundColor, size: bodyStyle.backgroundSize,
      position: bodyStyle.backgroundPosition, repeat: bodyStyle.backgroundRepeat, attachment: bodyStyle.backgroundAttachment,
    },
    elements, visibleLines: visibleLines.slice(0, 100), matchedCss, cssFiles, inlineOverlaps, fixedBoxes,
    fontStatus: Array.from(document.fonts || []).map((font) => ({ family: font.family, weight: font.weight, status: font.status })),
    fontChecks: { dkSongti: document.fonts ? document.fonts.check('20px "DK-SONGTI"') : null },
    failedImages: Array.from(document.images || []).filter((img) => !img.complete || img.naturalWidth === 0).map((img) => img.getAttribute('src')),
  };
}

async function launchChrome() {
  const profile = await mkdtemp(join(tmpdir(), 'epub-adapt-chrome-'));
  const child = spawn(chromePath, [
    '--headless=new', '--disable-gpu', '--hide-scrollbars', '--no-first-run',
    '--no-default-browser-check', '--disable-background-networking', '--disable-component-update',
    '--allow-file-access-from-files', '--remote-debugging-port=0', `--user-data-dir=${profile}`, 'about:blank',
  ], { stdio: ['ignore', 'ignore', 'pipe'] });
  let stderr = '';
  const devtoolsUrl = await new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error(`Chrome 未在 ${timeoutMs}ms 内开放 CDP：${stderr.slice(-400)}`)), timeoutMs);
    child.stderr.on('data', (chunk) => {
      stderr += chunk.toString();
      const match = stderr.match(/DevTools listening on (ws:\/\/\S+)/);
      if (match) { clearTimeout(timer); resolve(match[1]); }
    });
    child.on('error', (error) => { clearTimeout(timer); reject(error); });
    child.on('exit', (code) => { clearTimeout(timer); reject(new Error(`Chrome 提前退出：${code} ${stderr.slice(-200)}`)); });
  });
  return { child, profile, devtoolsUrl };
}

async function main() {
  const { child, profile, devtoolsUrl } = await launchChrome();
  let socket;
  try {
    const port = new URL(devtoolsUrl).port;
    const targets = await (await fetch(`http://127.0.0.1:${port}/json/list`)).json();
    const page = targets.find((target) => target.type === 'page');
    if (!page) throw new Error('Chrome 没有可用的页面 target');
    socket = new WebSocket(page.webSocketDebuggerUrl);
    await new Promise((resolve, reject) => {
      socket.addEventListener('open', resolve, { once: true });
      socket.addEventListener('error', () => reject(new Error('CDP WebSocket 连接失败')), { once: true });
    });
    let sequence = 0;
    const pending = new Map();
    socket.addEventListener('message', (event) => {
      const message = JSON.parse(event.data);
      if (message.id === undefined) return;
      const entry = pending.get(message.id);
      if (!entry) return;
      pending.delete(message.id);
      if (message.error) entry.reject(new Error(`${entry.method}: ${message.error.message}`));
      else entry.resolve(message.result ?? {});
    });
    const call = (method, params = {}) => new Promise((resolve, reject) => {
      const id = ++sequence;
      pending.set(id, { resolve, reject, method });
      socket.send(JSON.stringify({ id, method, params }));
    });
    const evaluate = async (expression, awaitPromise = false) => {
      const result = await call('Runtime.evaluate', { expression, returnByValue: true, awaitPromise });
      if (result.exceptionDetails) throw new Error(`页面脚本异常：${result.exceptionDetails.exception?.description || result.exceptionDetails.text}`);
      return result.result?.value;
    };

    await call('Page.enable');
    await call('Runtime.enable');
    await call('Emulation.setDeviceMetricsOverride', {
      width, height, deviceScaleFactor: dpr, mobile: false,
    });
    await call('Page.navigate', { url });
    const deadline = Date.now() + timeoutMs;
    let ready = false;
    while (Date.now() < deadline) {
      try {
        if (await evaluate('document.readyState') === 'complete') { ready = true; break; }
      } catch { /* 导航尚未建立执行上下文，继续等待 */ }
      await sleep(120);
    }
    if (!ready) throw new Error('页面加载超时');

    await evaluate(`(() => {
      let style = document.getElementById('__epub_adapt_font_aliases');
      if (!style) {
        style = document.createElement('style');
        style.id = '__epub_adapt_font_aliases';
        document.head.appendChild(style);
      }
      style.textContent = ${JSON.stringify(FONT_ALIAS_CSS)};
      return true;
    })()`);

    if (readerMode && Number.isFinite(readerScale)) {
      await evaluate(`(${applyReaderScale.toString()})(${readerScale})`);
    }

    if (styleCss) {
      await evaluate(`(() => {
        let style = document.getElementById('__epub_adapt_style');
        if (!style) {
          style = document.createElement('style');
          style.id = '__epub_adapt_style';
          (document.head || document.documentElement).appendChild(style);
        }
        style.textContent = ${JSON.stringify(styleCss)};
        return true;
      })()`);
    }

    // 等字体和图片解码稳定，再按 CFI 滚动；否则异步资源可能改变行高。
    await evaluate(`(() => {
      window.__epubAdaptReady = false;
      Promise.resolve(document.fonts && document.fonts.ready).then(() => Promise.all(
        Array.from(document.images || []).map((img) => img.complete ? 0 :
          new Promise((resolve) => { img.addEventListener('load', resolve, { once: true }); img.addEventListener('error', resolve, { once: true }); }))
      )).then(() => {
        requestAnimationFrame(() => requestAnimationFrame(() => { window.__epubAdaptReady = true; }));
      });
    })()`);
    while (Date.now() < deadline && !(await evaluate('window.__epubAdaptReady === true'))) await sleep(120);

    const scrollInfo = await evaluate(`(() => {
      function parseSteps(value) {
        const body = value.replace(/^epubcfi\\(/, '').replace(/\\)$/, '');
        const local = body.split('!').pop();
        const result = [];
        for (const part of local.split('/')) {
          const match = part.match(/^(\\d+)(?:\\[([^\\]]*)\\])?(?::(\\d+))?/);
          if (!match) continue;
          result.push({ step: parseInt(match[1], 10), offset: match[3] === undefined ? null : parseInt(match[3], 10) });
        }
        return result;
      }
      function elementChildAt(parent, step) {
        let remaining = step / 2;
        for (const child of Array.from(parent.children || [])) {
          if (--remaining === 0) return child;
        }
        return null;
      }
      function textSlotAt(parent, step, offset) {
        let slot = 1;
        let remaining = offset;
        let boundary = null;
        for (const child of Array.from(parent.childNodes || [])) {
          if (slot > step) break;
          if (child.nodeType === 1) slot += 2;
          if (slot !== step || child.nodeType !== 3) continue;
          const length = (child.nodeValue || '').length;
          if (remaining < length) return { node: child, offset: remaining };
          remaining -= length;
          if (remaining === 0) boundary = { node: child, offset: length };
        }
        return boundary;
      }
      function resolveCfi(value) {
        let node = document.documentElement;
        for (const item of parseSteps(value)) {
          if (item.step % 2 === 0) {
            node = elementChildAt(node, item.step);
            if (!node) return null;
          } else {
            return textSlotAt(node, item.step, item.offset || 0);
          }
        }
        return node ? { node, offset: null } : null;
      }
      let anchor = null;
      const value = ${JSON.stringify(cfi)};
      let anchorTag = null;
      let anchorText = null;
      let savedOffset = null;
      if (value) {
        const target = resolveCfi(value);
        if (target && target.node && target.node.nodeType === 3) {
          const textNode = target.node;
          const text = textNode.nodeValue || '';
          const offset = Math.max(0, Math.min(target.offset == null ? 0 : target.offset, text.length));
          const range = document.createRange();
          const end = Math.min(text.length, Math.max(offset + 1, offset));
          range.setStart(textNode, Math.max(0, end - 1));
          range.setEnd(textNode, end);
          const charRect = Array.from(range.getClientRects()).find((r) => r.width > 0 && r.height > 0);
          if (charRect) {
            // 找到 offset 所在视觉行的上沿：前缀范围每行一个矩形。
            const prefix = document.createRange();
            prefix.setStart(textNode, 0);
            prefix.setEnd(textNode, offset);
            const lineRects = Array.from(prefix.getClientRects()).filter((r) => r.width > 0 && r.height > 0);
            const last = lineRects[lineRects.length - 1];
            const lineTop = last && Math.abs(last.top - charRect.top) < 1.5 ? last.top : charRect.top;
            window.scrollTo(0, Math.max(0, window.scrollY + lineTop));
            anchor = textNode.parentElement;
            anchorTag = anchor ? anchor.tagName : null;
            anchorText = text.slice(offset, offset + 80).trim();
            savedOffset = offset;
          }
        } else if (target && target.node) {
          anchor = target.node;
          window.scrollTo(0, Math.max(0, window.scrollY + anchor.getBoundingClientRect().top));
          anchorTag = anchor.tagName;
          anchorText = (anchor.textContent || '').trim().slice(0, 80);
        }
      }
      if (!anchor) window.scrollTo(0, 0);
      const rect = anchor ? anchor.getBoundingClientRect() : null;
      return {
        scrolledY: window.scrollY,
        anchorTag,
        anchorText,
        anchorOffset: savedOffset,
        anchorTop: rect ? rect.top : null,
        innerWidth: window.innerWidth,
        innerHeight: window.innerHeight,
        devicePixelRatio: window.devicePixelRatio,
        failedImages: Array.from(document.images || []).filter((img) => !img.complete || img.naturalWidth === 0).map((img) => img.getAttribute('src')),
      };
    })()`);
    if (!scrollInfo || scrollInfo.innerWidth !== width || scrollInfo.innerHeight !== height) {
      throw new Error(`视口设置失败：期望 ${width}x${height}，实际 ${JSON.stringify(scrollInfo)}`);
    }
    await sleep(120);
    const dom = await evaluate(`(${collectDomInfo.toString()})()`);
    const info = { ...scrollInfo, ...dom, readerScale };
    const screenshot = await call('Page.captureScreenshot', { format: 'png', fromSurface: true });
    await writeFile(out, Buffer.from(screenshot.data, 'base64'));
    if (infoPath) await writeFile(infoPath, JSON.stringify(info, null, 2));
    console.log(JSON.stringify({ ...scrollInfo, elements: dom.elements.length, inlineOverlaps: dom.inlineOverlaps.length, matchedCss: dom.matchedCss.length }));
    socket.close();
  } finally {
    try { if (socket && socket.readyState < 2) socket.close(); } catch { /* 浏览器已退出 */ }
    child.kill('SIGTERM');
    await sleep(120);
    if (child.exitCode === null) child.kill('SIGKILL');
    await rm(profile, { recursive: true, force: true }).catch(() => {});
  }
}

main().catch((error) => {
  console.error(error.stack || String(error));
  process.exit(1);
});
