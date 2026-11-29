/**
 * 影视 App · 自有域名加速（Cloudflare Worker 反向代理）
 *
 * 只转发白名单里的地址，并且只限你配置的 OWNER/REPO，不是开放代理：
 *   GET  /update.json                       → raw.githubusercontent.com/OWNER/REPO/BRANCH/update.json
 *   GET  /config.json（别名 /raw/config.json）→ 仓库根目录的 config.json（v1.4.1 App 运行时同步配置用）：永远公开，
 *                                            Cache-Control: max-age=30，30 秒一个防缓存参数绕过 raw 自己约 5 分钟的缓存，
 *                                            转发 ETag，带 If-None-Match 且没变时回 304；只服务这一个文件
 *   GET  /raw/<分支>/<路径>                 → raw.githubusercontent.com/OWNER/REPO/<分支>/<路径>
 *   GET  /releases/download/<tag>/<文件>    → github.com/OWNER/REPO/releases/download/…（在服务器端跟随跳转到
 *                                            objects / release-assets.githubusercontent.com，手机只连你的域名）
 *   GET  /admin/                            → 网页后台（GitHub Pages，失败时退回仓库里的 docs/admin/index.html），text/html
 *   *    /api/<路径>                        → api.github.com/<路径>（只允许 /repos/OWNER/REPO/…、/user、/rate_limit；
 *                                            透传 Authorization，带 CORS 头，后台网页可以直接用；写操作必须带令牌）
 * 所有响应（含 /admin/、跳转、404、错误）都带 CORS 头（v1.3.1）。
 * 其它一律 404。
 *
 * 环境变量（wrangler.toml 的 [vars]）：OWNER、REPO（必填），BRANCH（默认 main），
 *   PAGES_URL（可选，默认 https://OWNER.github.io/REPO）。后台的 GitHub 令牌只在请求头里经过，不落盘、不记录。
 *
 * v1.4 管理密码（可选）：ADMIN_PASSWORD —— 用 Cloudflare 后台「Settings → Variables and Secrets → Add → Type: Secret」
 *   或 `npx wrangler secret put ADMIN_PASSWORD` 设置（加密保存，不要写进 wrangler.toml）。设置后：
 *   - /admin/ 和 /api/* 需要先在 /admin/login 输入密码；成功后发一个 7 天有效的 Cookie
 *     （HttpOnly; Secure; SameSite=Strict；内容 = 过期时间 + HMAC-SHA256 签名，签名密钥由 ADMIN_PASSWORD 派生，改密码后旧 Cookie 全部失效）
 *   - 密码比较是常数时间的；同一 IP 连续输错 5 次锁 10 分钟（每个 Worker 实例内存里记，尽力而为），每次输错固定多等 0.6 秒
 *   - /update.json、/config.json、/releases/download/…、/raw/… 永远公开（App 要用）
 *   - 开了密码后 /api 的 CORS 只允许同一个域名带 Cookie 访问（Access-Control-Allow-Credentials），别的网站拿不到
 */

const RELEASE_HOSTS = new Set(['github.com', 'objects.githubusercontent.com', 'release-assets.githubusercontent.com']);
const API_METHODS = new Set(['GET', 'HEAD', 'POST', 'PUT', 'PATCH', 'DELETE']);
const MAX_REDIRECTS = 5;
const COOKIE = 'vp_admin';
const SESSION_SEC = 7 * 24 * 3600;
const MAX_FAILS = 5;
const LOCK_MS = 10 * 60 * 1000;
const FAIL_DELAY_MS = 600;
/** 每个 Worker 实例内存里的失败计数：ip -> {n, first, until}（实例重启就清空，尽力而为） */
const fails = new Map();

