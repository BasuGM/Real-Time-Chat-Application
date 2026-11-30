// End-to-end smoke test: REST + STOMP over WebSocket against a running backend.
// Usage: node smoke.mjs   (BASE_URL defaults to http://localhost:8080)
import { Client } from '@stomp/stompjs';
import WebSocket from 'ws';
import { randomBytes } from 'node:crypto';

const BASE = process.env.BASE_URL ?? 'http://localhost:8080';
const WS_URL = BASE.replace(/^http/, 'ws') + '/ws';
const failures = [];
let stepNo = 0;

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const step = (title) => console.log(`\n[${++stepNo}] ${title}`);
const log = (who, msg) => console.log(`    ${who.padEnd(8)} ${msg}`);
function expect(cond, label) {
  console.log(`    ${cond ? 'PASS' : 'FAIL'}  ${label}`);
  if (!cond) failures.push(label);
}
async function waitFor(pred, label, ms = 5000) {
  const end = Date.now() + ms;
  while (Date.now() < end) {
    if (pred()) return true;
    await sleep(25);
  }
  console.log(`    (timeout waiting for: ${label})`);
  return false;
}

async function api(method, path, { token, body } = {}) {
  const res = await fetch(BASE + path, {
    method,
    headers: {
      ...(body ? { 'Content-Type': 'application/json' } : {}),
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
    },
    body: body ? JSON.stringify(body) : undefined,
  });
  const text = await res.text();
  let json = null;
  try { json = text ? JSON.parse(text) : null; } catch { /* not JSON */ }
  return { status: res.status, json, text };
}

async function registerAndLogin(prefix) {
  const suffix = randomBytes(4).toString('hex');
  const username = `${prefix}_${suffix}`;
  const email = `${username}@example.com`;
  const password = 'smoke-pass-123';
  const reg = await api('POST', '/api/auth/register', { body: { username, email, password } });
  if (reg.status !== 201) throw new Error(`register ${username} -> ${reg.status} ${reg.text}`);
  const login = await api('POST', '/api/auth/login', { body: { email, password } });
  if (login.status !== 200) throw new Error(`login ${username} -> ${login.status} ${login.text}`);
  return { username, token: login.json.accessToken, id: reg.json.id };
}

// A STOMP session for one user, collecting everything it receives for a given room.
class Peer {
  constructor(user, roomId) {
    this.user = user;
    this.roomId = roomId;
    this.messages = [];
    this.events = [];
    this.errors = [];
    this.client = null;
  }
  connect() {
    return new Promise((resolve, reject) => {
      this.client = new Client({
        webSocketFactory: () => new WebSocket(WS_URL),
        connectHeaders: { Authorization: `Bearer ${this.user.token}` },
        reconnectDelay: 0,
        heartbeatIncoming: 0,
        heartbeatOutgoing: 0,
        onConnect: () => resolve(),
        onStompError: (f) => reject(new Error(`STOMP error for ${this.user.username}: ${f.headers.message}`)),
        onWebSocketError: (e) => reject(new Error(`socket error for ${this.user.username}: ${e.message ?? e}`)),
      });
      this.client.activate();
    });
  }
  subscribeAll() {
    const c = this.client;
    c.subscribe(`/topic/rooms/${this.roomId}`, (f) => {
      const m = JSON.parse(f.body);
      this.messages.push(m);
      log(this.user.username, `got message seq=${m.seq} from=${m.sender.username} "${m.content}"`);
    });
    c.subscribe(`/topic/rooms/${this.roomId}/events`, (f) => {
      const e = JSON.parse(f.body);
      this.events.push(e);
      log(this.user.username, `got event ${e.type} user=${e.user.username}`);
    });
    c.subscribe('/user/queue/errors', (f) => {
      const e = JSON.parse(f.body);
      this.errors.push(e);
      log(this.user.username, `got ERROR type=${e.type} detail="${e.detail}"`);
    });
    return sleep(400); // SUBSCRIBE has no ack here; give the broker a moment to register it
  }
  send(content) {
    this.client.publish({ destination: `/app/chat/${this.roomId}`, body: JSON.stringify({ content }) });
  }
  get connected() { return this.client?.connected === true; }
  async disconnect() { await this.client.deactivate(); }
}

