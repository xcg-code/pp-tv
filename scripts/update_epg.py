#!/usr/bin/env python3
"""
皮皮家族TV · 精简 EPG 节目单抓取与生成脚本。
仅提取 channels-template.json 中配置的央视与卫视频道今明两天节目表，
输出极轻量 sources/dist/epg.json 供客户端秒级加载并显示“正在播放 / 稍后播出”。
"""

from __future__ import annotations

import datetime as dt
import gzip
import json
import re
import ssl
import urllib.request
import xml.etree.ElementTree as ET
from pathlib import Path

from update_sources import match_channel_id, normalize_name

ROOT = Path(__file__).resolve().parent.parent
TEMPLATE_PATH = ROOT / "sources" / "channels-template.json"
DIST_EPG_PATH = ROOT / "sources" / "dist" / "epg.json"
SEED_EPG_PATH = ROOT / "app" / "src" / "main" / "assets" / "seed_epg.json"

EPG_URLS = [
    "http://epg.51zmt.top:8000/e.xml.gz",
    "https://epg.112114.xyz/pp.xml.gz",
    "https://epg.erw.cc/all.xml.gz",
]

SSL_CTX = ssl.create_default_context()
SSL_CTX.check_hostname = False
SSL_CTX.verify_mode = ssl.CERT_NONE
USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"
XMLTV_TIME_RE = re.compile(r"^(\d{14})\s*([+-]\d{4})?$")


def parse_xmltv_epoch(raw: str) -> int | None:
    m = XMLTV_TIME_RE.match(raw.strip())
    if not m:
        return None
    ts_part, tz_part = m.group(1), m.group(2) or "+0800"
    try:
        dt_obj = dt.datetime.strptime(f"{ts_part}{tz_part}", "%Y%m%d%H%M%S%z")
        return int(dt_obj.timestamp())
    except Exception:
        return None


def fetch_xmltv_bytes() -> bytes | None:
    for url in EPG_URLS:
        try:
            req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
            with urllib.request.urlopen(req, timeout=15, context=SSL_CTX) as resp:
                data = resp.read()
                if url.endswith(".gz") or data[:2] == b"\x1f\x8b":
                    data = gzip.decompress(data)
                if b"<tv" in data[:1000]:
                    print(f"[INFO] EPG fetched from {url} ({len(data)} bytes)")
                    return data
        except Exception as exc:
            print(f"[WARN] EPG fetch failed: {url} ({exc})")
    return None


def main() -> None:
    template = json.loads(TEMPLATE_PATH.read_text(encoding="utf-8"))

    alias_to_id: dict[str, str] = {}
    for grp in template["groups"]:
        if grp["id"] == "classic_drama":
            continue
        for ch in grp["channels"]:
            cid = ch["id"]
            for alias in [ch["name"], *ch.get("aliases", [])]:
                norm = normalize_name(alias)
                if norm:
                    alias_to_id[norm] = cid
                compact = alias.upper().replace("-", "").replace(" ", "")
                if compact.startswith("CCTV"):
                    alias_to_id[compact] = cid

    raw_xml = fetch_xmltv_bytes()
    if not raw_xml:
        print("[WARN] No EPG source reachable; keeping existing epg.json")
        return

    root = ET.fromstring(raw_xml)
    xml_id_to_our_id: dict[str, str] = {}
    for ch_elem in root.findall("channel"):
        xml_id = ch_elem.attrib.get("id", "").strip()
        if not xml_id:
            continue
        for dn in ch_elem.findall("display-name"):
            name = (dn.text or "").strip()
            if not name:
                continue
            our_id = match_channel_id(name, alias_to_id, [])
            if our_id:
                xml_id_to_our_id[xml_id] = our_id
                break

    now_sec = int(dt.datetime.now(dt.timezone.utc).timestamp())
    # 只保留前 6 小时到未来 42 小时，确保文件极小且支持跨零点展示
    win_start = now_sec - 6 * 3600
    win_end = now_sec + 42 * 3600

    programs_by_id: dict[str, list[dict]] = {}
    for prog in root.findall("programme"):
        xml_ch = prog.attrib.get("channel", "").strip()
        our_id = xml_id_to_our_id.get(xml_ch)
        if not our_id:
            continue
        s_sec = parse_xmltv_epoch(prog.attrib.get("start", ""))
        e_sec = parse_xmltv_epoch(prog.attrib.get("stop", ""))
        title = (prog.findtext("title") or "").strip()
        if not s_sec or not e_sec or not title or e_sec < win_start or s_sec > win_end:
            continue
        programs_by_id.setdefault(our_id, []).append({"s": s_sec, "e": e_sec, "t": title})

    for cid in programs_by_id:
        programs_by_id[cid].sort(key=lambda x: x["s"])

    updated_at = (dt.datetime.now(dt.timezone.utc) + dt.timedelta(hours=8)).strftime("%Y-%m-%d %H:%M CST")
    payload = {
        "updated_at": updated_at,
        "channels": programs_by_id,
    }
    text = json.dumps(payload, ensure_ascii=False, separators=(",", ":"))
    DIST_EPG_PATH.parent.mkdir(parents=True, exist_ok=True)
    DIST_EPG_PATH.write_text(text, encoding="utf-8")
    SEED_EPG_PATH.parent.mkdir(parents=True, exist_ok=True)
    SEED_EPG_PATH.write_text(text, encoding="utf-8")
    print(f"[INFO] wrote epg.json: {len(programs_by_id)} channels, {len(text) // 1024} KB")


if __name__ == "__main__":
    main()
