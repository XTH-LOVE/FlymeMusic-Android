// Flyme Music 官网联动层：GitHub 发新版，官网自动跟随，无需重新部署。
// - /version.json        结构化版本清单：优先读 Release 资产 version.json
//                        （发版时随 APK 一起上传，含 version/versionCode/
//                        sha256/size/notes），校验与 tag 一致后输出；
//                        无 manifest 时仅当静态 version.json 与最新
//                        tag 一致才用它，否则 503——不从发布说明正文
//                        正则猜 versionCode，猜错会让自更新误判
// - /downloads/<文件>.apk  Cloudflare 转发 GitHub Release 资产，完整 GET 落边缘缓存
//                        （X-Flyme-Cache: HIT/MISS），Range 优先从缓存切分，支持断点续传
// - /api/together        一起听短口令：POST 存房间快照返回 6 位口令，GET ?code= 取快照
//                        需在 Pages 项目绑定 KV 命名空间 TOGETHER_KV（24 小时过期）
//                        首次发布某口令返回一次性写令牌 writeToken，覆盖同一口令
//                        必须带令牌（KV 只存令牌 SHA-256）；知道口令只能读不能改
// - /together/<口令>     一起听邀请落地页：尝试拉起 App 直达房间，
//                        未安装/拉不起则显示口令 + 下载按钮
// - /song?... /playlist?d= 分享歌曲/歌单落地页：同上拉起 App 播放/导入
// - /theme?d=            分享主题包落地页：同上拉起 App 预览安装
// - /footprint?d= / ?c=  听歌足迹 App 深链落地页：拉起 App 内看卡
//                        （没装 App 时引导去 /share.html 网页看卡/下载）
// 统一分享深链对照表见 App ui/UnifiedShare.kt，改口径三处同步。
// - /share.html#d=<摘要> 听歌足迹落地页（静态页，摘要只在 URL 片段里，
//                        不经服务器；见 share.html）
// - /share/<口令>        足迹口令短链：跳 /share.html#c=<口令> 按口令取数
// - /api/share           足迹短链存取：POST 存摘要返回 6 位口令（KV 30 天
//                        过期、不可覆盖），GET ?code= 取摘要；与一起听
//                        共用 TOGETHER_KV，键加 share: 前缀防撞
// - 其余路径             交给静态资产（index.html 等）
const REPO = "XTH-LOVE/FlymeMusic-Android";
const SITE = "https://flyme-music-android.pages.dev";

async function latestRelease() {
  const r = await fetch(`https://api.github.com/repos/${REPO}/releases/latest`, {
    headers: { Accept: "application/vnd.github+json", "User-Agent": "flyme-music-android-site" },
    cf: { cacheTtl: 300, cacheEverything: true },
  });
  if (!r.ok) return null;
  return r.json();
}

function apkAsset(rel) {
  return (rel.assets || []).find((a) => /\.apk$/i.test(a.name)) || null;
}

function manifestAsset(rel) {
  return (rel.assets || []).find(
    (a) => a.name === "version.json" || a.name === "release-manifest.json",
  ) || null;
}

/** 校验结构化清单字段；不合规返回 null（宁可报错不猜）。 */
function validManifest(m, tagVersion) {
  if (!m || typeof m !== "object") return null;
  const version = String(m.version || "").replace(/^v/, "");
  const versionCode = Number(m.versionCode);
  if (!/^\d+\.\d+\.\d+$/.test(version) || version !== tagVersion) {
    return null;
  }
  if (!Number.isInteger(versionCode) || versionCode <= 0) return null;
  const sha256 = String(m.sha256 || "").toLowerCase();
  if (sha256 && !/^[0-9a-f]{64}$/.test(sha256)) return null;
  const size = Number(m.size || 0);
  if (!Number.isFinite(size) || size < 0) return null;
  return {
    version,
    versionCode,
    sha256,
    size,
    notes: String(m.notes || "").slice(0, 4000),
  };
}

