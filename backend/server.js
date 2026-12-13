const http = require('http');
const fs = require('fs');
const path = require('path');
const { WebSocketServer } = require('ws');

const PORT = process.env.PORT || 3000;
const RETENTION_FILE = path.join(__dirname, 'retention.json');
const THIRTY_DAYS_MS = 30 * 24 * 60 * 60 * 1000;

let latestData = null;
let history = [];

try {
  if (fs.existsSync(RETENTION_FILE)) {
    const raw = JSON.parse(fs.readFileSync(RETENTION_FILE, 'utf8'));
    if (Array.isArray(raw)) history = raw;
  }
} catch (_) {}

function pruneHistory(now = Date.now()) {
  history = history.filter((entry) => now - entry.ts <= THIRTY_DAYS_MS);
}

function recordSnapshot(data, now = Date.now()) {
  pruneHistory(now);
  const last = history[history.length - 1];
  if (!last || now - last.ts >= 60_000) {
    const players = Array.isArray(data.players) ? data.players : [];
    history.push({
      ts: now,
      onlinePlayers: Number(data.onlinePlayers ?? players.length),
      tps: Number(data.tps ?? 20),
      ramUsedMb: Number(data.ramUsedMb ?? 0),
      totalBlocksBroken: Number(data.totalBlocksBroken ?? 0),
      playerNames: players.map((p) => p.name).filter(Boolean)
    });
    try {
      fs.writeFileSync(RETENTION_FILE, JSON.stringify(history));
    } catch (_) {}
  }
}

function computeRetention(now = Date.now()) {
  pruneHistory(now);
  const periods = [
    { key: '1h', label: 'Dernière heure', ms: 60 * 60 * 1000 },
    { key: '24h', label: '24 heures', ms: 24 * 60 * 60 * 1000 },
    { key: '7d', label: '7 jours', ms: 7 * 24 * 60 * 60 * 1000 },
    { key: '30d', label: '30 jours', ms: THIRTY_DAYS_MS }
  ];

  const result = {};
  for (const p of periods) {
    const slice = history.filter((item) => now - item.ts <= p.ms);
    if (slice.length === 0) {
      result[p.key] = {
        label: p.label,
        samples: 0,
        avgPlayers: 0,
        peakPlayers: 0,
        avgTps: 20,
        uniquePlayers: 0,
        retentionPct: 0,
        blocksBrokenDelta: 0
      };
      continue;
    }

    const uniqueSet = new Set();
    let sumPlayers = 0;
    let peakPlayers = 0;
    let sumTps = 0;
    let returningSamples = 0;

    for (const s of slice) {
      sumPlayers += s.onlinePlayers;
      if (s.onlinePlayers > peakPlayers) peakPlayers = s.onlinePlayers;
      sumTps += s.tps;
      if (s.onlinePlayers > 0) returningSamples++;
      for (const name of s.playerNames || []) uniqueSet.add(name);
    }

    const firstBlocks = Number(slice[0].totalBlocksBroken ?? 0);
    const lastBlocks = Number(slice[slice.length - 1].totalBlocksBroken ?? 0);
    const retentionPct = Math.round((returningSamples / slice.length) * 100);

    result[p.key] = {
      label: p.label,
      samples: slice.length,
      avgPlayers: Number((sumPlayers / slice.length).toFixed(1)),
      peakPlayers,
      avgTps: Number((sumTps / slice.length).toFixed(2)),
      uniquePlayers: uniqueSet.size,
      retentionPct,
      blocksBrokenDelta: Math.max(0, lastBlocks - firstBlocks)
    };
  }
  return result;
}

const server = http.createServer((req, res) => {
  res.setHeader('Access-Control-Allow-Origin', '*');
  res.setHeader('Access-Control-Allow-Methods', 'GET, POST, OPTIONS');
  res.setHeader('Access-Control-Allow-Headers', 'Content-Type');

  if (req.method === 'OPTIONS') {
    res.writeHead(204);
    return res.end();
  }

  if (req.method === 'GET' && req.url === '/') {
    res.writeHead(200, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({
      ok: true,
      hasData: Boolean(latestData),
      retention: computeRetention(),
      latestData
    }));
  }

  if (req.method === 'POST' && req.url === '/api/ingest') {
    let body = '';
    req.on('data', (chunk) => { body += chunk.toString(); });
    req.on('end', () => {
      try {
        latestData = JSON.parse(body);
        const now = Date.now();
        recordSnapshot(latestData, now);
        const packet = JSON.stringify({
          type: 'telemetry',
          data: latestData,
          retention: computeRetention(now)
        });
        wss.clients.forEach((client) => {
          if (client.readyState === 1) {
            client.send(packet);
          }
        });
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ ok: true }));
      } catch (err) {
        res.writeHead(400, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ ok: false, error: err.message }));
      }
    });
    return;
  }

  res.writeHead(404);
  res.end('Not found');
});

const wss = new WebSocketServer({ server });

wss.on('connection', (ws) => {
  const now = Date.now();
  if (latestData) {
    ws.send(JSON.stringify({
      type: 'telemetry',
      data: latestData,
      retention: computeRetention(now)
    }));
  }
});

server.listen(PORT, () => {
  console.log(`MineWork relay listening on ${PORT}`);
});
