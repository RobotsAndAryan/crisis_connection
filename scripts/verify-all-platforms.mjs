import fs from 'node:fs';
import path from 'node:path';
import { execSync } from 'node:child_process';

const root = process.cwd();
let failures = 0;

function ok(msg) {
  console.log(`  [PASS] ${msg}`);
}

function fail(msg) {
  console.error(`  [FAIL] ${msg}`);
  failures++;
}

function note(msg) {
  console.log(`  [INFO] ${msg}`);
}

function checkExists(relPath) {
  const abs = path.join(root, relPath);
  if (fs.existsSync(abs)) {
    ok(relPath);
    return true;
  }
  fail(`Missing required file: ${relPath}`);
  return false;
}

console.log('\n1. Web PWA (dist/)');
for (const p of ['dist/index.html', 'dist/manifest.json', 'dist/sw.js', 'dist/icon.svg']) {
  checkExists(p);
}

console.log('\n2. Chrome Extension MV3 Side Panel (chrome-extension/dist/)');
if (checkExists('chrome-extension/dist/manifest.json')) {
  const mf = JSON.parse(fs.readFileSync(path.join(root, 'chrome-extension/dist/manifest.json'), 'utf8'));
  if (mf.manifest_version === 3) ok('manifest_version === 3');
  else fail(`Expected manifest_version 3, got ${mf.manifest_version}`);

  const refs = [
    mf.side_panel?.default_path,
    mf.background?.service_worker,
    ...Object.values(mf.icons ?? {}),
    ...Object.values(mf.action?.default_icon ?? {}),
  ].filter(Boolean);
  for (const r of new Set(refs)) {
    checkExists(path.join('chrome-extension/dist', r));
  }

  if (!fs.existsSync(path.join(root, 'chrome-extension/dist/sw.js'))) {
    ok('PWA sw.js excluded from MV3 package');
  } else {
    fail('sw.js should not exist inside chrome-extension/dist/');
  }

  const extHtml = fs.readFileSync(path.join(root, 'chrome-extension/dist/index.html'), 'utf8');
  if (!extHtml.includes('rel="manifest"')) ok('PWA manifest link stripped from extension index.html');
  else fail('PWA manifest link still present in chrome-extension/dist/index.html');
  if (extHtml.includes('./assets/')) ok('Extension asset URLs use relative ./assets/ paths');
  else fail('Expected relative ./assets/ URLs in chrome-extension/dist/index.html');
}

console.log('\n3. Android Native (android/)');
const androidRequired = [
  'android/settings.gradle.kts',
  'android/build.gradle.kts',
  'android/gradle.properties',
  'android/gradle/wrapper/gradle-wrapper.properties',
  'android/app/build.gradle.kts',
  'android/app/proguard-rules.pro',
  'android/app/src/main/AndroidManifest.xml',
  'android/app/src/main/res/values/strings.xml',
  'android/app/src/main/res/values/themes.xml',
  'android/app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml',
  'android/app/src/main/java/com/crisisconnection/android/MainActivity.kt',
  'android/app/src/main/java/com/crisisconnection/android/DemoSequence.kt',
  'android/app/src/main/java/com/crisisconnection/android/CrisisConnectionApp.kt',
  'android/app/src/main/java/com/crisisconnection/android/HybridAiRepository.kt',
  'android/app/src/main/java/com/crisisconnection/android/SafePathRouter.kt',
  'android/app/src/main/java/com/crisisconnection/android/theme/CrisisTheme.kt',
  'android/app/src/main/java/com/crisisconnection/android/data/CrisisSeedData.kt',
  'android/app/src/main/java/com/crisisconnection/android/ui/CrisisComponents.kt',
  'android/app/src/test/java/com/crisisconnection/android/SafePathRouterTest.kt',
];
for (const p of androidRequired) checkExists(p);

const gradleProps = fs.readFileSync(path.join(root, 'android/gradle.properties'), 'utf8');
if (gradleProps.includes('android.useAndroidX=true')) ok('android.useAndroidX=true configured');
else fail('android/gradle.properties missing android.useAndroidX=true');

const androidGradle = fs.readFileSync(path.join(root, 'android/app/build.gradle.kts'), 'utf8');
if (androidGradle.includes('kotlinx-coroutines-play-services')) ok('kotlinx-coroutines-play-services declared');
else fail('android/app/build.gradle.kts missing kotlinx-coroutines-play-services for Tasks.await()');

