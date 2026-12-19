import express from 'express';
import http from 'http';
import { WebSocketServer } from 'ws';
import crypto from 'crypto';
import fs from 'fs';
import path from 'path';

const app = express();
app.use(express.json({ limit: '4mb' }));

app.use((req, res, next) => {
  res.header('Access-Control-Allow-Origin', '*');
  res.header('Access-Control-Allow-Headers', 'Origin, X-Requested-With, Content-Type, Accept, Authorization, X-Api-Key');
  res.header('Access-Control-Allow-Methods', 'GET, POST, OPTIONS');
  if (req.method === 'OPTIONS') return res.sendStatus(204);
  next();
});

const PASSWORDS = {
  Kalwa: process.env.PASS_KALWA || '',
  SteveQuest: process.env.PASS_STEVEQUEST || ''
};

const PLUGIN_API_KEY = process.env.PLUGIN_API_KEY || '';
const WORKSPACE_ROOT = process.env.SERVER_FILES_ROOT ? path.resolve(process.env.SERVER_FILES_ROOT) : null;

const sessions = new Map();
const pendingActions = [];
const moderationLogs = [];
const consoleLogs = [];
let latestTelemetry = null;

function safeEqual(a, b) {
  if (typeof a !== 'string' || typeof b !== 'string' || !a || !b) return false;
  const ba = Buffer.from(a, 'utf8');
  const bb = Buffer.from(b, 'utf8');
  if (ba.length !== bb.length) return false;
  return crypto.timingSafeEqual(ba, bb);
}

function requireAuth(req, res, next) {
  const header = req.headers.authorization || '';
  const token = header.startsWith('Bearer ') ? header.slice(7) : '';
  const session = sessions.get(token);
  if (!session || session.exp < Date.now()) {
    sessions.delete(token);
    return res.status(401).json({ error: 'Non authentifié' });
  }
  req.user = session.user;
  next();
}

function requirePluginKey(req, res, next) {
  if (!PLUGIN_API_KEY) return next();
  const provided = String(req.headers['x-api-key'] || '');
  if (!safeEqual(provided, PLUGIN_API_KEY)) {
    return res.status(401).json({ error: 'Clé plugin invalide' });
  }
  next();
}

function resolveSafePath(relPath = '') {
  if (!WORKSPACE_ROOT) return null;
  const cleaned = String(relPath).replace(/^\/+/, '');
  const resolved = path.resolve(WORKSPACE_ROOT, cleaned);
  if (resolved !== WORKSPACE_ROOT && !resolved.startsWith(WORKSPACE_ROOT + path.sep)) {
    return null;
  }
  return resolved;
}

app.post('/api/auth/login', (req, res) => {
  const { username, password } = req.body || {};
  const expected = Object.prototype.hasOwnProperty.call(PASSWORDS, username) ? PASSWORDS[username] : '';

  if (safeEqual(password, expected)) {
    const token = crypto.randomBytes(32).toString('hex');
    const ttlMs = 1000 * 60 * 60 * 12;
    sessions.set(token, { user: username, exp: Date.now() + ttlMs });
    return res.json({ token, user: username, expiresInMs: ttlMs });
  }
  return res.status(401).json({ error: 'Identifiant ou mot de passe invalide' });
});

app.post('/api/auth/logout', requireAuth, (req, res) => {
  const token = req.headers.authorization.slice(7);
  sessions.delete(token);
  res.json({ ok: true });
});

app.get('/api/auth/me', requireAuth, (req, res) => {
  res.json({ ok: true, user: req.user });
});

const server = http.createServer(app);
const wss = new WebSocketServer({ server });

function broadcast(payload) {
  const raw = JSON.stringify(payload);
  for (const client of wss.clients) {
    if (client.readyState === 1) {
      client.send(raw);
    }
  }
}

wss.on('connection', (ws) => {
  if (latestTelemetry) {
    ws.send(JSON.stringify({
      type: 'telemetry',
      data: { ...latestTelemetry, moderationLogs: moderationLogs.slice(-100) }
    }));
  }
});

app.post('/api/ingest', requirePluginKey, (req, res) => {
  const body = req.body || {};
  if (Array.isArray(body.moderationEvents)) {
    for (const ev of body.moderationEvents) {
      const entry = {
        id: ev.id || crypto.randomUUID(),
        ts: ev.ts || Date.now(),
        by: ev.by || 'Serveur',
        type: ev.type || 'INFO',
        target: ev.target || '-',
        duration: ev.duration || '',
        reason: ev.reason || '',
        chatMessage: ev.chatMessage || ''
      };
      moderationLogs.push(entry);
      consoleLogs.push({
        ts: entry.ts,
        line: `[${new Date(entry.ts).toLocaleTimeString('fr-FR')}] [${entry.type}] ${entry.chatMessage || entry.reason}`
      });
    }
    if (moderationLogs.length > 250) {
      moderationLogs.splice(0, moderationLogs.length - 250);
    }
    if (consoleLogs.length > 300) {
      consoleLogs.splice(0, consoleLogs.length - 300);
    }
  }

  latestTelemetry = {
    ...body,
    moderationLogs: moderationLogs.slice(-100)
  };
  broadcast({ type: 'telemetry', data: latestTelemetry });
  res.json({ ok: true });
});

