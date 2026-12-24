# 皮皮家族TV (pp-tv) · 项目开发与运维指南

本仓库是个人自用的 Android TV 直播与经典剧轮播 App **「皮皮家族TV」**（包名 `com.xcgcode.pptv`），采用“客户端 + 零成本云端源测活 + GitHub Actions 自动编译签名发版”一体化架构。

## 关键目录

- `app/`：Android TV 客户端（Kotlin + Jetpack Compose + Media3 + DataStore）
  - `app/src/main/assets/seed_channels.json`：随包内置的离线全量频道源，确保冷启动 0 延迟有台可看
  - `app/src/main/java/com/xcgcode/pptv/ui/SplashOverlay.kt`：方案 B（暖光温馨家庭风）纯 GPU 4K 矢量 2 秒开屏页
  - `app/src/main/java/com/xcgcode/pptv/player/TvPlayerController.kt`：前置 302 探测、格式精准识别、无 IPv6 自动跳过、静默切线
  - `app/src/main/java/com/xcgcode/pptv/player/VirtualLoopEngine.kt`：经典剧 24 小时同步时间轴轮播引擎
  - `app/src/main/java/com/xcgcode/pptv/updater/AppUpdater.kt`：OTA 检查更新与国内镜像下载兜底
- `sources/`：
  - `channels-template.json`：央视、卫视与经典剧轮播定义（经典剧务必使用 `exact_name` + `prefer_year` + `must_not_contain` 防止误抓翻拍/短剧）
  - `upstream-sources.json`：上游公开 IPTV 源池与经典剧 VOD HLS 接口
  - `dist/channels.json` & `dist/live.m3u` & `dist/version.json`：自动发布产物
- `scripts/`：
  - `update_sources.py`：零依赖 Python 深度视频分片测活与发布脚本
  - `add_drama.py`：一键搜索、抽检切片并添加新经典剧轮播的 CLI 工具
- `worker/`：可选 Cloudflare Worker 边缘加速与动态轮播间 302 解析
- `docs/SOURCE_PLAYBOOK.md`：完整的找源方法论、测活流程、新增剧集 SOP 与避坑备忘

## 必读约束

1. **Git 身份隔离**：本仓本地 `user.name=xcg-code`、`user.email=1450152983@qq.com`，remote `origin` 使用独立 SSH 别名 `git@github-xcg:xcg-code/pp-tv.git`，禁止混入公司邮箱。
2. **源更新与客户端更新分离**：
   - 新增经典剧或调整上游直播源：只需修改 `sources/`、运行 `python3 scripts/update_sources.py`、同步 `app/src/main/assets/seed_channels.json` 后推送 `main` 即可，电视端刷新源立即生效，无需发新 APK。
   - 修改 `app/` 客户端代码：提交推送 `main` 后，打 `vX.Y.Z` tag 并推送，触发 GitHub Actions 使用 Secrets 固定签名编译并发布 Release，电视端可一键覆盖在线升级。
3. **新增经典剧前必须先核实正宗原版**：先执行 `python3 scripts/add_drama.py <剧名>` 检查年份/主演/集数并抽检分片，再写入模板。
4. **R8 混淆保护**：修改 `com.xcgcode.pptv.data` 模型时确保 `app/proguard-rules.pro` 持续保留该包所有类与枚举。
5. **交互底线**：自动切线必须 100% 静默，不得在播放界面直接展示底层错误码或“线路异常”技术文案。