// ---- 一起听 KV 防护：写令牌 + 简单限流 ----
// 限流是 isolate 内存计数（尽力而为，冷启动/多 colo 会重置），
// 目的是抬高口令枚举与刷写成本；不用 KV 计数以免烧免费写额度。
const rateBuckets = new Map(); // ip -> {windowStart, post, get}
function rateLimited(request, kind) {
  const ip = request.headers.get("CF-Connecting-IP") || "unknown";
  const now = Date.now();
  let bucket = rateBuckets.get(ip);
  if (!bucket || now - bucket.windowStart >= 60_000) {
    bucket = { windowStart: now, post: 0, get: 0 };
    rateBuckets.set(ip, bucket);
    if (rateBuckets.size > 10_000) {
      for (const [k, v] of rateBuckets) {
        if (now - v.windowStart >= 60_000) rateBuckets.delete(k);
      }
    }
  }
  bucket[kind] += 1;
  // 房主同步更新是 POST（切歌/暂停才发），30/分钟足够；
  // 客人轮询 GET 约 10/分钟/人，120/分钟容忍同 NAT 多人
  return kind === "post" ? bucket.post > 30 : bucket.get > 120;
}

function randomCode() {
  const alphabet = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
  const bytes = new Uint8Array(6);
  crypto.getRandomValues(bytes);
  // 31 个字符，256 % 31 的偏差可忽略（口令只是房间标识，防伪靠签名+写令牌）
  return Array.from(bytes, (b) => alphabet[b % alphabet.length]).join("");
}

function randomToken() {
  const bytes = new Uint8Array(32);
  crypto.getRandomValues(bytes);
  return Array.from(bytes, (b) => b.toString(16).padStart(2, "0")).join("");
}

async function sha256Hex(text) {
  const digest = await crypto.subtle.digest(
    "SHA-256", new TextEncoder().encode(text));
  return Array.from(new Uint8Array(digest),
    (b) => b.toString(16).padStart(2, "0")).join("");
}

function timingSafeEqual(a, b) {
  if (typeof a !== "string" || typeof b !== "string" || a.length !== b.length) {
    return false;
  }
  let diff = 0;
  for (let i = 0; i < a.length; i++) diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return diff === 0;
}

// ---- 深链落地页（一起听邀请 / 分享歌曲 / 分享歌单） ----
// 已装 App：页面加载即尝试 flymemusic:// 拉起并直达；
// 未装/被内置浏览器拦截：停留在落地页，显示口令与下载按钮。
function escapeHtml(s) {
  return String(s || "").replace(/[&<>"']/g, (ch) => ({
    "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;",
  }[ch]));
}

