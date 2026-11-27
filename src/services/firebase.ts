import { initializeApp, getApps, deleteApp, FirebaseApp } from 'firebase/app';
import { getAI, GoogleAIBackend, AI } from 'firebase/ai';
import {
  initializeAppCheck,
  ReCaptchaV3Provider,
  AppCheck,
} from 'firebase/app-check';
import { getFirestore, Firestore } from 'firebase/firestore';
import {
  initializeAuth,
  getAuth,
  browserLocalPersistence,
  inMemoryPersistence,
  signInAnonymously,
  Auth,
  User,
} from 'firebase/auth';
import {
  getRemoteConfig,
  fetchAndActivate,
  getValue,
  RemoteConfig,
} from 'firebase/remote-config';
import { RemoteConfigParams } from '../types/crisis';

export interface FirebaseConfigValues {
  apiKey: string;
  authDomain: string;
  projectId: string;
  storageBucket: string;
  messagingSenderId: string;
  appId: string;
  recaptchaSiteKey?: string;
  appCheckDebugToken?: string;
}

const RUNTIME_CONFIG_STORAGE_KEY = 'crisis_connection_firebase_config_v1';

export const DEFAULT_REMOTE_CONFIG: RemoteConfigParams = {
  cloudModelName: import.meta.env.VITE_CLOUD_GEMINI_MODEL || 'gemini-2.5-flash',
  defaultInferenceMode: 'prefer_on_device',
  dangerWeight: 0.45,
  meshBaseCycleSec: 15,
  emergencyBedThreshold: 5,
  fetchedFromCloud: false,
};

export interface FirebaseRuntimeState {
  configured: boolean;
  app: FirebaseApp | null;
  ai: AI | null;
  db: Firestore | null;
  auth: Auth | null;
  user: User | null;
  appCheck: AppCheck | null;
  appCheckActive: boolean;
  appCheckDebugMode: boolean;
  remoteConfig: RemoteConfig | null;
  remoteParams: RemoteConfigParams;
  initError: string | null;
  projectId: string;
}

let runtimeState: FirebaseRuntimeState = {
  configured: false,
  app: null,
  ai: null,
  db: null,
  auth: null,
  user: null,
  appCheck: null,
  appCheckActive: false,
  appCheckDebugMode: false,
  remoteConfig: null,
  remoteParams: { ...DEFAULT_REMOTE_CONFIG },
  initError: null,
  projectId: '',
};

export function loadStoredFirebaseConfig(): FirebaseConfigValues | null {
  try {
    const raw = localStorage.getItem(RUNTIME_CONFIG_STORAGE_KEY);
    if (!raw) return null;
    const parsed = JSON.parse(raw) as FirebaseConfigValues;
    if (parsed.apiKey && parsed.projectId && parsed.appId) {
      return parsed;
    }
  } catch {
    // ignore storage errors
  }
  return null;
}

export function saveStoredFirebaseConfig(config: FirebaseConfigValues | null): void {
  if (!config) {
    localStorage.removeItem(RUNTIME_CONFIG_STORAGE_KEY);
    return;
  }
  localStorage.setItem(RUNTIME_CONFIG_STORAGE_KEY, JSON.stringify(config));
}

export function resolveFirebaseConfig(): FirebaseConfigValues | null {
  const stored = loadStoredFirebaseConfig();
  if (stored) return stored;

  const apiKey = import.meta.env.VITE_FIREBASE_API_KEY;
  const projectId = import.meta.env.VITE_FIREBASE_PROJECT_ID;
  const appId = import.meta.env.VITE_FIREBASE_APP_ID;

  if (
    apiKey &&
    projectId &&
    appId &&
    !apiKey.includes('your_api_key') &&
    !projectId.includes('your_project_id')
  ) {
    return {
      apiKey,
      authDomain: import.meta.env.VITE_FIREBASE_AUTH_DOMAIN || `${projectId}.firebaseapp.com`,
      projectId,
      storageBucket:
        import.meta.env.VITE_FIREBASE_STORAGE_BUCKET || `${projectId}.firebasestorage.app`,
      messagingSenderId: import.meta.env.VITE_FIREBASE_MESSAGING_SENDER_ID || '',
      appId,
      recaptchaSiteKey: import.meta.env.VITE_RECAPTCHA_SITE_KEY || '',
      appCheckDebugToken: import.meta.env.VITE_APP_CHECK_DEBUG_TOKEN || '',
    };
  }

  return null;
}

