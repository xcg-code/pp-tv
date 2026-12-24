#!/usr/bin/env python3
"""
皮皮家族TV 自动化直播源抓取、归类、测活与发布脚本。
仅使用 Python 标准库，可在 GitHub Actions 中零依赖高速运行。
"""

from __future__ import annotations

import concurrent.futures
import datetime as dt
import json
import os
import re
import ssl
import time
import urllib.error
import urllib.request
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parent.parent
TEMPLATE_PATH = ROOT / "sources" / "channels-template.json"
UPSTREAM_PATH = ROOT / "sources" / "upstream-sources.json"
DIST_DIR = ROOT / "sources" / "dist"

USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"
SSL_CTX = ssl.create_default_context()
SSL_CTX.check_hostname = False
SSL_CTX.verify_mode = ssl.CERT_NONE

GROUP_RE = re.compile(r'group-title="([^"]*)"')
UA_RE = re.compile(r'http-user-agent="([^"]*)"')
REF_RE = re.compile(r'http-referrer="([^"]*)"')


def normalize_name(name: str) -> str:
    s = name.upper().strip()
    s = re.sub(r"[\s\-_\[\]【】()（）·•|+]+", "", s)
    for noise in ("高清", "超清", "标清", "蓝光", "4K", "8K", "HD", "FHD", "UHD", "1080P", "720P", "IPV6", "IPV4", "综合频道", "频道"):
        s = s.replace(noise, "")
    return s


def is_ipv6_url(url: str) -> bool:
    return "://[" in url


def fetch_text(url: str, timeout: float = 12.0) -> str:
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    try:
        with urllib.request.urlopen(req, timeout=timeout, context=SSL_CTX) as resp:
            raw = resp.read()
            for enc in ("utf-8", "gb18030", "latin-1"):
                try:
                    return raw.decode(enc)
                except UnicodeDecodeError:
                    continue
    except Exception as exc:
        print(f"[WARN] fetch failed: {url} ({exc})")
    return ""


def parse_feed_items(content: str, feed_tag: str) -> list[dict[str, Any]]:
    items: list[dict[str, Any]] = []
    if not content:
        return items

    lines = [line.strip() for line in content.splitlines() if line.strip()]
    is_m3u = any(line.startswith("#EXTINF") for line in lines[:50])

    if is_m3u:
        pending_name = ""
        pending_group = ""
        pending_headers: dict[str, str] = {}
        for line in lines:
            if line.startswith("#EXTINF:"):
                pending_headers = {}
                m_grp = GROUP_RE.search(line)
                pending_group = m_grp.group(1).strip() if m_grp else ""
                m_ua = UA_RE.search(line)
                if m_ua and m_ua.group(1).strip():
                    pending_headers["User-Agent"] = m_ua.group(1).strip()
                m_ref = REF_RE.search(line)
                if m_ref and m_ref.group(1).strip():
                    pending_headers["Referer"] = m_ref.group(1).strip()
                pending_name = line.rsplit(",", 1)[-1].strip()
            elif line.startswith("#EXTVLCOPT:"):
                opt = line[len("#EXTVLCOPT:") :].strip()
                if opt.startswith("http-user-agent="):
                    pending_headers["User-Agent"] = opt.split("=", 1)[1].strip()
                elif opt.startswith("http-referrer="):
                    pending_headers["Referer"] = opt.split("=", 1)[1].strip()
            elif not line.startswith("#") and pending_name:
                if line.startswith(("http://", "https://")):
                    items.append(
                        {
                            "name": pending_name,
                            "group": pending_group,
                            "url": line,
                            "headers": dict(pending_headers),
                            "tag": feed_tag,
                        }
                    )
                pending_name = ""
                pending_headers = {}
    else:
        current_group = ""
        for line in lines:
            if line.startswith("#"):
                continue
            if line.endswith(",#genre#"):
                current_group = line[:-8].strip()
                continue
            if "," in line:
                name, url = line.split(",", 1)
                name, url = name.strip(), url.strip()
                if name and url.startswith(("http://", "https://")):
                    items.append(
                        {
                            "name": name,
                            "group": current_group,
                            "url": url,
                            "headers": {},
                            "tag": feed_tag,
                        }
                    )
    return items


