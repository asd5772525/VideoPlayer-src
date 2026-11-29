# 影视 · 通用视频播放器（Android）

> 一个干净、快速、不内置任何内容的安卓视频播放器。源由你自己配置，编译和更新全交给 GitHub，不需要服务器。

![App 界面预览](docs/images/app-preview.png)

---

## 写在前面

我做这个项目，是因为市面上的「影视壳」大多有三个毛病：起播慢、广告多、配置一改就得重新折腾服务器。

所以我给它定了几条原则：

- **只做播放器，不碰内容。** App 里没有任何内置片源。它兼容苹果CMS v10 采集接口，接什么源由你决定。
- **快是第一位的。** 点封面直接开播（v1.4 起没有详情页了），再次观看会自动跳回上次的位置。
- **不要服务器。** 配置、编译、发布、在线更新全部用 GitHub 完成：Actions 负责编译，Pages 做后台，Release 托管安装包。
- **小白也能维护。** 加源、改解析、发公告都在网页上点几下，不需要手改 JSON，也不需要会写代码。

> ⚠️ 本项目只是一个播放器外壳，不提供、不存储、不推荐任何影视资源。请只添加你有权使用的接口，并遵守所在地的法律法规。因使用者自行添加的内容产生的任何问题，与本项目无关。

---

## 它能做什么

**看得快**
- 三个播放内核可选：**ExoPlayer**（Media3，默认）、**IJK**（ijkplayer + FFmpeg，格式最全）、**系统播放器**（最省内存）。「自动」模式先用 ExoPlayer，遇到它解不了的格式自动换 IJK，进度不丢
- 加载策略预设：**极速起播**（缓冲半秒就开播）/ **均衡**（默认）/ **流畅优先**（大缓冲，少卡顿）/ **自定义**
- 设置里能看到每个内核在你手机上的**实测起播耗时**（点播放到出画面），方便对比哪个更快
- 直链（m3u8 / mp4 / flv）直接播放，不绕路；不是直链时，用这个源自己的解析接口，再用通用解析兜底，最后用 WebView 嗅探
- **解析竞速**：前两个解析接口同时请求，谁先返回能用的地址就用谁
- 启动时和点封面时提前和源、解析接口建立连接（DNS + TLS 握手），起播时少等一次握手
- 按下封面的同时就开始解析地址、准备播放器；片尾前 2 分钟预缓冲下一集的前 30 秒
- 接口和图片都做了多级缓存：先显示缓存内容，后台再刷新

**看得顺**
- 播放记忆：每 5 秒，以及暂停、切集、退到后台时都会保存进度，精确到每一集
- 0.5–3 倍速、跳过片头片尾（每部剧单独记）、自动下一集
- 长按屏幕右半边按设定倍速快进（默认 3 倍），长按左半边连续快退，屏幕上会显示「快进 3x ▶▶」/「◀◀ 快退 3x」，手机会轻震一下；松手恢复
- 双击左边退 10 秒、双击右边进 10 秒，双击中间暂停
- 手势：左边滑动调亮度，右边调音量，横滑拖动进度；还有锁屏、横屏全屏、画中画
- 横屏时右侧抽屉选集 / 换线路 / 换源，不用退出全屏；片尾「5 秒后播放下一集」可以取消
- 片头片尾按「源 + 影片」记住，没单独设置的用全局默认；睡眠定时（播完本集 / 15 / 30 / 60 分钟）；可选网速 / 缓冲浮层
- 后台播放（只放声音，可选）：切到后台继续播并显示媒体通知
- 自动换线：播放出错或卡住超过 8 秒，自动换下一个解析、再换下一条线路，集数和进度都保留，换了会弹个提示
- 去除插播广告：很多 m3u8 会在正片中间夹几段十几秒的广告，App 会识别出来跳过去，在线播放和下载都生效（可以在设置里关掉；ExoPlayer 和 IJK 内核支持，系统播放器内核不支持）

**点了就播（v1.4）**
- **没有详情页了**：首页、分类、搜索、收藏、历史、继续观看，点封面直接进播放器开始播——有观看记录就接着上次的集数和进度，没有就从第 1 集、用最快的线路播
- 原来详情页上的东西都搬到了播放器下面：片名、年份 / 类型 / 评分、可展开的简介、收藏、下载（本集 / 全季 / 只下未看的）、换源、线路（带测速 ms，可重新测速）、选集（标出看过 ✓ 和已下载 ↓）
- **按下封面那一刻就开始干活**：列表里本来就带了播放地址，所以起播集、线路和地址解析马上开始，完整详情同时在后台加载，不再是先等详情再解析；画面区域先显示封面
- **默认用最快的源**：没在首页固定源时，每次启动按测速结果自动用最快的那个（首页源名前显示 ⚡；下拉里选「⚡ 自动」可以改回来）；每部片记住它最快的线路，下次直接用
- **首页秒开**：上一次的首页 / 分类第一页存在本机，打开先画出来，后台再刷新（顶部一条细进度条）
- **长按封面**：收藏 / 下载 / 换源，在历史里还有「从历史移除」
- 封面按实际显示尺寸解码，省内存、滑得更顺

**找得到、换得快（v1.3）**
- **聚合搜索**：所有启用的源同时搜（最多 6 个并发，每个源 10 秒超时），先返回的先显示；同名同年的片合并成一条，标出每个源的速度和集数，可以按源筛选
- **一键换源**：播放器里点「换源」（或长按封面），列出其它源里的同一部片（按速度排序）；集数一样时保留当前集和进度。彻底播不了时会自动推荐最快的其它源
- **人话错误**：网络超时 / 无法连接 / 源返回异常 / 地址无法播放 / 解析失败，每个都带「重试」「换个源」，原始信息在「详情」里（也写进日志）
- 首页、分类加载时显示骨架屏，播放器出画面前显示封面；没有封面的统一显示占位图
- 第一次打开、还没有源时，有 3 步引导（什么是源 → 添加 → 测速）

**源自己管**
- 适配苹果CMS v10 的 JSON 和 XML 接口，支持多源切换
- 多条线路并发测速，自动选最快的线路
- 源连续 3 次测速失败会自动下架，随时可以恢复

**离线也能看**
- 多线程下载：默认「自动」——从 8 个线程开始，按实际速度、出错率和服务器限流（HTTP 429 / 503）在 4–16 之间自动调整；也可以手动固定 1–16。M3U8 分片并发下载（支持 AES-128 加密），MP4 分块下载并支持断点续传
- 某个分片在这条线路上下载失败时，会去同一集的其它线路找**同一份切片**（分片数、每片时长、加密 key 都一样才算）补下，不会整集失败（v1.4）
- 下载完可以合并成一个 MP4（实验，默认关，见「已知不足」）
- 在后台下载，App 重启后自动继续；可以设置只在 Wi-Fi 下载