export async function initFirebaseServices(
  onRemoteParamsUpdate?: (params: RemoteConfigParams) => void
): Promise<FirebaseRuntimeState> {
  const config = resolveFirebaseConfig();

  for (const existing of getApps()) {
    try {
      await deleteApp(existing);
    } catch {
      // ignore cleanup failures
    }
  }

  // Sandbox mode without cloud credentials: still initializes local Firebase AI Logic
  // so InferenceMode.ONLY_ON_DEVICE can invoke Chrome's built-in Gemini Nano 4.
  if (!config) {
    try {
      const localApp = initializeApp(
        {
          apiKey: 'local-on-device-mode',
          projectId: 'crisis-connection-local',
          appId: '1:000000000000:web:local',
        },
        'crisis-local-ai'
      );
      const localAi = getAI(localApp, { backend: new GoogleAIBackend() });

      runtimeState = {
        configured: false,
        app: localApp,
        ai: localAi,
        db: null,
        auth: null,
        user: null,
        appCheck: null,
        appCheckActive: false,
        appCheckDebugMode: true,
        remoteConfig: null,
        remoteParams: { ...DEFAULT_REMOTE_CONFIG },
        initError: null,
        projectId: 'local-sandbox',
      };
    } catch (err) {
      runtimeState = {
        ...runtimeState,
        configured: false,
        initError: err instanceof Error ? err.message : 'Local AI initialization error',
      };
    }
    return runtimeState;
  }

  try {
    const appOptions = {
      apiKey: config.apiKey,
      authDomain: config.authDomain,
      projectId: config.projectId,
      storageBucket: config.storageBucket,
      messagingSenderId: config.messagingSenderId,
      appId: config.appId,
    };

    // 1. Primary FirebaseApp for fast, non-blocking Auth + real-time Firestore cross-device sync.
    //    Keeping Auth & Firestore on [DEFAULT] ensures an unregistered App Check debug token on a
    //    new phone, browser, or Chrome Extension never stalls multi-device Firestore connectivity.
    const app = initializeApp(appOptions);

    let auth: Auth;
    try {
      auth = initializeAuth(app, {
        persistence: [browserLocalPersistence, inMemoryPersistence],
      });
    } catch {
      auth = getAuth(app);
    }

    const db = getFirestore(app);

    let user: User | null = null;
    try {
      const cred = await signInAnonymously(auth);
      user = cred.user;
    } catch (err) {
      console.warn('[CrisisConnection] Anonymous Auth warning:', err);
    }

    // 2. Dedicated FirebaseApp ('crisis-ai') for App Check + Firebase AI Logic (Cloud & Hybrid Gemini).
    const aiApp = initializeApp(appOptions, 'crisis-ai');
    let appCheck: AppCheck | null = null;
    let appCheckActive = false;
    const debugTokenSetting = (config.appCheckDebugToken ?? '').trim();
    const hasExplicitDebugUuid =
      debugTokenSetting.length > 8 &&
      debugTokenSetting !== 'true' &&
      debugTokenSetting !== 'false';
    const hasRecaptchaKey = Boolean(config.recaptchaSiteKey && config.recaptchaSiteKey.length > 10);

    if (hasExplicitDebugUuid || hasRecaptchaKey) {
      try {
        if (hasExplicitDebugUuid && typeof self !== 'undefined') {
          (self as unknown as Record<string, unknown>).FIREBASE_APPCHECK_DEBUG_TOKEN =
            debugTokenSetting;
        }
        const siteKey = config.recaptchaSiteKey || '6LeIxAcTAAAAAJcZVRqyHh71UMIEGNQ_MXjiZKhI';
        appCheck = initializeAppCheck(aiApp, {
          provider: new ReCaptchaV3Provider(siteKey),
          isTokenAutoRefreshEnabled: true,
        });
        appCheckActive = true;
      } catch (err) {
        console.warn('[CrisisConnection] App Check warning:', err);
      }
    }

    const ai = getAI(aiApp, { backend: new GoogleAIBackend() });

    // 3. Remote Config fetched asynchronously in background so Firestore sync starts immediately (<250ms)
    let remoteConfig: RemoteConfig | null = null;
    try {
      remoteConfig = getRemoteConfig(app);
      remoteConfig.settings.minimumFetchIntervalMillis = 60_000;
      remoteConfig.defaultConfig = {
        cloud_model_name: DEFAULT_REMOTE_CONFIG.cloudModelName,
        default_inference_mode: DEFAULT_REMOTE_CONFIG.defaultInferenceMode,
        danger_weight: DEFAULT_REMOTE_CONFIG.dangerWeight,
        mesh_base_cycle_sec: DEFAULT_REMOTE_CONFIG.meshBaseCycleSec,
        emergency_bed_threshold: DEFAULT_REMOTE_CONFIG.emergencyBedThreshold,
      };
      const rc = remoteConfig;
      fetchAndActivate(rc)
        .then(() => {
          const modeVal = getValue(rc, 'default_inference_mode').asString();
          const validMode =
            modeVal === 'prefer_on_device' ||
            modeVal === 'only_on_device' ||
            modeVal === 'prefer_in_cloud' ||
            modeVal === 'only_in_cloud'
              ? modeVal
              : DEFAULT_REMOTE_CONFIG.defaultInferenceMode;

          const updated: RemoteConfigParams = {
            cloudModelName:
              getValue(rc, 'cloud_model_name').asString() || DEFAULT_REMOTE_CONFIG.cloudModelName,
            defaultInferenceMode: validMode,
            dangerWeight:
              getValue(rc, 'danger_weight').asNumber() || DEFAULT_REMOTE_CONFIG.dangerWeight,
            meshBaseCycleSec:
              getValue(rc, 'mesh_base_cycle_sec').asNumber() ||
              DEFAULT_REMOTE_CONFIG.meshBaseCycleSec,
            emergencyBedThreshold:
              getValue(rc, 'emergency_bed_threshold').asNumber() ||
              DEFAULT_REMOTE_CONFIG.emergencyBedThreshold,
            fetchedFromCloud: true,
          };
          runtimeState = { ...runtimeState, remoteParams: updated };
          onRemoteParamsUpdate?.(updated);
        })
        .catch(() => {
          // Keep resilient local defaults when offline or unconfigured
        });
    } catch {
      // Ignore RemoteConfig init warning
    }

    runtimeState = {
      configured: true,
      app,
      ai,
      db,
      auth,
      user,
      appCheck,
      appCheckActive,
      appCheckDebugMode: hasExplicitDebugUuid,
      remoteConfig,
      remoteParams: { ...DEFAULT_REMOTE_CONFIG },
      initError: null,
      projectId: config.projectId,
    };
  } catch (err) {
    runtimeState = {
      ...runtimeState,
      configured: false,
      initError: err instanceof Error ? err.message : 'Failed to initialize Firebase',
    };
  }

  return runtimeState;
}

export function getFirebaseRuntime(): FirebaseRuntimeState {
  return runtimeState;
}
