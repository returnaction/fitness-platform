// T008.6 only. Forward the test APK to the local Gateway without logging payloads.
import { createHash, X509Certificate } from 'node:crypto';
import { existsSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import { createServer, request } from 'node:http';
import { join } from 'node:path';
import { buffer } from 'node:stream/consumers';
import { setTimeout as wait } from 'node:timers/promises';

const directory = process.argv[2];
if (!directory) throw new Error('Supply a private temporary directory for the drop-next marker');
const marker = join(directory, 'drop-next');
const stand = join(directory, '..', 't0086');
const devices = '/api/v1/video-proof/devices';
const ids = new Map();

// The stand replaces state.json before acknowledging a fresh SQL read.
async function snapshot() {
  const flag = join(stand, 'state');
  writeFileSync(flag, '', { flag: 'wx' });
  const deadline = Date.now() + 5000;
  while (existsSync(flag)) {
    if (Date.now() > deadline) throw new Error('No SQL confirmation');
    await wait(50);
  }
  const state = JSON.parse(readFileSync(join(stand, 'state.json'), 'utf8'));
  const rows = Object.entries(state).filter(([, s]) => s.devices || s.pending || s.attempts)
    .map(([alias, s]) => [alias, s.devices, s.keys, s.consumed, s.matched, s.pending,
      s.expired, s.attempts, ...(s.modes ?? [])].join('/')).join(' ');
  console.log('SQL', rows);
  return state;
}

function consumeDropRequest(state) {
  if (!existsSync(marker)) return false;
  const player = readFileSync(marker, 'utf8').trim();
  renameSync(marker, marker + '.used');
  const row = state?.[player];
  if (['p12', 'p13', 'p14'].includes(player) && row?.devices === 1 && row.keys === 1 &&
      row.consumed === 1 && row.matched === 1 && row.pending === 0 && row.attempts === 0) {
    return true;
  }
  console.error('Drop cancelled: expected registration not confirmed');
  return false;
}

function label(kind, value) {
  if (!value) return '?';
  if (!ids.has(kind)) ids.set(kind, new Map());
  const values = ids.get(kind);
  if (!values.has(value)) values.set(value, kind + (values.size + 1));
  return values.get(value);
}

function describe(path, status, body, result) {
  const data = result.length ? JSON.parse(result) : {};
  if (path === devices) {
    const proof = JSON.parse(body);
    const challenge = label('A', proof.registrationChallengeId);
    const leaf = new X509Certificate(Buffer.from(proof.certificateChain[0], 'base64url'));
    const spki = leaf.publicKey.export({ type: 'spki', format: 'der' });
    const sha256 = createHash('sha256').update(spki).digest('hex');
    const key = label('K', sha256);
    const command = label('POST', createHash('sha256').update(body).digest('hex'));
    if (status === 422 && data.error?.code === 'device_attestation_failed' && process.env.T0086_AVD_ROOT) {
      const root = new X509Certificate(Buffer.from(proof.certificateChain.at(-1), 'base64url'));
      const sources = [process.env.T0086_AVD_ROOT,
        'services/video-proof-service/src/main/resources/android-attestation-roots.pem.txt'];
      const matches = sources.map(file => {
        const pem = readFileSync(file, 'utf8');
        return pem.match(/-----BEGIN CERTIFICATE-----[^-]+-----END CERTIFICATE-----/g)
          .some(cert => new X509Certificate(cert).raw.equals(root.raw));
      });
      console.log('device_attestation_failed, root matches SDK / built-in:', ...matches);
    }
    const outcome = status === 404 && data.error?.code === 'registration_challenge_not_found'
      ? 'registration_challenge_not_found' : label('D', data.deviceId);
    if (status === 201 && data.deviceId) {
      // Private input for the read-only instrumentation check. Removed with the disposable stand.
      writeFileSync(join(stand, outcome + '.json'), JSON.stringify({
        registrationChallengeId: proof.registrationChallengeId, sha256,
        deviceSha256: createHash('sha256').update(data.deviceId).digest('hex'),
      }), { flag: 'wx', mode: 0o600 });
    }
    return ['devices', status, challenge, key, command, outcome];
  }
  if (path === devices + '/registration-challenges') {
    return ['issue', status, label('A', data.registrationChallengeId)];
  }
  const task = path.match(/^\/api\/v1\/video-proof\/tasks\/([^/]+)\/preparation$/);
  if (task) {
    const preview = data.taskId === task[1] && data.nextAction === 'PREVIEW';
    const players = JSON.parse(readFileSync(join(stand, 'players.json'), 'utf8'));
    const targets = Object.values(players).flatMap(player => Object.entries(player.tasks));
    const target = targets.find(([, id]) => id === task[1]);
    return ['prepare', status, label('T', task[1]), 'target', target?.[0] ?? '?',
      preview ? 'matched PREVIEW' : 'no matched PREVIEW'];
  }
  return ['other video request', status];
}

createServer(async (req, res) => {
  if (!req.url.startsWith('/api/v1/')) return res.writeHead(404).end();
  const headers = { ...req.headers, host: '127.0.0.1:8088', 'accept-encoding': 'identity' };
  const upstream = request({
    hostname: '127.0.0.1', port: 8088, path: req.url, method: req.method, headers,
  });
  upstream.on('error', () => res.destroy());
  const observed = req.url.startsWith('/api/v1/video-proof/');
  let body;
  upstream.on('response', async reply => {
    const status = reply.statusCode;
    if (!observed) return reply.pipe(res.writeHead(status, reply.headers));
    try {
      const result = await buffer(reply);
      let summary;
      try {
        summary = describe(req.url, status, body, result);
      } catch {
        // A malformed response must still reach the app.
        summary = ['unclassified', status];
      }
      let state;
      if (req.url === devices || req.url.endsWith('/preparation')) {
        try {
          state = await snapshot();
        } catch {
          console.error('SQL snapshot unavailable');
        }
      }
      let drop = false;
      if (req.method === 'POST' && req.url === devices && status === 201) {
        try {
          drop = consumeDropRequest(summary[0] === 'devices' && summary.at(-1) !== '?' ? state : null);
        } catch {
          console.error('Drop cancelled: marker unavailable');
        }
      }
      console.log(new Date().toISOString(), req.method, ...summary, drop ? 'DROPPED' : 'forwarded');
      if (drop) return res.destroy();
      res.writeHead(status, reply.headers).end(result);
    } catch {
      console.error('Observation failed', status);
      res.destroy();
    }
  });
  if (!observed) return req.pipe(upstream);
  try {
    body = await buffer(req);
    upstream.end(body);
  } catch {
    upstream.destroy();
  }
}).listen(18088, '127.0.0.1', () => console.log('Observing loopback Gateway'));