**其他**
- 收藏（有更新时显示角标）、观看历史、继续观看（进度条 +「第 N 集 · 剩 X 分钟」）；历史和收藏都有「编辑」多选删除
- 选集格子标出看过（进度 > 90%）和已下载的集；下载页显示剩余空间；下载完成的通知点一下直接离线播放
- 搜索历史，分类筛选（源返回了年份 / 地区时，还有年份 / 地区筛选）
- 设置分成 播放 / 源与解析 / 下载 / 网络 / 通用 / 关于 六组
- 深色、浅色或跟随系统；可选应用锁
- 在线更新：启动后在后台检查，不影响打开速度；自动挑适合你手机 CPU 的安装包，下载后先校验 MD5 再安装；大陆网络会依次尝试自有加速域名、jsDelivr、GitHub（见「大陆网络使用说明」）
- 出了问题可以在「我的 → 导出日志」把崩溃记录和播放错误日志分享出来（只存在本机，最多留最近 10 次崩溃）

---

## 安装

### 我只想用 App

到本仓库的 [**Releases**](../../releases/latest) 页面下载最新的安装包，在手机上安装即可。系统提示「允许安装未知来源应用」时，选择允许。

每个版本会有好几个 APK，区别只是适配的 CPU 不同：

| 文件名结尾 | 适合 | 大小（v1.2） |
|---|---|---|
| `-arm64-v8a.apk` | 近几年的绝大多数安卓手机（2017 年以后的基本都是）**推荐** | 约 8.4 MB |
| `-armeabi-v7a.apk` | 很老的 32 位手机、部分电视盒子 | 约 8.1 MB |
| `-x86_64.apk` | 电脑上的安卓模拟器 | 约 9.1 MB |
| `-universal.apk` | 所有手机都能装（不确定就下这个） | 约 19.5 MB |

> v1.2 加了 IJK 内核（自带 FFmpeg），每个 CPU 架构多了约 5~6 MB 的 native 库，所以现在分包比通用包小很多。**大多数手机下 arm64-v8a 就行**；装不上再换 universal。在线更新时 App 会自动挑适合自己 CPU 的那个包。

装好以后，App 有新版本会自动提醒，也可以在「我的 → 检查更新」里手动检查。

> 第一次打开如果首页是空的，说明发布者还没有配置播放源。你也可以在「我的 → 播放与接口设置」里添加自己的源。

### 我想自己部署一份

整个过程大约 15 分钟，全程在浏览器里完成，不需要安装 Android Studio。

#### 第 1 步：把项目放到你的 GitHub

1. 在 GitHub 新建一个仓库（比如叫 `VideoPlayer`），**选择 Public（公开）**。私有仓库下，用户手机拿不到更新信息和安装包。
2. 进入仓库，点 `Add file → Upload files`，把解压后的所有文件拖进去，然后点 `Commit changes`。
   - 别漏了 `.github` 文件夹。在 macOS 的访达里，按 `Cmd + Shift + .` 可以显示隐藏文件。
3. 打开仓库的 **Actions** 页面。如果提示要启用工作流，点启用。

#### 第 2 步：配置签名（只做一次，很重要）

App 要能覆盖升级，每个版本的签名必须一致。

仓库 → **Settings → Secrets and variables → Actions → New repository secret**，添加以下 4 项：

| 名称 | 填什么 |
|---|---|
| `KEYSTORE_BASE64` | 签名文件 `release.jks` 转成的 Base64 文本（一整段，原样粘贴） |
| `KEYSTORE_PASSWORD` | 签名文件密码 |
| `KEY_ALIAS` | 别名，例如 `vplayer` |
| `KEY_PASSWORD` | 密钥密码（没有单独设置的话，和签名文件密码相同） |

<details>
<summary>还没有签名文件？点这里看怎么生成</summary>

需要电脑上装有 JDK：

```bash
keytool -genkeypair -v -keystore release.jks -alias vplayer -keyalg RSA -keysize 2048 -validity 36500

# 转成 Base64
base64 -i release.jks | tr -d '\n' > release.jks.b64                                   # macOS / Linux
[Convert]::ToBase64String([IO.File]::ReadAllBytes("release.jks")) > release.jks.b64    # Windows PowerShell
```

把 `release.jks.b64` 的全部内容填到 `KEYSTORE_BASE64`。
</details>

> 🔐 请把 `release.jks` 和密码保存在安全的地方，**不要上传到仓库**。签名文件一旦丢失，已安装的用户就只能卸载后重装。
> 如果没有配置签名，CI 仍然能编译，但每次用的都是临时签名，App 无法覆盖升级。

#### 第 3 步：打开网页后台