function landingPage({ title, heading, sub, code, appLink }) {
  const codeBlock = code
    ? `<div class="label">房间口令</div><div class="code">${escapeHtml(code)}</div>
       <button class="ghost" id="copyBtn" type="button">复制口令</button>`
    : "";
  const html = `<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>${escapeHtml(title)} · Flyme Music</title>
<style>
  *{box-sizing:border-box} body{margin:0;font-family:-apple-system,"PingFang SC","Microsoft YaHei",sans-serif;
    background:#f3f4f6;color:#111114;display:flex;min-height:100vh;align-items:center;justify-content:center;padding:24px}
  .card{background:rgba(255,255,255,.92);border-radius:28px;padding:36px 28px;max-width:420px;width:100%;
    text-align:center;box-shadow:0 18px 48px rgba(17,17,20,.10)}
  .brand{font-size:13px;letter-spacing:.14em;color:#63636a;font-weight:600}
  h1{font-size:26px;line-height:1.3;margin:14px 0 8px}
  .sub{font-size:15px;line-height:1.6;color:#63636a;margin:0 0 8px}
  .label{font-size:13px;color:#63636a;margin-top:20px}
  .code{font-size:44px;font-weight:800;letter-spacing:.18em;margin:4px 0 10px}
  .btn{display:block;background:#111114;color:#fff;text-decoration:none;font-size:17px;font-weight:600;
    border-radius:999px;padding:16px 20px;margin-top:22px}
  .ghost{background:#ececf0;border:0;border-radius:999px;padding:10px 20px;font-size:14px;font-weight:600;color:#111114;cursor:pointer}
  .dl{display:block;margin-top:14px;color:#111114;font-size:15px;font-weight:600;text-decoration:none;
    border:1.5px solid #d8d8de;border-radius:999px;padding:14px 20px}
  .hint{font-size:13px;line-height:1.6;color:#8a8a92;margin-top:18px}
</style></head><body>
<main class="card">
  <div class="brand">FLYME MUSIC</div>
  <h1>${escapeHtml(heading)}</h1>
  <p class="sub">${escapeHtml(sub)}</p>
  ${codeBlock}
  <a class="btn" id="openBtn" href="${escapeHtml(appLink)}">打开 Flyme Music</a>
  <a class="dl" id="dlBtn" href="/#download">还没装？下载 Flyme Music</a>
  <p class="hint">点「打开」没反应，说明还没安装，或当前浏览器拦截了跳转：
  先下载安装，再点开分享链接；一起听也可以打开 App 手动输入口令加入。</p>
</main>
<script>
  var appLink = ${JSON.stringify(appLink)};
  var code = ${JSON.stringify(code || "")};
  // 已装 App 时自动拉起；拉不起就停留在本页（不做无条件跳转下载，避免误伤）
  setTimeout(function(){ try { location.href = appLink; } catch(e){} }, 350);
  var copyBtn = document.getElementById("copyBtn");
  if (copyBtn) copyBtn.addEventListener("click", function(){
    if (navigator.clipboard) navigator.clipboard.writeText(code);
    copyBtn.textContent = "已复制";
  });
  // 下载按钮指向最新版 APK 直链（取不到就保持首页下载区）
  fetch("/version.json").then(function(r){ return r.json(); }).then(function(v){
    if (v && v.apkUrl) document.getElementById("dlBtn").href = v.apkUrl;
  }).catch(function(){});
</script>
</body></html>`;
  return new Response(html, {
    headers: {
      "Content-Type": "text/html; charset=utf-8",
      "Cache-Control": "no-store",
      "X-Content-Type-Options": "nosniff",
      "Referrer-Policy": "strict-origin-when-cross-origin",
    },
  });
}

function togetherLanding(url) {
  const m = url.pathname.match(/^\/together\/([A-Za-z0-9]{6})\/?$/);
  const raw = (m ? m[1] : url.searchParams.get("code") || "").toUpperCase();
  const code = /^[A-Z0-9]{6}$/.test(raw) ? raw : "";
  if (!code) {
    return landingPage({
      title: "一起听",
      heading: "一起听邀请",
      sub: "这个邀请链接里的口令不完整，让朋友重新发一次邀请链接或 6 位口令。",
      code: "",
      appLink: "flymemusic://together",
    });
  }
  return landingPage({
    title: "一起听 " + code,
    heading: "朋友邀你一起听",
    sub: "打开 Flyme Music 即可直达房间，同队列、同进度、实时聊天点歌。",
    code,
    appLink: "flymemusic://together/" + code,
  });
}

function songLanding(url) {
  const name = (url.searchParams.get("name") || "").slice(0, 80);
  const artist = (url.searchParams.get("artist") || "").slice(0, 80);
  const qs = url.search.slice(1);
  return landingPage({
    title: name ? "《" + name + "》" : "分享歌曲",
    heading: name ? "《" + name + "》" : "朋友分享了一首歌",
    sub: (artist ? artist + " · " : "") + "打开 Flyme Music 直接播放这首歌。",
    code: "",
    appLink: "flymemusic://song" + (qs ? "?" + qs : ""),
  });
}

