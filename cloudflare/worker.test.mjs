// 用法：node cloudflare/worker.test.mjs   （Node 18+；全程用假的 fetch，不访问任何网络）
import assert from 'node:assert/strict';
import { handle, safeHandle, makeToken, checkToken, safeEqual, _resetFails, _resetV161, blockedHost, checkTarget, buildSearch, firstBookUrl, cleanLogPayload } from './worker.js';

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


/* ================= v1.4 管理密码（ADMIN_PASSWORD） ================= */
const penv = { ...env, ADMIN_PASSWORD: 'correct horse 电池' };
const form = (pw, next = '/admin/', ip = '1.1.1.1') => req('/admin/login', {
  method: 'POST', body: new URLSearchParams({ password: pw, next }), headers: { 'Content-Type': 'application/x-www-form-urlencoded', 'CF-Connecting-IP': ip },
});
const cookieFrom = r => (r.headers.get('Set-Cookie') || '').split(';')[0];

await t('v1.4 没设 ADMIN_PASSWORD：和以前一样，/admin/ 与 /api 不需要登录', async () => {
  routes['https://demo.github.io/VideoPlayer/admin/'] = () => new Response('<meta name="robots" content="noindex">');
  routes['https://api.github.com/rate_limit'] = () => new Response('{}');
  assert.equal((await handle(req('/admin/'), env)).status, 200);
  assert.equal((await handle(req('/api/rate_limit'), env)).status, 200);
  const l = await handle(req('/admin/login'), env);
  assert.equal(l.status, 302, '没开密码时 /admin/login 直接回后台');
});

await t('v1.4 设了密码：/admin/ 跳登录页，/api 401（不转发），公开路由照常', async () => {
  _resetFails();
  routes['https://raw.githubusercontent.com/demo/VideoPlayer/main/update.json'] = () => new Response('{"versionCode":1}');
  routes['https://github.com/demo/VideoPlayer/releases/download/v1/x.apk'] = () => new Response('APK');
  routes['https://raw.githubusercontent.com/demo/VideoPlayer/dist/a.apk'] = () => new Response('A');
  const a = await handle(req('/admin/'), penv);
  assert.equal(a.status, 302);
  assert.equal(a.headers.get('Location'), ORIGIN + '/admin/login?next=/admin/');
  calls = [];
  const api = await handle(req('/api/repos/demo/VideoPlayer/contents/config.json', { headers: { Authorization: 'Bearer github_pat_X', Origin: ORIGIN } }), penv);
  assert.equal(api.status, 401);
  assert.equal((await api.json()).admin_login, true);
  assert.equal(calls.length, 0, '未登录不转发到 GitHub');
  assert.equal(api.headers.get('Access-Control-Allow-Origin'), ORIGIN);
  assert.equal(api.headers.get('Access-Control-Allow-Credentials'), 'true');
  // App 要用的三个路由永远公开
  assert.equal((await handle(req('/update.json'), penv)).status, 200);
  assert.equal((await handle(req('/releases/download/v1/x.apk'), penv)).status, 200);
  assert.equal((await handle(req('/raw/dist/a.apk'), penv)).status, 200);
  const lp = await handle(req('/admin/login'), penv);
  assert.equal(lp.status, 200);
  assert.match(lp.headers.get('Content-Type'), /text\/html/);
  assert.match(await lp.text(), /name="password"/);
});

