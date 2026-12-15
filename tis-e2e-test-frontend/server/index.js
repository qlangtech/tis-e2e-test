/**
 * Node 中间层：文件是唯一事实源，tail results/<runId>/events.jsonl 增量推送给前端。
 * 端口 3100。
 *   GET /api/runs                 列出 results/ 下全部 run（含进行中标记）
 *   GET /api/runs/:id/events      全量回放 events.jsonl（done=true 表示 runFinished 已出现）
 *   GET /api/runs/:id/case.json   案例配置
 *   GET /screenshots/:runId/:file 截图静态资源
 *   WS  /ws/:runId                增量推送新事件行
 */
const express = require('express');
const fs = require('fs');
const path = require('path');
const http = require('http');
const { WebSocketServer } = require('ws');

const RESULTS_ROOT = process.env.E2E_RESULTS_ROOT
  || path.resolve(__dirname, '../../results');
const PORT = process.env.E2E_UI_PORT || 3100;

const app = express();
app.use(express.json());
app.use((req, res, next) => {
  res.setHeader('Access-Control-Allow-Origin', '*');
  next();
});

// ── /api/runs ────────────────────────────────────────────────
app.get('/api/runs', (req, res) => {
  let runs = [];
  try {
    for (const name of fs.readdirSync(RESULTS_ROOT)) {
      const dir = path.join(RESULTS_ROOT, name);
      if (!fs.statSync(dir).isDirectory()) continue;
      const eventsPath = path.join(dir, 'events.jsonl');
      if (!fs.existsSync(eventsPath)) continue;
      runs.push({ runId: name, dir });
    }
  } catch (e) { /* results root missing */ }
  runs.sort((a, b) => b.runId.localeCompare(a.runId));
  res.json({ runs: runs.map(r => r.runId) });
});

// ── /api/runs/:id/events（全量回放） ─────────────────────────
app.get('/api/runs/:id/events', (req, res) => {
  const eventsPath = path.join(RESULTS_ROOT, req.params.id, 'events.jsonl');
  if (!fs.existsSync(eventsPath)) {
    return res.status(404).json({ error: 'run not found: ' + req.params.id });
  }
  const events = [];
  let done = false;
  const lines = fs.readFileSync(eventsPath, 'utf8').split('\n');
  for (const line of lines) {
    if (!line.trim()) continue;
    try {
      const e = JSON.parse(line);
      events.push(e);
      if (e.event === 'runFinished') done = true;
    } catch (ignore) { /* 半行（写入中）跳过 */ }
  }
  res.json({ done, events });
});

// ── /api/runs/:id/case.json ──────────────────────────────────
app.get('/api/runs/:id/case.json', (req, res) => {
  // case 配置在 runner 侧 cases 目录；这里只透传 run 内存的 caseSnapshot.json（若有）
  const snap = path.join(RESULTS_ROOT, req.params.id, 'caseSnapshot.json');
  if (fs.existsSync(snap)) return res.sendFile(snap);
  res.status(404).json({ error: 'no caseSnapshot' });
});

// ── screenshots ──────────────────────────────────────────────
app.get('/screenshots/:runId/:file', (req, res) => {
  const f = path.join(RESULTS_ROOT, req.params.runId, 'screenshots', path.basename(req.params.file));
  if (fs.existsSync(f)) return res.sendFile(f);
  res.status(404).end();
});

// ── WS 增量推送 ──────────────────────────────────────────────
const server = http.createServer(app);
const wss = new WebSocketServer({ server });
const watchers = new Map(); // runId -> fs watcher

wss.on('connection', (ws, req) => {
  const runId = req.url.replace(/^\/ws\//, '').split('?')[0];
  const eventsPath = path.join(RESULTS_ROOT, runId, 'events.jsonl');
  if (!fs.existsSync(eventsPath)) {
    ws.send(JSON.stringify({ event: '__notfound__', runId }));
    return;
  }
  let offset = fs.statSync(eventsPath).size;
  // 连接建立即从当前末尾开始 tail（回放由 REST 完成，WS 只管增量）
  const sendNew = () => {
    fs.open(eventsPath, 'r', (err, fd) => {
      if (err) return;
      const len = fs.fstatSync(fd).size;
      if (len <= offset) { fs.closeSync(fd); return; }
      const buf = Buffer.alloc(len - offset);
      fs.read(fd, buf, 0, buf.length, offset, (e2) => {
        fs.closeSync(fd);
        if (e2) return;
        offset = len;
        for (const line of buf.toString('utf8').split('\n')) {
          if (line.trim()) {
            try { ws.send(line); } catch (ignore) { }
          }
        }
      });
    });
  };
  let watcher = watchers.get(runId);
  if (!watcher) {
    watcher = { listeners: new Set() };
    watchers.set(runId, watcher);
    try {
      watcher.fsWatch = fs.watch(path.dirname(eventsPath), (evt, filename) => {
        if (filename === 'events.jsonl') watcher.listeners.forEach(fn => fn());
      });
    } catch (ignore) { }
  }
  watcher.listeners.add(sendNew);
  sendNew();
  ws.on('close', () => {
    watcher.listeners.delete(sendNew);
    if (watcher.listeners.size === 0 && watcher.fsWatch) {
      watcher.fsWatch.close();
      watchers.delete(runId);
    }
    clearInterval(pollTimer);
  });
  // fs.watch 在 macOS 偶发丢事件，轮询兜底
  const pollTimer = setInterval(sendNew, 2000);
});

server.listen(PORT, () => console.log(`e2e report server: http://localhost:${PORT}`));