def probe_stream(item: dict[str, Any], timeout: float) -> tuple[bool, float]:
    """
    检查 HTTP/HTTPS 直播流是否真实可播，过滤返回 HTML 报错页的假 200 死链。
    注意：GitHub Actions runner 通常只有 IPv4 出口，对 IPv6 线路做格式放行，
    但在排序时优先把实测可用的 IPv4 排前面，确保无 IPv6 设备也能秒播。
    """
    url = item["url"]
    if is_ipv6_url(url) and os.getenv("RUNNER_HAS_IPV6", "0") != "1":
        return True, 300.0

    headers = {"User-Agent": USER_AGENT, "Range": "bytes=0-2048"}
    headers.update(item.get("headers") or {})
    req = urllib.request.Request(url, headers=headers)
    start = time.monotonic()
    try:
        with urllib.request.urlopen(req, timeout=timeout, context=SSL_CTX) as resp:
            code = getattr(resp, "status", 200)
            if code >= 400:
                return False, 99999.0
            ctype = (resp.headers.get("Content-Type") or "").lower()
            chunk = resp.read(1024)
            elapsed_ms = (time.monotonic() - start) * 1000.0
            if not chunk:
                return False, 99999.0

            head_text = chunk[:256].decode("utf-8", errors="ignore").lstrip().lower()
            # 过滤 HTML 错误页与 JSON 错误返回
            if "text/html" in ctype or head_text.startswith(("<!doctype", "<html", "<head", "<body", "{\"code\":", "{\"error\"")):
                return False, 99999.0
            # m3u8 链接必须返回 #EXTM3U
            if ".m3u8" in url.lower() and not head_text.startswith("#extm3u"):
                return False, 99999.0
            return True, elapsed_ms
    except Exception:
        return False, 99999.0


def match_channel_id(
    raw_name: str,
    alias_to_id: dict[str, str],
    keyword_rules: list[tuple[str, str]],
) -> str | None:
    norm = normalize_name(raw_name)
    if norm in alias_to_id:
        return alias_to_id[norm]

    # CCTV 精确数字匹配，避免 CCTV1 误匹配 CCTV10
    m_cctv = re.match(r"^CCTV(\d+)(\+)?", raw_name.upper().replace("-", "").replace(" ", ""))
    if m_cctv:
        key = f"CCTV{m_cctv.group(1)}{m_cctv.group(2) or ''}"
        if key in alias_to_id:
            return alias_to_id[key]

    upper_raw = raw_name.upper()
    for kw, ch_id in keyword_rules:
        if kw.upper() in upper_raw:
            return ch_id
    return None