await t('v1.4 登录成功：303 + HttpOnly / Secure / SameSite=Strict 的 7 天 Cookie，带 Cookie 能访问 /admin/ 与 /api', async () => {
  _resetFails();
  const r = await handle(form('correct horse 电池', '/admin/'), penv);
  assert.equal(r.status, 303);
  assert.equal(r.headers.get('Location'), ORIGIN + '/admin/');
  const sc = r.headers.get('Set-Cookie');
  for (const part of ['HttpOnly', 'Secure', 'SameSite=Strict', 'Path=/', 'Max-Age=604800']) assert.ok(sc.includes(part), 'Set-Cookie 缺少 ' + part + '：' + sc);
  assert.ok(!sc.includes('correct horse'), 'Cookie 里不能有密码');
  const ck = cookieFrom(r);
  routes['https://demo.github.io/VideoPlayer/admin/'] = () => new Response('<meta name="robots" content="noindex">');
  const adm = await handle(req('/admin/', { headers: { Cookie: 'x=1; ' + ck } }), penv);
  assert.equal(adm.status, 200);
  assert.match(await adm.text(), /vp-locked/);
  assert.equal(adm.headers.get('Cache-Control'), 'no-store');
  routes['https://api.github.com/repos/demo/VideoPlayer'] = init => new Response(JSON.stringify({ cookie: init.headers.get('Cookie'), auth: init.headers.get('Authorization') }));
  const api = await handle(req('/api/repos/demo/VideoPlayer', { headers: { Cookie: ck, Authorization: 'Bearer github_pat_X', Origin: ORIGIN } }), penv);
  assert.equal(api.status, 200);
  const j = await api.json();
  assert.equal(j.cookie, null, '管理 Cookie 不转发给 GitHub');
  assert.equal(j.auth, 'Bearer github_pat_X');
  assert.equal(api.headers.get('Access-Control-Allow-Origin'), ORIGIN);
  assert.equal(api.headers.get('Access-Control-Allow-Credentials'), 'true');
  // 别的网站来的请求：不给 CORS（拿不到响应）
  const evil = await handle(req('/api/repos/demo/VideoPlayer', { headers: { Cookie: ck, Origin: 'https://evil.example' } }), penv);
  assert.equal(evil.headers.get('Access-Control-Allow-Origin'), null);
  // next 只能是 /admin/ 下面的路径（不能跳到别的网站）
  const r2 = await handle(form('correct horse 电池', 'https://evil.example/'), penv);
  assert.equal(r2.headers.get('Location'), ORIGIN + '/admin/');
});

await t('v1.4 Cookie 校验：篡改 / 过期 / 换了密码 / 乱写 都无效', async () => {
  const now = 1_800_000_000;
  const tok = await makeToken(penv, now);
  assert.equal(await checkToken(penv, tok, now + 10), true);
  assert.equal(await checkToken(penv, tok, now + 7 * 24 * 3600 + 1), false, '7 天后过期');
  const [exp, sig] = tok.split('.');
  assert.equal(await checkToken(penv, (+exp + 3600) + '.' + sig, now), false, '改过期时间');
  assert.equal(await checkToken(penv, exp + '.' + sig.slice(0, -1) + (sig.endsWith('A') ? 'B' : 'A'), now), false, '改签名');
  assert.equal(await checkToken({ ...penv, ADMIN_PASSWORD: 'new-password' }, tok, now), false, '改密码后旧 Cookie 失效');
  for (const bad of ['', 'x', '123.abc', exp + '.', '.' + sig, 'a'.repeat(200)]) assert.equal(await checkToken(penv, bad, now), false, bad);
  const r = await handle(req('/api/repos/demo/VideoPlayer', { headers: { Cookie: 'vp_admin=' + exp + '.' + sig.replace(/./, 'Z') } }), penv);
  assert.equal(r.status, 401);
});

await t('v1.4 常数时间比较 + 输错限流（5 次锁 10 分钟，按 IP）+ 固定延迟', async () => {
  assert.equal(await safeEqual('abc', 'abc'), true);
  assert.equal(await safeEqual('abc', 'abd'), false);
  assert.equal(await safeEqual('abc', 'abcd'), false);
  _resetFails();
  const t0 = Date.now();
  const w = await handle(form('wrong', '/admin/', '9.9.9.9'), penv);
  assert.ok(Date.now() - t0 >= 500, '输错要固定延迟');
  assert.equal(w.status, 401);
  assert.match(await w.text(), /还能再试 4 次/);
  for (let i = 0; i < 3; i++) await handle(form('wrong', '/admin/', '9.9.9.9'), penv);
  const fifth = await handle(form('wrong', '/admin/', '9.9.9.9'), penv);
  assert.equal(fifth.status, 429);
  const locked = await handle(form('correct horse 电池', '/admin/', '9.9.9.9'), penv);
  assert.equal(locked.status, 429, '锁定期间密码对了也不行');
  assert.equal(locked.headers.get('Set-Cookie'), null);
  const other = await handle(form('correct horse 电池', '/admin/', '8.8.8.8'), penv);
  assert.equal(other.status, 303, '别的 IP 不受影响');
});

