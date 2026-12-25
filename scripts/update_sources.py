#!/usr/bin/env python3
"""
皮皮家族TV 自动化直播源抓取、深度视频分片测活与经典剧 24h 时间轴轮播生成脚本。
零外部依赖（纯 Python 标准库），可在 GitHub Actions 高速运行。
"""

from __future__ import annotations

import concurrent.futures
import datetime as dt
import json
import os
import re
import ssl
import time
import urllib.parse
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
DIRECT_OPENER = urllib.request.build_opener(
    urllib.request.ProxyHandler({}),
    urllib.request.HTTPSHandler(context=SSL_CTX),
)

GROUP_RE = re.compile(r'group-title="([^"]*)"')
UA_RE = re.compile(r'http-user-agent="([^"]*)"')
REF_RE = re.compile(r'http-referrer="([^"]*)"')
M3U8_URL_RE = re.compile(r"(https?://[^\s$#]+\.m3u8[^\s$#]*)")
EP_NUM_RE = re.compile(r"(\d+)")


def normalize_name(name: str) -> str:
    s = name.upper().strip()
    s = re.sub(r"[\s\-_\[\]【】()（）·•|+]+", "", s)
    for noise in (
        "高清", "超清", "标清", "蓝光", "4K", "8K", "HD", "FHD", "UHD",
        "1080P", "720P", "IPV6", "IPV4", "综合频道", "频道",
    ):
        s = s.replace(noise, "")
    return s


def is_ipv6_url(url: str) -> bool:
    return "://[" in url


def fetch_text(url: str, timeout: float = 10.0) -> str:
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


def _first_media_uri_from_m3u8(m3u8_text: str, base_url: str) -> str | None:
    for raw in m3u8_text.splitlines():
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        return urllib.parse.urljoin(base_url, line)
    return None


def matches_blacklist(text: str, blacklist: list[str]) -> bool:
    lower = text.lower()
    return any(p in lower for p in blacklist)


def _open_stream(req: urllib.request.Request, timeout: float):
    """
    优先直连探测（不走海外 HTTP_PROXY），真实模拟中国大陆家庭电视网络环境；
    在 GitHub Actions 无国内直连环境（环境变量 PROBE_USE_ENV_PROXY=1）时走默认网络。
    """
    if os.getenv("PROBE_USE_ENV_PROXY", "0") == "1":
        return urllib.request.urlopen(req, timeout=timeout, context=SSL_CTX)
    return DIRECT_OPENER.open(req, timeout=timeout)


