# 皮皮家族TV · 直播源与经典剧轮播发现/测活运维手册

本文档沉淀「皮皮家族TV」寻找、清洗、深度测活及持续维护 **电视直播源（央视/卫视）** 与 **经典电视剧 24h 轮播源** 的完整流程与防坑经验。

---

## 一、两大类片源的获取原理

### 1. 央视频道 & 卫视频道（公开多源聚合 + 深度切片测活）

不依赖单一死链，而是通过 `sources/upstream-sources.json` 维护一个**多上游公共 IPTV 源池**，由 `scripts/update_sources.py` 自动完成 4 个阶段：

1. **上游源池选型标准**
   - 优先选择**长期通过 GitHub Actions 自动更新且公开 Raw 可拉取**的开源聚合源（如 `CCSH/IPTV`、`Guovin/iptv-api`、`suxuang/myIPTV`、`vbskycn/iptv`、`Kimentanm/aptv` 等）。
   - 同时覆盖 IPv4 与 IPv6 源池，但**默认优先将实测最快的 IPv4 线路排在前列**（兼容未开启 IPv6 的路由器/手机网络），并在末尾补充 1~2 条 IPv6 高清备用线路。
2. **频道名称归一化与归类**
   - `sources/channels-template.json` 定义标准频道名与常见别名（如 `CCTV1` / `CCTV-1综合` / `中央一台` 统一归并到 `CCTV-1 综合`），并对 CCTV 做精确数字匹配，防止 `CCTV1` 误匹配 `CCTV10`。
3. **深度视频分片测活（核心质量门禁）**
   - 普通 HTTP 状态码检查很容易放进“返回 200 的 HTML 错误页”或“m3u8 列表 200 但里面 ts 分片 404/卡死”的假活源。
   - `scripts/update_sources.py` 的 `probe_stream()` 会：
     - 过滤黑名单与 `Content-Type: text/html`、`video/mp4`、`ftyp` 静态广告片等假流；
     - 对 HLS（`#EXTM3U`）继续向下解析（最多 2 层），**持续下载第一个 `.ts`/`.m4s` 视频分片最多 512KB 测真实吞吐带宽（KB/s / Mbps）**，按带宽降序淘汰“首包快但看 3 秒就卡”的小水管；
     - 每个频道保留实测带宽最高的 IPv4 线路 + 2 条三大运营商官方 IPv6 高清大带宽线路；客户端支持智能双栈调度（设备有 IPv6 优先走运营商官方 IPv6 大带宽源，无 IPv6 自动跳过直走最高带宽 IPv4）。
4. **定时自动保活**
   - `.github/workflows/update-sources.yml` 每天北京时间 06:00 与 18:00 自动执行 `scripts/update_sources.py`，将最新 `sources/dist/channels.json` 提交回 `main`；客户端启动时自动同步。

---

### 2. 经典电视剧 24h 轮播（为什么放弃“野直播间”改用时间轴伪轮播）

#### 踩坑总结
- 虎牙/斗鱼/YY 的经典剧 24h 轮播间属于第三方挂机推流，面临**主播下播、版权封房（如《甄嬛传》极难常驻）、中转代理超时、FLV/HLS 无后缀跳转**等问题，稳定性天然有天花板。

#### 终版稳定方案：全集高清 HLS + 客户端 `VirtualLoopEngine`
1. **源获取**：从 `sources/upstream-sources.json` 中配置的 AppleCMS 标准 JSON 接口（`vod_apis`）按剧名检索全集 `.m3u8` 清单。
2. **防抓错原版（关键防呆）**：
   - 同名短剧/翻拍/续集极多（例如搜《知否知否》会命中同名短剧、搜《雪豹》会命中 2014 翻拍、搜《潜伏》会命中《潜伏在黎明之前》、搜《琅琊榜》会命中《风起长林》）。
   - 因此模板字段支持 `exact_name`（精确剧名）、`prefer_year`（原版年份）、`must_not_contain`（排除词）与 `min_episodes`（最低集数），并按集数数字升序重排（修正部分接口倒序返回）。