await t('v1.4 退出登录清掉 Cookie；OPTIONS 预检同域带 Credentials', async () => {
  const r = await handle(req('/admin/logout'), penv);
  assert.equal(r.status, 302);
  assert.match(r.headers.get('Set-Cookie'), /vp_admin=; Path=\/; Max-Age=0; HttpOnly; Secure; SameSite=Strict/);
  const o = await handle(req('/api/repos/demo/VideoPlayer', { method: 'OPTIONS', headers: { Origin: ORIGIN } }), penv);
  assert.equal(o.status, 204);
  assert.equal(o.headers.get('Access-Control-Allow-Credentials'), 'true');
  assert.equal(o.headers.get('Access-Control-Allow-Origin'), ORIGIN);
});

/* ================= v1.4.1 /config.json（App 运行时同步配置） ================= */
const CFG_RAW = 'https://raw.githubusercontent.com/demo/VideoPlayer/main/config.json';
const cfgBody = '{"configVersion":3,"revision":7,"sources":[{"name":"示例","api":"https://your-api.example/api.php/provide/vod"}]}';
/** /config.json 的上游地址带 ?vpcb= 防缓存参数，按前缀匹配 */
function cfgUpstream(make) {
  globalThis.fetch = async (url, init = {}) => {
    url = String(url); calls.push({ url, init });
    if (url.startsWith(CFG_RAW + '?vpcb=')) return make(init);
    return new Response('upstream 404', { status: 404 });
  };
}
const realFetch = globalThis.fetch;

await t('v1.4.1 /config.json：公开、max-age=30、转发 ETag、带防缓存参数和 30 秒边缘缓存', async () => {
  cfgUpstream(() => new Response(cfgBody, { headers: { 'Content-Type': 'text/plain', ETag: '"abc123"' } }));
  try {
    const r = await handle(req('/config.json'), env);
    assert.equal(r.status, 200);
    assert.equal(await r.text(), cfgBody);
    assert.equal(r.headers.get('Cache-Control'), 'public, max-age=30');
    assert.equal(r.headers.get('ETag'), '"abc123"');
    assert.match(r.headers.get('Content-Type'), /application\/json/);
    assert.equal(r.headers.get('Access-Control-Allow-Origin'), '*');
    assert.match(r.headers.get('Access-Control-Expose-Headers'), /ETag/);
    assert.equal(calls.length, 1);
    assert.match(calls[0].url, /\?vpcb=\d+$/);
    assert.equal(calls[0].init.cf.cacheTtl, 30);
    assert.equal(calls[0].init.headers['If-None-Match'], undefined, '不把 If-None-Match 转给上游');
  } finally { globalThis.fetch = realFetch }
});

await t('v1.4.1 /config.json：If-None-Match 一致 → 304（空 body，仍带 ETag / CORS）；不一致 → 200', async () => {
  cfgUpstream(() => new Response(cfgBody, { headers: { ETag: 'W/"abc123"' } }));
  try {
    const r = await handle(req('/config.json', { headers: { 'If-None-Match': '"abc123"' } }), env);
    assert.equal(r.status, 304);
    assert.equal(await r.text(), '');
    assert.equal(r.headers.get('ETag'), 'W/"abc123"');
    assert.equal(r.headers.get('Access-Control-Allow-Origin'), '*');
    const r2 = await handle(req('/config.json', { headers: { 'If-None-Match': '"old"' } }), env);
    assert.equal(r2.status, 200);
    assert.equal(await r2.text(), cfgBody);
  } finally { globalThis.fetch = realFetch }
});

