// 用法：node cloudflare/worker.test.mjs   （Node 18+；全程用假的 fetch，不访问任何网络）
import assert from 'node:assert/strict';
import { handle, safeHandle } from './worker.js';

const env = { OWNER: 'demo', REPO: 'VideoPlayer', BRANCH: 'main' };
const ORIGIN = 'https://gh.example.com';
let calls = [];
let routes = {};

globalThis.fetch = async (url, init = {}) => {
  url = String(url);
  calls.push({ url, init });
  const f = routes[url];
  if (!f) return new Response('upstream 404', { status: 404 });
  return f(init);
};

const req = (path, init = {}) => new Request(ORIGIN + path, init);
let passed = 0;
async function t(name, fn) {
  calls = []; routes = {};
  try { await fn(); passed++; console.log('PASS', name) } catch (e) { console.log('FAIL', name, '\n ', e.message); process.exitCode = 1 }
}

await t('update.json → raw main，带短缓存', async () => {
  routes['https://raw.githubusercontent.com/demo/VideoPlayer/main/update.json'] = () => new Response('{"versionCode":170}', { headers: { 'Content-Type': 'text/plain' } });
  const r = await handle(req('/update.json'), env);
  assert.equal(r.status, 200);
  assert.equal(await r.text(), '{"versionCode":170}');
  assert.match(r.headers.get('Cache-Control'), /max-age=60/);
  assert.equal(r.headers.get('Access-Control-Allow-Origin'), '*');
});

await t('/raw 只能读配置的仓库', async () => {
  routes['https://raw.githubusercontent.com/demo/VideoPlayer/dist/a.apk'] = () => new Response('APK');
  const r = await handle(req('/raw/dist/a.apk'), env);
  assert.equal(await r.text(), 'APK');
  assert.equal(calls[0].url, 'https://raw.githubusercontent.com/demo/VideoPlayer/dist/a.apk');
  for (const bad of ['/raw/main/..%2F..%2Fother/repo/x', '/raw/main/a%2Fb', '/raw/ma..in/x', '/raw/main/a%5c..%5cb']) {
    calls = [];
    const b = await handle(req(bad), env);
    assert.ok(b.status === 400 || b.status === 404, bad + ' → ' + b.status);
    assert.equal(calls.length, 0, bad + ' 不应该发出请求');
  }
});

await t('releases/download：服务器端跟随跳转到 objects.githubusercontent.com，透传 Range', async () => {
  routes['https://github.com/demo/VideoPlayer/releases/download/v1.3.0/VideoPlayer-v1.3.0-arm64-v8a.apk'] =
    () => new Response(null, { status: 302, headers: { Location: 'https://objects.githubusercontent.com/github-production-release-asset/1?sig=x' } });
  routes['https://objects.githubusercontent.com/github-production-release-asset/1?sig=x'] =
    init => new Response('PART', { status: 206, headers: { 'Content-Range': 'bytes 0-3/100', 'Content-Type': 'application/octet-stream', 'Set-Cookie': 'x=1' } });
  const r = await handle(req('/releases/download/v1.3.0/VideoPlayer-v1.3.0-arm64-v8a.apk', { headers: { Range: 'bytes=0-3', Cookie: 'secret=1' } }), env);
  assert.equal(r.status, 206);
  assert.equal(await r.text(), 'PART');
  assert.equal(r.headers.get('Content-Range'), 'bytes 0-3/100');
  assert.equal(r.headers.get('Set-Cookie'), null);
  assert.equal(calls.length, 2);
  assert.equal(calls[1].init.headers.get('Range'), 'bytes=0-3');
  assert.equal(calls[0].init.headers.get('Cookie'), null, 'Cookie 不能转发');
  assert.equal(calls[0].init.redirect, 'manual');
});

await t('releases/download：跳到白名单外的主机被拦截', async () => {
  routes['https://github.com/demo/VideoPlayer/releases/download/v1/x.apk'] =
    () => new Response(null, { status: 302, headers: { Location: 'https://evil.example/x.apk' } });
  const r = await handle(req('/releases/download/v1/x.apk'), env);
  assert.equal(r.status, 502);
  assert.equal(calls.length, 1);
});

