import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

export function createGateway({ file, token = 'local-demo-token' }) {
  fs.mkdirSync(path.dirname(file), { recursive: true });
  const data = fs.existsSync(file) ? JSON.parse(fs.readFileSync(file, 'utf8')) : {};
  const save = () => { fs.writeFileSync(file + '.tmp', JSON.stringify(data)); fs.renameSync(file + '.tmp', file); };
  return http.createServer(async (req, res) => {
    const send = (status, body) => { if (!res.destroyed) { res.writeHead(status, { 'Content-Type': 'application/json' }); res.end(JSON.stringify(body)); } };
    if (req.headers.authorization !== 'Bearer ' + token) return send(401, { error: 'UNAUTHORIZED' });
    const match = /^\/payments\/([a-f0-9-]{36})(\/refund)?$/.exec(req.url ?? '');
    if (!match) return send(404, { error: 'NOT_FOUND' });
    const [, id, refund] = match;
    if (req.method === 'GET' && !refund) {
      const p = data[id];
      return !p?.state ? send(404, { error: 'NOT_FOUND' }) : send(200, { id, amount: p.amount, state: p.state });
    }
    if (!(req.method === 'PUT' && !refund || req.method === 'POST' && refund)) return send(405, { error: 'METHOD' });
    let body;
    try {
      let input = '';
      for await (const chunk of req) { input += chunk; if (input.length > 8192) return send(413, { error: 'TOO_LARGE' }); }
      body = JSON.parse(input);
    } catch { return send(400, { error: 'JSON' }); }
    if (!Number.isSafeInteger(body.amount) || body.amount < 0) return send(400, { error: 'AMOUNT' });
    const key = refund ? 'refund-' + id : 'charge-' + id;
    if (req.headers['idempotency-key'] !== key) return send(400, { error: 'IDEMPOTENCY_KEY' });
    const scenarios = ['APPROVE', 'DECLINE', 'SERVER_ERROR', 'TIMEOUT_BEFORE_APPROVAL', 'TIMEOUT_AFTER_APPROVAL', 'REFUND_ERROR', 'REFUND_TIMEOUT'];
    if (!refund && !scenarios.includes(body.scenario)) return send(400, { error: 'SCENARIO' });
    let p = data[id];
    if (p && (p.amount !== body.amount || !refund && p.scenario !== body.scenario)) return send(409, { error: 'KEY_REUSED_WITH_DIFFERENT_REQUEST' });
    if (refund && !p?.state) return send(404, { error: 'NOT_FOUND' });
    if (!p) p = data[id] = { amount: body.amount, scenario: body.scenario, chargeAttempts: 0, refundAttempts: 0 };
    if (!refund && p.state) return send(200, { id, amount: p.amount, state: p.state });
    if (refund && p.state === 'REFUNDED') return send(200, { id, amount: p.amount, state: p.state });
    if (refund && p.state !== 'PAID') return send(409, { error: 'NOT_PAID' });
    const attempts = refund ? ++p.refundAttempts : ++p.chargeAttempts;
    save();
    if ((refund && p.scenario === 'REFUND_ERROR' || !refund && p.scenario === 'SERVER_ERROR') && attempts <= 2)
      return send(503, { error: 'INJECTED_FAILURE' });
    if (!refund && p.scenario === 'TIMEOUT_BEFORE_APPROVAL' && attempts <= 2)
      return setTimeout(() => send(503, { error: 'INJECTED_TIMEOUT' }), 5000);
    p.state = refund ? 'REFUNDED' : p.scenario === 'DECLINE' ? 'DECLINED' : 'PAID';
    save(); // Persist the result before simulating a lost response.
    const result = { id, amount: p.amount, state: p.state };
    if (attempts === 1 && (refund && p.scenario === 'REFUND_TIMEOUT' || !refund && p.scenario === 'TIMEOUT_AFTER_APPROVAL'))
      return setTimeout(() => send(200, result), 5000);
    send(200, result);
  });
}
if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const server = createGateway({ file: process.env.MOCK_PG_FILE ?? path.resolve('data/payments.json'), token: process.env.MOCK_PG_TOKEN ?? 'local-demo-token' });
  server.listen(Number(process.env.PORT ?? 9091), process.env.HOST ?? '127.0.0.1', () => console.log('Mock PG listening on port ' + (process.env.PORT ?? 9091)));
}