await t('v1.4.1 /config.json：上游没给 ETag 时用内容哈希生成，同内容同 ETag', async () => {
  cfgUpstream(() => new Response(cfgBody));
  try {
    const a = await handle(req('/config.json'), env), b = await handle(req('/raw/config.json'), env);
    assert.match(a.headers.get('ETag'), /^"[0-9a-f]{32}"$/);
    assert.equal(a.headers.get('ETag'), b.headers.get('ETag'), '/raw/config.json 是同一个路由');
    const c304 = await handle(req('/config.json', { headers: { 'If-None-Match': a.headers.get('ETag') } }), env);
    assert.equal(c304.status, 304);
  } finally { globalThis.fetch = realFetch }
});

await t('v1.4.1 /config.json：开了 ADMIN_PASSWORD 也不用登录', async () => {
  cfgUpstream(() => new Response(cfgBody, { headers: { ETag: '"x"' } }));
  try {
    const r = await handle(req('/config.json'), penv);
    assert.equal(r.status, 200);
    assert.equal(await r.text(), cfgBody);
    const h = await handle(req('/config.json', { method: 'HEAD' }), penv);
    assert.equal(h.status, 200);
    // 对照：/admin/ 和 /api 仍然要登录
    assert.equal((await handle(req('/admin/'), penv)).status, 302);
    assert.equal((await handle(req('/api/repos/demo/VideoPlayer'), penv)).status, 401);
  } finally { globalThis.fetch = realFetch }
});

await t('v1.4.1 /config.json：上游错误 / 不是 JSON → 不缓存的错误；只服务根目录这一个文件', async () => {
  cfgUpstream(() => new Response('<html>rate limited</html>', { status: 200 }));
  try {
    const r = await handle(req('/config.json'), env);
    assert.equal(r.status, 502);
    assert.equal(r.headers.get('Cache-Control'), 'no-store');
  } finally { globalThis.fetch = realFetch }
  cfgUpstream(() => new Response('nope', { status: 404 }));
  try {
    const r = await handle(req('/config.json'), env);
    assert.equal(r.status, 404);
    assert.equal(r.headers.get('Cache-Control'), 'no-store');
  } finally { globalThis.fetch = realFetch }
  cfgUpstream(() => new Response('oops', { status: 500 }));
  try { assert.equal((await handle(req('/config.json'), env)).status, 502) } finally { globalThis.fetch = realFetch }
  // 其它看起来像配置的路径不走这个路由
  calls = [];
  for (const p of ['/config.json/../x', '/docs/config.json', '/status.json', '/removed.json']) {
    const r = await handle(req(p), env);
    assert.ok(r.status === 404 || r.status === 400, p + ' → ' + r.status);
  }
  assert.ok(calls.every(c => !c.url.includes('config.json?vpcb')), '别的路径不会去读 config.json');
  // 写方法不允许
  assert.equal((await handle(req('/config.json', { method: 'POST', body: '{}' }), env)).status, 405);
});

await t('v1.6 /config.json：bookSourceSubs（书源订阅）原样透传，不过滤 / 不改写字段', async () => {
  const body = JSON.stringify({ revision: 9, sources: [], bookSourceSubs: [{ name: '我的订阅', url: 'https://your-api.example/sources.json', enabled: true, type: 'novel' }, { name: '漫画', url: 'https://your-api.example/comic.json', enabled: false, type: 'comic' }] });
  cfgUpstream(() => new Response(body, { headers: { ETag: '"bs1"' } }));
  try {
    const r = await handle(req('/config.json'), env);
    assert.equal(r.status, 200);
    const j = JSON.parse(await r.text());
    assert.deepEqual(j.bookSourceSubs, JSON.parse(body).bookSourceSubs);
    assert.equal(j.bookSourceSubs[1].enabled, false);
  } finally { globalThis.fetch = realFetch }
});


