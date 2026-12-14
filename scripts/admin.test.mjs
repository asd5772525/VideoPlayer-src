// 后台页面纯函数测试（v1.4 / v1.4.1）：node scripts/admin.test.mjs   （Node 18+，不联网、不需要浏览器）
// 从 docs/admin/index.html 里取出函数源码单独执行：管理密码加解密、自动命名 / 识别、编译进度、APK 下载地址选择、二维码。
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createHash, webcrypto } from 'node:crypto';
import { fileURLToPath } from 'node:url';
import { dirname, join } from 'node:path';

if (!globalThis.crypto) globalThis.crypto = webcrypto;
const KNOWN_QR_SHA256 = '34f347b526969f565149d16b23284fcd274a82305b9e08ccfedf6502c69106fb';
const html = readFileSync(join(dirname(fileURLToPath(import.meta.url)), '..', 'docs', 'admin', 'index.html'), 'utf8');
const scripts = [...html.matchAll(/<script>([\s\S]*?)<\/script>/g)].map(m => m[1]);
assert.equal(scripts.length, 2, '两个 <script>：二维码库 + 后台');
assert.match(scripts[0], /Copyright \(c\) Project Nayuki\. \(MIT License\)/, '二维码库的 MIT 许可声明要保留');
assert.ok(!/<script[^>]+src=/.test(html), '不引用任何外部脚本');
const main = scripts[1];

/** 取出顶层 function / async function 的完整源码（大括号配对） */
function fn(name) {
  const m = new RegExp(`(?:async )?function ${name}\\(`).exec(main);
  if (!m) throw new Error('找不到函数 ' + name);
  let i = main.indexOf('{', m.index + m[0].length - 1), depth = 0;
  // 跳过参数列表里的默认值对象
  const paramsEnd = (() => { let d = 0; for (let j = m.index + m[0].length - 1; j < main.length; j++) { if (main[j] === '(') d++; else if (main[j] === ')' && --d === 0) return j } })();
  i = main.indexOf('{', paramsEnd);
  for (let j = i; j < main.length; j++) {
    if (main[j] === '{') depth++;
    else if (main[j] === '}' && --depth === 0) return main.slice(m.index, j + 1);
  }
  throw new Error('函数没结束 ' + name);
}
const line = re => { const m = re.exec(main); if (!m) throw new Error('找不到 ' + re); return m[0] };
const env = [
  'const hostOf = ' + /function hostOf\(u\) \{[^\n]*\}/.exec(main)[0].replace(/^function hostOf/, 'function'),
  /function cleanApi\(u\) \{[^\n]*\}/.exec(main)[0],
  /function isMirror\(u\) \{[^\n]*\}/.exec(main)[0],
  line(/const PBKDF2_ITER = \d+;/), line(/const b64e = [^\n]+/), line(/const b64d = [^\n]+/),
  ...['autoName', 'apiVariants', 'detectFromUrl', 'stampRevision', 'purgeUrl', 'deriveKey', 'encryptWithKey', 'encryptToken', 'decryptToken', 'speedRank', 'buildSummary', 'fmtDur', 'pickApkLink', 'qrSvg', 'validateAppName', 'normBookSubs', 'bookSubUrlOk', 'bookSubErrors'].map(fn),
  line(/const BS_TYPES = [^\n]+/),
].join('\n');
const qrcodegen = new Function(scripts[0] + '\nreturn qrcodegen;')();
const api = new Function('qrcodegen', env + '\nreturn { autoName, apiVariants, detectFromUrl, stampRevision, purgeUrl, encryptToken, decryptToken, encryptWithKey, PBKDF2_ITER, b64d, speedRank, buildSummary, fmtDur, pickApkLink, qrSvg, validateAppName, normBookSubs, bookSubUrlOk, bookSubErrors };')(qrcodegen);

let passed = 0;
async function t(name, f) { try { await f(); passed++; console.log('PASS', name) } catch (e) { console.log('FAIL', name, '\n ', e.stack || e.message); process.exitCode = 1 } }

