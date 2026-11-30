#!/usr/bin/env node
/**
 * Compiles (if needed) and launches the macOS Native CoreBluetooth Localhost BLE Mesh Bridge.
 * Listens strictly on ws://127.0.0.1:41902 so http://localhost:5173 gains true automatic
 * Peripheral + Central Bluetooth LE mesh discovery with nearby Android & iOS phones while offline.
 */
import { spawn, spawnSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const rootDir = path.resolve(__dirname, '..');
const swiftSrc = path.join(__dirname, 'local-ble-bridge.swift');
const infoPlist = path.join(__dirname, 'local-ble-bridge-info.plist');
const cacheDir = path.join(rootDir, 'node_modules', '.cache');
const binPath = path.join(cacheDir, 'crisis-local-ble-bridge');

if (process.platform !== 'darwin') {
  console.log(
    '[local-ble-bridge] Native CoreBluetooth bridge is macOS-only. On Windows/Linux/Android, use the built-in Web Bluetooth "Pair BLE" button in Chrome.'
  );
  process.exit(0);
}

fs.mkdirSync(cacheDir, { recursive: true });

function needsCompile() {
  if (!fs.existsSync(binPath)) return true;
  const binMtime = fs.statSync(binPath).mtimeMs;
  const srcMtime = fs.statSync(swiftSrc).mtimeMs;
  const plistMtime = fs.statSync(infoPlist).mtimeMs;
  return srcMtime > binMtime || plistMtime > binMtime;
}

if (needsCompile()) {
  console.log('[local-ble-bridge] Compiling macOS CoreBluetooth BLE bridge...');
  const moduleCachePath = path.join(os.tmpdir(), 'crisis-swift-module-cache');
  const compile = spawnSync(
    'swiftc',
    [
      '-O',
      '-module-cache-path',
      moduleCachePath,
      '-framework',
      'CoreBluetooth',
      '-framework',
      'Foundation',
      '-framework',
      'Network',
      '-Xlinker',
      '-sectcreate',
      '-Xlinker',
      '__TEXT',
      '-Xlinker',
      '__info_plist',
      '-Xlinker',
      infoPlist,
      swiftSrc,
      '-o',
      binPath,
    ],
    { stdio: 'inherit' }
  );
  if (compile.status !== 0) {
    console.error('[local-ble-bridge] Swift compilation failed.');
    process.exit(compile.status ?? 1);
  }
  spawnSync('codesign', ['--force', '--sign', '-', binPath], { stdio: 'ignore' });
}

const child = spawn(binPath, [], {
  stdio: 'inherit',
  env: {
    ...process.env,
    LOCAL_BLE_BRIDGE_PORT: process.env.LOCAL_BLE_BRIDGE_PORT || '41902',
  },
});

for (const sig of ['SIGINT', 'SIGTERM']) {
  process.on(sig, () => {
    child.kill(sig);
  });
}

child.on('exit', (code) => {
  process.exit(code ?? 0);
});