function cors(h = new Headers()) {
  h.set('Access-Control-Allow-Origin', '*');
  h.set('Access-Control-Allow-Methods', 'GET, HEAD, POST, PUT, PATCH, DELETE, OPTIONS');
  h.set('Access-Control-Allow-Headers', 'Authorization, Content-Type, Accept, X-GitHub-Api-Version');
  h.set('Access-Control-Expose-Headers', 'ETag, Link, X-RateLimit-Remaining, X-RateLimit-Reset');
  h.set('Access-Control-Max-Age', '86400');
  return h;
}

function text(status, body, extra = {}) {
  const h = cors(new Headers({ 'Content-Type': 'text/plain; charset=utf-8', ...extra }));
  return new Response(body, { status, headers: h });
}

function cfgOf(env) {
  const owner = String(env.OWNER || '').trim();
  const repo = String(env.REPO || '').trim();
  const branch = String(env.BRANCH || 'main').trim() || 'main';
  const pages = String(env.PAGES_URL || (owner && repo ? `https://${owner.toLowerCase()}.github.io/${repo}` : '')).replace(/\/+$/, '');
  return { owner, repo, branch, pages };
}

/* ================= v1.4 管理密码 ================= */
const te = new TextEncoder();
const b64url = buf => btoa(String.fromCharCode(...new Uint8Array(buf))).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
const sleep = ms => new Promise(r => setTimeout(r, ms));
const hasPassword = env => typeof env.ADMIN_PASSWORD === 'string' && env.ADMIN_PASSWORD.length > 0;

/** 常数时间比较：先各自 SHA-256（长度固定），再逐字节异或 */
export async function safeEqual(a, b) {
  const [x, y] = await Promise.all([crypto.subtle.digest('SHA-256', te.encode(String(a))), crypto.subtle.digest('SHA-256', te.encode(String(b)))]);
  const u = new Uint8Array(x), v = new Uint8Array(y);
  let d = 0;
  for (let i = 0; i < u.length; i++) d |= u[i] ^ v[i];
  return d === 0;
}

/** Cookie 签名密钥：HKDF-SHA256(ADMIN_PASSWORD) → HMAC-SHA256，改密码后旧 Cookie 全部失效 */
async function signKey(env) {
  const base = await crypto.subtle.importKey('raw', te.encode(env.ADMIN_PASSWORD), 'HKDF', false, ['deriveKey']);
  return crypto.subtle.deriveKey({ name: 'HKDF', hash: 'SHA-256', salt: te.encode('vp-admin-cookie-v1'), info: te.encode(String(env.OWNER || '') + '/' + String(env.REPO || '')) },
    base, { name: 'HMAC', hash: 'SHA-256', length: 256 }, false, ['sign', 'verify']);
}

export async function makeToken(env, nowSec = Math.floor(Date.now() / 1000)) {
  const exp = nowSec + SESSION_SEC;
  const sig = await crypto.subtle.sign('HMAC', await signKey(env), te.encode('vp-admin|' + exp));
  return exp + '.' + b64url(sig);
}

export async function checkToken(env, token, nowSec = Math.floor(Date.now() / 1000)) {
  const m = /^(\d{9,11})\.([A-Za-z0-9_-]{43})$/.exec(String(token || ''));
  if (!m) return false;
  const exp = +m[1];
  if (exp <= nowSec || exp > nowSec + SESSION_SEC + 60) return false;
  let sig;
  try { sig = Uint8Array.from(atob(m[2].replace(/-/g, '+').replace(/_/g, '/') + '='), c => c.charCodeAt(0)) } catch (e) { return false }
  // crypto.subtle.verify 本身是常数时间比较
  return crypto.subtle.verify('HMAC', await signKey(env), sig, te.encode('vp-admin|' + exp));
}

function cookieOf(req, name) {
  for (const part of (req.headers.get('Cookie') || '').split(';')) {
    const i = part.indexOf('=');
    if (i > 0 && part.slice(0, i).trim() === name) return part.slice(i + 1).trim();
  }
  return '';
}

const authed = async (req, env) => !hasPassword(env) || checkToken(env, cookieOf(req, COOKIE));
const clientIp = req => req.headers.get('CF-Connecting-IP') || req.headers.get('X-Forwarded-For') || 'unknown';