await t('管理密码：AES-GCM + PBKDF2-SHA256 往返、随机盐 / IV、密码不对解不开', async () => {
  const token = 'github_pat_11AAAA_example_token_value';
  assert.ok(api.PBKDF2_ITER >= 200000, '迭代次数 ≥ 20 万');
  const a = await api.encryptToken(token, '我的管理密码1');
  const b = await api.encryptToken(token, '我的管理密码1');
  assert.equal(a.blob.alg, 'AES-GCM'); assert.equal(a.blob.kdf, 'PBKDF2-SHA256'); assert.equal(a.blob.iter, api.PBKDF2_ITER);
  assert.equal(api.b64d(a.blob.salt).length, 16); assert.equal(api.b64d(a.blob.iv).length, 12);
  assert.notEqual(a.blob.salt, b.blob.salt, '每次随机盐'); assert.notEqual(a.blob.iv, b.blob.iv, '每次随机 IV'); assert.notEqual(a.blob.ct, b.blob.ct);
  const stored = JSON.stringify(a.blob);
  assert.ok(!stored.includes(token) && !stored.includes('我的管理密码1') && !stored.includes('github_pat'), '保存的内容里没有明文令牌和密码');
  assert.equal((await api.decryptToken(JSON.parse(stored), '我的管理密码1')).token, token);
  await assert.rejects(api.decryptToken(a.blob, '我的管理密码2'), '密码不对要失败');
  // 解锁后用同一把密钥加密新令牌（换令牌不用再输密码），旧密码照样能解
  const r = await api.decryptToken(a.blob, '我的管理密码1');
  const c = await api.encryptWithKey(r.key, r.salt, r.iter, 'github_pat_NEW');
  assert.equal((await api.decryptToken(c, '我的管理密码1')).token, 'github_pat_NEW');
  // 篡改密文 → GCM 校验失败
  const bad = { ...a.blob, ct: a.blob.ct.slice(0, -4) + (a.blob.ct.slice(-4) === 'AAAA' ? 'BBBB' : 'AAAA') };
  await assert.rejects(api.decryptToken(bad, '我的管理密码1'));
  // 迭代次数被改小（低于 10 万）时按 10 万算，解不开 → 防降级
  await assert.rejects(api.decryptToken({ ...a.blob, iter: 1 }, '我的管理密码1'));
});

await t('添加源：从域名自动起名、JSON / XML 两个地址', () => {
  const n = api.autoName;
  assert.equal(n('https://api.demo-vod.example/api.php/provide/vod'), 'demo-vod');
  assert.equal(n('https://cj.sample-cms.example/api.php/provide/vod/at/xml'), 'sample-cms');
  assert.equal(n('http://www.example.com.cn:8080/x'), 'example');
  assert.equal(n('https://myzyapi.example/api.php/provide/vod'), 'myzyapi');
  assert.equal(n('http://127.0.0.1:8765/good/api.php/provide/vod'), '127.0.0.1');
  assert.equal(n('not a url'), '');
  assert.deepEqual(api.apiVariants('https://a.example/api.php/provide/vod/?ac=list&pg=2'), { json: 'https://a.example/api.php/provide/vod', xml: 'https://a.example/api.php/provide/vod/at/xml', preferXml: false });
  assert.deepEqual(api.apiVariants('https://a.example/api.php/provide/vod/at/xml/'), { json: 'https://a.example/api.php/provide/vod', xml: 'https://a.example/api.php/provide/vod/at/xml', preferXml: true });
  assert.deepEqual(api.apiVariants('https://a.example/api.php/provide/vod?key=1&ac=list'), { json: 'https://a.example/api.php/provide/vod?key=1', xml: 'https://a.example/api.php/provide/vod/at/xml?key=1', preferXml: false });
  // v1.4.1：不在浏览器里测，只按地址识别（不拦着添加）
  assert.deepEqual(api.detectFromUrl('https://cj.sample-cms.example/api.php/provide/vod/at/xml/?ac=list'), { api: 'https://cj.sample-cms.example/api.php/provide/vod/at/xml', type: 'xml', name: 'sample-cms' });
  assert.deepEqual(api.detectFromUrl('https://your-api.example/api.php/provide/vod/'), { api: 'https://your-api.example/api.php/provide/vod', type: 'json', name: 'your-api' });
  assert.ok(api.speedRank({ ok: true, latency: 300 }) < api.speedRank(undefined));
  assert.ok(api.speedRank(undefined) < api.speedRank({ ok: false }));
  assert.ok(!/probeOne|browserTest|浏览器测速|detectSource|modeSw|adv-only|vp_mode/.test(html), 'v1.4.1 已删除浏览器测速和普通 / 高级模式');
});

await t('v1.4.1 保存：revision +1、写 updatedAt；内容没变保留原值；旧配置从 configVersion 接着往上；purge 地址', () => {
  const now = '2026-11-28T12:00:00.000Z';
  const base = { configVersion: 5, sources: [{ name: 'a', api: 'https://your-api.example/api.php/provide/vod' }], parses: [] };
  const a = api.stampRevision(base, { ...base, sources: [] }, now);
  assert.equal(a.revision, 6, '旧配置没有 revision：从 configVersion 接着 +1（保证比旧 App 认的版本大）');
  assert.equal(a.updatedAt, now);
  const b = api.stampRevision({ ...base, revision: 9, updatedAt: 'x' }, { ...base, configVersion: 6, notice: { text: '新' } }, now);
  assert.equal(b.revision, 10);
  const same = api.stampRevision({ ...base, revision: 9, updatedAt: 'old' }, { ...base, configVersion: 7, revision: 1, updatedAt: 'whatever' }, now);
  assert.deepEqual([same.revision, same.updatedAt], [9, 'old'], '只有 configVersion / revision / updatedAt 不同 = 没改');
  const legacy = api.stampRevision(base, { ...base }, now);
  assert.ok(!('revision' in legacy) && !('updatedAt' in legacy), '没改时不给旧配置凭空加字段');
  assert.deepEqual([api.stampRevision(null, { sources: [] }, now).revision], [1]);
  assert.equal(api.purgeUrl('o', 'r', 'main', 'config.json'), 'https://purge.jsdelivr.net/gh/o/r@main/config.json');
});