/* ================= v1.6.1 书源测试 / 报错日志 ================= */
const TOKEN = 'ghp_' + 'x'.repeat(36);
const okRepo = () => routes['https://api.github.com/repos/demo/VideoPlayer'] = () => new Response(JSON.stringify({ permissions: { push: true } }), { headers: { 'Content-Type': 'application/json' } });
const roRepo = () => routes['https://api.github.com/repos/demo/VideoPlayer'] = () => new Response(JSON.stringify({ permissions: { push: false, pull: true } }), { headers: { 'Content-Type': 'application/json' } });
const SRC = { bookSourceUrl: 'https://your-api.example', bookSourceName: '测试源', searchUrl: '/search?q={{key}}&p={{page}}',
  ruleSearch: { bookList: '$.data.list', bookUrl: '$.url', name: '$.name' } };
const bt = (body, headers = { Authorization: 'Bearer ' + TOKEN }, ip = '1.1.1.1') => req('/api/book-test', { method: 'POST', body: JSON.stringify(body), headers: { 'Content-Type': 'application/json', 'CF-Connecting-IP': ip, ...headers } });
class FakeKV {
  constructor() { this.m = new Map() }
  async put(k, v, o = {}) { this.m.set(k, { v, meta: o.metadata, ttl: o.expirationTtl }) }
  async get(k, type) { const x = this.m.get(k); if (!x) return null; return type === 'json' ? JSON.parse(x.v) : x.v }
  async delete(k) { this.m.delete(k) }
  async list({ prefix = '', limit = 1000, cursor } = {}) {
    const all = [...this.m.keys()].filter(k => k.startsWith(prefix)).sort();
    const start = cursor ? +cursor : 0, page = all.slice(start, start + limit);
    const done = start + limit >= all.length;
    return { keys: page.map(name => ({ name, metadata: this.m.get(name).meta })), list_complete: done, cursor: done ? undefined : String(start + limit) };
  }
}
const logBody = (n = 1, extra = {}) => JSON.stringify({ v: 1, app: { ver: '1.6.1', code: 194 }, device: { model: 'Pixel', sdk: 34, abi: 'arm64-v8a' },
  entries: Array.from({ length: n }, (_, i) => ({ sig: 'abc' + i, cat: 'player', msg: 'boom ' + i, stack: 'java.lang.X\n\tat a.b(c)', step: 'line=1', count: 2, first: 1, last: 2, ver: '1.6.1', code: 194 })),
  checks: [{ h: 'a1b2c3d4e5f6', name: '测试源', kind: 'check', status: 'search', ok: false, step: '搜索失败', ms: 1200, error: 'HTTP 500', time: 5 }], ...extra });
const logReq = (body, ip = '2.2.2.2', method = 'POST') => req('/api/logs', { method, body, headers: { 'Content-Type': 'application/json', 'CF-Connecting-IP': ip } });

await t('v1.6.1 book-test：没有令牌 401，令牌没有写权限 403，不发测试请求', async () => {
  _resetV161();
  let r = await handle(bt({ source: SRC }, {}), env);
  assert.equal(r.status, 401);
  assert.equal(calls.length, 0);
  roRepo();
  r = await handle(bt({ source: SRC }), env);
  assert.equal(r.status, 403);
  assert.ok(calls.every(c => !c.url.includes('your-api.example')), '没通过校验不能请求书源');
  // 开了管理密码：没登录被统一拦下
  r = await handle(bt({ source: SRC }), { ...env, ADMIN_PASSWORD: 'pw-12345678' });
  assert.equal(r.status, 401);
});

