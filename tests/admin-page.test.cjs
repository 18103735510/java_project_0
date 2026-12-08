'use strict';

// No browser framework or npm dependencies: exercise the inline controller
// against small DOM/fetch doubles, including the reported old-backend case.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const html = fs.readFileSync(path.join(__dirname, '..', 'web', 'admin.html'), 'utf8');
const script = html.match(/<script>([\s\S]*?)<\/script>/)[1];

class Element {
  constructor() {
    this.textContent = '';
    this.value = '';
    this.hidden = false;
    this.disabled = false;
    this.innerHTML = '';
    this.children = [];
    this.listeners = new Map();
  }
  append(...items) { this.children.push(...items); }
  addEventListener(name, handler) { this.listeners.set(name, handler); }
}

async function boot(responder) {
  const elements = new Map([...html.matchAll(/id="([^"]+)"/g)]
    .map(match => [match[1], new Element()]));
  elements.get('login-button').disabled = true;
  elements.get('admin-view').hidden = true;
  elements.get('username').value = 'admin';
  elements.get('password').value = '123456';
  const requests = [];
  const document = {
    getElementById(id) {
      assert.ok(elements.has(id), `Unknown DOM id: ${id}`);
      return elements.get(id);
    },
    createElement() { return new Element(); }
  };
  const context = vm.createContext({
    document,
    window: { scrollTo() {} },
    fetch: async (url, options = {}) => {
      requests.push({ url, options });
      const reply = responder(url, options);
      return { status: reply.status || 200, json: async () => reply.body };
    }
  });
  vm.runInContext(script, context, { filename: 'admin.html' });
  for (let i = 0; i < 4; i++) await new Promise(resolve => setImmediate(resolve));
  return {
    elements,
    requests,
    async submit() {
      await elements.get('login-form').listeners.get('submit')({ preventDefault() {} });
    }
  };
}

const health = { ok: true, data: { service: 'survey', apiVersion: 2, adminApi: true } };
const anonymous = { ok: true, data: { authenticated: false, username: '' } };
let passed = 0;
async function test(name, fn) {
  await fn();
  passed++;
  console.log(`PASS ${name}`);
}

(async () => {
  await test('old backend: show actionable message, disable login, never send credentials', async () => {
    const app = await boot(() => ({ status: 404, body: { ok: false, error: 'Not found' } }));
    assert.equal(app.elements.get('login-button').disabled, true);
    assert.match(app.elements.get('login-message').textContent, /run\.cmd/);
    assert.match(app.elements.get('login-message').textContent, /旧 Java 进程/);
    assert.match(app.elements.get('login-message').textContent, /清空/);
    await app.submit();
    assert.deepEqual(app.requests.map(r => r.url), ['/api/health']);
  });

  await test('incorrect health marker: reject another service on the port', async () => {
    const app = await boot(() => ({ body: { ok: true, data: { service: 'other', apiVersion: 9, adminApi: true } } }));
    assert.equal(app.elements.get('login-button').disabled, true);
    assert.match(app.elements.get('login-message').textContent, /后端缺少管理员接口/);
  });

  await test('missing health version: reject incomplete capability response', async () => {
    const app = await boot(() => ({ body: { ok: true, data: { service: 'survey', adminApi: true } } }));
    assert.equal(app.elements.get('login-button').disabled, true);
    assert.match(app.elements.get('login-message').textContent, /后端缺少管理员接口/);
    assert.equal(app.requests.length, 1);
  });

  await test('missing session route: reject partially updated backend', async () => {
    const app = await boot(url => url === '/api/health'
      ? { body: health }
      : { status: 404, body: { ok: false, error: 'Not found' } });
    assert.equal(app.elements.get('login-button').disabled, true);
    assert.match(app.elements.get('login-message').textContent, /run\.cmd/);
  });

  await test('current backend: enable login only after health and session checks', async () => {
    const app = await boot(url => ({ body: url === '/api/health' ? health : anonymous }));
    assert.equal(app.elements.get('login-button').disabled, false);
    assert.equal(app.elements.get('login-message').textContent, '');
    assert.deepEqual(app.requests.map(r => r.url), ['/api/health', '/api/admin/session']);
  });

  await test('wrong password: retain login view, re-enable retry, no missing-route diagnosis', async () => {
    const app = await boot(url => url === '/api/health' ? { body: health }
      : url === '/api/admin/session' ? { body: anonymous }
      : { status: 401, body: { ok: false, error: '用户名或密码不正确' } });
    await app.submit();
    assert.equal(app.elements.get('login-view').hidden, false);
    assert.equal(app.elements.get('admin-view').hidden, true);
    assert.equal(app.elements.get('login-button').disabled, false);
    assert.match(app.elements.get('login-message').textContent, /用户名或密码不正确/);
  });

  await test('successful login: correct URL/method/JSON, dashboard shown and list loaded', async () => {
    const app = await boot(url => ({ body: url === '/api/health' ? health
      : url === '/api/admin/session' ? anonymous
      : url === '/api/admin/login' ? { ok: true, data: { username: 'admin' } }
      : { ok: true, data: [] } }));
    await app.submit();
    const request = app.requests.find(r => r.url === '/api/admin/login');
    assert.equal(request.options.method, 'POST');
    assert.equal(request.options.credentials, 'same-origin');
    assert.deepEqual(JSON.parse(request.options.body), { username: 'admin', password: '123456' });
    assert.equal(app.elements.get('login-view').hidden, true);
    assert.equal(app.elements.get('admin-view').hidden, false);
    assert.equal(app.elements.get('password').value, '');
    assert.ok(app.requests.some(r => r.url === '/api/admin/questionnaires'));
  });

  await test('login route disappeared: keep login disabled and identify stale process', async () => {
    const app = await boot(url => url === '/api/health' ? { body: health }
      : url === '/api/admin/session' ? { body: anonymous }
      : { status: 404, body: { ok: false, error: 'Not found' } });
    await app.submit();
    assert.equal(app.elements.get('login-button').disabled, true);
    assert.match(app.elements.get('login-message').textContent, /旧 Java 进程/);
  });

  console.log(`Passed ${passed} admin page regression tests.`);
})().catch(error => {
  console.error(error);
  process.exitCode = 1;
});
