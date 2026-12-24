#!/usr/bin/env python3
"""
皮皮家族TV · 一键检索并添加经典电视剧轮播工具。
用法：
  python3 scripts/add_drama.py 庆余年
  python3 scripts/add_drama.py 人民的名义 --apply --year 2017
"""

from __future__ import annotations

import argparse
import json
import re
import ssl
import urllib.parse
import urllib.request
from pathlib import Path

from update_sources import probe_stream

ROOT = Path(__file__).resolve().parent.parent
TEMPLATE_PATH = ROOT / "sources" / "channels-template.json"
UPSTREAM_PATH = ROOT / "sources" / "upstream-sources.json"

USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"
SSL_CTX = ssl.create_default_context()
SSL_CTX.check_hostname = False
SSL_CTX.verify_mode = ssl.CERT_NONE
M3U8_URL_RE = re.compile(r"(https?://[^\s$#]+\.m3u8[^\s$#]*)")


def search_drama(keyword: str) -> list[dict]:
    upstream = json.loads(UPSTREAM_PATH.read_text(encoding="utf-8"))
    results = []
    for api in upstream.get("vod_apis", []):
        base_url = api.get("base_url", "")
        if not base_url:
            continue
        try:
            req = urllib.request.Request(base_url + urllib.parse.quote(keyword), headers={"User-Agent": USER_AGENT})
            with urllib.request.urlopen(req, timeout=10, context=SSL_CTX) as resp:
                data = json.loads(resp.read().decode("utf-8", errors="ignore"))
        except Exception as exc:
            print(f"[WARN] API {api.get('name')} failed: {exc}")
            continue

        for item in data.get("list") or []:
            best_eps = []
            for grp in str(item.get("vod_play_url", "")).split("$$$"):
                eps = [m.group(1) for seg in grp.split("#") if (m := M3U8_URL_RE.search(seg))]
                if len(eps) > len(best_eps):
                    best_eps = eps
            if len(best_eps) >= 10:
                results.append(
                    {
                        "api": api.get("name"),
                        "name": str(item.get("vod_name", "")).strip(),
                        "year": str(item.get("vod_year", "")).strip(),
                        "actor": str(item.get("vod_actor", ""))[:36],
                        "episodes": len(best_eps),
                        "sample_url": best_eps[0],
                    }
                )
        if results:
            break
    return results


def make_slug(name: str) -> str:
    # 生成简单稳定的 ascii id
    h = abs(hash(name)) % 100000
    ascii_part = re.sub(r"[^a-zA-Z0-9]+", "", name).lower()
    return f"drama_{ascii_part or h}"


def main() -> None:
    parser = argparse.ArgumentParser(description="检索经典剧全集 HLS 源并一键加入皮皮家族TV轮播模板")
    parser.add_argument("keyword", help="剧名关键词，如 庆余年")
    parser.add_argument("--year", default="", help="指定优先匹配的年份，如 2019")
    parser.add_argument("--exact", default="", help="精确匹配的剧名，留空默认取命中结果剧名")
    parser.add_argument("--id", dest="ch_id", default="", help="自定义频道 ID（可选）")
    parser.add_argument("--apply", action="store_true", help="将选中的剧直接写入 sources/channels-template.json")
    args = parser.parse_args()

    hits = search_drama(args.keyword)
    if not hits:
        print(f"未查到包含「{args.keyword}」且集数 >= 10 的 HLS 剧集。")
        return

    print(f"=== 检索到 {len(hits)} 个候选版本 ===")
    for idx, h in enumerate(hits, start=1):
        print(f"[{idx}] {h['name']} ({h['year']}) | {h['episodes']}集 | 主演: {h['actor']} | 来源: {h['api']}")

    chosen = hits[0]
    if args.exact:
        chosen = next((h for h in hits if h["name"] == args.exact), chosen)
    elif args.year:
        chosen = next((h for h in hits if h["year"] == args.year), chosen)

    ok, speed_kbps, _ = probe_stream({"url": chosen["sample_url"], "headers": {}}, timeout=5.0)
    print(f"\n抽检目标：{chosen['name']} ({chosen['year']}, {chosen['episodes']}集)")
    print(f"切片测活：{'PASS' if ok else 'FAIL'} ({speed_kbps:.0f} KB/s) -> {chosen['sample_url']}")

    if not args.apply:
        print("\n提示：确认版本正确后，加上 --apply 即可写入 sources/channels-template.json，随后运行 python3 scripts/update_sources.py 刷新云端源。")
        return

    template = json.loads(TEMPLATE_PATH.read_text(encoding="utf-8"))
    drama_group = next((g for g in template["groups"] if g["id"] == "classic_drama"), None)
    if not drama_group:
        raise RuntimeError("classic_drama group not found in channels-template.json")

    display_name = args.keyword
    ch_id = args.ch_id or make_slug(display_name)
    if any(c["name"] == display_name or c["id"] == ch_id for c in drama_group["channels"]):
        print(f"频道「{display_name}」已存在于模板中，跳过重复添加。")
        return

    drama_group["channels"].append(
        {
            "id": ch_id,
            "name": display_name,
            "aliases": [display_name, chosen["name"]],
            "keywords": [display_name],
            "vod_loop": {
                "query": args.keyword,
                "exact_name": chosen["name"],
                "prefer_year": chosen["year"],
                "must_contain": chosen["name"],
                "must_not_contain": [],
                "min_episodes": max(10, chosen["episodes"] - 5),
                "default_episode_sec": 2700,
            },
            "extra_live_urls": [],
            "worker_rooms": [],
        }
    )
    TEMPLATE_PATH.write_text(json.dumps(template, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"已写入 sources/channels-template.json -> 经典剧轮播 / {display_name} ({chosen['name']}, {chosen['year']})")


if __name__ == "__main__":
    main()