await t('v1.6.1 book-test：搜索一步 + 用简单 JSON 规则取第一本的详情（状态 / 耗时 / 大小 / 类型 / 前 2KB / JSON 键）', async () => {
  _resetV161(); okRepo();
  routes['https://your-api.example/search?q=%E6%88%91%E7%9A%84&p=1'] = () => new Response(JSON.stringify({ code: 0, data: { list: [{ name: '书一', url: '/book/1' }] } }), { headers: { 'Content-Type': 'application/json' } });
  routes['https://your-api.example/book/1'] = () => new Response('<html><h1>书一</h1>' + 'x'.repeat(5000) + '</html>', { headers: { 'Content-Type': 'text/html; charset=utf-8' } });
  const r = await handle(bt({ source: SRC }), env);
  assert.equal(r.status, 200);
  const j = await r.json();
  assert.equal(j.key, '我的');
  assert.equal(j.steps.length, 2);
  const [s1, s2] = j.steps;
  assert.equal(s1.status, 200); assert.ok(s1.ok); assert.match(s1.type, /json/); assert.deepEqual(s1.jsonKeys, ['code', 'data']);
  assert.ok(s1.size > 10 && typeof s1.ms === 'number');
  assert.equal(s2.name, 'detail'); assert.equal(s2.url, 'https://your-api.example/book/1'); assert.equal(s2.head.length, 2048); assert.equal(s2.size, new TextEncoder().encode('<html><h1>书一</h1>' + 'x'.repeat(5000) + '</html>').length);
  // 不转发浏览器的 Cookie / Authorization 到书源
  const call = calls.find(c => c.url.startsWith('https://your-api.example/search'));
  assert.equal(call.init.headers.get('Cookie'), null);
  assert.equal(call.init.headers.get('Authorization'), null);
});

await t('v1.6.1 book-test：SSRF —— 内网 / 本机 / 保留 IP / Worker 自己 / 非 http(s) 一律拒绝，跳转到内网也拒绝', async () => {
  for (const h of ['localhost', '127.0.0.1', '10.1.2.3', '192.168.1.1', '172.20.0.1', '169.254.169.254', '100.64.0.1', '0.0.0.0', '[::1]', '[fd00::1]', '[fe80::1]', '[::ffff:127.0.0.1]', 'printer.local', 'db.internal', 'intranet', 'gh.example.com'])
    assert.ok(checkTarget('http://' + h + '/x', 'gh.example.com').error, h + ' 应该被拒绝');
  for (const u of ['http://2130706433/', 'http://0x7f000001/', 'http://0177.0.0.1/', 'ftp://your-api.example/', 'file:///etc/passwd', 'http://user:pw@your-api.example/'])
    assert.ok(checkTarget(u, 'gh.example.com').error, u + ' 应该被拒绝');
  assert.equal(checkTarget('https://your-api.example:8443/a', 'gh.example.com').error, undefined);
  assert.equal(blockedHost('203.0.113.9'), '');
  _resetV161(); okRepo();
  const bad = await handle(bt({ source: { ...SRC, bookSourceUrl: 'http://127.0.0.1:8080', searchUrl: '/s?q={{key}}' } }), env);
  const bj = await bad.json();
  assert.match(bj.steps[0].error, /不允许/);
  assert.ok(calls.every(c => !c.url.includes('127.0.0.1')), '不能请求内网');
  // 跳转到内网
  routes['https://your-api.example/search?q=%E6%88%91%E7%9A%84&p=1'] = () => new Response(null, { status: 302, headers: { Location: 'http://169.254.169.254/latest/meta-data' } });
  const red = await (await handle(bt({ source: SRC }), env)).json();
  assert.match(red.steps[0].error, /不允许/);
  assert.ok(calls.every(c => !c.url.includes('169.254')), '跳转后的内网地址不能请求');
  // Worker 自己
  const self = await (await handle(bt({ source: { ...SRC, bookSourceUrl: 'https://gh.example.com', searchUrl: '/api/logs?x={{key}}' } }), env)).json();
  assert.match(self.steps[0].error, /Worker 自己/);
});

await t('v1.6.1 book-test：响应最多读 10MB（截断并标记），超时报错', async () => {
  _resetV161(); okRepo();
  const chunk = new Uint8Array(1024 * 1024).fill(65);
  let pulled = 0;
  routes['https://your-api.example/search?q=%E6%88%91%E7%9A%84&p=1'] = () => new Response(new ReadableStream({ pull(c) { pulled++; if (pulled > 30) c.close(); else c.enqueue(chunk) } }), { headers: { 'Content-Type': 'text/html' } });
  const j = await (await handle(bt({ source: SRC, second: false }), env)).json();
  assert.equal(j.steps[0].size, 10 * 1024 * 1024);
  assert.equal(j.steps[0].truncated, true);
  assert.ok(pulled <= 12, '超过上限后不再继续读（读了 ' + pulled + ' 块）');
});

