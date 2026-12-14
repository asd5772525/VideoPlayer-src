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
 *
 * v1.6.1 后台「书源测试」和「报错日志」（都不是开放代理）：
 *   POST   /api/book-test   后台用：按书源的 searchUrl 发一次搜索请求（可选再取第一本的详情页），返回状态、耗时、大小、类型、前 2KB。
 *                           必须是管理员：开了 ADMIN_PASSWORD 时用登录 Cookie；否则请求头里的 GitHub 令牌要对 OWNER/REPO 有写权限（向 GitHub 验证，缓存 5 分钟）。
 *                           只允许 http / https；拒绝 localhost、内网 / 保留 IP、*.local / *.internal、Worker 自己的域名；跳转每一跳都重新检查（最多 3 跳）；
 *                           每个 IP 每分钟 20 次；单次响应最多读 10MB、15 秒超时；不转发 Cookie。需要 JS / 复杂规则的写法只回提示，交给 App 的「书源调试」。
 *   POST   /api/logs        App 上传错误日志（设置里默认关）：不用登录，但每个 IP 每分钟 30 次、每次 ≤ 128KB、字段校验和截断。
 *   GET    /api/logs        后台读日志（管理员，同上）；DELETE /api/logs 清空（管理员）。
 *   日志存在 KV 里，要先绑定一个名为 LOGS 的 KV 命名空间（见 README「报错日志」）；没绑定时这三个接口回 503「未配置日志存储」。
 *   保留最近 500 条 / 7 天；书源检测结果每个书源只留最新一次（30 天）。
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


/* ================= v1.6.1 管理员校验 / 限流 ================= */
const TOKEN_CACHE_MS = 5 * 60 * 1000;
const tokenCache = new Map();   // sha256(token) -> { ok, until }
const buckets = new Map();      // key -> [timestamps]
export function _resetV161() { tokenCache.clear(); buckets.clear() }

async function sha256hex(s) {
  const d = new Uint8Array(await crypto.subtle.digest('SHA-256', te.encode(String(s))));
  return [...d].map(b => b.toString(16).padStart(2, '0')).join('');
}

/** 滑动窗口限流：每个 key 在 windowMs 内最多 max 次（每个 Worker 实例内存里，尽力而为） */
function rateLimited(key, max, windowMs, now = Date.now()) {
  const arr = (buckets.get(key) || []).filter(t => now - t < windowMs);
  if (arr.length >= max) { buckets.set(key, arr); return Math.ceil((windowMs - (now - arr[0])) / 1000) }
  arr.push(now); buckets.set(key, arr);
  if (buckets.size > 5000) buckets.delete(buckets.keys().next().value);
  return 0;
}

/**
 * 管理员：开了管理密码 → 有效的登录 Cookie；否则 Authorization 里的 GitHub 令牌必须对 OWNER/REPO 有写权限。
 * 返回 null = 通过，否则返回一个 401 / 403 响应。
 */
async function requireAdmin(c, req, env, url) {
  if (hasPassword(env) && await checkToken(env, cookieOf(req, COOKIE))) return null;
  const auth = req.headers.get('Authorization') || '';
  const m = /^(?:Bearer|token)\s+(\S{10,})$/i.exec(auth);
  if (!m) return json(401, { message: hasPassword(env) ? '需要先登录管理后台' : '需要管理员令牌（后台「连接」里的 GitHub 令牌）', code: 'auth' }, req, env, url);
  const key = await sha256hex(m[1]);
  const hit = tokenCache.get(key);
  if (hit && hit.until > Date.now()) return hit.ok ? null : json(403, { message: '令牌没有这个仓库的写权限', code: 'forbidden' }, req, env, url);
  let ok = false;
  try {
    const r = await fetch(`https://api.github.com/repos/${c.owner}/${c.repo}`, { headers: { Authorization: 'Bearer ' + m[1], Accept: 'application/vnd.github+json', 'User-Agent': 'vp-accelerator' } });
    if (r.ok) { const j = await r.json().catch(() => ({})); ok = !!(j.permissions && (j.permissions.push || j.permissions.admin)) }
  } catch (e) { return json(502, { message: '验证令牌失败：连不上 GitHub', code: 'auth_upstream' }, req, env, url) }
  tokenCache.set(key, { ok, until: Date.now() + TOKEN_CACHE_MS });
  if (tokenCache.size > 1000) tokenCache.delete(tokenCache.keys().next().value);
  return ok ? null : json(403, { message: '令牌没有这个仓库的写权限', code: 'forbidden' }, req, env, url);
}

