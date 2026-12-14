import assert from 'node:assert/strict';
import { createHash, randomUUID, X509Certificate } from 'node:crypto';
import { once } from 'node:events';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, unlinkSync, writeFileSync } from 'node:fs';
import { createServer, request } from 'node:http';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { createObserver } from './observe-android-registration.mjs';

const leaf = new X509Certificate(readFileSync(new URL(
  '../services/video-proof-service/src/main/resources/android-attestation-roots.pem.txt', import.meta.url)));
const digest = value => createHash('sha256').update(value).digest('hex');
const fingerprint = digest(leaf.publicKey.export({ type: 'spki', format: 'der' }));

async function listen(server) {
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  return server.address().port;
}

test('P12–P14 drop only the confirmed registration and forward its replay', async t => {
  const dir = mkdtempSync(join(tmpdir(), 'observer-'));
  const stand = join(dir, 't0086');
  const control = join(dir, 'observe');
  const marker = join(control, 'drop-next');
  const flag = join(stand, 'state');
  mkdirSync(stand);
  mkdirSync(control);
  let state, deviceId, status;
  const gateway = createServer((req, res) => {
    req.resume();
    res.writeHead(status).end(JSON.stringify({ deviceId, status: 'ACTIVE', registeredAt: new Date().toISOString() }));
  });
  const observer = createObserver(control, await listen(gateway));
  const port = await listen(observer);
  const timer = setInterval(() => {
    if (!existsSync(flag)) return;
    writeFileSync(join(stand, 'state.json'), JSON.stringify(state));
    unlinkSync(flag);
  }, 10);
  t.after(() => {
    clearInterval(timer);
    observer.close();
    gateway.close();
    rmSync(dir, { recursive: true });
  });

  function post(registrationChallengeId) {
    return new Promise((resolve, reject) => {
      const req = request({
        host: '127.0.0.1', port, path: '/api/v1/video-proof/devices', method: 'POST', agent: false,
      }, res => {
        res.resume();
        res.on('end', () => resolve(res.statusCode));
      });
      req.on('error', reject);
      req.end(JSON.stringify({ registrationChallengeId, certificateChain: [leaf.raw.toString('base64url')] }));
    });
  }

  for (const player of ['p12', 'p13', 'p14']) {
    writeFileSync(marker, player, { flag: 'wx' });
    status = 201;
    const challenge = randomUUID();
    const row = { devices: 1, keys: 1, consumed: 1, matched: 1, pending: 0, expired: 0, attempts: 0 };
    const binding = (id = challenge, device = deviceId, key = fingerprint) => digest([id, device, key].join(':'));
    for (const mismatch of ['owner', 'challenge', 'device', 'key', 'revoked', 'attempt']) {
      deviceId = randomUUID();
      const actual = { ...row, active_bindings: [binding()] };
      state = { [player]: actual };
      switch (mismatch) {
        case 'owner':
          state.other = actual;
          state[player] = { ...row, active_bindings: [binding(randomUUID(), randomUUID())] };
          break;
        case 'challenge': actual.active_bindings = [binding(randomUUID())]; break;
        case 'device': actual.active_bindings = [binding(challenge, randomUUID())]; break;
        case 'key': actual.active_bindings = [binding(challenge, deviceId, digest('other'))]; break;
        case 'revoked': actual.active_bindings = null; break;
        case 'attempt': actual.attempts = 1; break;
      }
      assert.equal(await post(challenge), 201, mismatch);
      assert.ok(existsSync(marker), mismatch);
    }

    deviceId = randomUUID();
    state = { [player]: { ...row, active_bindings: [binding()] } };
    await assert.rejects(post(challenge), { code: 'ECONNRESET' });
    assert.ok(!existsSync(marker));
    assert.equal(readFileSync(marker + '.used', 'utf8'), player);
    status = 200;
    assert.equal(await post(challenge), 200);
  }
});