await t('API：只允许 /repos/OWNER/REPO、/user、/rate_limit，透传 Authorization，带 CORS', async () => {
  routes['https://api.github.com/repos/demo/VideoPlayer/contents/config.json?ref=main'] =
    init => new Response(JSON.stringify({ sha: 'abc', auth: init.headers.get('Authorization') }), { headers: { 'Content-Type': 'application/json', 'Set-Cookie': 'k=v' } });
  const r = await handle(req('/api/repos/demo/VideoPlayer/contents/config.json?ref=main', { headers: { Authorization: 'Bearer github_pat_TEST', Origin: 'null' } }), env);
  assert.equal(r.status, 200);
  assert.equal((await r.json()).auth, 'Bearer github_pat_TEST');
  assert.equal(r.headers.get('Access-Control-Allow-Origin'), '*');
  assert.equal(r.headers.get('Set-Cookie'), null);
  // 大小写不同的 owner/repo 也认（GitHub 本身不区分）
  routes['https://api.github.com/repos/Demo/videoplayer'] = () => new Response('{}');
  assert.equal((await handle(req('/api/repos/Demo/videoplayer'), env)).status, 200);
  routes['https://api.github.com/user'] = () => new Response('{}');
  assert.equal((await handle(req('/api/user'), env)).status, 200);
  for (const bad of ['/api/repos/other/repo/contents/x', '/api/repos/demo/VideoPlayer2', '/api/user/repos', '/api/search/code?q=x',
                     '/api/repos/demo/VideoPlayer/..%2F..%2Fother']) {
    calls = [];
    const b = await handle(req(bad), env);
    assert.equal(b.status, 403, bad);
    assert.equal(calls.length, 0, bad + ' 不应该发出请求');
  }
});

await t('API：PUT 带 body 转发；OPTIONS 预检直接 204', async () => {
  routes['https://api.github.com/repos/demo/VideoPlayer/contents/config.json'] =
    async init => new Response(JSON.stringify({ method: init.method, body: new TextDecoder().decode(init.body) }), { status: 201 });
  const r = await handle(req('/api/repos/demo/VideoPlayer/contents/config.json', { method: 'PUT', body: '{"message":"x [skip ci]"}', headers: { 'Content-Type': 'application/json', Authorization: 'Bearer github_pat_TEST' } }), env);
  assert.equal(r.status, 201);
  assert.deepEqual(await r.json(), { method: 'PUT', body: '{"message":"x [skip ci]"}' });
  const o = await handle(req('/api/repos/demo/VideoPlayer/dispatches', { method: 'OPTIONS' }), env);
  assert.equal(o.status, 204);
  assert.match(o.headers.get('Access-Control-Allow-Headers'), /Authorization/);
});

await t('/admin/ 返回 text/html（Pages 优先，注入仓库信息）', async () => {
  routes['https://demo.github.io/VideoPlayer/admin/'] = () => new Response('<html><head><meta name="robots" content="noindex"></head></html>');
  const r = await handle(req('/admin/'), env);
  assert.equal(r.status, 200);
  assert.match(r.headers.get('Content-Type'), /^text\/html/);
  assert.match(await r.text(), /<meta name="vp-repo" content="demo\/VideoPlayer">/);
  const red = await handle(req('/admin'), env);
  assert.equal(red.status, 301);
});

await t('/admin/ Pages 不可用时退回仓库里的 docs/admin/index.html', async () => {
  routes['https://raw.githubusercontent.com/demo/VideoPlayer/main/docs/admin/index.html'] = () => new Response('<meta name="robots" content="noindex">RAW', { headers: { 'Content-Type': 'text/plain' } });
  const r = await handle(req('/admin/'), env);
  assert.match(r.headers.get('Content-Type'), /^text\/html/);
  assert.match(await r.text(), /RAW$/);
});