const androidRepo = fs.readFileSync(
  path.join(root, 'android/app/src/main/java/com/crisisconnection/android/HybridAiRepository.kt'),
  'utf8'
);
if (androidRepo.includes('com.google.firebase.ai.type.PublicPreviewAPI')) ok('Correct PublicPreviewAPI package');
else fail('HybridAiRepository.kt must import com.google.firebase.ai.type.PublicPreviewAPI');
if (!androidRepo.includes('inferenceSource.name')) ok('No invalid InferenceSource.name enum property access');
else fail('InferenceSource is not an enum and has no .name property');
if (!androidRepo.includes('.update(')) ok('Firestore writes use merge-set instead of fragile .update()');
else fail('HybridAiRepository.kt uses .update() which fails on unseeded Firestore documents');

const skipNativeCompile = process.env.SKIP_NATIVE_COMPILE === '1';
const sdkRoot = process.env.ANDROID_HOME || process.env.ANDROID_SDK_ROOT || '';
const hasAndroidSdk35 =
  Boolean(sdkRoot) && fs.existsSync(path.join(sdkRoot, 'platforms', 'android-35'));

if (!skipNativeCompile && hasAndroidSdk35 && fs.existsSync(path.join(root, 'android/gradlew'))) {
  try {
    execSync('./gradlew testDebugUnitTest assembleDebug --no-daemon', {
      cwd: path.join(root, 'android'),
      stdio: 'inherit',
    });
    ok('Android Gradle testDebugUnitTest + assembleDebug succeeded');
  } catch {
    fail('Android Gradle build failed');
  }
} else {
  note(
    skipNativeCompile
      ? 'Native Gradle compile delegated to dedicated Android CI job; static Android checks passed'
      : 'Android SDK platform 35 not installed on this host: verified Gradle config, manifests, resources, and Kotlin sources statically'
  );
}

console.log('\n4. iOS & macOS Native (ios/)');
const iosRequired = [
  'ios/Package.swift',
  'ios/Sources/CrisisConnectionBootstrap.swift',
  'ios/Sources/SafePathRouter.swift',
  'ios/Sources/CrisisSeedData.swift',
  'ios/Sources/HybridAiService.swift',
  'ios/Sources/CrisisPalette.swift',
  'ios/Sources/DemoSequence.swift',
  'ios/Sources/ContentView.swift',
  'ios/AppTemplate/CrisisConnectionApp.swift',
  'ios/Tests/CrisisConnectionCoreTests/SafePathRouterTests.swift',
];
for (const p of iosRequired) checkExists(p);

const swiftSources = fs
  .readdirSync(path.join(root, 'ios/Sources'))
  .filter((f) => f.endsWith('.swift'))
  .map((f) => ({ file: f, text: fs.readFileSync(path.join(root, 'ios/Sources', f), 'utf8') }));

if (swiftSources.every((s) => !/^\s*@main\b/m.test(s.text))) {
  ok('No @main attribute inside Swift .library target (ios/Sources)');
} else {
  fail('@main found inside Swift library target ios/Sources/');
}

if (swiftSources.every((s) => !s.text.includes('.secondarySystemBackground'))) {
  ok('No unguarded UIKit-only UIColor(.secondarySystemBackground) in multiplatform iOS/macOS package');
} else {
  fail('UIKit-only Color(.secondarySystemBackground) breaks macOS compilation');
}

const iosPkg = fs.readFileSync(path.join(root, 'ios/Package.swift'), 'utf8');
if (!(iosPkg.includes('swift-tools-version: 6.0') && iosPkg.includes('.v26'))) {
  ok('ios/Package.swift swift-tools-version matches declared platform versions');
} else {
  fail('ios/Package.swift uses .v26 with swift-tools-version: 6.0 (invalid manifest)');
}

const iosService = fs.readFileSync(path.join(root, 'ios/Sources/HybridAiService.swift'), 'utf8');
if (iosService.includes('import Combine')) ok('HybridAiService.swift imports Combine for ObservableObject/@Published');
else fail('HybridAiService.swift missing import Combine');

if (!skipNativeCompile && process.platform === 'darwin') {
  try {
    execSync('swift test', { cwd: path.join(root, 'ios'), stdio: 'inherit' });
    ok('Swift Package swift test succeeded on macOS');
  } catch {
    fail('Swift Package build/test failed');
  }
} else {
  note('Xcode / macOS toolchain not available on Linux host: verified Package.swift, library constraints, and cross-platform SwiftUI sources statically');
}