await t('v1.6.1 book-test：限流（每个 IP 每分钟 20 次），需要 JS 的写法只提示「在 App 内书源调试」', async () => {
  _resetV161(); okRepo();
  routes['https://your-api.example/search?q=%E6%88%91%E7%9A%84&p=1'] = () => new Response('[]', { headers: { 'Content-Type': 'application/json' } });
  let last;
  for (let i = 0; i < 21; i++) last = await handle(bt({ source: SRC, second: false }, undefined, '9.9.9.9'), env);
  assert.equal(last.status, 429);
  assert.ok(+last.headers.get('Retry-After') > 0);
  assert.equal((await handle(bt({ source: SRC, second: false }, undefined, '8.8.8.8'), env)).status, 200, '别的 IP 不受影响');
  const js = await (await handle(bt({ source: { ...SRC, searchUrl: '@js:java.ajax("x")' } }, undefined, '7.7.7.7'), env)).json();
  assert.equal(js.steps.length, 0);
  assert.match(js.note, /App 内「书源调试」/);
  assert.equal(buildSearch({ ...SRC, searchUrl: '/s?q={{key}},{"charset":"gbk"}' }, '我的').needsApp, '关键字要按 gbk 编码');
  const post = buildSearch({ ...SRC, searchUrl: '/s,{"method":"POST","body":"kw={{key}}&p={{page}}"}' }, '我的');
  assert.equal(post.init.method, 'POST'); assert.equal(post.init.body, 'kw=%E6%88%91%E7%9A%84&p=1');
  assert.equal(firstBookUrl({ ruleSearch: { bookList: 'class.item', bookUrl: 'tag.a@href' } }, '<div class="x item"><a href="/b/9">书</a></div>', false, 'https://your-api.example/s').url, 'https://your-api.example/b/9');
  assert.ok(firstBookUrl({ ruleSearch: { bookList: '@js:x', bookUrl: 'a' } }, '', false, 'https://your-api.example/').why);
});

await t('v1.6.1 POST /api/logs：没绑定 KV → 503「未配置日志存储」', async () => {
  _resetV161();
  const r = await handle(logReq(logBody()), env);
  assert.equal(r.status, 503);
  const j = await r.json();
  assert.equal(j.code, 'no_kv'); assert.match(j.message, /未配置日志存储/);
  // GET 也一样（先要过管理员校验）
  okRepo();
  const g = await handle(req('/api/logs', { headers: { Authorization: 'Bearer ' + TOKEN } }), env);
  assert.equal(g.status, 503);
});

await t('v1.6.1 POST /api/logs：有 KV 时存下（7 天过期），检测结果按书源哈希只留最新，字段截断 / 校验', async () => {
  _resetV161();
  const kv = new FakeKV();
  const r = await handle(logReq(logBody(2)), { ...env, LOGS: kv });
  assert.equal(r.status, 200);
  assert.deepEqual(await r.json(), { ok: true, entries: 2, checks: 1 });
  const batch = [...kv.m.entries()].find(([k]) => k.startsWith('e:'));
  assert.equal(batch[1].ttl, 7 * 24 * 3600);
  assert.equal(batch[1].meta.n, 2);
  assert.ok(kv.m.has('c:a1b2c3d4e5f6'));
  assert.equal((await handle(logReq('not json'), { ...env, LOGS: kv })).status, 400);
  assert.equal((await handle(logReq(JSON.stringify({ entries: 'x' })), { ...env, LOGS: kv })).status, 400);
  assert.equal((await handle(logReq('x'.repeat(130 * 1024)), { ...env, LOGS: kv })).status, 413);
  const c = cleanLogPayload({ entries: [{ sig: 'a<b>', cat: 'x;y', msg: 'm'.repeat(5000), count: -3 }], checks: [{ h: 'not-hex' }] });
  assert.equal(c.entries[0].sig, 'ab'); assert.equal(c.entries[0].msg.length, 600); assert.equal(c.entries[0].count, 1); assert.equal(c.checks.length, 0);
});