function playlistLanding(url) {
  const qs = url.search.slice(1);
  return landingPage({
    title: "分享歌单",
    heading: "朋友分享了一个歌单",
    sub: "打开 Flyme Music 即可把这个歌单导入你的曲库。",
    code: "",
    appLink: "flymemusic://playlist" + (qs ? "?" + qs : ""),
  });
}

function themeLanding(url) {
  const qs = url.search.slice(1);
  return landingPage({
    title: "分享主题包",
    heading: "朋友分享了一套主题",
    sub: "打开 Flyme Music 即可预览这套主题包，确认后安装使用。",
    code: "",
    appLink: "flymemusic://theme" + (qs ? "?" + qs : ""),
  });
}

function footprintLanding(url) {
  const qs = url.search.slice(1);
  return landingPage({
    title: "听歌足迹",
    heading: "朋友的听歌足迹",
    sub: "打开 Flyme Music 在 App 内看这张足迹卡；" +
      "没装 App 也可以点下方下载，或让朋友发官网足迹链接网页看。",
    code: "",
    appLink: "flymemusic://footprint" + (qs ? "?" + qs : ""),
  });
}

// ---- 听歌足迹分享（方案 D） ----
// 长链摘要在 share.html#d= 片段里、不经服务器；这里只处理
// 口令短链：/share/<口令> 跳落地页，/api/share 存取摘要。
// 存入前按 v1 白名单校验并重新编码（与 App FootprintShare /
// share.html 同一份字段定义），KV 里不落任意内容；口令随机
// 生成、不可指定、不可覆盖，30 天过期自动消失。
const SHARE_CODE_RE = /^[ABCDEFGHJKMNPQRSTUVWXYZ23456789]{6}$/;
const SHARE_TTL_SECONDS = 30 * 86400;

function b64urlDecodeText(payload) {
  const b64 = String(payload).replace(/-/g, "+").replace(/_/g, "/");
  const padded = b64 + "=".repeat((4 - (b64.length % 4)) % 4);
  const bin = atob(padded);
  const bytes = Uint8Array.from(bin, (ch) => ch.charCodeAt(0));
  return new TextDecoder("utf-8").decode(bytes);
}

