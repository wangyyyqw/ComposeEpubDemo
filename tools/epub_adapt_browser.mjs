#!/usr/bin/env node
// EPUB 适配流程的浏览器渲染助手：用 Chrome DevTools Protocol 精确设置内容视口并截图。
// 不用 --window-size 是因为 Chrome headless 在 macOS 上会把布局宽度钳到 500px。
import { spawn } from 'node:child_process';
import { mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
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
const timeoutMs = Number(option('timeout-ms') || 30000);

if (!chromePath || !url || !out) {
  console.error('用法：node epub_adapt_browser.mjs --chrome PATH --url URL --out PATH [--width 364 --height 683 --dpr 1 --cfi CFI --style-css CSS --info JSON]');
  process.exit(2);
}

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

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
      if (result.exceptionDetails) throw new Error(`页面脚本异常：${result.exceptionDetails.text}`);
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
      function resolveCfi(value) {
        const body = value.replace(/^epubcfi\\(/, '').replace(/\\)$/, '');
        const local = body.split('!').pop();
        const steps = local.split('/').filter(Boolean);
        let node = document.documentElement;
        for (const raw of steps) {
          const [stepText] = raw.split(':');
          const step = parseInt(stepText, 10);
          if (!Number.isFinite(step) || !node) break;
          if (step % 2 === 0) {
            node = node.children[step / 2 - 1] || null;
          } else {
            const texts = Array.from(node.childNodes || []).filter((item) => item.nodeType === 3);
            node = texts[(step - 1) / 2] || null;
          }
        }
        if (!node) return null;
        return node.nodeType === 3 ? node.parentElement : node;
      }
      let anchor = null;
      const value = ${JSON.stringify(cfi)};
      if (value) anchor = resolveCfi(value);
      if (anchor) window.scrollTo(0, Math.max(0, anchor.getBoundingClientRect().top + window.scrollY));
      else window.scrollTo(0, 0);
      const rect = anchor ? anchor.getBoundingClientRect() : null;
      return {
        scrolledY: window.scrollY,
        anchorTag: anchor ? anchor.tagName : null,
        anchorText: anchor ? (anchor.textContent || '').trim().slice(0, 80) : null,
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
    const screenshot = await call('Page.captureScreenshot', { format: 'png', fromSurface: true });
    await writeFile(out, Buffer.from(screenshot.data, 'base64'));
    if (infoPath) await writeFile(infoPath, JSON.stringify(scrollInfo, null, 2));
    console.log(JSON.stringify(scrollInfo));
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
