// Client for the visual-e2e control API (/api/dev-e2e/**). Uses the shared secret header, never the user session.
export class Control {
  constructor(config) { this.base = config.backendUrl + '/api/dev-e2e'; this.token = config.controlToken; }
  async call(method, path, body) {
    const response = await fetch(this.base + path, {
      method, headers: { 'X-E2E-Token': this.token, ...(body ? { 'Content-Type': 'application/json' } : {}) },
      body: body ? JSON.stringify(body) : undefined,
    });
    const text = await response.text();
    if (!response.ok) throw new Error(`제어 API ${method} ${path} → HTTP ${response.status} ${text}`);
    return text ? JSON.parse(text) : null;
  }
  info() { return this.call('GET', '/info'); }
  clock() { return this.call('GET', '/clock'); }
  set(at, frozen = true) { return this.call('POST', '/clock/set', { at, frozen }); }
  advance({ seconds = 0, minutes = 0, hours = 0 }) { return this.call('POST', '/clock/advance', { seconds, minutes, hours }); }
  resetClock() { return this.call('POST', '/clock/reset'); }
  sweep() { return this.call('POST', '/scheduler/sweep'); }
  pump(rounds = 1, advanceSeconds = 0) { return this.call('POST', '/pg/pump', { rounds, advanceSeconds }); }
  resetData() { return this.call('POST', '/reset'); }
}