app.post('/api/actions', requireAuth, (req, res) => {
  const { player, container, action, slot, material, amount, reason, durationMinutes } = req.body || {};
  if (!player || !action) {
    return res.status(400).json({ error: 'Paramètres manquants' });
  }
  const cmd = {
    id: crypto.randomUUID(),
    by: req.user,
    ts: Date.now(),
    player: String(player),
    container: String(container || 'INVENTORY'),
    action: String(action).toUpperCase(),
    slot: Number.isFinite(Number(slot)) ? Number(slot) : -1,
    material: material ? String(material) : '',
    amount: Number.isFinite(Number(amount)) ? Number(amount) : 1,
    reason: reason ? String(reason).slice(0, 200) : 'Aucune raison',
    durationMinutes: Number.isFinite(Number(durationMinutes)) ? Math.max(0, Number(durationMinutes)) : 60
  };
  pendingActions.push(cmd);
  consoleLogs.push({
    ts: cmd.ts,
    line: `[${new Date(cmd.ts).toLocaleTimeString('fr-FR')}] [ACTION] ${cmd.by} -> ${cmd.action} (${cmd.player}) : ${cmd.reason}`
  });
  console.log(`[ACTION] ${cmd.by} -> ${cmd.action} sur ${cmd.player} (${cmd.container}) raison="${cmd.reason}"`);
  res.json({ ok: true, queued: cmd });
});

app.get('/api/actions', requirePluginKey, (req, res) => {
  const batch = pendingActions.splice(0, pendingActions.length);
  res.json({ actions: batch });
});

app.post('/api/console/log', requirePluginKey, (req, res) => {
  const lines = Array.isArray(req.body?.lines) ? req.body.lines : [];
  for (const line of lines) {
    consoleLogs.push({
      ts: Date.now(),
      line: String(line).slice(0, 500)
    });
  }
  if (consoleLogs.length > 300) {
    consoleLogs.splice(0, consoleLogs.length - 300);
  }
  broadcast({ type: 'console', lines: consoleLogs.slice(-150) });
  res.json({ ok: true });
});

app.get('/api/console/log', requireAuth, (req, res) => {
  res.json({ lines: consoleLogs.slice(-150) });
});

app.get('/api/files', requireAuth, (req, res) => {
  const target = resolveSafePath(req.query.path || '');
  if (!target) {
    return res.status(503).json({ error: 'SERVER_FILES_ROOT non configuré sur le relais' });
  }
  if (!fs.existsSync(target)) {
    return res.status(404).json({ error: 'Chemin introuvable' });
  }
  const stat = fs.statSync(target);
  if (!stat.isDirectory()) {
    return res.status(400).json({ error: 'Le chemin ciblé n’est pas un dossier' });
  }
  const entries = fs.readdirSync(target, { withFileTypes: true }).map((d) => {
    const full = path.join(target, d.name);
    const st = d.isFile() ? fs.statSync(full) : null;
    return {
      name: d.name,
      isDir: d.isDirectory(),
      size: st ? st.size : 0
    };
  });
  res.json({ path: String(req.query.path || ''), entries });
});

app.get('/api/files/read', requireAuth, (req, res) => {
  const target = resolveSafePath(req.query.path || '');
  if (!target) {
    return res.status(503).json({ error: 'SERVER_FILES_ROOT non configuré sur le relais' });
  }
  if (!fs.existsSync(target) || fs.statSync(target).isDirectory()) {
    return res.status(404).json({ error: 'Fichier introuvable' });
  }
  const st = fs.statSync(target);
  if (st.size > 256 * 1024) {
    return res.status(400).json({ error: 'Fichier trop volumineux (> 256 Ko)' });
  }
  res.json({ path: String(req.query.path || ''), content: fs.readFileSync(target, 'utf8') });
});

app.post('/api/files/write', requireAuth, (req, res) => {
  const target = resolveSafePath(req.body?.path || '');
  if (!target) {
    return res.status(503).json({ error: 'SERVER_FILES_ROOT non configuré sur le relais' });
  }
  fs.writeFileSync(target, String(req.body?.content ?? ''), 'utf8');
  res.json({ ok: true });
});

app.get('/', (req, res) => {
  res.json({
    service: 'MineWork Relay',
    status: 'online',
    configuredAccounts: Object.entries(PASSWORDS).filter(([, v]) => Boolean(v)).map(([k]) => k)
  });
});

const port = process.env.PORT || 3000;
server.listen(port, () => {
  console.log(`MineWork Relay actif sur le port ${port}`);
});
