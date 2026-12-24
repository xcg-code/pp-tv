/**
 * 皮皮家族TV - Cloudflare Worker
 * 职责：
 * 1. /channels.json、/live.m3u、/version.json：加速代理你 GitHub 仓库里的最新频道与版本信息（边缘缓存 5 分钟）
 * 2. /live/bili/:roomId、/live/huya/:roomId：动态换取平台轮播间实时流地址并返回 302 Redirect（视频流量不经过 Worker）
 */

const UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36";

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const repo = env.GITHUB_REPO || "xcg-code/pp-tv";
    const branch = env.GITHUB_BRANCH || "main";

    if (url.pathname === "/" || url.pathname === "/health") {
      return new Response(JSON.stringify({ ok: true, service: "pp-tv-worker" }), {
        headers: { "content-type": "application/json; charset=utf-8" },
      });
    }

    if (url.pathname === "/channels.json") {
      return proxyGitHubFile(repo, branch, "sources/dist/channels.json", "application/json; charset=utf-8");
    }

    if (url.pathname === "/live.m3u") {
      return proxyGitHubFile(repo, branch, "sources/dist/live.m3u", "audio/x-mpegurl; charset=utf-8");
    }

    if (url.pathname === "/version.json") {
      return proxyGitHubFile(repo, branch, "sources/dist/version.json", "application/json; charset=utf-8");
    }

    if (url.pathname === "/epg.json") {
      return proxyGitHubFile(repo, branch, "sources/dist/epg.json", "application/json; charset=utf-8");
    }

    // 动态解析 B站直播间 -> 302 重定向到实时 HLS 流
    const biliMatch = url.pathname.match(/^\/live\/bili\/(\d+)$/);
    if (biliMatch) {
      return resolveBilibiliRoom(biliMatch[1]);
    }

    // 动态解析虎牙轮播间 -> 302 重定向到实时流
    const huyaMatch = url.pathname.match(/^\/live\/huya\/([a-zA-Z0-9_-]+)$/);
    if (huyaMatch) {
      return resolveHuyaRoom(huyaMatch[1]);
    }

    return new Response("Not Found", { status: 404 });
  },
};

async function proxyGitHubFile(repo, branch, path, contentType) {
  const candidates = [
    `https://raw.githubusercontent.com/${repo}/${branch}/${path}`,
    `https://cdn.jsdelivr.net/gh/${repo}@${branch}/${path}`,
  ];
  for (const target of candidates) {
    try {
      const resp = await fetch(target, {
        headers: { "User-Agent": UA },
        cf: { cacheTtl: 300, cacheEverything: true },
      });
      if (resp.ok) {
        const body = await resp.text();
        return new Response(body, {
          headers: {
            "content-type": contentType,
            "cache-control": "public, max-age=300",
            "access-control-allow-origin": "*",
          },
        });
      }
    } catch (_) {
      // try next upstream
    }
  }
  return new Response("Upstream unavailable", { status: 502 });
}

async function resolveBilibiliRoom(roomId) {
  try {
    const api = `https://api.live.bilibili.com/xlive/web-room/v2/index/getRoomPlayInfo?room_id=${roomId}&protocol=0,1&format=0,1,2&codec=0,1&qn=10000&platform=h5&ptype=8`;
    const resp = await fetch(api, {
      headers: {
        "User-Agent": UA,
        Referer: `https://live.bilibili.com/${roomId}`,
      },
    });
    const data = await resp.json();
    const streams = data?.data?.playurl_info?.playurl?.stream || [];
    for (const s of streams) {
      for (const fmt of s.format || []) {
        for (const codec of fmt.codec || []) {
          const base = codec.base_url;
          const info = (codec.url_info || [])[0];
          if (base && info?.host) {
            const playUrl = `${info.host}${base}${info.extra || ""}`;
            return Response.redirect(playUrl, 302);
          }
        }
      }
    }
    return new Response("Room offline or no playable stream", { status: 404 });
  } catch (err) {
    return new Response(`Resolve error: ${err.message}`, { status: 502 });
  }
}

async function resolveHuyaRoom(roomId) {
  try {
    const resp = await fetch(`https://m.huya.com/${roomId}`, {
      headers: {
        "User-Agent": "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36",
      },
    });
    const html = await resp.text();
    const m = html.match(/"liveLineUrl"\s*:\s*"([^"]+)"/);
    if (!m || !m[1]) {
      return new Response("Huya room offline", { status: 404 });
    }
    let decoded = atob(m[1]);
    if (decoded.startsWith("//")) decoded = `https:${decoded}`;
    decoded = decoded.replace("_2000", "").replace("ratio=2000", "");
    return Response.redirect(decoded, 302);
  } catch (err) {
    return new Response(`Resolve error: ${err.message}`, { status: 502 });
  }
}
