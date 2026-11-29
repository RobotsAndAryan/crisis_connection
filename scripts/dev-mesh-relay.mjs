#!/usr/bin/env node
/**
 * Dev-only Simulator / Emulator BLE Mesh Relay (127.0.0.1:41901 / 10.0.2.2:41901).
 *
 * Bridges raw cross-platform Crisis Connection BLE wire packets (<= 180-byte JSON)
 * between Xcode iOS Simulator (`127.0.0.1:41901`) and Android Studio Emulator
 * (`127.0.0.1:41901` via `adb reverse tcp:41901 tcp:41901`, or `10.0.2.2:41901`).
 *
 * Never runs on physical devices (strictly gated behind `#if targetEnvironment(simulator)`
 * on iOS and `isAndroidEmulator()` on Android).
 */
import net from 'node:net';

const parsedPort = Number(process.env.DEV_MESH_RELAY_PORT || 41901);
const PORT = Number.isInteger(parsedPort) && parsedPort > 0 && parsedPort <= 65535 ? parsedPort : 41901;
const HOST = process.env.DEV_MESH_RELAY_HOST || '127.0.0.1';
const MAX_BUFFER_BYTES = 8192;
const MAX_PACKET_BYTES = 512;

/** @type {Map<net.Socket, { callsign: string, buffer: string }>} */
const clients = new Map();

function broadcastPeers() {
  const peerList = Array.from(clients.values())
    .map((c) => c.callsign)
    .filter(Boolean);
  const frame = JSON.stringify({ type: 'peers', peers: peerList }) + '\n';
  for (const sock of clients.keys()) {
    if (!sock.destroyed) {
      sock.write(frame);
    }
  }
}

function forwardRawFrame(sender, rawLine) {
  let forwarded = 0;
  for (const sock of clients.keys()) {
    if (sock !== sender && !sock.destroyed) {
      sock.write(rawLine + '\n');
      forwarded += 1;
    }
  }
  return forwarded;
}

const server = net.createServer((socket) => {
  socket.setNoDelay(true);
  socket.setKeepAlive(true, 10_000);
  const state = { callsign: `PEER-${Math.random().toString(16).slice(2, 6).toUpperCase()}`, buffer: '' };
  clients.set(socket, state);

  socket.on('data', (chunk) => {
    state.buffer += chunk.toString('utf8');
    if (Buffer.byteLength(state.buffer, 'utf8') > MAX_BUFFER_BYTES) {
      socket.destroy();
      return;
    }
    let newlineIdx;
    while ((newlineIdx = state.buffer.indexOf('\n')) !== -1) {
      const line = state.buffer.slice(0, newlineIdx).trim();
      state.buffer = state.buffer.slice(newlineIdx + 1);
      if (!line || Buffer.byteLength(line, 'utf8') > MAX_PACKET_BYTES) continue;

      let parsed = null;
      try {
        parsed = JSON.parse(line);
      } catch {
        continue;
      }

      if (parsed && parsed.type === 'hello' && typeof parsed.callsign === 'string' && parsed.callsign.trim()) {
        state.callsign = parsed.callsign.trim().slice(0, 16);
        console.log(`[dev-mesh-relay] Connected: ${state.callsign} (total=${clients.size})`);
        broadcastPeers();
        continue;
      }

      // Forward raw Crisis Connection BLE wire packets (camp updates & mesh text/broadcasts)
      if (parsed && parsed.v === 1) {
        const count = forwardRawFrame(socket, line);
        const kind = parsed.k === 'msg' ? (parsed.bc === 1 ? 'BROADCAST' : 'MSG') : `CAMP:${parsed.id}`;
        console.log(`[dev-mesh-relay] ${state.callsign} -> ${count} peer(s) [${kind}] (${Buffer.byteLength(line, 'utf8')}B)`);
      }
    }
  });

  const onClose = () => {
    const info = clients.get(socket);
    clients.delete(socket);
    if (info) {
      console.log(`[dev-mesh-relay] Disconnected: ${info.callsign} (total=${clients.size})`);
    }
    broadcastPeers();
  };

  socket.on('close', onClose);
  socket.on('error', () => {
    socket.destroy();
  });
});

server.on('error', (err) => {
  console.error(`[dev-mesh-relay] Failed to bind ${HOST}:${PORT}: ${err.message}`);
  process.exitCode = 1;
});

server.listen(PORT, HOST, () => {
  console.log(`[dev-mesh-relay] Listening on ${HOST}:${PORT} (dev loopback only)`);
  console.log(`[dev-mesh-relay] iOS Simulator connects via 127.0.0.1:${PORT}`);
  console.log(`[dev-mesh-relay] Android Emulator connects via 127.0.0.1:${PORT} (adb reverse) or 10.0.2.2:${PORT}`);
});
