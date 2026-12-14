// Loads e2e/.env.e2e (created by `npm run e2e:init`) and exposes every port, URL and secret in one place.
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

export const E2E_DIR = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
export const ROOT_DIR = path.resolve(E2E_DIR, '..');
export const ENV_FILE = path.join(E2E_DIR, '.env.e2e');
export const DATA_DIR = path.join(E2E_DIR, '.data');
export const LEDGER_FILE = path.join(DATA_DIR, 'mock-pg', 'payments.json');

export function readEnvFile(file = ENV_FILE) {
  if (!fs.existsSync(file)) return null;
  const values = {};
  for (const line of fs.readFileSync(file, 'utf8').split(/\r?\n/)) {
    const match = /^\s*([A-Z0-9_]+)\s*=\s*(.*)\s*$/.exec(line);
    if (match) values[match[1]] = match[2];
  }
  return values;
}

export function loadConfig() {
  const env = readEnvFile();
  if (!env) throw new Error('e2e/.env.e2e가 없습니다. e2e 폴더에서 `npm run e2e:init`을 먼저 실행하세요.');
  const config = {
    env,
    dbHost: '127.0.0.1',
    dbPort: Number(env.E2E_DB_PORT ?? 3308),
    dbName: env.E2E_DB_NAME ?? 'moimyeon_e2e',
    dbUser: env.E2E_DB_USER ?? 'moimyeon_e2e',
    dbPassword: env.E2E_DB_PASSWORD,
    pgPort: Number(env.E2E_PG_PORT ?? 19091),
    pgToken: env.E2E_PG_TOKEN,
    backendPort: Number(env.E2E_BACKEND_PORT ?? 18080),
    frontendPort: Number(env.E2E_FRONTEND_PORT ?? 15173),
    controlToken: env.E2E_CONTROL_TOKEN,
    // shared = use an existing MySQL (see docs). Reset stays refused unless the schema ends with _e2e.
    dbMode: env.E2E_DB_MODE ?? 'isolated',
    dbUrlOverride: env.E2E_DB_URL ?? '',
  };
  config.backendUrl = `http://127.0.0.1:${config.backendPort}`;
  config.frontendUrl = `http://127.0.0.1:${config.frontendPort}`;
  return config;
}