def main() -> None:
    template = json.loads(TEMPLATE_PATH.read_text(encoding="utf-8"))
    upstream = json.loads(UPSTREAM_PATH.read_text(encoding="utf-8"))

    max_per_channel = int(template.get("max_sources_per_channel", 5))
    prefer_ipv6 = bool(template.get("prefer_ipv6", True))
    probe_timeout = float(template.get("probe_timeout_sec", 4.0))
    worker_base = os.getenv("PP_TV_WORKER_URL", "").strip().rstrip("/")

    # 建立名称映射索引
    alias_to_id: dict[str, str] = {}
    keyword_rules: list[tuple[str, str]] = []
    for grp in template["groups"]:
        for ch in grp["channels"]:
            ch_id = ch["id"]
            for alias in [ch["name"], *ch.get("aliases", [])]:
                norm = normalize_name(alias)
                if norm:
                    alias_to_id[norm] = ch_id
                raw_compact = alias.upper().replace("-", "").replace(" ", "")
                if raw_compact.startswith("CCTV"):
                    alias_to_id[raw_compact] = ch_id
            for kw in ch.get("keywords", []):
                keyword_rules.append((kw, ch_id))

    # 并发拉取上游源
    all_raw_items: list[dict[str, Any]] = []
    feeds = upstream.get("feeds", [])
    with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
        futures = {pool.submit(fetch_text, f["url"]): f for f in feeds}
        for fut in concurrent.futures.as_completed(futures):
            f = futures[fut]
            text = fut.result()
            parsed = parse_feed_items(text, f.get("tag", "默认"))
            print(f"[INFO] feed={f['name']} parsed={len(parsed)}")
            all_raw_items.extend(parsed)

    # 归类去重
    candidates_by_id: dict[str, list[dict[str, Any]]] = {}
    seen_urls_by_id: dict[str, set[str]] = {}
    for item in all_raw_items:
        ch_id = match_channel_id(item["name"], alias_to_id, keyword_rules)
        if not ch_id:
            continue
        seen = seen_urls_by_id.setdefault(ch_id, set())
        if item["url"] in seen:
            continue
        seen.add(item["url"])
        candidates_by_id.setdefault(ch_id, []).append(item)

    # 限制每个频道待测候选数，提高巡检效率
    to_probe: list[tuple[str, dict[str, Any]]] = []
    for ch_id, items in candidates_by_id.items():
        ipv4_items = [x for x in items if not is_ipv6_url(x["url"])][:30]
        ipv6_items = [x for x in items if is_ipv6_url(x["url"])][:6]
        for x in ipv4_items + ipv6_items:
            to_probe.append((ch_id, x))

    print(f"[INFO] probing {len(to_probe)} candidate streams...")
    alive_by_id: dict[str, list[dict[str, Any]]] = {}
    with concurrent.futures.ThreadPoolExecutor(max_workers=32) as pool:
        fut_map = {pool.submit(probe_stream, item, probe_timeout): (ch_id, item) for ch_id, item in to_probe}
        for fut in concurrent.futures.as_completed(fut_map):
            ch_id, item = fut_map[fut]
            ok, latency_ms = fut.result()
            if ok:
                enriched = dict(item)
                enriched["latency_ms"] = round(latency_ms, 1)
                enriched["is_ipv6"] = is_ipv6_url(item["url"])
                alive_by_id.setdefault(ch_id, []).append(enriched)

    # 组装最终 channels.json 与 live.m3u
    updated_at = (dt.datetime.now(dt.timezone.utc) + dt.timedelta(hours=8)).strftime("%Y-%m-%d %H:%M CST")
    out_groups: list[dict[str, Any]] = []
    m3u_lines: list[str] = ["#EXTM3U"]
    channel_number = 1

    for grp in template["groups"]:
        out_channels: list[dict[str, Any]] = []
        for ch in grp["channels"]:
            ch_id = ch["id"]
            sources: list[dict[str, Any]] = []

            # 1. 优先注入已配置的 Cloudflare Worker 动态轮播间（永不过期 302）
            if worker_base:
                for idx, room in enumerate(ch.get("worker_rooms", []), start=1):
                    platform = room.get("platform", "").strip()
                    room_id = str(room.get("room_id", "")).strip()
                    if platform and room_id:
                        sources.append(
                            {
                                "url": f"{worker_base}/live/{platform}/{room_id}",
                                "label": room.get("label") or f"动态轮播{idx}",
                                "headers": {},
                                "priority": 100 - idx,
                                "is_ipv6": False,
                            }
                        )

            # 2. 追加测活通过的上游源：优先保留最快的 IPv4 实测线路（兼容无 IPv6 设备），再补充 IPv6 高清备用线路
            alive = alive_by_id.get(ch_id, [])
            v4_alive = sorted([x for x in alive if not x["is_ipv6"]], key=lambda x: x["latency_ms"])
            v6_alive = sorted([x for x in alive if x["is_ipv6"]], key=lambda x: x["latency_ms"])

            remaining = max_per_channel - len(sources)
            if remaining > 0:
                v4_quota = max(1, remaining - 2) if v6_alive else remaining
                selected = v4_alive[:v4_quota] + v6_alive[: max(0, remaining - min(len(v4_alive), v4_quota))]
                if len(selected) < remaining:
                    leftover = [x for x in v4_alive + v6_alive if x not in selected]
                    selected.extend(leftover[: remaining - len(selected)])

                for idx, item in enumerate(selected, start=1):
                    prefix = "IPv6" if item["is_ipv6"] else item.get("tag", "线路")
                    sources.append(
                        {
                            "url": item["url"],
                            "label": f"{prefix} 线路{idx}",
                            "headers": item.get("headers") or {},
                            "priority": max(1, 50 - idx),
                            "is_ipv6": item["is_ipv6"],
                        }
                    )

            if not sources:
                continue

            out_channels.append(
                {
                    "id": ch_id,
                    "name": ch["name"],
                    "group": grp["name"],
                    "number": channel_number,
                    "mode": "live",
                    "sources": sources,
                }
            )
            for src in sources:
                m3u_lines.append(f'#EXTINF:-1 group-title="{grp["name"]}",{ch["name"]}')
                m3u_lines.append(src["url"])
            channel_number += 1

        if out_channels:
            out_groups.append(
                {
                    "id": grp["id"],
                    "name": grp["name"],
                    "channels": out_channels,
                }
            )

    DIST_DIR.mkdir(parents=True, exist_ok=True)
    if not out_groups:
        print("[WARN] no live groups generated; keeping existing dist files.")
        return

    feed_payload = {
        "version": 1,
        "updated_at": updated_at,
        "groups": out_groups,
    }
    (DIST_DIR / "channels.json").write_text(
        json.dumps(feed_payload, ensure_ascii=False, indent=2) + "\n",
        encoding="utf-8",
    )
    (DIST_DIR / "live.m3u").write_text("\n".join(m3u_lines) + "\n", encoding="utf-8")
    print(f"[INFO] wrote {channel_number - 1} channels across {len(out_groups)} groups.")


if __name__ == "__main__":
    main()