await t('其它一律 404 / 405，不是开放代理', async () => {
  for (const p of ['/https://evil.example/', '/gh/other/repo', '/favicon.ico', '/demo/VideoPlayer/releases/download/v1/a.apk']) {
    calls = [];
    const r = await handle(req(p), env);
    assert.equal(r.status, 404, p);
    assert.equal(calls.length, 0);
  }
  assert.equal((await handle(req('/update.json', { method: 'POST', body: 'x' }), env)).status, 405);
  assert.equal((await handle(req('/update.json'), {})).status, 500, '没配置 OWNER/REPO 时拒绝工作');
});


await t('v1.3.1 每个路由的响应都带 Access-Control-Allow-Origin（含 /admin/、跳转、404、405、错误）', async () => {
  const ok = (r, label) => assert.equal(r.headers.get('Access-Control-Allow-Origin'), '*', label + ' 缺少 CORS 头（status ' + r.status + '）');
  routes['https://raw.githubusercontent.com/demo/VideoPlayer/main/update.json'] = () => new Response('{}');
  routes['https://raw.githubusercontent.com/demo/VideoPlayer/dist/a.apk'] = () => new Response('A');
  routes['https://demo.github.io/VideoPlayer/admin/'] = () => new Response('<html><meta name="robots" content="noindex"></html>');
  routes['https://github.com/demo/VideoPlayer/releases/download/v1/x.apk'] = () => new Response('APK');
  routes['https://api.github.com/rate_limit'] = () => new Response('{"rate":{"limit":60,"remaining":0}}');
  const cases = [
    ['/', {}], ['/update.json', {}], ['/update.json', { method: 'HEAD' }], ['/raw/dist/a.apk', {}], ['/raw/main/a%2Fb', {}],
    ['/admin/', {}], ['/admin/index.html', {}], ['/admin', {}], ['/releases/download/v1/x.apk', {}], ['/releases/download/v1/missing.apk', {}],
    ['/api/rate_limit', {}], ['/api/repos/other/repo', {}], ['/api/rate_limit', { method: 'OPTIONS' }], ['/nope', {}], ['/update.json', { method: 'POST' }],
  ];
  for (const [path, init] of cases) ok(await handle(req(path, init), env), (init.method || 'GET') + ' ' + path);
  const adm = await handle(req('/admin/'), env);
  assert.equal(adm.status, 200);
  assert.match(adm.headers.get('Content-Type'), /text\/html/);
  const redir = await handle(req('/admin'), env);
  assert.equal(redir.status, 301);
  assert.equal(redir.headers.get('Location'), ORIGIN + '/admin/');
  // Pages 和仓库都拿不到 admin：错误也带 CORS
  routes = {};
  const miss = await handle(req('/admin/'), env);
  assert.equal(miss.status, 404); ok(miss, 'admin 404');
  // 配置缺失 → 500 也带 CORS
  ok(await handle(req('/update.json'), {}), 'missing OWNER');
  // 上游直接抛异常（连不上）：safeHandle 兜底 502 + CORS
  globalThis.__throw = true;
  const saved = globalThis.fetch;
  globalThis.fetch = async () => { throw new Error('connect ETIMEDOUT') };
  const boom = await safeHandle(req('/update.json'), env);
  globalThis.fetch = saved;
  assert.equal(boom.status, 502); ok(boom, 'upstream throw');
  assert.match(await boom.text(), /ETIMEDOUT/);
});

await t('v1.3.1 API 写操作必须带令牌（不允许匿名经 Worker 改仓库）', async () => {
  routes['https://api.github.com/repos/demo/VideoPlayer/contents/config.json'] = () => new Response('{}');
  for (const m of ['PUT', 'POST', 'PATCH', 'DELETE']) {
    calls = [];
    const r = await handle(req('/api/repos/demo/VideoPlayer/contents/config.json', { method: m, body: m === 'DELETE' ? undefined : '{}' }), env);
    assert.equal(r.status, 401, m);
    assert.equal(r.headers.get('Access-Control-Allow-Origin'), '*');
    assert.equal(calls.length, 0, m + ' 不应转发');
  }
  const r = await handle(req('/api/repos/demo/VideoPlayer/contents/config.json', { method: 'PUT', body: '{}', headers: { Authorization: 'Bearer github_pat_X' } }), env);
  assert.equal(r.status, 200);
});

console.log(`\n${passed}/11 worker checks passed`);