1. 仓库 → **Settings → Pages**：Source 选 `Deploy from a branch`，Branch 选 `main`，文件夹选 `/docs`，然后点 Save。
2. 等大约 1 分钟，打开 `https://<你的用户名>.github.io/<仓库名>/admin/`
3. 后台需要一个令牌才能修改仓库。到 [这里](https://github.com/settings/personal-access-tokens/new) 创建一个 **Fine-grained token**：
   - Repository access：选 **Only select repositories**，只勾选这个仓库
   - Permissions：**Contents** 设为 `Read and write`，**Actions** 设为 `Read and write`
4. 第一次打开后台时会弹出向导。填入仓库地址（直接粘贴仓库链接就行）和令牌，就完成了。

> 令牌只保存在你当前这个浏览器里，不会发到任何其他地方。

#### 第 4 步：添加源，一键发布

![后台：播放源管理](docs/images/admin-sources.png)

- **加源**：点「＋ 添加播放源」，填名称和地址，点「测试」看能不能连上。地址很多？用「📋 批量添加」，一行一个。
- **解析接口（可选，跟着播放源走）**：大多数源是 m3u8 / mp4 直链，**不用填**。某个源的播放地址是网页时，在添加这个源的弹窗里展开「这个源需要解析接口吗？」，或者在源卡片上点「编辑」，在「解析接口（可选）」里直接填解析地址就行（名称可留空，类型选 JSON 或网页嗅探）。可以填多个，按顺序尝试；「高级」里能填 Referer、User-Agent、超时、返回字段（比如 `data.playurl`），还能限定「只用于这些线路」（线路名和片源里的 `vod_play_from` 一样，比如 `m3u8`）。填好的解析会以小标签显示在源卡片上，只给这个源用；删掉源时它的解析也一起删掉。
- **通用解析（可不填）**：「通用解析」标签页里的是所有源共用的兜底：某个源自己的解析都失败了、或者没填时，按测速顺序依次尝试。需要的话，可以在源的「编辑 → 优先使用哪些通用解析」里调整顺序。
- **播放内核**：「播放器设置」里选默认内核（推荐「自动」）和加载策略；个别源的视频 ExoPlayer 经常播不了时，可以在这个源的「编辑 → 首选播放内核」里指定 IJK。
- **播放器默认设置、公告**：分别在对应的标签页里填写。
- **去广告**：同样在「编辑」里。「去除插播广告」默认是开的，App 会自动识别；如果你知道这个源的广告分片地址长什么样（比如都带 `/ad/` 或 `adslot`），把关键词一行一个填进去，识别会更准。某个源被误删了内容，就把开关关掉，这个源就完全不过滤。
- **测速**：点「⚡ 一键测速」，GitHub 会替你测一遍所有源和解析，按速度排好序、把连续失败 3 次的移走，**结果只保存到仓库，不会编译**。测完页面上会提示「测速结果已保存，点「编译发布」后 App 才会更新」。
- **发布**：点「预览修改」，会用大白话列出这次改了什么（包括每个源的解析接口、内核、去广告怎么设的）。确认后点「**编译发布**」，大约 5–10 分钟后新版 APK 出现在 Releases，用户手机会收到更新提醒。「仅保存」只把配置存进仓库，不编译、不推送更新。

![后台：修改预览](docs/images/admin-diff.png)

到这里就部署完了。🎉

---

## 用自己的域名加速（推荐）

如果你有自己的域名，花 10 分钟部署一个 Cloudflare Worker，App 更新、安装包下载、网页后台在大陆都会稳定很多。**它是第一选择**；没有域名也能用，会自动退到下面「大陆网络使用说明」里的免域名镜像。

Worker 的代码在 `cloudflare/worker.js`，只转发白名单里的地址，而且只限你自己的仓库，**不是开放代理**：

| 访问 | 转发到 |
|---|---|
| `https://你的域名/update.json` | 仓库 main 分支的 `update.json` |
| `https://你的域名/releases/download/<版本>/<文件>` | 你仓库的 GitHub Release 文件（Worker 在服务器端跟随跳转到 `objects.githubusercontent.com`，手机只连你的域名） |
| `https://你的域名/admin/` | 网页后台（以 `text/html` 返回，能直接打开） |
| `https://你的域名/api/…` | `api.github.com`，只允许 `/repos/你/仓库/…`、`/user`、`/rate_limit`；令牌（Authorization）原样透传、不保存，带 CORS 头给后台用 |
| `https://你的域名/raw/<分支>/<路径>` | 你仓库的 raw 文件 |

其它地址一律 404。

### 第 1 步：让域名由 Cloudflare 管理

- **域名的 DNS 已经在 Cloudflare：** 直接跳到第 2 步。
- **还没有：** 注册 Cloudflare（免费）→「添加站点」输入你的域名 → 选 Free 计划 → Cloudflare 会给你两个 nameserver（形如 `xxx.ns.cloudflare.com`）→ 到你买域名的地方（阿里云 / 腾讯云 / Namecheap 等）的「DNS 服务器 / Nameservers」里换成这两个 → 等 Cloudflare 显示「有效」（几分钟到 24 小时）。原来的解析记录 Cloudflare 一般会自动导入，换之前核对一下，别把网站或邮箱弄断。

### 第 2 步：部署 Worker（只用网页控制台，不用装任何软件）

先选一个**子域名**，例如 `gh.example.com`。**不要用 Cloudflare 默认的 `*.workers.dev`：它在大陆基本打不开。**

1. 登录 Cloudflare 控制台 → 左侧「Workers 和 Pages」→「创建」→「创建 Worker」→ 名字随便填（如 `vp-gh`）→「部署」（先部署默认的 Hello World）。
2. 部署好后点「编辑代码」→ 把编辑器里的内容**全部删掉** → 打开本仓库的 `cloudflare/worker.js`，**全选复制**粘贴进去 → 右上角「部署」。
3. 回到这个 Worker →「设置」→「变量和机密」→「添加」，类型选 **文本**（不是机密）：
   - `OWNER` = 你的 GitHub 用户名
   - `REPO` = 仓库名（例如 `VideoPlayer-src`）
   - `BRANCH` = `main`（可选，不填就是 main）

   保存并部署。
4. 「设置」→「域和路由」→「添加」→「自定义域」→ 填 `gh.example.com` → 添加。Cloudflare 会自动建 DNS 记录并申请证书（一般几分钟）。
5. 浏览器打开 `https://gh.example.com/update.json`，能看到内容就成功了；`https://gh.example.com/` 会显示「影视 App 加速节点：你的用户名/仓库」。

> **已经部署过 Worker 的：v1.4 又改了 `worker.js`（加了可选的管理密码），要按第 2 步重新粘贴一次再部署。**变量和自定义域不用动；不设管理密码的话，行为和以前完全一样。
>
> v1.3.1 那次的改动：
> 改了什么：所有响应（包括 `/admin/`、跳转、404 和错误）都带 CORS 头——旧版 `/admin/` 没带，后台「测试加速域名」会显示「浏览器拦截（CORS）或网络失败」；另外 `/api/` 的写操作（PUT / POST / PATCH / DELETE）不带令牌会直接拒绝。

会用命令行的也可以用 wrangler：编辑 `cloudflare/wrangler.toml` 里的域名、`OWNER`、`REPO`，然后在 `cloudflare/` 目录下 `npx wrangler login && npx wrangler deploy`。

**「测试加速域名」的结果怎么看：**

| 显示 | 意思 |
|---|---|
| ✅ update.json / 网页后台 / API | 都正常 |
| ❌ 浏览器拦截（CORS）或网络失败 | 多半是 Worker 还是旧版代码，重新粘贴 `worker.js`；或者域名还没生效 |
| ❌ HTTP 404 | Worker 没有这个路由（旧版代码）或 `OWNER` / `REPO` 填错 |
| ⚠️ API 剩余 0/60 | 没连接令牌时，GitHub 对 Cloudflare 出口 IP 的匿名额度（每小时 60 次）是**很多人共享**的，经常是 0。**连接令牌后为 5000 次/小时**，后台的所有操作本来就带令牌，不受影响 |

### 第 3 步：告诉 App 和后台

- 网页后台 →「版本与发布」→「大陆网络加速」里填 `https://gh.example.com`，点「测试加速域名」（会分别检查 update.json、后台页面、API 转发），然后「保存并编译发布」。它会写进 `config.json` 的 `mirror` 字段并打包进新版本：App 下载 update.json 和安装包时**最先**走这个域名，然后才是 jsDelivr、GitHub。**每条路线下载的安装包都必须通过 MD5 校验**才会安装。
- 已经装了旧版本的用户，也可以在 App「设置 → 网络 → 自有加速域名」手动填。
- 后台本身：直接打开 `https://gh.example.com/admin/`（会自动填好仓库，并把「API 地址」设成 `https://gh.example.com/api`）；或者在「⚙ 连接」里把 API 地址改成 `https://gh.example.com/api`。

说明：
- 免费版 Worker 每天 **10 万次请求**，个人用足够（App 每天最多检查一次更新；后台一次操作几到十几个请求）。超过后当天会报错，App 会自动退到 jsDelivr / GitHub。
- 安装包由 Worker 从 GitHub 拉取再转给手机，流量走 Cloudflare。Cloudflare 在大陆没有节点，速度取决于你的运营商到 Cloudflare 的线路，**通常比直连 GitHub 稳，但不保证一定快**。
- Worker 不保存任何东西。唯一可选的密钥是下面的管理密码。

### 给后台加一道门（管理密码，v1.4，可选）

后台有两层密码，可以只开一层，也可以都开：

**第一层：加速域名的管理密码（Worker 层，管“谁能打开后台”）**

开了以后，`https://你的域名/admin/` 和 `https://你的域名/api/…` 要先输密码才能用，别人知道你的域名也进不来。

1. Cloudflare 控制台 → 你的 Worker →「设置」→「变量和机密」→「添加」，**类型选「机密」（Secret）**，名称 `ADMIN_PASSWORD`，值填一个够长的密码（建议 12 位以上）→ 保存并部署。会用命令行的也可以在 `cloudflare/` 目录下 `npx wrangler secret put ADMIN_PASSWORD`。
   **不要**写进 `wrangler.toml` 的 `[vars]`，那里是明文。
2. 打开 `https://你的域名/admin/`，会先跳到一个登录页，输密码后 **7 天内**这个浏览器免输。

它是怎么保护的（不用记，放心就行）：
- 登录成功后发的是一个 Cookie，里面只有“过期时间 + 签名”，没有密码；签名的密钥由 `ADMIN_PASSWORD` 算出来，**改密码后所有人都要重新登录**。Cookie 设置了 HttpOnly（网页脚本读不到）、Secure（只走 https）、SameSite=Strict（别的网站带不过来）。
- 比较密码用的是常数时间算法；同一个 IP 连续输错 5 次锁 10 分钟，每次输错还会故意多等 0.6 秒，猜不动。（这个计数存在 Worker 的内存里，Cloudflare 换机器时会清零，所以是“尽力而为”，主要靠密码本身够长。）
- 开了以后 `/api` 只接受**同一个域名**带 Cookie 的请求，别的网站即使骗你点开也拿不到数据。
- `/update.json`、`/releases/download/…`、`/raw/…` **永远公开**，App 检查更新、下载安装包不受影响。
- 退出登录：打开 `https://你的域名/admin/logout`。

**第二层：网页后台的管理密码（浏览器层，管“这台电脑上的令牌”）**

后台要用 GitHub 令牌才能改仓库，令牌存在你浏览器里。在后台「⚙ 连接 → 🔒 管理密码」里设一个密码后：
- 令牌会**加密**后再保存（AES-GCM 加密，密钥由你的密码经过 25 万次 PBKDF2-SHA256 计算得到，每次随机加盐）。以前明文存着的令牌，设密码时会自动换成加密的。
- 以后每次打开后台先输密码解锁。**密码本身不保存在任何地方。**
- 可以随时「修改密码」「移除密码」（都要先输当前密码）。
- **忘记密码？** 解锁框里点「忘记密码」，会清掉这个浏览器里保存的令牌，重新填一次令牌就行（可以到 GitHub 重新生成一个，旧的顺手删掉）。仓库和配置都不受影响。

**github.io 上那份后台呢？** `https://你的用户名.github.io/仓库名/admin/` 那份是公开网页，谁都能打开，这个没法关（GitHub Pages 不支持密码）。但它**没有令牌什么都做不了**：令牌只存在你自己的浏览器里，别人打开看到的只是一个空的「连接仓库」页面。所以真正要保护的是你的令牌：给它设过期时间、只授权这一个仓库，再加上上面的浏览器层密码。开了 Worker 层密码后，github.io 那份后台要用的话，「API 地址」请填 `https://api.github.com`（它不能经过你加了密码的域名）。

## 大陆网络使用说明

这一节讲没有自有域名、只用 GitHub 时怎么尽量用得顺。先说清楚**哪些地方需要 GitHub**：

| 环节 | 需要 GitHub 吗 | 大陆网络的办法 |
|---|---|---|
| 看片（源 / 解析 / 播放） | **不需要**。请求直接发往你配置的源和解析接口，不经过 GitHub，也不依赖任何 Google 服务 | 源本身必须能从你的网络直连；连不上只能换源 |
| App 启动 | 不需要。更新检查在后台进行，连不上会自动跳过，不会卡住或闪退 | — |
| 检查更新（update.json） | 需要能连到下面任意一个 | 自有加速域名 → jsDelivr（fastly / cdn / gcore）→ raw.githubusercontent → GitHub Pages → Release；每个地址连接超时 4 秒，**记住上次成功的地址**下次先试 |
| 下载安装包 | 同上 | 自有加速域名 → jsDelivr（`dist` 分支）→ GitHub Release → 可选「GitHub 加速前缀」；失败自动换下一条，**每条都校验 MD5** |
| 网页后台 | 需要连 `api.github.com` | 离线后台 + 设置 API 地址（见下） |
| 编译发布 | 在 GitHub 服务器上进行，与你的网络无关 | — |

### 安装包镜像（`dist` 分支 + jsDelivr）

每次发布时，Actions 会把**小于 20MB** 的分包（arm64-v8a / armeabi-v7a / x86_64）和一份离线后台推到孤儿分支 `dist`，只保留最新一版、强制推送（提交带 `[skip ci]`），仓库不会越来越大。jsDelivr 单文件上限 20MB，所以 universal 通用包（约 20MB 以上）不放进去，只走 Release / 自有域名。文件名带版本号，CDN 不会给旧文件；发布后会顺手请求 `purge.jsdelivr.net` 刷新缓存（失败不影响发布）。

**v1.3.1：主地址选「最容易下载到」的那条。**旧版 App（例如 1.0.0-r8）只认 `apkUrl` 和 `apks[abi].url`，不认 `mirrors`，而大陆连不上 github.com 的 Release 下载。所以发布时 Actions 会先推 `dist` 分支、purge jsDelivr、创建 Release，再在 GitHub 服务器上用 HEAD 逐条检查（jsDelivr 最多等约 2 分钟），按下面的顺序选主地址写进 `url`，**确认能下载之后**才提交 update.json：

1. 自有加速域名的 `/releases/download/…`（配置了 `mirror` 才有）
2. `fastly.jsdelivr.net/gh/<用户>/<仓库>@dist/…`（小于 20MB 的包）
3. GitHub Release 原地址（前两条都检查不通时；Actions 日志里会有警告）

`mirrors` 是完整的有序列表（主地址在第一，含 GitHub），新版 App 按顺序逐条尝试。MD5 不变，每条都要校验。

`update.json` 里每个包的 `mirrors` 列表（旧版 App 会忽略它）：

```json
"arm64-v8a": { "url": "https://gh.example.com/releases/download/v1.3.1.57/VideoPlayer-v1.3.1.57-arm64-v8a.apk",
               "md5": "…", "size": "8.8 MB", "route": "domain",
               "mirrors": [ "https://gh.example.com/releases/download/v1.3.1.57/VideoPlayer-v1.3.1.57-arm64-v8a.apk",
                            "https://fastly.jsdelivr.net/gh/<用户>/<仓库>@dist/VideoPlayer-v1.3.1.57-arm64-v8a.apk",
                            "https://cdn.jsdelivr.net/gh/<用户>/<仓库>@dist/VideoPlayer-v1.3.1.57-arm64-v8a.apk",
                            "https://gcore.jsdelivr.net/gh/<用户>/<仓库>@dist/VideoPlayer-v1.3.1.57-arm64-v8a.apk",
                            "https://github.com/<用户>/<仓库>/releases/download/v1.3.1.57/VideoPlayer-v1.3.1.57-arm64-v8a.apk" ] }
```

（自有域名那条只有配置了 `mirror` 才有；没配置时主地址一般是 fastly.jsdelivr。`route` 记录选中的是哪条，仅供排查。）手动下载也可以用这些地址；后台「版本与发布」里会列出来。

### 离线后台

GitHub Pages 打不开时：在后台右上角点「⬇ 下载离线后台」，得到一个 `VideoPlayer-admin.html`。它是**一个完整的单文件**（样式和脚本都在里面，不加载任何外部 CDN 或字体），保存到电脑后双击就能用，只需要能连上「API 地址」。

- 「⚙ 连接」里的 **API 地址** 默认 `https://api.github.com`，可以改成 `https://你的域名/api`（自有加速域名）或你信任的其它代理。连不上时页面会提示：「连接 GitHub 失败：大陆网络可尝试 离线后台 / 设置 API 代理 / 换网络」。
- `dist` 分支里也有一份 `admin/index.html`。注意：**jsDelivr 和 raw.githubusercontent 会把 HTML 当成纯文本（text/plain）返回**，浏览器只会显示源代码、不会渲染，所以 `https://cdn.jsdelivr.net/gh/<用户>/<仓库>@dist/admin/index.html` 只能用来「另存为」下载，不能直接当网页用。推荐的路线是：自有加速域名的 `/admin/` > GitHub Pages > 下载的离线文件。

### GitHub 加速前缀（可选，第三方）

App「设置 → 网络 → GitHub 加速前缀」可以填一个形如 `https://ghproxy.example/` 的第三方代理，App 会把 GitHub 地址拼在它后面，作为 update.json 和安装包的**最后一道兜底**。这类代理不是本项目提供的，**用不用、用哪个是你自己的选择**，可能随时失效；安装包同样强制校验 MD5，被篡改的文件不会安装。

### DNS 加速（DoH）

App「设置 → 网络 → DNS 加速」：关闭（默认）/ 阿里 DoH（`https://dns.alidns.com/dns-query`）/ 腾讯 DNSPod（`https://doh.pub/dns-query`）。开启后，只有在**系统 DNS 解析失败**时才用 DNS-over-HTTPS 再解析一次，解决部分运营商 DNS 污染 / 超时的问题。它只影响域名解析：IP 本身被封、或源服务器在你的网络下就是连不上，DoH 帮不了。

### 诚实地说

- jsDelivr 在大陆的可用性**因地区和运营商而异**，时好时坏，曾经整体不可用过；所以它只是众多路线之一，App 会自动换下一个。
- GitHub Pages / raw.githubusercontent 在很多地区不稳定或打不开。
- 源和解析接口必须能从**用户自己的网络**访问到，这一点任何镜像都替代不了。
- 最稳的方案是「用自己的域名加速」。

## 它是怎么运转的

```
你在网页后台改配置 ──▶ 提交 config.json ──▶ GitHub Actions 编译签名
                                                   │
用户手机收到更新提醒 ◀── update.json ◀── 发布到 Releases
```

- **配置写死在每个版本里。** `config.json` 在编译时打进 APK，App 启动时不去联网拉配置，所以打开速度不受影响。改配置等于发一个新版本，用户通过在线更新拿到它。
- **自动巡检。** `source-check.yml` 每 6 小时测一遍所有源，按速度重新排序；连续 3 次失败的源会被移到 `removed.json`（后台可以一键恢复）。**测速只保存结果，不会编译**：要让 App 用上新的顺序，到后台点「编译发布」。
- **只有你明确要求时才编译。** 见下表。
- **App 本机也会测速。** 用户网络和 GitHub 服务器的网络情况不同，所以 App 会按本机测速结果排序，并在本地隐藏连续失败的源。

### 什么时候会编译

| 操作 | 会编译吗 | 会发布（Release + 推送更新）吗 |
|---|---|---|
| 后台点「编译发布」/「保存并编译发布」 | ✅ | ✅ |
| 推送 `v*` 标签（如 `v1.2.0`） | ✅ | ✅ |
| 在 Actions 页面手动运行「构建与发布 APK」 | ✅ | 按勾选的 `release` |
| 推送到 main 且改了 App 代码（`app/**`、Gradle 脚本、`build.yml`） | ✅ 只编译检查 | ❌ |
| 后台「仅保存」、在网页上直接改 `config.json` | ❌ | ❌ |
| 一键测速 / 每 6 小时的定时测速（改 `status.json` / `removed.json` / `config.json` 排序） | ❌ | ❌ |
| 改 README、`docs/`、`scripts/`、`update.json` | ❌ | ❌ |
| 在 Actions 页面手动运行「播放源测速」并勾选 `rebuild` | ✅（源列表有变化时） | ✅ |

### 版本号规则（v1.3.1 起）

基础版本号**只写在一个地方**：`gradle.properties` 里的 `appVersionName=1.3.1`。Gradle（本地构建）和 Actions（`build.yml`）都读它。要发新功能版本时改这一行即可。

| 在哪构建 | versionName | versionCode |
|---|---|---|
| GitHub Actions（「编译发布」/ 手动运行 / 推送 tag / 改代码的推送） | `appVersionName.运行编号`，例如 `1.3.1.57` | `10000 + 运行编号`，例如 `10057` |
| 本地 `./gradlew assemble…` | `1.3.1` | `171` |

- `versionCode` 只增不减（运行编号每次 +1），在线更新据此判断新版本。从 10000 起跳，所以**一定大于**以前的 `100 + 运行编号`（例如 r8 的 108）和以前本地包的 160 / 170，旧用户都能收到。
- 推送 tag（例如 `v1.3.1`）同样会发布，Release 用这个 tag 名，版本名仍是 `1.3.1.运行编号`；tag 说明会作为更新日志，多条用 `|` 分隔：

```bash
git tag -a v1.3.1 -m "在线更新更稳|修复若干问题" && git push origin v1.3.1
```

---

## 进阶

<details>
<summary>不用后台，直接改 config.json</summary>

在仓库里打开 `config.json`，点铅笔图标编辑，然后 Commit。改完**不会自动编译**，到后台点「编译发布」（或在 Actions 里手动运行「构建与发布 APK」）。

```json
{
  "configVersion": 2,
  "sources": [
    { "key": "s1", "name": "示例源", "api": "https://your-api.example/api.php/provide/vod",
      "type": "json", "enabled": true, "order": 1, "default": true,
      "parses": ["s1p1", "p1"],
      "lineParses": { "m3u8": ["p1"] },
      "kernel": "ijk",
      "adFilter": { "enabled": true, "keywords": ["/ad/"], "regex": "", "discontinuityMax": 30 } }
  ],
  "parses": [
    { "key": "s1p1", "name": "示例源专属解析", "url": "https://your-parse.example/a?url=", "type": "json", "owner": "s1" },
    { "key": "p1", "name": "通用解析", "url": "https://your-parse.example/?url=",
      "type": "json", "enabled": true, "order": 1,
      "headers": { "Referer": "https://your-parse.example/" }, "timeout": 10, "jsonPath": "data.url" }
  ],
  "player": { "kernel": "auto", "preset": "balanced",
              "bufferSeconds": 30, "hwDecode": true, "preloadNext": true, "autoNext": true,
              "defaultSpeed": 1.0, "longPressSpeed": 3.0, "directFirst": true, "parseRace": true,
              "downloadConcurrency": 8, "maxDownloadTasks": 2 },
  "notice": { "enabled": false, "id": "notice-1", "title": "公告", "text": "", "link": "" }
}
```

- XML 接口的地址形如 `…/api.php/provide/vod/at/xml`，`type` 填 `xml`
- 解析接口的 `type`：`json` 表示接口返回 JSON；`webview` 表示网页嗅探
- 下面这些字段都是可选的，不写就是默认行为：
  - `parses[].owner`：填播放源的 `key` = 这个源专属的解析（只给它用）；不写 = 通用解析（所有源共用的兜底）
  - `sources[].parses`：这个源优先用的解析（填 `parses[].key`，按顺序）；`sources[].lineParses`：按线路名单独指定，优先级更高。只写在 `lineParses` 里的专属解析只用于那些线路
  - 手写时也可以偷懒，直接把解析对象写在源里：`"parses": [{ "name": "A", "url": "https://…/?url=" }]`，App 和后台都会自动整理成上面的格式（下次在后台保存时写回）
  - `sources[].kernel`：这个源的首选内核 `exo` / `ijk` / `system`，只在 App 里选「自动」时生效
  - `player.kernel`：默认内核 `auto`（推荐）/ `exo` / `ijk` / `system`；`player.preset`：`fast` / `balanced` / `smooth` / `custom`（custom 时用 `minBufferSeconds`、`bufferSeconds`、`startMs`、`rebufferMs`、`cacheMb`、`connectTimeout`、`readTimeout`、`preloadNext`、`dnsPrefetch`）
  - `sources[].adFilter`：不写 = 智能识别插播广告；`enabled: false` = 这个源不过滤；`keywords` / `regex` 匹配分片地址；`discontinuityMax` 是一段广告最长多少秒（默认 30）
  - `parses[].headers`：请求解析接口时带的请求头（常用 `Referer`、`User-Agent`），播放解析出来的地址时也会带上；`timeout`：超时秒数；`jsonPath`：视频地址在返回 JSON 里的位置，不填就依次试 `url`、`data.url`、`playurl`、`data.playurl`、`m3u8`、`data`、`result.url`
</details>

<details>
<summary>在线更新地址和 update.json</summary>

App 按以下顺序查找 `update.json`（v1.3；地址在编译时自动写入，App 也会按同样规则自己排序）：

1. 上次成功的地址（记在本机）
2. 设置里手动填的更新地址（一般不用填）
3. 自有加速域名 `https://你的域名/update.json`（App 设置里填的优先，其次是 `config.json` 的 `mirror`）
4. jsDelivr：`fastly.jsdelivr.net` → `cdn.jsdelivr.net` → `gcore.jsdelivr.net`（`/gh/<用户>/<仓库>@main/update.json`，发布后会自动 purge 缓存）
5. `raw.githubusercontent.com/<用户>/<仓库>/main/update.json`
6. GitHub Pages：`https://<用户>.github.io/<仓库>/update.json`（发布时同时写一份到 `docs/update.json`）
7. Releases 里的 `update.json`
8. 「GitHub 加速前缀」+ raw 地址（只有你在设置里填了才有）

每个地址连接超时 4 秒、最多 10 秒，失败马上换下一个。也可以在 `config.json` 的 `updateUrl` 里指定其他地址。安装包的下载路线见「大陆网络使用说明」，**每条路线都校验 MD5**；没有 MD5 的手写 update.json 只会走原地址（不走任何镜像）。

```json
{ "versionCode": 10057, "versionName": "1.3.1.57",
  "apkUrl": "https://github.com/<用户>/<仓库>/releases/download/v1.1.0/VideoPlayer-v1.1.0-universal.apk",
  "size": "3.1 MB", "changelog": ["起播速度提升"], "force": false, "md5": "…",
  "apks": {
    "universal":   { "url": "…/VideoPlayer-v1.1.0-universal.apk",   "md5": "…", "size": "3.1 MB" },
    "arm64-v8a":   { "url": "…/VideoPlayer-v1.1.0-arm64-v8a.apk",   "md5": "…", "size": "3.1 MB" },
    "armeabi-v7a": { "url": "…/VideoPlayer-v1.1.0-armeabi-v7a.apk", "md5": "…", "size": "3.1 MB" },
    "x86_64":      { "url": "…/VideoPlayer-v1.1.0-x86_64.apk",      "md5": "…", "size": "3.1 MB" } } }
```

顶层的 `apkUrl` / `md5` / `size` 永远指向 universal 包，老版本 App 只认这几个字段，所以照样能升级。新版本会按手机支持的 CPU（`Build.SUPPORTED_ABIS`）去 `apks` 里找对应的包，找不到就用 universal。这些都由 CI 自动生成，不用手改。
</details>

<details>
<summary>App 内添加本地源 / 订阅导入</summary>

在「我的 → 播放与接口设置」添加的源只在本机生效，内置源只读。订阅导入支持以下格式：
`[{"name","api"}]`、`{"sources":[…],"parses":[…]}`，以及 TVBox 风格的 `{"sites":[…],"parses":[…]}`。
</details>

<details>
<summary>本地编译</summary>

需要 JDK 17 和 Android SDK 35：

```bash
./gradlew assembleDebug          # 输出在 app/build/outputs/apk/debug/：universal + 各 ABI 分包
./gradlew assembleDebug -Pvp.abiSplit=false   # 只要一个包
./gradlew testDebugUnitTest      # MockServerTest 需要设置 MOCK_BASE，否则自动跳过
```

`gradle.properties` 里开了配置缓存、构建缓存和并行编译，第二次起会快很多。CI 上只编 release、跳过 lintVital，依赖和构建缓存由 `setup-gradle` 管理（只有默认分支会写缓存）。想让配置缓存也在 CI 上复用，可以加一个 `GRADLE_ENCRYPTION_KEY` Secret（任意一段随机 Base64，用 `openssl rand -base64 16` 生成），不加也不影响编译。
</details>

### 项目结构

```
app/src/main/java/com/vplayer/app/
  data/       苹果CMS 适配、缓存、数据库、测速
  player/     播放器、地址解析（专属 / 通用解析、竞速、JSON 字段）、线路测速、手势与自动换线逻辑
  player/engine/  播放内核：ExoPlayer / IJK / 系统播放器（统一成 Media3 Player 接口）、加载预设
  player/ad/  M3U8 插播广告过滤（播放和下载共用）
  download/   M3U8 / MP4 多线程下载
  util/       崩溃日志、运行日志、日志导出
  update/     在线更新
  ui/         各个页面
cloudflare/            自有域名加速：Worker 代码（worker.js，含可选的管理密码）、配置模板（wrangler.toml）、测试（node worker.test.mjs）
config.json            App 配置（编译时打包；可选 mirror = 自有加速域名）
update.json            更新信息（发布时自动更新）
docs/admin/            网页后台（单文件；二维码用的是内嵌的 Nayuki QR Code generator，MIT 许可）
scripts/               测速脚本；后台页面的纯函数测试（node scripts/admin.test.mjs）
.github/workflows/     编译发布 / 定时测速
```

技术栈：Kotlin、Jetpack Compose（Material 3）、Media3 ExoPlayer、ijkplayer（GSYVideoPlayer 在 Maven Central 发布的构建）、Room、WorkManager、Paging 3、OkHttp、Coil、DataStore。

---

## 常见问题

**升级代码后，后台加的源不见了？**
上传新版源码时不要覆盖仓库里的 `config.json`、`update.json`、`status.json`、`removed.json`，这几个文件保存的是你的配置和发布状态。我发布的升级包会去掉它们，直接上传即可。

**升级时提示「签名不一致」？**
说明之前没有配置签名。配置好第 2 步的 4 个 Secrets 后，卸载旧版、重装一次新版，以后就都能直接覆盖升级了。

**App 收不到更新 / 更新失败？**
按顺序排查：
1. **还没发布。** 改了配置或升级了源码，都要在后台点「编译发布」（或「保存并编译发布」），等 Actions 跑完（5–10 分钟）。后台「版本与发布 → 当前线上版本」能看到线上 update.json 的版本，点「🔎 检查线上更新文件」会按 App 的顺序读一遍并检查字段和下载地址。
2. **还没到检查时间。** App 每天自动检查一次（启动后约 2 秒、或回到前台时，距上次**成功**检查满 24 小时才查；失败不算，下次还会试）。点过「稍后」的版本 24 小时内不再自动弹（强制更新除外）。想马上看：「我的 → 检查更新」，会显示「已是最新」/ 新版本弹窗 / 失败原因和试过的路线，下面一行是上次成功检查的时间和来源。
3. **签名不同（debug 版 / 测试版）。** 手机上装的如果是 debug 签名的包（没配置签名 Secrets 时编译的、或者别人给的测试包），正式版装不上去。v1.3.1 会在安装前检查并提示「安装包签名与当前 App 不同（可能装的是测试版/debug 版），请卸载后重新安装正式版」，点「打开发布页」下载正式版，**卸载旧的再装**一次，以后就能直接在线更新了。
4. **没允许「安装未知应用」。** 第一次更新时系统会跳到这个设置，打开开关后返回 App 会自动继续安装；没打开的话，弹窗里的「安装」可以再点一次。
5. **大陆网络。** update.json 和安装包都会按 自有加速域名 → jsDelivr → GitHub 依次尝试，断了会断点续传、每条路线重试 2 次。最稳的是部署「用自己的域名加速」；也可以在 App「设置 → 网络」填自有域名或 GitHub 加速前缀。下载慢可以点「后台下载」，进度在通知栏，完成后点通知安装。
6. **为什么 r8 用户必须先装这个过渡版本？** 已安装的 1.0.0-r8 只认 update.json 里的 `apkUrl` / `apks[abi].url`（不认 `mirrors`），而以前这两个字段都是 GitHub Release 地址，大陆下载失败；它的 versionCode 规则也是 100+N。从 v1.3.1 起 Actions 会把这两个字段换成确认能下载的 jsDelivr / 自有域名地址，versionCode 改成 10000+N（一定比 108 大），r8 用户就能收到并装上这一版；装上之后就有了多路线、续传、签名检查这些新逻辑。**所以升级源码后请马上点一次「编译发布」。**

**后台测试提示「浏览器无法直接访问」？**
很多接口不允许浏览器跨域访问，或者用的是 http 地址，这并不代表源不能用。点「⚡ 一键测速」，用 GitHub 服务器测出的结果为准。

**为什么测速完 App 里的源顺序没变？**
测速只把结果存进仓库，不会编译。到后台点「编译发布」，新版本里才是新的顺序（App 本机也会自己测速排序，所以不发布也能用）。

**改了配置，用户多久能收到？**
改完要点「编译发布」。编译需要 5–10 分钟。用户的 App 会在下次启动后约 2 秒（或回到前台时）自动检查更新（每天最多一次），也可以在「我的 → 检查更新」里手动检查。

**Releases 里那么多 APK，下哪个？**
下 `arm64-v8a`（现在的手机基本都是）；不确定就下 `universal`。它们功能完全一样，universal 只是把三种 CPU 的 IJK 库都带上了，所以大很多。

**选哪个播放内核？**
保持「自动」就好：先用 ExoPlayer（起播快、去广告最完整），遇到它播不了的格式（比如部分 HEVC / 特殊封装）自动换 IJK。想对比快慢，可以在播放页「播放器面板 → 播放内核」临时切换，设置页「起播速度对比」里有每个内核的实测平均耗时。

**去广告会不会把正片删掉？**
我把它做得很保守：只看 m3u8 里被 `#EXT-X-DISCONTINUITY` 隔开、总长不超过 30 秒、而且和正片的地址目录或文件命名明显不一样的片段；最长的那一段永远当正片不动；一次最多删全片的 20%，超过就一段都不删。单凭时长不一样是不会删的。真遇到误删，在后台把这个源的「去除插播广告」关掉，或者在 App 设置里关掉总开关。

**令牌安全吗？**
令牌只存在你的浏览器本地，权限也只限这一个仓库。建议设置过期时间，并在「⚙ 连接 → 🔒 管理密码」里设个密码，令牌就是加密保存的；用自有域名的，还可以给 Worker 加 `ADMIN_PASSWORD`（见「给后台加一道门」）。万一泄露，到 GitHub 设置里删掉即可。

**后台里「普通」和「高级」有什么区别？**
默认是「普通」：只管播放源的名称、地址和测试，够绝大多数人用。点右上角「高级」才会出现每个源的解析接口、播放内核、去广告、加速域名和「通用解析」页。选择会记在这个浏览器里；切回「普通」不会删掉高级里设置过的东西。

**添加播放源时说「测不通，不会添加」？**
v1.4 起粘贴地址后会自动用 JSON 和 XML 两种格式各试一次，用域名起名字、顺便测速。真的测不通（返回错误、超时、内容不对）的不会添加，免得 App 里多一个打不开的源；确定要用就点「仍然添加」。浏览器因为跨域测不了的（显示「未验证」）会照常添加，保存后点「⚡ 一键测速」由 GitHub 服务器测。「🧹 一键清理失效源」会把测速失败的源挪到「已移除」，随时能恢复。

**点「编译发布」之后看什么？**
「版本与发布」页最上面会出现「编译进度」：排队 / 正在跑哪一步（第几步 / 共几步）/ 已用时，每几秒刷新。成功后直接显示安装包的**二维码**和「复制链接」：有自有加速域名时用域名地址，没有就用 jsDelivr（小于 20MB 的包），再不行用 GitHub。手机扫一下就能下载安装。

---

## 已知不足

- 解析接口支持两种：返回 JSON 的（字段路径可配置），和网页嗅探。需要签名、加密参数之类的接口暂不支持。
- 去插播广告是启发式的：广告和正片用同一个目录、同样的命名时认不出来（这时可以在后台填关键词）；直播流不处理。
- 长按快退其实是每 0.2 秒往回跳一小段（ExoPlayer 不能倒放），画面是一跳一跳的，不是平滑倒放。
- IJK / 系统播放器内核：没有「播放列表预缓冲下一集」（只提前解析好下一集地址），也不支持按下封面时预热播放器（只提前解析地址）；IJK 去广告靠本地改写 m3u8，需要自定义请求头（Referer 等）的地址不改写；系统播放器内核不去广告。
- IJK 只带了 arm64-v8a / armeabi-v7a / x86_64 三种 CPU 的库，32 位 x86 设备会自动退回系统播放器。
- 自动换线判断「卡顿」用的是缓冲超过 8 秒，网特别慢时拖动进度也可能触发换线；不想要可以在设置里关掉「播放失败自动换线」。
- 分类页的年份 / 地区筛选只在**已经加载的页面**里本地筛选（苹果CMS 没有标准的筛选参数），结果少时要往下多滑几页；源不返回年份 / 地区字段时不显示筛选。
- 聚合搜索每个源只取第一页结果；同名合并靠「归一化片名 + 年份」，个别写法差异很大的片（改名、错别字）不会被合并，换源时也找不到。
- 后台播放：ExoPlayer 后台只解码声音；IJK / 系统播放器内核没法单独关掉画面，后台仍在解码（更耗电），部分机型的系统播放器没有画面输出时会暂停。媒体通知由 Media3 提供，各厂商系统的显示样式不同。
- 换源保留进度只在两边集数相同时生效；集数不同时按集名对上、从头播放。
- Baseline Profile（启动加速规则）是手写的，不是在真机上跑基准测试生成的，效果比不上专门生成的。
- v1.4 起播加速用的是“按下封面就解析地址 + 提前创建好全局 ExoPlayer”，以及 Media3 的播放列表预加载（下一集前 30 秒）。Media3 1.5 里的 `DefaultPreloadManager` 是给“一屏好多个视频、滑到哪个播哪个”设计的，我们一次只播一部，没有用它。
- 下载完合并成 MP4（实验，默认关）用的是 Media3 Transformer 转封装，**只在编译和单元测试层面验证过，没有在真机上跑过**；不同手机的编码器 / 封装器支持不一样，失败时会保留原来的分片（离线照样能播），所以最坏情况只是没合并。开了它安装包会大约多 1MB。
- 分片换线路只在两条线路是同一份切片时才用（大多数“同源多 CDN”线路是这样）；切片不同（重新转码过）的线路不能拿来补分片。
- 默认用最快的源：同一次运行里不会因为后台测速而换源（免得首页突然变了），新的测速结果下次启动才生效。
- 下载线程自适应是按单个任务算的；同时下载多个任务时，它们各自调整。

欢迎提 Issue 和 PR。如果这个项目对你有帮助，点个 ⭐ 就是对我最大的鼓励。

## 许可

本项目仅供学习交流使用，代码按原样提供。内容与使用责任由使用者自行承担。