await t('编译进度：排队 / 进行中（当前步骤、x/y）/ 成功 / 失败在哪一步', () => {
  const steps = (k, cur) => Array.from({ length: 8 }, (_, i) => ({ name: 'S' + i, status: i < k ? 'completed' : i === k ? cur : 'queued', conclusion: i < k ? 'success' : null }));
  assert.equal(api.buildSummary(null, []).phase, 'waiting');
  assert.equal(api.buildSummary({ status: 'queued' }, []).phase, 'queued');
  const r = api.buildSummary({ status: 'in_progress' }, [{ name: 'build', steps: steps(3, 'in_progress') }]);
  assert.deepEqual([r.phase, r.step, r.done, r.total, r.pct], ['running', 'S3', 3, 8, 38]);
  const ok = api.buildSummary({ status: 'completed', conclusion: 'success' }, [{ name: 'b', steps: steps(8) }]);
  assert.deepEqual([ok.phase, ok.pct], ['success', 100]);
  const f = steps(5, 'completed'); f[5].conclusion = 'failure';
  const bad = api.buildSummary({ status: 'completed', conclusion: 'failure' }, [{ name: 'b', steps: f }]);
  assert.deepEqual([bad.phase, bad.failed], ['failure', 'S5']);
  assert.equal(api.fmtDur(65), '1 分 05 秒'); assert.equal(api.fmtDur(9.7), '9 秒');
});

await t('APK 下载地址：自有域名 → jsDelivr（< 20MB）→ GitHub', () => {
  const rel = (uniSize, armSize) => ({ tag_name: 'v1.4.0-r57', assets: [
    { name: 'VideoPlayer-v1.4.0-r57-arm64-v8a.apk', size: armSize, browser_download_url: 'https://github.com/o/r/releases/download/v1.4.0-r57/VideoPlayer-v1.4.0-r57-arm64-v8a.apk' },
    { name: 'VideoPlayer-v1.4.0-r57-universal.apk', size: uniSize, browser_download_url: 'https://github.com/o/r/releases/download/v1.4.0-r57/VideoPlayer-v1.4.0-r57-universal.apk' },
    { name: 'update.json', size: 300, browser_download_url: 'x' }] });
  assert.deepEqual(api.pickApkLink(rel(21e6, 9e6), 'https://gh.example.com/', 'o', 'r'),
    { kind: 'domain', name: 'VideoPlayer-v1.4.0-r57-universal.apk', size: 21e6, url: 'https://gh.example.com/releases/download/v1.4.0-r57/VideoPlayer-v1.4.0-r57-universal.apk' });
  assert.equal(api.pickApkLink(rel(21e6, 9e6), '', 'o', 'r').url, 'https://fastly.jsdelivr.net/gh/o/r@dist/VideoPlayer-v1.4.0-r57-arm64-v8a.apk');
  assert.equal(api.pickApkLink(rel(5e6, 4e6), 'not-a-mirror', 'o', 'r').url, 'https://fastly.jsdelivr.net/gh/o/r@dist/VideoPlayer-v1.4.0-r57-universal.apk');
  const gh = api.pickApkLink(rel(21e6, 21e6), '', 'o', 'r');
  assert.equal(gh.kind, 'github'); assert.match(gh.url, /^https:\/\/github\.com\/.*universal\.apk$/);
  assert.equal(api.pickApkLink({ assets: [] }, '', 'o', 'r'), null);
});