def probe_stream(item: dict[str, Any], timeout: float, blacklist: list[str] | None = None) -> tuple[bool, float, str]:
    """
    深度探测直播流真实可播性与持续吞吐带宽（返回 speed_kbps 越大越好）：
    1. 过滤黑名单（纯音频、Flash、已知循环广告野站）；
    2. 优先直连测活，真实反映国内电视网络；
    3. 过滤假 200 HTML/JSON 错误页与静态 MP4 广告占位视频（ftyp）；
    4. 对 HLS (#EXTM3U) 跟踪到真实媒体分片并持续下载最多 512KB 测真实下载速度（KB/s），
       彻底淘汰“首包快但看3秒就卡”的小水管；
    5. 返回 (是否可用, speed_kbps, 跳转后去参路径key用于跨台同广告流去重)。
    """
    bl = [p.lower() for p in (blacklist or [])]
    url = item["url"]
    if matches_blacklist(url, bl):
        return False, 0.0, ""
    if url.startswith("migu://"):
        # 客户端直接向咪咕官方接口实时签发 H.264 直连流（无过期代理、三网互通）
        return True, (6500.0 if "/hd/" in url else 5800.0), url
    if url.startswith("huya://"):
        return True, 1200.0, url
    if is_ipv6_url(url) and os.getenv("RUNNER_HAS_IPV6", "0") != "1":
        parsed = urllib.parse.urlsplit(url)
        return True, 2000.0, f"{parsed.scheme}://{parsed.netloc}{parsed.path}"

    headers = {"User-Agent": USER_AGENT}
    headers.update(item.get("headers") or {})

    try:
        req = urllib.request.Request(url, headers=headers)
        with _open_stream(req, timeout=timeout) as resp:
            if getattr(resp, "status", 200) >= 400:
                return False, 0.0, ""
            final_url = resp.geturl()
            if matches_blacklist(final_url, bl):
                return False, 0.0, ""
            ctype = (resp.headers.get("Content-Type") or "").lower()
            if "flash" in ctype or "audio/" in ctype or "video/mp4" in ctype:
                return False, 0.0, ""
            t_read0 = time.monotonic()
            first_bytes = resp.read(16384)
            if not first_bytes:
                return False, 0.0, ""

        # 过滤静态 MP4 占位/循环广告视频（魔数第 4~8 字节为 ftyp）
        if len(first_bytes) >= 12 and first_bytes[4:8] == b"ftyp":
            return False, 0.0, ""

        parsed_final = urllib.parse.urlsplit(final_url)
        final_key = f"{parsed_final.scheme}://{parsed_final.netloc}{parsed_final.path}"

        head_text = first_bytes[:300].decode("utf-8", errors="ignore").lstrip()
        head_lower = head_text.lower()
        if "text/html" in ctype or head_lower.startswith(
            ("<!doctype", "<html", "<head", "<body", '{"code":', '{"error"')
        ):
            return False, 0.0, ""

        # 如果是 HLS playlist，深度探测到真实视频分片并下载最多 512KB 测真实吞吐带宽
        if head_text.startswith("#EXTM3U") or "mpegurl" in ctype or ".m3u8" in final_url.lower():
            if not head_text.startswith("#EXTM3U"):
                return False, 0.0, ""
            cur_text = first_bytes.decode("utf-8", errors="ignore")
            if matches_blacklist(cur_text, bl):
                return False, 0.0, ""
            cur_base = final_url
            measured_kbps = 0.0
            for _ in range(2):
                next_uri = _first_media_uri_from_m3u8(cur_text, cur_base)
                if not next_uri or matches_blacklist(next_uri, bl):
                    return False, 0.0, ""
                t_seg0 = time.monotonic()
                seg_req = urllib.request.Request(next_uri, headers=headers)
                with _open_stream(seg_req, timeout=timeout) as seg_resp:
                    if getattr(seg_resp, "status", 200) >= 400:
                        return False, 0.0, ""
                    if matches_blacklist(seg_resp.geturl(), bl):
                        return False, 0.0, ""
                    seg_head_bytes = seg_resp.read(8192)
                    if len(seg_head_bytes) < 64:
                        return False, 0.0, ""
                    seg_head = seg_head_bytes[:128].decode("utf-8", errors="ignore").lstrip()
                    if seg_head.startswith("#EXTM3U"):
                        cur_text = (seg_head_bytes + seg_resp.read(16384)).decode("utf-8", errors="ignore")
                        cur_base = seg_resp.geturl()
                        continue
                    if seg_head.lower().startswith(("<!doctype", "<html")):
                        return False, 0.0, ""

                    total_bytes = len(seg_head_bytes)
                    target_bytes = 524288  # 512KB 真实吞吐测速
                    deadline = t_seg0 + min(timeout, 3.5)
                    while total_bytes < target_bytes and time.monotonic() < deadline:
                        chunk = seg_resp.read(65536)
                        if not chunk:
                            break
                        total_bytes += len(chunk)
                    dt_sec = max(0.05, time.monotonic() - t_seg0)
                    measured_kbps = (total_bytes / 1024.0) / dt_sec
                    break
            if measured_kbps < 80.0:
                return False, 0.0, ""
            return True, round(measured_kbps, 1), final_key

        # 非 HLS 直播流仅放行 FLV 或 MPEG-TS (sync byte 0x47)
        is_flv = first_bytes[:3] == b"FLV"
        is_ts = len(first_bytes) >= 377 and first_bytes[0] == 0x47 and first_bytes[188] == 0x47
        if not (is_flv or is_ts):
            return False, 0.0, ""
        dt_sec = max(0.05, time.monotonic() - t_read0)
        return True, round((len(first_bytes) / 1024.0) / dt_sec, 1), final_key
    except Exception:
        return False, 0.0, ""


def match_channel_id(
    raw_name: str,
    alias_to_id: dict[str, str],
    keyword_rules: list[tuple[str, str]],
) -> str | None:
    norm = normalize_name(raw_name)
    if norm in alias_to_id:
        return alias_to_id[norm]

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


def _episode_sort_key(title: str, fallback_idx: int) -> tuple[int, int]:
    m = EP_NUM_RE.search(title)
    if m:
        return (0, int(m.group(1)))
    return (1, fallback_idx)


