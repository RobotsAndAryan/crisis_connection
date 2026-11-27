import fs from 'node:fs';
import path from 'node:path';

const root = process.cwd();
const distDir = path.join(root, 'dist');
const extSrcDir = path.join(root, 'chrome-extension');
const outDir = path.join(extSrcDir, 'dist');

if (!fs.existsSync(distDir)) {
  console.error('dist/ not found. Run `npm run build` first.');
  process.exit(1);
}

fs.rmSync(outDir, { recursive: true, force: true });
fs.mkdirSync(outDir, { recursive: true });

// Copy compiled Vite app
fs.cpSync(distDir, outDir, { recursive: true });

// Copy Manifest V3 extension files (overriding PWA manifest with Chrome Extension manifest)
fs.copyFileSync(path.join(extSrcDir, 'manifest.json'), path.join(outDir, 'manifest.json'));
fs.copyFileSync(path.join(extSrcDir, 'background.js'), path.join(outDir, 'background.js'));
fs.copyFileSync(path.join(extSrcDir, 'icon.png'), path.join(outDir, 'icon.png'));
fs.cpSync(path.join(extSrcDir, 'icons'), path.join(outDir, 'icons'), { recursive: true });

// Remove PWA-only service worker & large home-screen icons from MV3 extension package
for (const pwaOnly of ['sw.js', 'apple-touch-icon.png', 'icon-192.png', 'icon-512.png']) {
  const target = path.join(outDir, pwaOnly);
  if (fs.existsSync(target)) {
    fs.rmSync(target);
  }
}

// Sanitize extension index.html: strip PWA manifest & Apple touch links, use relative paths
const indexPath = path.join(outDir, 'index.html');
let html = fs.readFileSync(indexPath, 'utf8');
html = html.replace(/\s*<link\s+rel="manifest"\s+href="\/manifest\.json"\s*\/?>\s*/i, '\n');
html = html.replace(/\s*<link\s+rel="apple-touch-icon"\s+href="\/apple-touch-icon\.png"\s*\/?>\s*/i, '\n');
html = html.replace(/href="\/icon\.svg"/g, 'href="./icon.svg"');
html = html.replace(/(src|href)="\/assets\//g, '$1="./assets/');
fs.writeFileSync(indexPath, html, 'utf8');

// Verify MV3 manifest & every referenced local artifact exists
const manifest = JSON.parse(fs.readFileSync(path.join(outDir, 'manifest.json'), 'utf8'));
const requiredPaths = [
  manifest.side_panel?.default_path,
  manifest.background?.service_worker,
  ...Object.values(manifest.icons ?? {}),
  ...Object.values(manifest.action?.default_icon ?? {}),
].filter(Boolean);

for (const rel of new Set(requiredPaths)) {
  const abs = path.join(outDir, rel);
  if (!fs.existsSync(abs)) {
    console.error(`Missing Chrome Extension asset referenced in manifest.json: ${rel}`);
    process.exit(1);
  }
}

console.log(`Chrome Extension (Manifest V3 Side Panel) packaged and verified at: ${outDir}`);
console.log(`Verified ${new Set(requiredPaths).size} manifest references -> Load unpacked in chrome://extensions`);