await t('二维码：纯 JS 生成，结构正确，和已知向量一致', () => {
  const url = 'https://gh.example.com/releases/download/v1.4.0-r57/VideoPlayer-v1.4.0-r57-universal.apk';
  const q = qrcodegen.QrCode.encodeText(url, qrcodegen.QrCode.Ecc.MEDIUM);
  assert.equal(q.size, q.version * 4 + 17);
  // 三个定位图形（7×7，外圈黑、中间 3×3 黑）
  for (const [ox, oy] of [[0, 0], [q.size - 7, 0], [0, q.size - 7]]) {
    for (let i = 0; i < 7; i++) {
      assert.ok(q.getModule(ox + i, oy) && q.getModule(ox + i, oy + 6) && q.getModule(ox, oy + i) && q.getModule(ox + 6, oy + i));
    }
    for (let i = 2; i <= 4; i++) for (let j = 2; j <= 4; j++) assert.ok(q.getModule(ox + i, oy + j));
  }
  let bits = '';
  for (let y = 0; y < q.size; y++) for (let x = 0; x < q.size; x++) bits += q.getModule(x, y) ? '1' : '0';
  // 已知向量：这个矩阵在沙箱里用 jsQR 解码验证过能读出原文（sim/admin_sim.py 浏览器里也会再解一次）
  assert.equal(q.version, 6);
  assert.equal(createHash('sha256').update(bits).digest('hex'), KNOWN_QR_SHA256);
  const svg = api.qrSvg(url);
  assert.match(svg, /^<svg[^>]+viewBox="0 0 45 45"/);
  assert.equal((svg.match(/h1v1h-1z/g) || []).length, [...bits].filter(b => b === '1').length);
});

await t('应用外观：名称规则与 App / CI 一致（1–20 个字、禁止换行和特殊字符）', () => {
  const v = api.validateAppName;
  for (const good of ['GH影视', 'a'.repeat(20), '影'.repeat(20), 'Movie Box 2', '  空白  ', '🎬'.repeat(20)]) assert.equal(v(good), null, good);
  for (const bad of ['', '   ', 'a'.repeat(21), '影'.repeat(21), '🎬'.repeat(21), 'a\nb', 'a\tb', 'a\u2028b', '<b>', 'a"b', 'a\\b', 'a`b', 'a$b', 'a&b', "a'b", '@x', '?x'])
    assert.notEqual(v(bad), null, JSON.stringify(bad));
  assert.match(v('a'.repeat(21)), /20/);
  assert.notEqual(v(12), null, '非字符串');
  // 后台页面里的默认图标字标与 App 的 vector（drawable/ic_launcher_fg.xml）同一组路径
  const vec = readFileSync(join(dirname(fileURLToPath(import.meta.url)), '..', 'app', 'src', 'main', 'res', 'drawable', 'ic_launcher_fg.xml'), 'utf8');
  const pd = /android:pathData="([^"]+)"/.exec(vec)[1];
  assert.ok(main.includes(`d="${pd}"`), '后台预览用的默认图标路径与 App 一致');
  assert.ok(html.includes('id="brandBox"') && html.includes('恢复默认图标') && html.includes('编译发布'), '应用外观折叠区');
});

await t('v1.6 书源订阅：规范化、地址校验、重复检查；后台没有任何预填地址', () => {
  const n = api.normBookSubs([{ name: ' A ', url: ' https://your-api.example/sources.json ', type: 'novel' }, { url: 'https://your-api.example/c.json', enabled: false, type: 'x' }, null, 'bad']);
  assert.deepEqual(n, [{ name: ' A ', url: 'https://your-api.example/sources.json', enabled: true, type: 'novel' }, { name: '', url: 'https://your-api.example/c.json', enabled: false, type: 'mixed' }]);
  assert.deepEqual(api.normBookSubs(undefined), []);
  for (const ok of ['https://your-api.example/sources.json', 'http://your-api.example/a?b=1', 'http://127.0.0.1:8080/s.json']) assert.ok(api.bookSubUrlOk(ok), ok);
  for (const bad of ['', 'your-api.example/s.json', 'ftp://your-api.example/s.json', 'https://', 'https:// x.com', 'javascript:alert(1)']) assert.ok(!api.bookSubUrlOk(bad), bad);
  assert.deepEqual(api.bookSubErrors(n), []);
  const e = api.bookSubErrors([{ url: 'https://your-api.example/a.json' }, { url: 'https://your-api.example/a.json' }, { url: 'nope' }]);
  assert.equal(e.length, 2); assert.match(e[0], /重复/); assert.match(e[1], /第 3 个/);
  assert.ok(html.includes('填返回书源 JSON 的地址（不是网页）'), '提示文字');
  assert.ok(html.includes('placeholder="https://your-api.example/sources.json"'), '占位符只用示例域名');
  assert.ok(/id="bookSubsBox"/.test(html) && /id="bsList"/.test(html), '书源订阅折叠区');
  // 后台里不出现任何真实书源站点：订阅地址只能是用户填的
  const urls = [...html.matchAll(/https?:\/\/[a-z0-9.-]+/gi)].map(m => m[0].toLowerCase()).filter(u => !/(your-api\.example|example\.com|gh\.example\.com|github\.com|githubusercontent|jsdelivr|api\.github|127\.0\.0\.1|localhost|www\.w3\.org|nayuki)/.test(u));
  assert.deepEqual([...new Set(urls)].filter(u => /book|novel|comic|txt|read|shu/.test(u)), [], '没有书源站点地址');
});

console.log(`\n${passed}/8 admin checks passed`);