def fetch_vod_virtual_loop(
    vod_cfg: dict[str, Any],
    vod_apis: list[dict[str, str]],
    timeout: float,
) -> dict[str, Any] | None:
    """
    为经典剧抓取正宗原版全集 HLS 列表并做真实切片抽检，生成客户端 24h 时间轴同步轮播配置。
    支持 exact_name / prefer_year / must_contain / must_not_contain，防止误抓翻拍、续集或同名短剧。
    """
    query = vod_cfg.get("query", "").strip()
    exact_name = vod_cfg.get("exact_name", "").strip()
    prefer_year = str(vod_cfg.get("prefer_year", "")).strip()
    must_contain = vod_cfg.get("must_contain", query)
    must_not_contain = [str(x) for x in vod_cfg.get("must_not_contain", []) if str(x)]
    min_episodes = int(vod_cfg.get("min_episodes", 20))
    default_dur = int(vod_cfg.get("default_episode_sec", 2700))

    for api in vod_apis:
        base_url = api.get("base_url", "")
        if not base_url:
            continue
        all_items: list[dict[str, Any]] = []
        for pg in (1, 2):
            url = f"{base_url}{urllib.parse.quote(query)}&pg={pg}"
            raw = fetch_text(url, timeout=12.0) or fetch_text(url, timeout=12.0)
            if not raw:
                break
            try:
                data = json.loads(raw)
            except Exception:
                break
            page_items = data.get("list") or []
            all_items.extend(page_items)
            if pg >= int(data.get("pagecount") or 1):
                break
        if not all_items:
            continue

        best_score = (-1, -1, -1)
        best_eps: list[tuple[str, str]] = []
        best_name = ""
        for item in all_items:
            vod_name = str(item.get("vod_name", "")).strip()
            vod_year = str(item.get("vod_year", "")).strip()
            if exact_name and vod_name != exact_name:
                continue
            if must_contain and must_contain not in vod_name:
                continue
            if any(bad in vod_name for bad in must_not_contain):
                continue

            play_url = str(item.get("vod_play_url", ""))
            for group_str in play_url.split("$$$"):
                eps: list[tuple[str, str]] = []
                for seg in group_str.split("#"):
                    m = M3U8_URL_RE.search(seg)
                    if not m:
                        continue
                    title = seg.split("$", 1)[0].strip() or f"第{len(eps) + 1}集"
                    eps.append((title, m.group(1)))
                if len(eps) < min_episodes:
                    continue
                score = (
                    1 if (prefer_year and vod_year == prefer_year) else 0,
                    1 if (vod_name == query or (exact_name and vod_name == exact_name)) else 0,
                    len(eps),
                )
                if score > best_score:
                    best_score = score
                    best_eps = eps
                    best_name = f"{vod_name} ({vod_year})" if vod_year else vod_name

        if not best_eps:
            continue

        # 按集数数字升序排列（修正部分接口倒序返回的问题）
        indexed = list(enumerate(best_eps))
        indexed.sort(key=lambda pair: _episode_sort_key(pair[1][0], pair[0]))
        ordered_eps = [pair[1] for pair in indexed]

        # 抽检第 1 集与中间集的真实分片是否可播
        sample_indices = sorted({0, len(ordered_eps) // 2})
        all_ok = True
        for s_idx in sample_indices:
            ok, speed_kbps, _ = probe_stream({"url": ordered_eps[s_idx][1], "headers": {}}, timeout=max(timeout, 4.5))
            if not ok:
                all_ok = False
                break
            print(f"[INFO] vod_loop verified: {best_name} {ordered_eps[s_idx][0]} ({speed_kbps:.0f} KB/s)")

        if not all_ok:
            continue

        return {
            "epoch_sec": 1767225600,  # 2026-01-01 00:00:00 UTC
            "episodes": [
                {
                    "title": title,
                    "url": ep_url,
                    "duration_sec": default_dur,
                    "headers": {},
                }
                for title, ep_url in ordered_eps
            ],
        }
    return None


def main() -> None:
    template = json.loads(TEMPLATE_PATH.read_text(encoding="utf-8"))
    upstream = json.loads(UPSTREAM_PATH.read_text(encoding="utf-8"))

    max_per_channel = int(template.get("max_sources_per_channel", 5))
    probe_timeout = float(template.get("probe_timeout_sec", 3.2))
    worker_base = os.getenv("PP_TV_WORKER_URL", "").strip().rstrip("/")
    vod_apis = upstream.get("vod_apis", [])
    blacklist = [str(p).lower() for p in upstream.get("blacklist_patterns", [])]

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
    with concurrent.futures.ThreadPoolExecutor(max_workers=10) as pool:
        futures = {pool.submit(fetch_text, f["url"]): f for f in feeds}
        for fut in concurrent.futures.as_completed(futures):
            f = futures[fut]
            text = fut.result()
            parsed = parse_feed_items(text, f.get("tag", "默认"))
            for p_item in parsed:
                p_item["feed_name"] = f["name"]
            print(f"[INFO] feed={f['name']} parsed={len(parsed)}")
            all_raw_items.extend(parsed)

    # 归类去重（先过滤黑名单，避免黑名单链接挤占每频道候选名额）
    candidates_by_id: dict[str, list[dict[str, Any]]] = {}
    seen_urls_by_id: dict[str, set[str]] = {}
    for item in all_raw_items:
        if matches_blacklist(item["url"], blacklist):
            continue
        ch_id = match_channel_id(item["name"], alias_to_id, keyword_rules)
        if not ch_id:
            continue
        seen = seen_urls_by_id.setdefault(ch_id, set())
        if item["url"] in seen:
            continue
        seen.add(item["url"])
        candidates_by_id.setdefault(ch_id, []).append(item)

    # 加入模板中指定的额外直连线路
    for grp in template["groups"]:
        for ch in grp["channels"]:
            ch_id = ch["id"]
            seen = seen_urls_by_id.setdefault(ch_id, set())
            for extra in ch.get("extra_live_urls", []):
                u = extra.get("url", "").strip()
                if u and u not in seen and not matches_blacklist(u, blacklist):
                    seen.add(u)
                    candidates_by_id.setdefault(ch_id, []).insert(
                        0,
                        {
                            "name": ch["name"],
                            "group": grp["name"],
                            "url": u,
                            "headers": extra.get("headers") or {},
                            "tag": extra.get("label") or "直连",
                            "feed_name": "__extra__",
                        },
                    )

    # 按来源池 Round-Robin 穿插选取每频道待测候选，避免单个大源池挤掉其他优质源
    def round_robin_pick(items: list[dict[str, Any]], limit: int) -> list[dict[str, Any]]:
        buckets: dict[str, list[dict[str, Any]]] = {}
        for x in items:
            buckets.setdefault(x.get("feed_name", "default"), []).append(x)
        picked: list[dict[str, Any]] = []
        keys = list(buckets.keys())
        idx = 0
        while len(picked) < limit and keys:
            k = keys[idx % len(keys)]
            bucket = buckets[k]
            if bucket:
                picked.append(bucket.pop(0))
            if not bucket:
                keys.remove(k)
            else:
                idx += 1
        return picked

    to_probe: list[tuple[str, dict[str, Any]]] = []
    for ch_id, items in candidates_by_id.items():
        ipv4_items = round_robin_pick([x for x in items if not is_ipv6_url(x["url"])], 40)
        ipv6_items = round_robin_pick([x for x in items if is_ipv6_url(x["url"])], 8)
        for x in ipv4_items + ipv6_items:
            to_probe.append((ch_id, x))

    print(f"[INFO] deep-probing {len(to_probe)} candidate streams (blacklist={len(blacklist)})...")
    alive_by_id: dict[str, list[dict[str, Any]]] = {}
    final_key_channels: dict[str, set[str]] = {}
    with concurrent.futures.ThreadPoolExecutor(max_workers=40) as pool:
        fut_map = {
            pool.submit(probe_stream, item, probe_timeout, blacklist): (ch_id, item)
            for ch_id, item in to_probe
        }
        for fut in concurrent.futures.as_completed(fut_map):
            ch_id, item = fut_map[fut]
            ok, speed_kbps, final_key = fut.result()
            if ok:
                enriched = dict(item)
                enriched["speed_kbps"] = round(speed_kbps, 1)
                enriched["is_ipv6"] = is_ipv6_url(item["url"])
                enriched["final_key"] = final_key
                alive_by_id.setdefault(ch_id, []).append(enriched)
                if final_key:
                    final_key_channels.setdefault(final_key, set()).add(ch_id)

    # 跨频道同流自动封杀：若不同频道 302 指向同一个终态流地址，判定为统一广告/停播占位视频并全库剔除
    duplicate_ad_keys = {k for k, chs in final_key_channels.items() if len(chs) >= 2}
    if duplicate_ad_keys:
        print(f"[INFO] filtered {len(duplicate_ad_keys)} shared placeholder/ad stream targets: {list(duplicate_ad_keys)[:5]}")
        for ch_id in list(alive_by_id.keys()):
            alive_by_id[ch_id] = [
                x for x in alive_by_id[ch_id] if x.get("final_key") not in duplicate_ad_keys
            ]

    # 读取上次已验证的 virtual_loop 缓存，防止单次 VOD 接口网络抖动导致经典剧集丢失
    prev_virtual_loops: dict[str, dict[str, Any]] = {}
    prev_dist = DIST_DIR / "channels.json"
    if prev_dist.exists():
        try:
            old_data = json.loads(prev_dist.read_text(encoding="utf-8"))
            for og in old_data.get("groups") or []:
                for oc in og.get("channels") or []:
                    vl = oc.get("virtual_loop")
                    if vl and vl.get("episodes"):
                        prev_virtual_loops[oc["id"]] = vl
        except Exception:
            pass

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

            # 1. Worker 动态轮播间（若已配置）
            if worker_base:
                for idx, room in enumerate(ch.get("worker_rooms", []), start=1):
                    platform = room.get("platform", "").strip()
                    room_id = str(room.get("room_id", "")).strip()
                    if platform and room_id:
                        sources.append(
                            {
                                "url": f"{worker_base}/live/{platform}/{room_id}",
                                "label": room.get("label") or f"动态线路{idx}",
                                "headers": {},
                                "priority": 100 - idx,
                                "is_ipv6": False,
                            }
                        )

            # 2. 按真实持续吞吐带宽（KB/s 降序）优选 IPv4，并保留 2 条官方 IPv6 高清大带宽线路（有 IPv6 的家庭电视优先直连）
            alive = alive_by_id.get(ch_id, [])
            v4_alive = sorted([x for x in alive if not x["is_ipv6"]], key=lambda x: x["speed_kbps"], reverse=True)
            v6_alive = sorted([x for x in alive if x["is_ipv6"]], key=lambda x: x["speed_kbps"], reverse=True)

            remaining = max_per_channel - len(sources)
            if remaining > 0:
                v6_quota = min(2, len(v6_alive)) if remaining >= 3 else min(1, len(v6_alive))
                v4_quota = remaining - v6_quota
                selected = v4_alive[:v4_quota] + v6_alive[:v6_quota]
                if len(selected) < remaining:
                    leftover = [x for x in v4_alive + v6_alive if x not in selected]
                    selected.extend(leftover[: remaining - len(selected)])

                for idx, item in enumerate(selected, start=1):
                    if item["url"].startswith("migu://"):
                        label = item.get("tag") or ("咪咕高清" if "/hd/" in item["url"] else "咪咕极速")
                    elif item["is_ipv6"]:
                        label = f"IPv6 高清{idx}"
                    else:
                        mbps = item["speed_kbps"] * 8.0 / 1024.0
                        label = f"高清 {mbps:.1f}M" if mbps >= 1.0 else f"线路{idx}"
                    sources.append(
                        {
                            "url": item["url"],
                            "label": label,
                            "headers": item.get("headers") or {},
                            "priority": max(1, 50 - idx),
                            "is_ipv6": item["is_ipv6"],
                        }
                    )

            # 3. 经典剧全集 24h 时间轴同步轮播（接口临时超时时自动复用上次已验证全集，永不丢失）
            virtual_loop = None
            if ch.get("vod_loop"):
                virtual_loop = fetch_vod_virtual_loop(ch["vod_loop"], vod_apis, probe_timeout) or prev_virtual_loops.get(ch_id)

            if not sources and not virtual_loop:
                continue

            ch_obj: dict[str, Any] = {
                "id": ch_id,
                "name": ch["name"],
                "group": grp["name"],
                "number": channel_number,
                "mode": "virtual_loop" if virtual_loop else "live",
                "sources": sources,
            }
            if virtual_loop:
                ch_obj["virtual_loop"] = virtual_loop

            out_channels.append(ch_obj)
            for src in sources:
                if src["url"].startswith(("http://", "https://")):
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