console.log('\n5. Cross-Platform Play Demo Timing Parity (1:00 Mobile + 1:00 Web)');
if (checkExists('shared/demo-sequence.json')) {
  const canonical = JSON.parse(
    fs.readFileSync(path.join(root, 'shared/demo-sequence.json'), 'utf8')
  );

  const mobileSteps = Array.isArray(canonical.mobileSteps) ? canonical.mobileSteps : [];
  const webSteps = Array.isArray(canonical.webSteps) ? canonical.webSteps : [];
  const totalMs = Number(canonical.totalDurationMs);
  const maxAllowedMs = Number(canonical.maxAllowedDurationMs);
  const tickMs = Number(canonical.tickIntervalMs);

  if (maxAllowedMs === 150000 && totalMs === 60000 && totalMs <= maxAllowedMs) {
    ok(`Canonical per-track duration ${totalMs} ms (1:00 exact) <= max ${maxAllowedMs} ms (2m 30s)`);
  } else {
    fail(`Invalid canonical timeline bounds: total=${totalMs}, max=${maxAllowedMs}`);
  }

  for (const [label, list] of [
    ['Mobile (Android + iOS)', mobileSteps],
    ['Web (Command Center + Extension)', webSteps],
  ]) {
    let expectedOffset = 0;
    let contiguous = list.length === 6;
    for (const step of list) {
      if (
        step.offsetMs !== expectedOffset ||
        step.durationMs <= 0 ||
        step.effectDelayMs <= 0 ||
        step.effectDelayMs >= step.durationMs
      ) {
        contiguous = false;
        fail(
          `Invalid ${label} step ${step.id}: offset=${step.offsetMs} (expected ${expectedOffset}), duration=${step.durationMs}, effectDelay=${step.effectDelayMs}`
        );
      }
      expectedOffset += step.durationMs;
    }
    if (contiguous && expectedOffset === totalMs) {
      ok(`${label}: 6 contiguous steps sum to exactly ${totalMs} ms (01:00)`);
    } else if (expectedOffset !== totalMs) {
      fail(`${label} step durations sum to ${expectedOffset} ms, expected ${totalMs} ms`);
    }
  }

  const mobileIdSet = new Set(mobileSteps.map((s) => s.id));
  const overlap = webSteps.filter((s) => mobileIdSet.has(s.id));
  if (overlap.length === 0) {
    ok('Zero step-ID overlap between 1:00 Mobile Field demo and 1:00 Web Command demo');
  } else {
    fail(`Overlap detected between Mobile and Web demos: ${overlap.map((s) => s.id).join(', ')}`);
  }

  // Verify Web App + Chrome Extension source wiring
  const webSeqSrc = fs.readFileSync(path.join(root, 'src/data/demoSequence.ts'), 'utf8');
  const appSrc = fs.readFileSync(path.join(root, 'src/App.tsx'), 'utf8');
  const topBarSrc = fs.readFileSync(path.join(root, 'src/components/TopCommandBar.tsx'), 'utf8');
  const extPanelSrc = fs.readFileSync(path.join(root, 'src/components/ExtensionPanelView.tsx'), 'utf8');
  const demoBarSrc = fs.readFileSync(path.join(root, 'src/components/DemoPlaybackBar.tsx'), 'utf8');
  if (
    webSeqSrc.includes('shared/demo-sequence.json') &&
    appSrc.includes('performance.now()') &&
    appSrc.includes('scrollIntoView') &&
    demoBarSrc.includes('sticky bottom-0') &&
    topBarSrc.includes('onTogglePlayDemo') &&
    extPanelSrc.includes('onTogglePlayDemo')
  ) {
    ok('Web App + Chrome Extension consume shared/demo-sequence.json (webSteps) with bottom-docked bar, performance.now() clock & smooth auto-scroll');
  } else {
    fail('Web App / Chrome Extension Play Demo wiring incomplete');
  }

  // Verify Android DemoSequence.kt parity against canonical mobileSteps
  const ktSeq = fs.readFileSync(
    path.join(root, 'android/app/src/main/java/com/crisisconnection/android/DemoSequence.kt'),
    'utf8'
  );
  const ktMain = fs.readFileSync(
    path.join(root, 'android/app/src/main/java/com/crisisconnection/android/MainActivity.kt'),
    'utf8'
  );
  const ktTotal = Number((ktSeq.match(/TOTAL_DURATION_MS:\s*Long\s*=\s*([0-9_]+)L/)?.[1] ?? '').replace(/_/g, ''));
  const ktMax = Number((ktSeq.match(/MAX_ALLOWED_DURATION_MS:\s*Long\s*=\s*([0-9_]+)L/)?.[1] ?? '').replace(/_/g, ''));
  const ktTick = Number((ktSeq.match(/TICK_INTERVAL_MS:\s*Long\s*=\s*([0-9_]+)L/)?.[1] ?? '').replace(/_/g, ''));

  const ktEnumMap = new Map();
  for (const m of ktSeq.matchAll(/([A-Z0-9_]+)\("([a-z0-9_]+)"\)/g)) {
    ktEnumMap.set(m[1], m[2]);
  }
  const ktSteps = [];
  for (const m of ktSeq.matchAll(
    /DemoStepSpec\(\s*id\s*=\s*DemoStepId\.([A-Z0-9_]+),\s*offsetMs\s*=\s*([0-9_]+)L,\s*durationMs\s*=\s*([0-9_]+)L,\s*effectDelayMs\s*=\s*([0-9_]+)L,\s*actionTarget\s*=\s*"([a-z0-9_]+)",\s*effectTarget\s*=\s*"([a-z0-9_]+)"/g
  )) {
    ktSteps.push({
      id: ktEnumMap.get(m[1]) ?? m[1],
      offsetMs: Number(m[2].replace(/_/g, '')),
      durationMs: Number(m[3].replace(/_/g, '')),
      effectDelayMs: Number(m[4].replace(/_/g, '')),
      actionTarget: m[5],
      effectTarget: m[6],
    });
  }

  const canonicalMobileTuples = mobileSteps.map(
    (s) => `${s.id}@${s.offsetMs}+${s.durationMs}|fx+${s.effectDelayMs}:${s.actionTarget}->${s.effectTarget}`
  );
  const ktTuples = ktSteps.map(
    (s) => `${s.id}@${s.offsetMs}+${s.durationMs}|fx+${s.effectDelayMs}:${s.actionTarget}->${s.effectTarget}`
  );
  if (
    ktTotal === totalMs &&
    ktMax === maxAllowedMs &&
    ktTick === tickMs &&
    JSON.stringify(ktTuples) === JSON.stringify(canonicalMobileTuples) &&
    ktMain.includes('SystemClock.elapsedRealtime()') &&
    ktMain.includes('animateScrollToItem')
  ) {
    ok(`Android DemoSequence.kt matches all 6 two-beat mobile step timings & scroll targets (${ktTotal} ms, ${ktTick} ms tick, elapsedRealtime clock)`);
  } else {
    fail(
      `Android DemoSequence.kt timing drift detected (total=${ktTotal}, max=${ktMax}, tick=${ktTick}, steps=${ktTuples.length})`
    );
  }

  // Verify iOS/macOS DemoSequence.swift parity against canonical mobileSteps
  const swSeq = fs.readFileSync(path.join(root, 'ios/Sources/DemoSequence.swift'), 'utf8');
  const swView = fs.readFileSync(path.join(root, 'ios/Sources/ContentView.swift'), 'utf8');
  const swTotal = Number((swSeq.match(/totalDurationMs:\s*Int\s*=\s*([0-9_]+)/)?.[1] ?? '').replace(/_/g, ''));
  const swMax = Number((swSeq.match(/maxAllowedDurationMs:\s*Int\s*=\s*([0-9_]+)/)?.[1] ?? '').replace(/_/g, ''));
  const swTick = Number((swSeq.match(/tickIntervalMs:\s*Int\s*=\s*([0-9_]+)/)?.[1] ?? '').replace(/_/g, ''));

  const swEnumMap = new Map();
  for (const m of swSeq.matchAll(/case\s+([A-Za-z0-9_]+)\s*=\s*"([a-z0-9_]+)"/g)) {
    swEnumMap.set(m[1], m[2]);
  }
  const swSteps = [];
  for (const m of swSeq.matchAll(
    /DemoStepSpec\(\s*id:\s*\.([A-Za-z0-9_]+),\s*offsetMs:\s*([0-9_]+),\s*durationMs:\s*([0-9_]+),\s*effectDelayMs:\s*([0-9_]+),\s*actionTarget:\s*"([a-z0-9_]+)",\s*effectTarget:\s*"([a-z0-9_]+)"/g
  )) {
    swSteps.push({
      id: swEnumMap.get(m[1]) ?? m[1],
      offsetMs: Number(m[2].replace(/_/g, '')),
      durationMs: Number(m[3].replace(/_/g, '')),
      effectDelayMs: Number(m[4].replace(/_/g, '')),
      actionTarget: m[5],
      effectTarget: m[6],
    });
  }

  const swTuples = swSteps.map(
    (s) => `${s.id}@${s.offsetMs}+${s.durationMs}|fx+${s.effectDelayMs}:${s.actionTarget}->${s.effectTarget}`
  );
  if (
    swTotal === totalMs &&
    swMax === maxAllowedMs &&
    swTick === tickMs &&
    JSON.stringify(swTuples) === JSON.stringify(canonicalMobileTuples) &&
    swView.includes('ProcessInfo.processInfo.systemUptime') &&
    swView.includes('ScrollViewReader') &&
    !swView.includes('.safeAreaInset(edge: .top')
  ) {
    ok(`iOS/macOS DemoSequence.swift matches all 6 two-beat mobile step timings & scroll targets (${swTotal} ms, ${swTick} ms tick, bottom-docked, systemUptime clock)`);
  } else {
    fail(
      `iOS DemoSequence.swift timing drift detected (total=${swTotal}, max=${swMax}, tick=${swTick}, steps=${swTuples.length})`
    );
  }
}

if (failures > 0) {
  console.error(`\nPlatform verification failed with ${failures} issue(s).`);
  process.exit(1);
}
console.log('\nAll platform checks passed.');