function json(status, obj, req, env, url, extra = {}) {
  const h = new Headers({ 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store', ...extra });
  apiCors(h, req, env, url);
  return new Response(JSON.stringify(obj), { status, headers: h });
}

/* ================= v1.6.1 SSRF 检查 ================= */
const BLOCK_SUFFIX = ['.localhost', '.local', '.internal', '.lan', '.home.arpa', '.intranet', '.corp'];
function ipv4Of(h) {
  if (!/^[0-9.]+$/.test(h)) return null;
  const p = h.split('.');
  if (p.length !== 4 || p.some(x => x === '' || +x > 255)) return 'bad';
  return p.map(Number);
}
export function blockedHost(host, selfHost = '') {
  let h = String(host || '').toLowerCase().replace(/^\[|\]$/g, '').replace(/\.$/, '');
  if (!h) return '没有主机名';
  if (selfHost && h === String(selfHost).toLowerCase()) return '不能测 Worker 自己';
  if (h === 'localhost' || BLOCK_SUFFIX.some(s => h.endsWith(s)) || !h.includes('.') && !h.includes(':')) return '本机 / 内网主机名';
  if (/^0x|^\d+$/.test(h) || /^[0-9a-fx.]+$/.test(h) && /0x/.test(h)) return '非标准 IP 写法';
  const v4 = ipv4Of(h);
  if (v4 === 'bad') return '非标准 IP 写法';
  if (v4) {
    const [a, b] = v4;
    if (a === 0 || a === 10 || a === 127 || a >= 224 || (a === 169 && b === 254) || (a === 172 && b >= 16 && b <= 31) || (a === 192 && b === 168) ||
      (a === 100 && b >= 64 && b <= 127) || (a === 192 && b === 0) || (a === 198 && (b === 18 || b === 19))) return '内网 / 保留 IP';
    return '';
  }
  if (h.includes(':')) {
    if (h === '::' || h === '::1' || /^f[cd]/.test(h) || /^fe[89ab]/.test(h) || h.startsWith('::ffff:') || h.startsWith('64:ff9b:') || h.startsWith('100::') || h.startsWith('2001:db8')) return '内网 / 保留 IP';
  }
  return '';
}
export function checkTarget(u, selfHost) {
  let url;
  try { url = new URL(u) } catch (e) { return { error: '地址格式不对' } }
  if (!['http:', 'https:'].includes(url.protocol)) return { error: '只支持 http / https' };
  if (url.username || url.password) return { error: '地址里不能带用户名密码' };
  const why = blockedHost(url.hostname, selfHost);
  if (why) return { error: '不允许的地址：' + why };
  return { url };
}

const BT_MAX_BYTES = 10 * 1024 * 1024;
const BT_TIMEOUT_MS = 15000;
const BT_HEAD = 2048;
const BT_MAX_HOPS = 3;
const BT_RATE = 20;
const STRIP_HEADERS = new Set(['cookie', 'host', 'authorization', 'proxy-authorization', 'cf-connecting-ip', 'x-forwarded-for', 'x-real-ip', 'forwarded', 'connection', 'content-length']);

/** 读响应体，最多 max 字节（超过就停，标记 truncated） */
async function readCapped(r, max) {
  if (!r.body) return { bytes: new Uint8Array(0), truncated: false };
  const reader = r.body.getReader();
  const chunks = []; let n = 0, truncated = false;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    if (n + value.length > max) { chunks.push(value.subarray(0, max - n)); n = max; truncated = true; try { await reader.cancel() } catch (e) { /* 忽略 */ } break }
    chunks.push(value); n += value.length;
  }
  const out = new Uint8Array(n); let o = 0;
  for (const c of chunks) { out.set(c, o); o += c.length }
  return { bytes: out, truncated };
}

/** 一步：手动跟随跳转（每跳都检查），限时、限大小 */
async function btFetch(target, init, selfHost, signal) {
  let u = target;
  for (let hop = 0; hop <= BT_MAX_HOPS; hop++) {
    const chk = checkTarget(u, selfHost);
    if (chk.error) return { error: chk.error, url: u };
    const t0 = Date.now();
    const r = await fetch(chk.url.toString(), { ...init, redirect: 'manual', signal });
    if (r.status >= 300 && r.status < 400 && r.headers.get('Location')) {
      u = new URL(r.headers.get('Location'), chk.url).toString();
      if (init.method === 'POST' && r.status !== 307 && r.status !== 308) init = { ...init, method: 'GET', body: undefined };
      continue;
    }
    const { bytes, truncated } = await readCapped(r, BT_MAX_BYTES);
    return { r, bytes, truncated, url: chk.url.toString(), ms: Date.now() - t0, hops: hop };
  }
  return { error: '跳转太多（最多 ' + BT_MAX_HOPS + ' 次）', url: u };
}

const JS_RE = /@js:|<js>|java\.|\bresult\b\s*=|\{\{(?!\s*(key|page|searchKey|searchPage)\s*\}\})/;

/** 把 Legado 的 searchUrl 变成一次请求（只做不需要 JS 的子集）。返回 { url, init } 或 { needsApp: 原因 } */
export function buildSearch(src, key) {
  let s = String(src.searchUrl || '').trim();
  if (!s) return { error: '没有 searchUrl' };
  if (/^@js:|<js>/i.test(s) || JS_RE.test(s)) return { needsApp: 'searchUrl 里有 JS 或复杂模板' };
  let opt = {};
  const i = s.indexOf(',{');
  if (i > 0) {
    const tail = s.slice(i + 1);
    try { opt = JSON.parse(tail) } catch (e) {
      try { opt = JSON.parse(tail.replace(/'/g, '"')) } catch (e2) { return { needsApp: 'searchUrl 的选项不是标准 JSON' } }
    }
    s = s.slice(0, i);
  }
  const charset = String(opt.charset || '').toLowerCase();
  if (charset && !['utf-8', 'utf8'].includes(charset)) return { needsApp: `关键字要按 ${opt.charset} 编码` };
  if (opt.webView) return { needsApp: '需要 webView' };
  const enc = encodeURIComponent(key);
  const fill = t => String(t).replace(/\{\{\s*(key|searchKey)\s*\}\}/g, enc).replace(/\{\{\s*(page|searchPage)\s*\}\}/g, '1')
    .replace(/searchKey/g, enc).replace(/searchPage/g, '1').replace(/<([^<>]*,[^<>]*)>/g, (m, g) => g.split(',')[0].trim());
  s = fill(s);
  let base = String(src.bookSourceUrl || '').trim().replace(/#.*$/, '');
  let full;
  try { full = new URL(s, base || undefined).toString() } catch (e) { return { error: 'searchUrl 拼不出完整地址：' + s.slice(0, 120) } }
  const method = String(opt.method || 'GET').toUpperCase() === 'POST' ? 'POST' : 'GET';
  const headers = new Headers({ 'User-Agent': 'Mozilla/5.0 (Linux; Android 14) vp-book-test', Accept: '*/*' });
  const addHeaders = o => { if (o && typeof o === 'object') for (const [k, v] of Object.entries(o)) { if (!STRIP_HEADERS.has(k.toLowerCase()) && typeof v === 'string' && !JS_RE.test(v)) headers.set(k, v) } };
  if (src.header) {
    if (typeof src.header === 'string') { if (JS_RE.test(src.header)) return { needsApp: 'header 里有 JS' }; try { addHeaders(JSON.parse(src.header)) } catch (e) { /* 写法不标准：忽略 */ } }
    else addHeaders(src.header);
  }
  addHeaders(opt.headers);
  const init = { method, headers };
  if (method === 'POST') {
    init.body = fill(typeof opt.body === 'string' ? opt.body : opt.body ? JSON.stringify(opt.body) : '');
    if (!headers.has('Content-Type')) headers.set('Content-Type', /^\s*[{[]/.test(init.body) ? 'application/json' : 'application/x-www-form-urlencoded');
  }
  return { url: full, init };
}

function decodeText(bytes, type) {
  const m = /charset=([\w-]+)/i.exec(type || '');
  try { return new TextDecoder(m ? m[1] : 'utf-8', { fatal: false }).decode(bytes) } catch (e) { return new TextDecoder().decode(bytes) }
}

/** JSONPath 的极简子集：$.a.b、$.a[0]、$..x 不支持 */
function jsonGet(obj, path) {
  const p = String(path).trim().replace(/^@json:/, '');
  if (!/^\$?\.?[\w.[\]*]+$/.test(p)) return undefined;
  let cur = obj;
  for (const seg of p.replace(/^\$\.?/, '').split('.').filter(Boolean)) {
    const mm = /^(\w+)?((?:\[(?:\d+|\*)\])*)$/.exec(seg);
    if (!mm) return undefined;
    if (mm[1]) cur = cur == null ? undefined : cur[mm[1]];
    for (const ix of (mm[2].match(/\[(\d+|\*)\]/g) || [])) { const k = ix.slice(1, -1); if (k !== '*') cur = cur == null ? undefined : cur[+k] }
  }
  return cur;
}

/** 第二步：用简单规则从搜索结果里取第一本的地址。取不到 → 返回原因（需要 App） */
export function firstBookUrl(src, text, isJson, baseUrl) {
  const rs = src.ruleSearch || {};
  const list = String(rs.bookList || '').trim(), bu = String(rs.bookUrl || '').trim();
  if (!list || !bu) return { why: '没有 ruleSearch.bookList / bookUrl' };
  if (JS_RE.test(list + bu) || /##|&&|\|\||%%/.test(list + bu)) return { why: '规则里有 JS / 正则 / 组合写法' };
  let u = '';
  if (isJson) {
    let data; try { data = JSON.parse(text) } catch (e) { return { why: '结果不是 JSON' } }
    const arr = jsonGet(data, list);
    if (!Array.isArray(arr) || !arr.length) return { why: '按 bookList 没取到列表' };
    const v = jsonGet(arr[0], bu.startsWith('$') ? bu : '$.' + bu);
    if (typeof v !== 'string' && typeof v !== 'number') return { why: '按 bookUrl 没取到地址' };
    u = String(v);
  } else {
    const lm = /^(?:class\.|\.|id\.|#|tag\.)?([\w-]+)(?:\.\d+)?$/.exec(list.replace(/^@css:/, ''));
    const um = /^(?:(?:tag\.)?a(?:\.\d+)?@)?href$/.exec(bu.replace(/^@css:/, ''));
    if (!lm || !um) return { why: '不是简单的 CSS 规则' };
    const name = lm[1];
    const kind = /^(id\.|#)/.test(list) ? 'id' : /^tag\./.test(list) ? 'tag' : 'class';
    const re = kind === 'tag' ? new RegExp(`<${name}[\\s>]`, 'i') : new RegExp(`${kind}\\s*=\\s*["'][^"']*\\b${name}\\b`, 'i');
    const at = text.search(re);
    if (at < 0) return { why: '页面里没找到 bookList 对应的元素' };
    const hm = /href\s*=\s*["']([^"']+)["']/i.exec(text.slice(at, at + 5000));
    if (!hm) return { why: '列表里没找到链接' };
    u = hm[1].replace(/&amp;/g, '&');
  }
  try { return { url: new URL(u, baseUrl).toString() } } catch (e) { return { why: '地址拼不出来：' + u.slice(0, 80) } }
}

function stepInfo(name, res, extra = {}) {
  if (res.error) return { name, ok: false, error: res.error, url: res.url || '', ...extra };
  const type = res.r.headers.get('Content-Type') || '';
  const text = decodeText(res.bytes, type);
  const isJson = /json/i.test(type) || /^\s*[{[]/.test(text);
  let keys;
  if (isJson) { try { const j = JSON.parse(text); keys = Array.isArray(j) ? ['[' + j.length + ' 项]', ...Object.keys(j[0] || {}).slice(0, 30)] : Object.keys(j).slice(0, 40) } catch (e) { /* 截断或不是合法 JSON */ } }
  return { name, ok: res.r.status >= 200 && res.r.status < 300, status: res.r.status, ms: res.ms, size: res.bytes.length, truncated: res.truncated, type,
    url: res.url, hops: res.hops, head: text.slice(0, BT_HEAD), jsonKeys: keys, ...extra, _text: text, _json: isJson };
}

async function bookTest(c, req, env, url) {
  if (req.method !== 'POST') return json(405, { message: 'method not allowed' }, req, env, url);
  const denied = await requireAdmin(c, req, env, url);
  if (denied) return denied;
  const wait = rateLimited('bt:' + clientIp(req), BT_RATE, 60000);
  if (wait) return json(429, { message: `测试太频繁，${wait} 秒后再试`, code: 'rate' }, req, env, url, { 'Retry-After': String(wait) });
  const raw = await req.text();
  if (raw.length > 512 * 1024) return json(413, { message: '书源 JSON 太大（单次最多 512KB）' }, req, env, url);
  let body; try { body = JSON.parse(raw) } catch (e) { return json(400, { message: '请求不是 JSON' }, req, env, url) }
  // 读订阅地址（浏览器直接读被跨域拦下时）：只回文本，同样的 SSRF / 大小 / 超时限制
  if (typeof body.fetch === 'string') {
    const ac0 = new AbortController(); const tm0 = setTimeout(() => ac0.abort(), BT_TIMEOUT_MS);
    try {
      const res = await btFetch(body.fetch.trim(), { method: 'GET', headers: new Headers({ 'User-Agent': 'Mozilla/5.0 (Linux; Android 14) vp-book-test', Accept: 'application/json,*/*' }) }, url.hostname, ac0.signal);
      if (res.error) return json(200, { error: res.error }, req, env, url);
      if (res.r.status < 200 || res.r.status >= 300) return json(200, { error: 'HTTP ' + res.r.status, status: res.r.status }, req, env, url);
      return json(200, { status: res.r.status, type: res.r.headers.get('Content-Type') || '', size: res.bytes.length, truncated: res.truncated, text: decodeText(res.bytes, res.r.headers.get('Content-Type')) }, req, env, url);
    } catch (e) { return json(200, { error: ac0.signal.aborted ? `超时（${BT_TIMEOUT_MS / 1000} 秒）` : '请求失败：' + (e && e.message || e) }, req, env, url) }
    finally { clearTimeout(tm0) }
  }
  let src = body.source; if (Array.isArray(src)) src = src[0];
  if (!src || typeof src !== 'object') return json(400, { message: '缺少 source' }, req, env, url);
  const key = String(body.key || '我的').slice(0, 50);
  const out = { name: String(src.bookSourceName || ''), key, steps: [], needsApp: [] };
  const b = buildSearch(src, key);
  if (b.error) return json(200, { ...out, error: b.error }, req, env, url);
  if (b.needsApp) { out.needsApp.push(b.needsApp); out.note = '需要在 App 内「书源调试」测试'; return json(200, out, req, env, url) }
  const ac = new AbortController();
  const timer = setTimeout(() => ac.abort(), BT_TIMEOUT_MS);
  try {
    let s1;
    try { s1 = stepInfo('search', await btFetch(b.url, b.init, url.hostname, ac.signal), { method: b.init.method }) }
    catch (e) { s1 = { name: 'search', ok: false, url: b.url, error: ac.signal.aborted ? `超时（${BT_TIMEOUT_MS / 1000} 秒）` : '请求失败：' + (e && e.message || e) } }
    const { _text, _json, ...pub1 } = s1; out.steps.push(pub1);
    if (s1.ok && body.second !== false) {
      const f = firstBookUrl(src, _text, _json, s1.url);
      if (f.url) {
        let s2;
        try { s2 = stepInfo('detail', await btFetch(f.url, { method: 'GET', headers: new Headers({ 'User-Agent': b.init.headers.get('User-Agent') }) }, url.hostname, ac.signal), { method: 'GET', simple: true }) }
        catch (e) { s2 = { name: 'detail', ok: false, url: f.url, error: ac.signal.aborted ? `超时（${BT_TIMEOUT_MS / 1000} 秒）` : '请求失败：' + (e && e.message || e) } }
        const { _text: _a, _json: _b, ...pub2 } = s2; out.steps.push(pub2);
      } else { out.needsApp.push('第二步：' + f.why); out.note = '详情 / 目录 / 正文需要在 App 内「书源调试」测试' }
    }
  } finally { clearTimeout(timer) }
  return json(200, out, req, env, url);
}

/* ================= v1.6.1 报错日志（KV：LOGS） ================= */
const LOG_KEEP = 500;
const LOG_TTL = 7 * 24 * 3600;
const CHECK_TTL = 30 * 24 * 3600;
const LOG_MAX_BODY = 128 * 1024;
const LOG_RATE = 30;
const NO_KV = { message: '未配置日志存储：在 Cloudflare 给这个 Worker 绑定一个名为 LOGS 的 KV 命名空间（见 README「报错日志」）', code: 'no_kv' };
const cut = (v, n) => String(v == null ? '' : v).slice(0, n);
const num = v => (Number.isFinite(+v) ? +v : 0);

export function cleanLogPayload(p) {
  if (!p || typeof p !== 'object' || !Array.isArray(p.entries)) return null;
  const app = { ver: cut(p.app && p.app.ver, 40), code: num(p.app && p.app.code) };
  const device = { model: cut(p.device && p.device.model, 80), sdk: num(p.device && p.device.sdk), abi: cut(p.device && p.device.abi, 20) };
  const entries = p.entries.slice(0, 100).filter(e => e && typeof e === 'object').map(e => ({
    sig: cut(e.sig, 40).replace(/[^\w-]/g, ''), cat: cut(e.cat, 20).replace(/[^\w-]/g, ''), msg: cut(e.msg, 600), stack: cut(e.stack, 8000), step: cut(e.step, 600),
    count: Math.max(1, Math.min(1e6, Math.floor(num(e.count)) || 1)), first: num(e.first), last: num(e.last), ver: cut(e.ver || app.ver, 40), code: num(e.code || app.code),
  }));
  const checks = (Array.isArray(p.checks) ? p.checks : []).slice(0, 500).filter(x => x && typeof x === 'object' && /^[0-9a-f]{6,64}$/.test(String(x.h))).map(x => ({
    h: String(x.h), name: cut(x.name, 80), kind: x.kind === 'debug' ? 'debug' : 'check', status: cut(x.status, 20), ok: !!x.ok, step: cut(x.step, 60),
    ms: num(x.ms), error: cut(x.error, 300), time: num(x.time), ver: cut(x.ver, 40),
  }));
  return { app, device, entries, checks };
}

async function listAll(kv, prefix, limit = 1000) {
  const keys = []; let cursor;
  do {
    const r = await kv.list({ prefix, cursor, limit: Math.min(1000, limit - keys.length) });
    keys.push(...r.keys); cursor = r.list_complete ? undefined : r.cursor;
  } while (cursor && keys.length < limit);
  return keys;
}

/** 超过 LOG_KEEP 条（按 metadata.n 累计，新的在前）的旧批次删掉 */
async function trimLogs(kv) {
  const keys = await listAll(kv, 'e:', 2000);
  let n = 0; const del = [];
  for (const k of keys) { if (n >= LOG_KEEP) del.push(k.name); n += num(k.metadata && k.metadata.n) || 1 }
  await Promise.all(del.map(k => kv.delete(k)));
  return del.length;
}

async function logsPost(req, env, url, now = Date.now()) {
  if (!env.LOGS) return json(503, NO_KV, req, env, url);
  const wait = rateLimited('lg:' + clientIp(req), LOG_RATE, 60000, now);
  if (wait) return json(429, { message: '上传太频繁', code: 'rate' }, req, env, url, { 'Retry-After': String(wait) });
  const len = +(req.headers.get('Content-Length') || 0);
  if (len > LOG_MAX_BODY) return json(413, { message: '日志太大（单次最多 128KB）' }, req, env, url);
  const raw = await req.text();
  if (raw.length > LOG_MAX_BODY) return json(413, { message: '日志太大（单次最多 128KB）' }, req, env, url);
  let p; try { p = cleanLogPayload(JSON.parse(raw)) } catch (e) { p = null }
  if (!p) return json(400, { message: '格式不对' }, req, env, url);
  if (p.entries.length) {
    const key = 'e:' + String(1e13 - now).padStart(13, '0') + ':' + Math.random().toString(36).slice(2, 8);
    await env.LOGS.put(key, JSON.stringify({ t: now, app: p.app, device: p.device, entries: p.entries }), { expirationTtl: LOG_TTL, metadata: { n: p.entries.length } });
  }
  for (const x of p.checks) await env.LOGS.put('c:' + x.h, JSON.stringify({ ...x, recv: now, model: p.device.model }), { expirationTtl: CHECK_TTL });
  await trimLogs(env.LOGS);
  return json(200, { ok: true, entries: p.entries.length, checks: p.checks.length }, req, env, url);
}

async function logsAdmin(c, req, env, url) {
  const denied = await requireAdmin(c, req, env, url);
  if (denied) return denied;
  if (!env.LOGS) return json(503, NO_KV, req, env, url);
  if (req.method === 'DELETE') {
    const keys = [...await listAll(env.LOGS, 'e:', 5000), ...(url.searchParams.get('checks') === '0' ? [] : await listAll(env.LOGS, 'c:', 5000))];
    await Promise.all(keys.map(k => env.LOGS.delete(k.name)));
    return json(200, { ok: true, deleted: keys.length }, req, env, url);
  }
  if (req.method !== 'GET') return json(405, { message: 'method not allowed' }, req, env, url);
  const keys = await listAll(env.LOGS, 'e:', 1000);
  const entries = [];
  for (const k of keys) {
    if (entries.length >= LOG_KEEP) break;
    const b = await env.LOGS.get(k.name, 'json').catch(() => null);
    if (!b) continue;
    for (const e of b.entries || []) entries.push({ ...e, model: b.device && b.device.model, sdk: b.device && b.device.sdk, abi: b.device && b.device.abi, recv: b.t });
  }
  const ck = await listAll(env.LOGS, 'c:', 500);
  const checks = (await Promise.all(ck.map(k => env.LOGS.get(k.name, 'json').catch(() => null)))).filter(Boolean).sort((a, b) => b.time - a.time);
  return json(200, { entries: entries.slice(0, LOG_KEEP), checks, keep: LOG_KEEP, ttlDays: LOG_TTL / 86400 }, req, env, url);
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
  // v1.6.1 App 上传错误日志：不需要登录（App 没有令牌），靠限流 + 大小上限 + 字段校验；没绑 KV 回 503
  if (path === '/api/logs' && req.method === 'POST') return logsPost(req, env, url);
  if (path.startsWith('/api/')) {
    if (!(await authed(req, env))) {
      return new Response(JSON.stringify({ message: '需要先登录管理后台（' + url.origin + '/admin/login）', admin_login: true }), {
        status: 401, headers: apiCors(new Headers({ 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' }), req, env, url),
      });
    }
    if (path === '/api/book-test') return bookTest(c, req, env, url);
    if (path === '/api/logs') return logsAdmin(c, req, env, url);
    return api(c, req, path.slice(4), url.search, env, url);
  }

  if (!['GET', 'HEAD'].includes(req.method)) return text(405, 'method not allowed');

  if (path === '/' ) return text(200, `影视 App 加速节点：${c.owner}/${c.repo}\n/update.json  /config.json  /admin/  /releases/download/<tag>/<file>  /raw/<branch>/<path>  /api/…\n` + (env.LOGS ? '日志存储：已绑定 LOGS\n' : '日志存储：未绑定（可选）\n') + (hasPassword(env) ? '管理后台已开启管理密码\n' : ''));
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