async function main() {
  step('Register and log in two users');
  const A = await registerAndLogin('alice');
  const B = await registerAndLogin('bob');
  log('A', A.username);
  log('B', B.username);

  step('A creates a room, B joins via REST');
  const room = await api('POST', '/api/rooms', { token: A.token, body: { name: `smoke-${randomBytes(3).toString('hex')}` } });
  expect(room.status === 201, `create room -> 201 (got ${room.status})`);
  const roomId = room.json.id;
  const join = await api('POST', `/api/rooms/${roomId}/join`, { token: B.token });
  expect(join.status === 204, `B join -> 204 (got ${join.status})`);

  step('Both connect over STOMP and subscribe');
  const a = new Peer(A, roomId);
  let b = new Peer(B, roomId);
  await a.connect();
  await b.connect();
  await a.subscribeAll();
  await b.subscribeAll();
  expect(a.connected && b.connected, 'both STOMP sessions connected');

  step('A sends 3 messages, B sends 2');
  for (const t of ['a1', 'a2', 'a3']) a.send(t);
  await waitFor(() => a.messages.length >= 3 && b.messages.length >= 3, 'A messages delivered to both');
  for (const t of ['b1', 'b2']) b.send(t);
  await waitFor(() => a.messages.length >= 5 && b.messages.length >= 5, 'B messages delivered to both');
  const expected = ['a1', 'a2', 'a3', 'b1', 'b2'];
  expect(JSON.stringify(a.messages.map((m) => m.content)) === JSON.stringify(expected), 'A received all 5 in order');
  expect(JSON.stringify(b.messages.map((m) => m.content)) === JSON.stringify(expected), 'B received all 5 in order');
  const seqs = a.messages.map((m) => m.seq);
  expect(seqs.every((s, i) => i === 0 || s > seqs[i - 1]), `seq strictly increasing (${seqs.join(',')})`);
  expect(JSON.stringify(a.messages.map((m) => m.seq)) === JSON.stringify(b.messages.map((m) => m.seq)),
    'A and B saw identical seq numbers');
  const lastSeqSeenByB = Math.max(...b.messages.map((m) => m.seq));

  step('B sends a blank message -> private VALIDATION error, session stays up');
  b.send('   ');
  await waitFor(() => b.errors.length >= 1, 'B receives an error');
  expect(b.errors[0]?.type === 'VALIDATION', `error type is VALIDATION (got ${b.errors[0]?.type})`);
  expect(a.errors.length === 0, 'A did not receive B\'s error');
  await sleep(300);
  expect(b.connected, 'B is still connected after the error');
  expect(a.messages.length === 5, 'blank message was not broadcast');

  step('B disconnects; A sends 2; B reconnects, subscribes, fetches ?after=<lastSeq>');
  await b.disconnect();
  expect(!b.connected, 'B disconnected');
  a.send('a4');
  a.send('a5');
  await waitFor(() => a.messages.length >= 7, 'A sees its own 2 new messages');
  b = new Peer(B, roomId); // new session, as a real client would do
  await b.connect();
  await b.subscribeAll(); // subscribe first, then fetch: nothing can slip between the two
  const gap = await api('GET', `/api/rooms/${roomId}/messages?after=${lastSeqSeenByB}`, { token: B.token });
  expect(gap.status === 200, `GET ?after=${lastSeqSeenByB} -> 200 (got ${gap.status})`);
  const missed = gap.json?.messages ?? [];
  for (const m of missed) log('B', `fetched missed seq=${m.seq} from=${m.sender.username} "${m.content}"`);
  expect(JSON.stringify(missed.map((m) => m.content)) === JSON.stringify(['a4', 'a5']), 'B fetched exactly the 2 missed messages');
  expect(gap.json?.hasMore === false, 'hasMore is false');

  step('B leaves via REST; A sends 1 -> only A receives it');
  const bBefore = b.messages.length;
  const leave = await api('DELETE', `/api/rooms/${roomId}/members/me`, { token: B.token });
  expect(leave.status === 204, `B leave -> 204 (got ${leave.status})`);
  await waitFor(() => a.events.some((e) => e.type === 'LEFT'), 'A sees the LEFT event', 3000);
  expect(a.events.some((e) => e.type === 'LEFT' && e.user.username === B.username), 'A saw B\'s LEFT event');
  const aBefore = a.messages.length;
  a.send('a6');
  await waitFor(() => a.messages.length > aBefore, 'A receives a6');
  await sleep(1500); // give a leaked frame time to show up
  expect(a.messages.at(-1)?.content === 'a6', 'A received a6');
  expect(b.messages.length === bBefore, 'B (still connected) received nothing after leaving');

  await a.disconnect();
  await b.disconnect();
}

try {
  await main();
} catch (e) {
  failures.push(`unexpected error: ${e.stack ?? e}`);
}
console.log('');
if (failures.length === 0) {
  console.log('SMOKE TEST PASSED: all expectations held');
  process.exit(0);
}
console.error(`SMOKE TEST FAILED (${failures.length}):`);
for (const f of failures) console.error(`  - ${f}`);
process.exit(1);