function textToB64url(text) {
  const bytes = new TextEncoder().encode(text);
  let bin = "";
  bytes.forEach((b) => { bin += String.fromCharCode(b); });
  return btoa(bin).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

/** 摘要白名单校验 + 规范化；不合规返回 null。 */
function canonicalSharePayload(payload) {
  if (typeof payload !== "string" ||
      payload.length < 20 || payload.length > 4000 ||
      !/^[A-Za-z0-9_-]+$/.test(payload)) {
    return null;
  }
  let raw;
  try { raw = JSON.parse(b64urlDecodeText(payload)); } catch (e) { return null; }
  if (!raw || typeof raw !== "object" || raw.v !== 1) return null;
  const clampInt = (v, max) => {
    const n = Math.round(Number(v));
    return Number.isFinite(n) && n >= 0 ? Math.min(n, max) : 0;
  };
  const str = (v, max) => (typeof v === "string" ? v.slice(0, max) : "");
  const out = {
    v: 1,
    period: str(raw.period, 12) || "这一年",
    plays: clampInt(raw.plays, 10000000),
    mins: clampInt(raw.mins, 10000000),
    days: clampInt(raw.days, 10000),
    songs: clampInt(raw.songs, 1000000),
    artists: clampInt(raw.artists, 100000),
    peakMonth: clampInt(raw.peakMonth, 12),
    peakPlays: clampInt(raw.peakPlays, 1000000),
    tag: str(raw.tag, 12),
    evidence: str(raw.evidence, 60),
    tags: Array.isArray(raw.tags)
      ? raw.tags.slice(0, 3).map((t) => str(t, 12)).filter(Boolean)
      : [],
  };
  if (!out.tag || out.plays <= 0) return null;
  const nick = str(raw.nick, 16);
  if (nick) out.nick = nick;
  if (raw.topArtist && typeof raw.topArtist === "object" && str(raw.topArtist.n, 40)) {
    out.topArtist = {
      n: str(raw.topArtist.n, 40),
      c: clampInt(raw.topArtist.c, 1000000),
    };
  }
  if (raw.topSong && typeof raw.topSong === "object" && str(raw.topSong.n, 40)) {
    out.topSong = {
      n: str(raw.topSong.n, 40),
      a: str(raw.topSong.a, 40),
      c: clampInt(raw.topSong.c, 1000000),
    };
  }
  if (Array.isArray(raw.periods) && raw.periods.length === 4) {
    out.periods = raw.periods.map((p) => clampInt(p, 100));
  }
  return textToB64url(JSON.stringify(out));
}

async function shareApi(request, env, url) {
  const json = (obj, status = 200) => new Response(JSON.stringify(obj), {
    status,
    headers: { "Content-Type": "application/json; charset=utf-8", "Cache-Control": "no-store" },
  });
  if (!env.TOGETHER_KV) return json({ error: "kv_not_bound" }, 503);
  if (request.method === "POST") {
    if (rateLimited(request, "post")) return json({ error: "rate_limited" }, 429);
    let body;
    try { body = await request.json(); } catch (e) { return json({ error: "bad_json" }, 400); }
    const payload = canonicalSharePayload(body.payload);
    if (!payload) return json({ error: "bad_payload" }, 400);
    // 服务端随机口令，撞已占用重试，绝不覆盖别人的足迹
    for (let attempt = 0; attempt < 8; attempt++) {
      const code = randomCode();
      if (!SHARE_CODE_RE.test(code)) continue;
      const key = "share:" + code;
      if (await env.TOGETHER_KV.get(key)) continue;
      await env.TOGETHER_KV.put(key, payload, { expirationTtl: SHARE_TTL_SECONDS });
      return json({ code, ttlDays: 30 });
    }
    return json({ error: "code_unavailable" }, 503);
  }
  if (request.method === "GET") {
    if (rateLimited(request, "get")) return json({ error: "rate_limited" }, 429);
    const code = String(url.searchParams.get("code") || "").toUpperCase();
    if (!SHARE_CODE_RE.test(code)) return json({ error: "bad_code" }, 400);
    const payload = await env.TOGETHER_KV.get("share:" + code);
    if (!payload) return json({ error: "not_found" }, 404);
    return json({ code, payload });
  }
  return json({ error: "method_not_allowed" }, 405);
}

export default {
  async fetch(request, env, ctx) {
    const url = new URL(request.url);


    if (url.pathname === "/together" || url.pathname.startsWith("/together/")) {
      return togetherLanding(url);
    }
    if (url.pathname === "/song" || url.pathname === "/song/") {
      return songLanding(url);
    }
    if (url.pathname === "/playlist" || url.pathname === "/playlist/") {
      return playlistLanding(url);
    }
    if (url.pathname === "/theme" || url.pathname === "/theme/") {
      return themeLanding(url);
    }
    if (url.pathname === "/footprint" || url.pathname === "/footprint/") {
      return footprintLanding(url);
    }
    // 听歌足迹：口令短链 /share/<口令> 与长链兼容形 /share?d=<摘要>
    // 都归一到静态落地页（摘要/口令放片段，落地页本地解码渲染）；
    // /share.html 本身走静态资产，不在此拦截。
    if (url.pathname === "/share" || url.pathname === "/share/" ||
        url.pathname.startsWith("/share/")) {
      const m = url.pathname.match(/^\/share\/([A-Za-z0-9]{6})\/?$/);
      const code = (m ? m[1] : url.searchParams.get("c") ||
        url.searchParams.get("code") || "").toUpperCase();
      const d = url.searchParams.get("d") || "";
      const target = SHARE_CODE_RE.test(code)
        ? "/share.html#c=" + code
        : d
          ? "/share.html#d=" + encodeURIComponent(d)
          : "/share.html";
      return Response.redirect(new URL(target, url.origin).toString(), 302);
    }
    if (url.pathname === "/api/share") {
      return shareApi(request, env, url);
    }

    if (url.pathname === "/api/together") {
      const json = (obj, status = 200) => new Response(JSON.stringify(obj), {
        status,
        headers: { "Content-Type": "application/json; charset=utf-8", "Cache-Control": "no-store" },
      });
      if (!env.TOGETHER_KV) return json({ error: "kv_not_bound" }, 503);
      if (request.method === "POST") {
        if (rateLimited(request, "post")) {
          return json({ error: "rate_limited" }, 429);
        }
        let body;
        try { body = await request.json(); } catch (e) { return json({ error: "bad_json" }, 400); }
        const payload = String(body.payload || "");
        if (!payload.startsWith("flymemusic://together?d=") ||
            payload.length < 40 || payload.length > 60000) {
          return json({ error: "bad_payload" }, 400);
        }
        let code = String(body.code || "").toUpperCase();
        if (/^[A-Z0-9]{6}$/.test(code)) {
          // 指定口令：不存在才可首次占用并领取写令牌；
          // 已存在必须带对写令牌才能覆盖（旧格式无令牌条目一律拒绝覆盖，
          // 24 小时过期后自然释放）。知道口令的人改不了别人的快照。
          const existing = await env.TOGETHER_KV.get(code);
          if (existing) {
            let tokenHash = "";
            try { tokenHash = String(JSON.parse(existing).tokenHash || ""); }
            catch (e) { tokenHash = ""; }
            const provided = String(body.writeToken || "");
            const providedHash = provided ? await sha256Hex(provided) : "";
            if (!tokenHash || !timingSafeEqual(providedHash, tokenHash)) {
              return json({ error: "write_token_required" }, 403);
            }
            await env.TOGETHER_KV.put(
              code, JSON.stringify({ payload, tokenHash }),
              { expirationTtl: 86400 });
            return json({ code });
          }
          const writeToken = randomToken();
          await env.TOGETHER_KV.put(
            code,
            JSON.stringify({ payload, tokenHash: await sha256Hex(writeToken) }),
            { expirationTtl: 86400 });
          return json({ code, writeToken });
        }
        // 未指定口令：服务端加密随机生成，撞已占用口令重试，绝不覆盖
        for (let attempt = 0; attempt < 8; attempt++) {
          code = randomCode();
          if (await env.TOGETHER_KV.get(code)) continue;
          const writeToken = randomToken();
          await env.TOGETHER_KV.put(
            code,
            JSON.stringify({ payload, tokenHash: await sha256Hex(writeToken) }),
            { expirationTtl: 86400 });
          return json({ code, writeToken });
        }
        return json({ error: "code_unavailable" }, 503);
      }
      if (request.method === "GET") {
        if (rateLimited(request, "get")) {
          return json({ error: "rate_limited" }, 429);
        }
        const code = String(url.searchParams.get("code") || "").toUpperCase();
        if (!/^[A-Z0-9]{6}$/.test(code)) return json({ error: "bad_code" }, 400);
        const stored = await env.TOGETHER_KV.get(code);
        if (!stored) return json({ error: "not_found" }, 404);
        // 新格式 {payload, tokenHash} 只回 payload，令牌哈希不出服务端；
        // 旧格式纯 payload 字符串照常回（客户端会因无签名拒绝，属预期）
        let payload = stored;
        try {
          const parsed = JSON.parse(stored);
          if (parsed && typeof parsed.payload === "string") {
            payload = parsed.payload;
          }
        } catch (e) { /* 旧格式 */ }
        return json({ code, payload });
      }
      return json({ error: "method_not_allowed" }, 405);
    }

    if (url.pathname === "/version.json") {
      const jsonResp = (obj, status = 200) => new Response(
        JSON.stringify(obj, null, 2),
        {
          status,
          headers: {
            "Content-Type": "application/json; charset=utf-8",
            "Cache-Control": status === 200
              ? "public, max-age=300" : "no-store",
          },
        },
      );
      try {
        const rel = await latestRelease();
        const asset = rel && apkAsset(rel);
        if (rel && asset) {
          const tagVersion = String(rel.tag_name || "").replace(/^v/, "");
          // 1) Release 自带结构化 manifest 资产（发版流程必填）
          let manifest = null;
          const mAsset = manifestAsset(rel);
          if (mAsset) {
            const mr = await fetch(mAsset.browser_download_url, {
              headers: { "User-Agent": "flyme-music-android-site" },
              cf: { cacheTtl: 300, cacheEverything: true },
            });
            if (mr.ok) {
              const text = await mr.text();
              if (text.length <= 64 * 1024) {
                manifest = validManifest(
                  JSON.parse(text), tagVersion,
                );
              }
            }
          }
          // 2) 静态 version.json 与最新 tag 一致时可用（旧版过渡）
          if (!manifest) {
            const staticResp = await env.ASSETS.fetch(
              new Request(new URL("/version.json", url.origin)),
            );
            if (staticResp.ok) {
              manifest = validManifest(
                await staticResp.json(), tagVersion,
              );
            }
          }
          if (!manifest) {
            return jsonResp({
              error: "release_manifest_missing",
              message: "最新 Release 缺少结构化 version.json 资产" +
                "（须含 version/versionCode/sha256/size），" +
                "官网与自更新暂停跟随，请发版时补传",
              version: tagVersion,
            }, 503);
          }
          const digest = String(asset.digest || "");
          const githubSha = digest.startsWith("sha256:")
            ? digest.slice(7).toLowerCase() : "";
          return jsonResp({
            version: manifest.version,
            versionCode: manifest.versionCode,
            notes: manifest.notes ||
              String(rel.body || "").trim().slice(0, 4000),
            apkUrl: `${SITE}/downloads/${asset.name}`,
            // 大小/SHA 以 GitHub 资产实测为准，manifest 兜底
            size: asset.size || manifest.size || 0,
            sha256: githubSha || manifest.sha256 || "",
            pageUrl: `${SITE}/`,
            downloads: [
              `${SITE}/downloads/${asset.name}`,
              // 国内镜像（第三方转发 GitHub Release 资产，哪个快用哪个；
              // 2026-12-26 实测两家 Range 206 可用）
              `https://gh-proxy.com/${asset.browser_download_url}`,
              `https://ghproxy.net/${asset.browser_download_url}`,
              asset.browser_download_url,
            ],
          });
        }
      } catch (e) { /* 落到静态 version.json 兜底 */ }
      return env.ASSETS.fetch(request);
    }

    // /downloads/<资产名>：APK 安装包 + 宣传片 promo.mp4 / promo-poster.jpg
    // 都作为 GitHub Release 资产，经 Cloudflare 转发（支持 Range 断点/拖动）。
    // 完整 GET 走边缘缓存（caches.default，按节点 colo 分布）：首个下载
    // 回源 GitHub 并落缓存，之后同节点直接命中，不再每次回源；
    // Range 请求优先从缓存切分，缓存没有才回源透传。404 绝不缓存。
    if (url.pathname.startsWith("/downloads/") &&
        /\.(apk|mp4|jpg)$/.test(url.pathname)) {
      const name = decodeURIComponent(url.pathname.slice("/downloads/".length));
      const range = request.headers.get("Range");
      // 缓存 key 规范化：只认站点 + 资产名，不带查询串
      const cacheKey = new Request(`${SITE}/downloads/${encodeURIComponent(name)}`);
      const decorate = (headers) => {
        if (name.endsWith(".apk")) {
          headers.set("Content-Type", "application/vnd.android.package-archive");
          headers.set("Content-Disposition", `attachment; filename="${name}"`);
        } else if (name.endsWith(".mp4")) {
          headers.set("Content-Type", "video/mp4");
          headers.delete("Content-Disposition");
        } else {
          headers.set("Content-Type", "image/jpeg");
          headers.delete("Content-Disposition");
        }
        headers.set("Cache-Control", "public, max-age=86400");
        headers.set("Accept-Ranges", "bytes");
        return headers;
      };
      try {
        if (request.method === "GET") {
          const cached = await caches.default.match(cacheKey);
          if (cached && cached.status === 200) {
            if (!range) {
              const out = decorate(new Headers(cached.headers));
              out.set("X-Flyme-Cache", "HIT");
              return new Response(cached.body, { status: 200, headers: out });
            }
            // Range：从缓存完整响应切分（单段 bytes=a-b / a- / -n），
            // 多段或解析不了落到回源透传，不弄坏断点续传
            const m = /^bytes=(\d*)-(\d*)$/.exec(range.trim());
            if (m && (m[1] !== "" || m[2] !== "")) {
              const buf = await cached.arrayBuffer();
              const total = buf.byteLength;
              let start, end;
              if (m[1] === "") {
                const n = parseInt(m[2], 10);
                start = Math.max(0, total - n);
                end = total - 1;
              } else {
                start = parseInt(m[1], 10);
                end = m[2] === "" ? total - 1 : Math.min(parseInt(m[2], 10), total - 1);
              }
              if (start < total && start <= end) {
                const out = decorate(new Headers(cached.headers));
                out.set("Content-Range", `bytes ${start}-${end}/${total}`);
                out.set("Content-Length", String(end - start + 1));
                out.set("X-Flyme-Cache", "HIT");
                return new Response(buf.slice(start, end + 1), { status: 206, headers: out });
              }
              const out = decorate(new Headers(cached.headers));
              out.set("Content-Range", `bytes */${total}`);
              out.set("X-Flyme-Cache", "HIT");
              return new Response(null, { status: 416, headers: out });
            }
          }
        }
        const rel = await latestRelease();
        const asset = rel && (rel.assets || []).find((a) => a.name === name);
        if (asset) {
          const headers = {};
          if (range) headers.Range = range;
          const upstream = await fetch(asset.browser_download_url, { headers, redirect: "follow" });
          const out = decorate(new Headers(upstream.headers));
          out.set("X-Flyme-Cache", "MISS");
          const resp = new Response(upstream.body, { status: upstream.status, headers: out });
          // 只有完整 200 落缓存；206/错误/404 一律不缓存
          if (request.method === "GET" && !range && upstream.status === 200) {
            const cacheHeaders = new Headers(out);
            cacheHeaders.delete("Set-Cookie");
            cacheHeaders.delete("Content-Encoding");
            cacheHeaders.delete("X-Flyme-Cache");
            for (const k of [...cacheHeaders.keys()]) {
              if (k.startsWith("cf-")) cacheHeaders.delete(k);
            }
            const toCache = new Response(resp.clone().body, { status: 200, headers: cacheHeaders });
            const put = caches.default.put(cacheKey, toCache).catch(() => {});
            if (ctx && ctx.waitUntil) ctx.waitUntil(put); else await put;
          }
          return resp;
        }
      } catch (e) { /* 上游失败明确报错，绝不回落首页 HTML 冒充 APK */ }
      return new Response("download_not_ready", {
        status: 404,
        headers: { "Content-Type": "text/plain; charset=utf-8", "Cache-Control": "no-store" },
      });
    }

    return env.ASSETS.fetch(request);
  },
};