3. **真切片抽检**：生成配置前自动抽检第 1 集与中间集的真实 HLS 视频分片，确认 200 OK 且低延迟后才写入 `channels.json`。
4. **客户端 24h 同步轮播**：
   - 客户端 `VirtualLoopEngine` 根据固定基准时间 `epoch_sec` 与当前时间戳，计算 `(now - epoch) % totalDuration`，自动 `seekTo` 到当前应该播的“第 N 集第 M 秒”，播完无缝接下一集，且支持遥控器**左右键直接切上下集**。
   - 若未来某集偶发异常，自动切下一集或无缝降级到备用的真实直播轮播流。

---

## 二、常用维护操作 SOP

### 1. 新增一部经典电视剧轮播（最快 1 分钟，无需重装 App）

```bash
cd ~/project/person/pp-tv

# 第一步：检索候选版本并抽检切片（核对年份、主演、集数，防翻拍/短剧）
python3 scripts/add_drama.py 庆余年

# 第二步：确认无误后加 --apply 写入模板（可附带 --year 2019 指定原版）
python3 scripts/add_drama.py 庆余年 --year 2019 --apply

# 第三步：执行全量测活刷新 sources/dist/channels.json
python3 scripts/update_sources.py

# 第四步：推送到 GitHub（无需重新编译 APK！）
cp sources/dist/channels.json app/src/main/assets/seed_channels.json
git add sources/ app/src/main/assets/seed_channels.json
git commit -m "feat(sources): add 庆余年 classic drama loop"
git push origin main
```

推送后，电视打开 App -> **「设置与更新 -> 立即刷新云端直播源」**（或重开一次 App）即可立刻看到新剧。

### 2. 新增或替换上游 IPTV 直播源池
1. 在 GitHub 搜索维护活跃的开源 IPTV 仓库（关键词如 `iptv m3u ipv4`、`iptv-api`、`ChinaIPTV`），确认 Raw 链接返回有效 M3U/TXT。
2. 追加到 `sources/upstream-sources.json` 的 `feeds` 数组。
3. 运行 `python3 scripts/update_sources.py` 验证抓取条数与测活通过率后提交推送。

### 3. 发版与电视端一键在线升级（OTA）
- 仅更新频道源/新增剧集：**只需 push `main`**，无需发新版 APK。
- 修改了 Android 客户端代码（UI / 播放器 / 功能）：
  ```bash
  git tag v1.x.y
  git push origin main v1.x.y
  ```
- GitHub Actions 会自动使用 Secrets 里的固定签名证书打包 Release APK、发布 Release、更新 `sources/dist/version.json`。电视端打开会自动弹窗（或在设置中点「检查应用更新」）直接覆盖升级，收藏不会丢失。

---

## 三、已踩过的核心工程坑（避坑备忘）

1. **不要将 `cdn.jsdelivr.net@main` 放首位**：其边缘节点对 `@main` 分支文件可能长期滞留旧缓存；客户端现已优先走 `gh-proxy.com` + `raw.githubusercontent.com` 实时拉取，并内置 `assets/seed_channels.json` 离线全量兜底。
2. **Release 开启 R8 混淆必须保留序列化数据模型与枚举**：`app/proguard-rules.pro` 必须完整 `-keep class com.xcgcode.pptv.data.** { *; }`，否则 `ChannelMode` 枚举被裁剪会导致 JSON 反序列化静默失败。
3. **无扩展名的 302 跳转直播流必须前置预解析**：Media3 `DefaultMediaSourceFactory` 对无 `.m3u8` 后缀的跳转链接容易误判格式；`TvPlayerController` 已内置 OkHttp 302 前置探测与 `#EXTM3U` 魔数识别，精准指定 `MimeTypes.APPLICATION_M3U8`。
4. **本地推 GitHub 若 22 端口丢包**：`~/.ssh/config` 的 `github-xcg` 已配置通过 `ssh.github.com:443` + HTTP CONNECT 代理隧道推送。
5. **纯音频流、Flash 与跨台同广告占位流清洗**：`sources/upstream-sources.json` 维护 `blacklist_patterns` 拉黑 `/audio/` 纯音频伴音、`.swf`、已知咪咕防盗链循环广告野站等；同时 `update_sources.py` 内置**跨频道同流自动封杀**——若 2 个及以上不同频道 302 跳转到了同一个终态 URL，自动判定为停播/插播广告占位片并全库剔除。
