// Flyme Music 官网联动层：GitHub 发新版，官网自动跟随，无需重新部署。
// - /version.json        动态生成：读 GitHub 最新 Release 拼装版本清单（App 自更新备用通道）
// - /downloads/<文件>.apk  Cloudflare 直连代理：从 GitHub Release 资产流式转发，支持断点续传 Range
// - /api/together        一起听短口令：POST 存房间快照返回 6 位口令，GET ?code= 取快照
//                        需在 Pages 项目绑定 KV 命名空间 TOGETHER_KV（24 小时过期）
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

export default {
  async fetch(request, env) {
    const url = new URL(request.url);


    if (url.pathname === "/api/together") {
      const json = (obj, status = 200) => new Response(JSON.stringify(obj), {
        status,
        headers: { "Content-Type": "application/json; charset=utf-8", "Cache-Control": "no-store" },
      });
      if (!env.TOGETHER_KV) return json({ error: "kv_not_bound" }, 503);
      if (request.method === "POST") {
        let body;
        try { body = await request.json(); } catch (e) { return json({ error: "bad_json" }, 400); }
        const payload = String(body.payload || "");
        if (!payload.startsWith("flymemusic://together?d=") || payload.length > 60000) {
          return json({ error: "bad_payload" }, 400);
        }
        let code = String(body.code || "").toUpperCase();
        if (!/^[A-Z0-9]{6}$/.test(code)) {
          const alphabet = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
          for (let attempt = 0; attempt < 8; attempt++) {
            code = Array.from({ length: 6 },
              () => alphabet[Math.floor(Math.random() * alphabet.length)]).join("");
            if (!(await env.TOGETHER_KV.get(code))) break;
          }
        }
        await env.TOGETHER_KV.put(code, payload, { expirationTtl: 86400 });
        return json({ code });
      }
      if (request.method === "GET") {
        const code = String(url.searchParams.get("code") || "").toUpperCase();
        if (!/^[A-Z0-9]{6}$/.test(code)) return json({ error: "bad_code" }, 400);
        const payload = await env.TOGETHER_KV.get(code);
        if (!payload) return json({ error: "not_found" }, 404);
        return json({ code, payload });
      }
      return json({ error: "method_not_allowed" }, 405);
    }

    if (url.pathname === "/version.json") {
      try {
        const rel = await latestRelease();
        const asset = rel && apkAsset(rel);
        if (rel && asset) {
          const version = String(rel.tag_name || "").replace(/^v/, "");
          const digest = String(asset.digest || "");
          const body = {
            version,
            notes: String(rel.body || "").trim(),
            apkUrl: `${SITE}/downloads/${asset.name}`,
            size: asset.size || 0,
            sha256: digest.startsWith("sha256:") ? digest.slice(7) : "",
            pageUrl: `${SITE}/`,
            downloads: [`${SITE}/downloads/${asset.name}`, asset.browser_download_url],
          };
          return new Response(JSON.stringify(body, null, 2), {
            headers: {
              "Content-Type": "application/json; charset=utf-8",
              "Cache-Control": "public, max-age=300",
            },
          });
        }
      } catch (e) { /* 落到静态 version.json 兜底 */ }
      return env.ASSETS.fetch(request);
    }

    if (url.pathname.startsWith("/downloads/") && url.pathname.endsWith(".apk")) {
      const name = decodeURIComponent(url.pathname.slice("/downloads/".length));
      try {
        const rel = await latestRelease();
        const asset = rel && (rel.assets || []).find((a) => a.name === name);
        if (asset) {
          const headers = {};
          const range = request.headers.get("Range");
          if (range) headers.Range = range;
          const upstream = await fetch(asset.browser_download_url, { headers, redirect: "follow" });
          const out = new Headers(upstream.headers);
          out.set("Content-Type", "application/vnd.android.package-archive");
          out.set("Content-Disposition", `attachment; filename="${name}"`);
          out.set("Cache-Control", "public, max-age=86400");
          return new Response(upstream.body, { status: upstream.status, headers: out });
        }
      } catch (e) { /* 落到静态资产 / 404 */ }
      return env.ASSETS.fetch(request);
    }

    return env.ASSETS.fetch(request);
  },
};