function lockedFor(ip, now) {
  const f = fails.get(ip);
  if (!f) return 0;
  if (f.until && f.until > now) return f.until - now;
  if (now - f.first > LOCK_MS) fails.delete(ip);
  return 0;
}
function noteFail(ip, now) {
  const f = fails.get(ip);
  const n = f && now - f.first <= LOCK_MS ? f.n + 1 : 1;
  const rec = { n, first: f && now - f.first <= LOCK_MS ? f.first : now, until: n >= MAX_FAILS ? now + LOCK_MS : 0 };
  fails.set(ip, rec);
  if (fails.size > 5000) fails.delete(fails.keys().next().value); // 防止内存无限增长
  return rec;
}
export function _resetFails() { fails.clear() }

const safeNext = n => (typeof n === 'string' && /^\/admin\/[\w\-./]*$/.test(n) && !n.includes('..')) ? n : '/admin/';

function loginPage(msg, next, status = 200) {
  const html = `<!DOCTYPE html><html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><meta name="robots" content="noindex">
<title>管理后台 · 登录</title><style>body{margin:0;background:#0d0f14;color:#e8eaf0;font:15px/1.6 -apple-system,"PingFang SC","Microsoft YaHei",sans-serif;display:flex;min-height:100vh;align-items:center;justify-content:center}
form{background:#151821;border:1px solid #262a35;border-radius:16px;padding:24px;width:min(340px,90vw)}h1{font-size:18px;margin:0 0 6px}p{color:#8a8d9c;font-size:13px;margin:0 0 14px}
input{width:100%;box-sizing:border-box;background:#0f1117;border:1px solid #262a35;color:#e8eaf0;border-radius:10px;padding:11px 12px;font-size:15px}
button{width:100%;margin-top:12px;background:#ff5c8a;color:#fff;border:0;border-radius:10px;padding:11px;font-size:15px;cursor:pointer}.e{color:#ff5a5a;font-size:13px;margin-top:10px}</style></head>
<body><form method="post" action="/admin/login"><h1>影视 · 管理后台</h1><p>这个加速域名开启了管理密码（ADMIN_PASSWORD）。登录后 7 天内免输。</p>
<input type="password" name="password" placeholder="管理密码" autofocus autocomplete="current-password" required>
<input type="hidden" name="next" value="${String(next).replace(/[^\w\-./]/g, '')}">
<button type="submit">登录</button>${msg ? `<div class="e">${msg}</div>` : ''}</form></body></html>`;
  return new Response(html, { status, headers: cors(new Headers({ 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store', 'X-Frame-Options': 'DENY' })) });
}

async function login(req, env, url) {
  if (!hasPassword(env)) return new Response(null, { status: 302, headers: cors(new Headers({ Location: url.origin + '/admin/' })) });
  if (req.method === 'GET' || req.method === 'HEAD') return loginPage('', safeNext(url.searchParams.get('next')));
  if (req.method !== 'POST') return text(405, 'method not allowed');
  const ip = clientIp(req), now = Date.now();
  const wait = lockedFor(ip, now);
  if (wait > 0) return loginPage(`输错次数太多，请 ${Math.ceil(wait / 60000)} 分钟后再试`, '/admin/', 429);
  let form;
  try { form = await req.formData() } catch (e) { form = new FormData() }
  const pw = String(form.get('password') || ''), next = safeNext(form.get('next'));
  if (pw && await safeEqual(pw, env.ADMIN_PASSWORD)) {
    fails.delete(ip);
    const h = cors(new Headers({ Location: url.origin + next, 'Cache-Control': 'no-store' }));
    h.append('Set-Cookie', `${COOKIE}=${await makeToken(env)}; Path=/; Max-Age=${SESSION_SEC}; HttpOnly; Secure; SameSite=Strict`);
    return new Response(null, { status: 303, headers: h });
  }
  const f = noteFail(ip, now);
  await sleep(FAIL_DELAY_MS); // 固定延迟，拖慢暴力猜测
  return loginPage(f.until ? '输错次数太多，已锁定 10 分钟' : `密码不对（还能再试 ${MAX_FAILS - f.n} 次）`, next, f.until ? 429 : 401);
}

function logout(url) {
  const h = cors(new Headers({ Location: url.origin + '/admin/login', 'Cache-Control': 'no-store' }));
  h.append('Set-Cookie', `${COOKIE}=; Path=/; Max-Age=0; HttpOnly; Secure; SameSite=Strict`);
  return new Response(null, { status: 302, headers: h });
}

/** 开了管理密码时 /api 的 CORS：只给同一个域名，允许带 Cookie */
function apiCors(h, req, env, url) {
  if (!hasPassword(env)) return cors(h);
  cors(h);
  const origin = req.headers.get('Origin');
  if (origin && origin === url.origin) {
    h.set('Access-Control-Allow-Origin', origin);
    h.set('Access-Control-Allow-Credentials', 'true');
  } else h.delete('Access-Control-Allow-Origin');
  h.append('Vary', 'Origin');
  return h;
}

const safeSeg = s => /^[\w.\-]+$/.test(s) && !s.includes('..') && s !== '.';
/** 路径不能有 ..、编码过的斜杠或反斜杠（防止跳出 OWNER/REPO） */
const safePath = p => !/(^|\/)\.\.?(\/|$)|%2f|%5c|\\/i.test(p);

/** 只透传这几个请求头；Cookie / CF-* 等一律不转发 */
function pick(req, names) {
  const h = new Headers();
  for (const n of names) { const v = req.headers.get(n); if (v) h.set(n, v) }
  if (!h.has('User-Agent')) h.set('User-Agent', 'vp-accelerator');
  return h;
}

/** 服务器端跟随跳转，但每一跳都必须在白名单主机里 */
async function fetchFollow(url, init, allowHosts) {
  let u = url;
  for (let i = 0; i <= MAX_REDIRECTS; i++) {
    const host = new URL(u).hostname;
    if (!allowHosts.has(host)) return text(502, `blocked redirect host: ${host}`);
    const r = await fetch(u, { ...init, redirect: 'manual' });
    if (r.status >= 300 && r.status < 400 && r.headers.get('Location')) {
      u = new URL(r.headers.get('Location'), u).toString();
      continue;
    }
    return r;
  }
  return text(508, 'too many redirects');
}

function passthrough(r, extra = {}) {
  const h = new Headers();
  for (const k of ['Content-Type', 'Content-Length', 'Content-Range', 'Accept-Ranges', 'ETag', 'Last-Modified', 'Content-Disposition'])
    if (r.headers.get(k)) h.set(k, r.headers.get(k));
  for (const [k, v] of Object.entries(extra)) h.set(k, v);
  cors(h);
  return new Response(r.body, { status: r.status, headers: h });
}

async function raw(c, req, branch, path, extra) {
  if (!safeSeg(branch) || !safePath(path) || !path) return text(400, 'bad path');
  const url = `https://raw.githubusercontent.com/${c.owner}/${c.repo}/${branch}/${path}`;
  const r = await fetch(url, { method: req.method === 'HEAD' ? 'HEAD' : 'GET', headers: pick(req, ['Range', 'If-None-Match']) });
  return passthrough(r, extra);
}

/**
 * v1.4.1 /config.json：App 运行时同步配置。只服务仓库根目录的 config.json（不是任意路径）。
 * - 上游请求带 30 秒一变的参数（raw.githubusercontent 自己会缓存约 5 分钟，换参数才能拿到新的），并让 Cloudflare 缓存 30 秒
 * - 总是完整读上游（不转发 If-None-Match，避免边缘缓存把 304 当内容缓存），再自己比 ETag：一样就回 304
 * - 只接受看起来是 JSON 对象的 200 响应；上游 404 / 5xx 原样返回状态（不缓存）
 */
async function configJson(c, req, now = Date.now()) {
  const bucket = Math.floor(now / 30000);
  const url = `https://raw.githubusercontent.com/${c.owner}/${c.repo}/${c.branch}/config.json?vpcb=${bucket}`;
  const r = await fetch(url, { headers: { 'User-Agent': 'vp-accelerator' }, cf: { cacheTtl: 30, cacheEverything: true } });
  const noStore = { 'Cache-Control': 'no-store' };
  if (!r.ok) return text(r.status === 404 ? 404 : 502, r.status === 404 ? 'config.json not found' : 'upstream HTTP ' + r.status, noStore);
  const body = await r.text();
  if (!/^\s*\{/.test(body.replace(/^\uFEFF/, ''))) return text(502, 'upstream config.json is not a JSON object', noStore);
  let etag = r.headers.get('ETag');
  if (!etag) {
    const d = new Uint8Array(await crypto.subtle.digest('SHA-256', te.encode(body)));
    etag = '"' + [...d.slice(0, 16)].map(b => b.toString(16).padStart(2, '0')).join('') + '"';
  }
  const h = cors(new Headers({ 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'public, max-age=30', ETag: etag, 'X-Content-Type-Options': 'nosniff' }));
  const inm = req.headers.get('If-None-Match');
  if (inm && inm.split(',').map(x => x.trim().replace(/^W\//, '')).includes(etag.replace(/^W\//, ''))) return new Response(null, { status: 304, headers: h });
  return new Response(req.method === 'HEAD' ? null : body, { status: 200, headers: h });
}

async function admin(c, req, locked = false) {
  const inject = html => html.replace('<meta name="robots"', `<meta name="vp-repo" content="${c.owner}/${c.repo}"><meta name="vp-branch" content="${c.branch}">${locked ? '<meta name="vp-locked" content="1">' : ''}<meta name="robots"`);
  let html = null;
  if (c.pages) {
    try {
      const r = await fetch(`${c.pages}/admin/`, { headers: { 'User-Agent': 'vp-accelerator' } });
      if (r.ok) html = await r.text();
    } catch (e) { /* Pages 没开或不可用：退回仓库文件 */ }
  }
  if (html === null) {
    const r = await fetch(`https://raw.githubusercontent.com/${c.owner}/${c.repo}/${c.branch}/docs/admin/index.html`);
    if (!r.ok) return text(r.status, 'admin page not found');
    html = await r.text();
  }
  // raw.githubusercontent / jsDelivr 会把 HTML 当 text/plain；这里明确给 text/html，浏览器才会渲染
  // v1.3.1：带 CORS 头，后台网页「测试加速域名」从 github.io 跨域读取 /admin/ 时浏览器才不会拦截
  return new Response(inject(html), {
    status: 200,
    headers: cors(new Headers({ 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': locked ? 'no-store' : 'no-cache', 'X-Content-Type-Options': 'nosniff' })),
  });
}

function apiAllowed(c, path) {
  const p = path.toLowerCase();
  const base = `/repos/${c.owner}/${c.repo}`.toLowerCase();
  return p === base || p.startsWith(base + '/') || p === '/user' || p === '/rate_limit';
}

async function api(c, req, path, search, env = {}, url = new URL(req.url)) {
  if (!safePath(path) || !apiAllowed(c, path)) return text(403, 'only /repos/' + c.owner + '/' + c.repo + ' is allowed');
  if (!API_METHODS.has(req.method)) return text(405, 'method not allowed');
  // v1.3.1：写操作必须带令牌（Worker 的出口 IP 是共享的，绝不能匿名改仓库，也不该消耗共享的匿名额度）
  if (!['GET', 'HEAD'].includes(req.method) && !req.headers.get('Authorization')) return text(401, 'Authorization required for write requests');
  const h = pick(req, ['Authorization', 'Accept', 'Content-Type', 'X-GitHub-Api-Version', 'If-None-Match']);
  const body = ['GET', 'HEAD'].includes(req.method) ? undefined : await req.arrayBuffer();
  const r = await fetch('https://api.github.com' + path + search, { method: req.method, headers: h, body, redirect: 'follow' });
  const out = new Headers(r.headers);
  out.delete('Set-Cookie');
  apiCors(out, req, env, url);
  return new Response(r.body, { status: r.status, headers: out });
}

export { configJson as _configJson };

export async function handle(req, env) {
  const c = cfgOf(env);
  if (!c.owner || !c.repo || !safeSeg(c.owner) || !safeSeg(c.repo)) return text(500, 'set OWNER and REPO in wrangler.toml [vars]');
  const url = new URL(req.url);
  const path = url.pathname;
  if (req.method === 'OPTIONS') return new Response(null, { status: 204, headers: path.startsWith('/api/') ? apiCors(new Headers(), req, env, url) : cors() });

  // v1.4 管理密码：登录 / 退出（公开），/admin/ 与 /api/* 需要登录
  if (path === '/admin/login') return login(req, env, url);
  if (path === '/admin/logout') return logout(url);
  if (path.startsWith('/api/')) {
    if (!(await authed(req, env))) {
      return new Response(JSON.stringify({ message: '需要先登录管理后台（' + url.origin + '/admin/login）', admin_login: true }), {
        status: 401, headers: apiCors(new Headers({ 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' }), req, env, url),
      });
    }
    return api(c, req, path.slice(4), url.search, env, url);
  }

  if (!['GET', 'HEAD'].includes(req.method)) return text(405, 'method not allowed');

  if (path === '/' ) return text(200, `影视 App 加速节点：${c.owner}/${c.repo}\n/update.json  /config.json  /admin/  /releases/download/<tag>/<file>  /raw/<branch>/<path>  /api/…\n` + (hasPassword(env) ? '管理后台已开启管理密码\n' : ''));
  if (path === '/update.json') return raw(c, req, c.branch, 'update.json', { 'Cache-Control': 'public, max-age=60' });
  // v1.4.1：配置同步（公开，开了管理密码也不用登录）
  if (path === '/config.json' || path === '/raw/config.json') return configJson(c, req);
  if (path === '/admin') return new Response(null, { status: 301, headers: cors(new Headers({ Location: url.origin + '/admin/' })) });
  if (path === '/admin/' || path === '/admin/index.html') {
    if (!(await authed(req, env))) return new Response(null, { status: 302, headers: cors(new Headers({ Location: url.origin + '/admin/login?next=/admin/', 'Cache-Control': 'no-store' })) });
    return admin(c, req, hasPassword(env));
  }

  let m = path.match(/^\/raw\/([^/]+)\/(.+)$/);
  if (m) return raw(c, req, decodeURIComponent(m[1]), m[2], { 'Cache-Control': 'public, max-age=300' });

  m = path.match(/^\/releases\/download\/([^/]+)\/([^/]+)$/);
  if (m) {
    if (!safeSeg(decodeURIComponent(m[1])) || !safeSeg(decodeURIComponent(m[2]))) return text(400, 'bad file');
    const target = `https://github.com/${c.owner}/${c.repo}/releases/download/${m[1]}/${m[2]}`;
    const r = await fetchFollow(target, { method: req.method, headers: pick(req, ['Range']) }, RELEASE_HOSTS);
    // 文件名带版本号，内容不会变：可以长缓存
    return passthrough(r, r.ok ? { 'Cache-Control': 'public, max-age=86400' } : {});
  }
  return text(404, 'not found');
}

/** 任何未捕获的异常（上游连不上等）也返回带 CORS 的错误，浏览器里能看到真实原因而不是 Failed to fetch */
export async function safeHandle(req, env) {
  try { return await handle(req, env) } catch (e) { return text(502, 'upstream error: ' + (e && e.message || e)) }
}

export default { fetch: (req, env) => safeHandle(req, env) };
