# 皮皮家族TV (pp-tv)

自用 Android TV / 电视盒子纯净直播 App，主打**开箱即用（免导入源）、频道收藏、央视/卫视频道、经典电视剧轮播（《亮剑》《甄嬛传》《知否》等）**，以及**零服务器成本的自动源保活 + 云端自动编译升级**。

## 核心特性

- **开箱即用**：内置主/备云端订阅源，首次启动自动拉取并缓存到本地；下次启动先读缓存秒开播，后台静默同步最新线路。
- **收藏优先**：选台抽屉首位固定「我的收藏」，遥控器长按确定键一键收藏/取消收藏；下次打开自动续播上次观看频道。
- **多线路静默容错与分运营商记忆**：每个频道支持最多 5 条线路，客户端内置咪咕官方 H.264 实时直连解析（无过期代理、三网互通），按当前网络（联通/移动/电信 IPv6 或 IPv4）智能排序并分运营商独立记忆最优源；首帧超时或播放中途卡顿超 6.5 秒自动静默切备用源。
- **端上 Debug 诊断能力**：设置内可开启左上角实时监控浮窗（终态域名 / 首帧耗时 / 缓冲秒数 / 编码器 / 卡顿与丢帧统计），并支持手机一键复制日志、电视端局域网二维码扫码导出日志。
- **经典剧轮播双引擎**：
  - 兼容公开轮播源 + Cloudflare Worker 实时 302 动态解析（解决虎牙/B站等平台轮播间 Token 过期问题）；
  - 客户端内置 `VirtualLoopEngine` 时间轴伪轮播引擎，未来接入自有剧集直链也能零转码 24 小时同步轮播。
- **电视端一键自更新**：GitHub Actions 发版后自动更新 `version.json`，电视端启动自动弹窗下载安装，告别 U 盘反复拷包。

## 遥控器快捷键

| 按键 | 功能 |
| :--- | :--- |
| `上 / 下`（或频道加减） | 切换上一台 / 下一台 |
| `左 / 右` | 直播台切换备用线路；经典剧轮播切换上一集 / 下一集 |
| `数字键 0–9` | 输入频道号直接跳转对应频道（约 1.3 秒自动跳转或按确定立即跳） |
| `确定 (OK)` | 打开选台与收藏抽屉（手机端点击屏幕） |
| `长按确定 (OK)`（选台列表内） | 收藏 / 取消收藏该频道 |
| `菜单 (Menu)` | 打开设置（收藏、刷新源与节目单、画面比例、多档经典剧纯净裁边、检查更新） |
| `返回 (Back)` | 关闭菜单或清空数字输入；主界面双击退出 |

## 快速上手（零成本跑通）

### 1. 首次触发源更新与云编译
1. 在 GitHub 仓库打开 `Settings -> Actions -> General -> Workflow permissions`，勾选 **Read and write permissions**。
2. 进入 `Actions` -> 运行 **`Update Live Sources`**，等待约 1~2 分钟自动生成最新 `sources/dist/channels.json`（含央视、卫视、经典剧轮播）。
3. 进入 `Actions` -> 运行 **`Build Android TV APK`**（勾选发布 Release），等待约 3~5 分钟即可在 `Releases` 或 `Artifacts` 下载 `pp-tv-v1.0.x.apk` 安装到电视或手机。

### 2. （推荐）配置免费 Cloudflare Worker 加速与动态轮播间
1. 登录 Cloudflare Dashboard -> `Workers & Pages` -> 创建 Worker，把 `worker/src/index.js` 粘贴进去部署（或在 `worker/` 目录执行 `npx wrangler deploy`）。
2. 在 GitHub 仓库 `Settings -> Secrets and variables -> Actions -> Variables` 新增变量：
   - Name: `PP_TV_WORKER_URL`
   - Value: `https://你的worker域名.workers.dev`（如有自定义域名绑定后国内访问更稳）。
3. 想给《亮剑》《甄嬛传》《知否》等绑定长期稳定的虎牙/B站轮播间时，在 `sources/channels-template.json` 对应频道的 `worker_rooms` 里填入房间号即可，例如：
   ```json
   "worker_rooms": [
     { "platform": "huya", "room_id": "11352915", "label": "虎牙轮播1" },
     { "platform": "bili", "room_id": "123456", "label": "B站轮播2" }
   ]
   ```

### 3. （可选）固定正式签名密钥（建议配一次，以后电视可直接覆盖升级）
本地生成一次 keystore（或用任意带 `keytool` 的机器）：
```bash
keytool -genkey -v -keystore release.jks -keyalg RSA -keysize 2048 -validity 10000 -alias pptv
base64 -w 0 release.jks
```
将结果填入 GitHub `Settings -> Secrets and variables -> Actions -> Secrets`：
- `SIGNING_KEYSTORE_BASE64`
- `SIGNING_STORE_PASSWORD`
- `SIGNING_KEY_ALIAS`
- `SIGNING_KEY_PASSWORD`

## 目录说明

- `app/`：Android TV 客户端（Kotlin + Jetpack Compose + Media3 + DataStore）
- `sources/channels-template.json`：频道分组与经典剧轮播模板（可随时增删频道/别名）
- `sources/upstream-sources.json`：上游公开直播源池
- `scripts/update_sources.py`：零依赖 Python 并发抓取与测活脚本
- `worker/`：Cloudflare Worker 边缘加速与轮播间 302 动态解析
- `.github/workflows/`：自动构建 APK 与每日定时更新直播源工作流
