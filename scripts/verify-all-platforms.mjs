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

if (failures > 0) {
  console.error(`\nPlatform verification failed with ${failures} issue(s).`);
  process.exit(1);
}
console.log('\nAll platform checks passed.');