await t('v1.6.1 /api/logs：限流（每个 IP 每分钟 30 次）、只保留最近 500 条', async () => {
  _resetV161();
  const kv = new FakeKV();
  let last;
  for (let i = 0; i < 31; i++) last = await handle(logReq(logBody(1), '3.3.3.3'), { ...env, LOGS: kv });
  assert.equal(last.status, 429);
  _resetV161();
  for (let i = 0; i < 6; i++) await handle(logReq(logBody(100), '4.4.4.' + i), { ...env, LOGS: kv });
  const total = [...kv.m.entries()].filter(([k]) => k.startsWith('e:')).reduce((n, [, v]) => n + v.meta.n, 0);
  assert.ok(total <= 500 + 100 && total >= 500, '保留约 500 条，现在 ' + total);
});

await t('v1.6.1 GET / DELETE /api/logs：必须是管理员；返回打平的记录 + 检测结果；清空', async () => {
  _resetV161();
  const kv = new FakeKV();
  await handle(logReq(logBody(3)), { ...env, LOGS: kv });
  const e2 = { ...env, LOGS: kv };
  assert.equal((await handle(req('/api/logs'), e2)).status, 401);
  roRepo();
  assert.equal((await handle(req('/api/logs', { headers: { Authorization: 'Bearer ' + TOKEN } }), e2)).status, 403);
  _resetV161(); okRepo();
  const g = await handle(req('/api/logs', { headers: { Authorization: 'Bearer ' + TOKEN } }), e2);
  assert.equal(g.status, 200);
  const j = await g.json();
  assert.equal(j.entries.length, 3);
  assert.equal(j.entries[0].model, 'Pixel');
  assert.equal(j.checks.length, 1); assert.equal(j.checks[0].h, 'a1b2c3d4e5f6');
  // 开了管理密码：Cookie 就够了
  const pwEnv = { ...e2, ADMIN_PASSWORD: 'pw-12345678' };
  const cookie = 'vp_admin=' + await makeToken(pwEnv);
  assert.equal((await handle(req('/api/logs', { headers: { Cookie: cookie } }), pwEnv)).status, 200);
  const d = await handle(req('/api/logs', { method: 'DELETE', headers: { Authorization: 'Bearer ' + TOKEN } }), e2);
  assert.equal(d.status, 200);
  assert.equal(kv.m.size, 0);
  // App 上传不受管理密码影响（App 没有 Cookie）
  assert.equal((await handle(logReq(logBody(1), '5.5.5.5'), pwEnv)).status, 200);
});

await t('v1.6.1 令牌校验结果缓存 5 分钟（不会每次都问 GitHub）', async () => {
  _resetV161(); okRepo();
  routes['https://your-api.example/search?q=%E6%88%91%E7%9A%84&p=1'] = () => new Response('[]');
  await handle(bt({ source: SRC, second: false }), env);
  await handle(bt({ source: SRC, second: false }), env);
  assert.equal(calls.filter(c => c.url === 'https://api.github.com/repos/demo/VideoPlayer').length, 1);
});

await t('v1.6.1 book-test 读订阅地址：管理员才能用、内网拒绝、返回文本', async () => {
  _resetV161();
  assert.equal((await handle(bt({ fetch: 'https://your-api.example/sources.json' }, {}), env)).status, 401);
  okRepo();
  routes['https://your-api.example/sources.json'] = () => new Response('[{"bookSourceName":"a"}]', { headers: { 'Content-Type': 'application/json' } });
  const j = await (await handle(bt({ fetch: 'https://your-api.example/sources.json' }), env)).json();
  assert.equal(j.text, '[{"bookSourceName":"a"}]'); assert.equal(j.truncated, false);
  const bad = await (await handle(bt({ fetch: 'http://10.0.0.1/sources.json' }), env)).json();
  assert.match(bad.error, /不允许/);
  assert.ok(calls.every(c => !c.url.includes('10.0.0.1')));
});

console.log(`\n${passed}/34 worker checks passed`);
