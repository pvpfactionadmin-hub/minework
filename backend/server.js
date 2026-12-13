const express = require('express');
const http = require('http');
const WebSocket = require('ws');
const cors = require('cors');

const app = express();
app.use(cors());
app.use(express.json({ limit: '2mb' }));

const server = http.createServer(app);
const wss = new WebSocket.Server({ server });

let latestPayload = null;

app.get('/', (req, res) => {
  res.json({
    status: 'online',
    service: 'MineWork Relay',
    connectedClients: wss.clients.size,
    hasData: !!latestPayload
  });
});

app.post('/api/ingest', (req, res) => {
  latestPayload = {
    ...req.body,
    receivedAt: Date.now()
  };

  const message = JSON.stringify({ type: 'telemetry', data: latestPayload });
  wss.clients.forEach((client) => {
    if (client.readyState === WebSocket.OPEN) {
      client.send(message);
    }
  });

  res.json({ ok: true });
});

wss.on('connection', (ws) => {
  if (latestPayload) {
    ws.send(JSON.stringify({ type: 'telemetry', data: latestPayload }));
  }
});

const PORT = process.env.PORT || 3001;
server.listen(PORT, () => {
  console.log(`Relais MineWork actif sur le port ${PORT}`);
});
