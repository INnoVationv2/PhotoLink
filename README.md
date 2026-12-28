# SonyLink

专为 **Sony A7C II (ILCE-7CM2)** 打造的极简 **Android 手机看图伴侣**（采用 Readest Dark Slate 极简视觉设计）。

## 核心特性（v1）

- **双通道严格互斥连接（单相机模式）**：
  - **无线 Wi-Fi（固定 IP 热点 + 内置 FTP）**：App 启动自动创建固定 `192.168.49.1` 热点（`DIRECT-SL-SonyLink`），相机终身只配一次；拍完 1 秒自动推入相册，拍完随手关相机电源也能在手机离线 0 秒放大看原图。
  - **USB-C 有线（MTP）**：插线 1 秒扫描整张 SD 卡缩略图，按需点击「显示原图」下载完整 3300 万像素 JPEG。
  - 任一通道连通后立即停止另一通道检测；相机断开超 3 分钟且 App 在后台时自动休眠热点，零后台常驻耗电。
- **广色域与 3300 万像素瓦片级无损验焦**：
  - 开启 Android `wideColorGamut` 并保留 JPEG 内嵌 ICC 色彩空间（sRGB / Display P3 / AdobeRGB）；单击进入 `#000000` 纯中性黑沉浸校色。
  - 基于 `BitmapRegionDecoder` 瓦片分块解码，1:1 原始像素验焦不闪退、不假糊。
- **最小化收藏夹（❤）与防撑爆缓存**：
  - 自动过滤 `.ARW`（RAW），仅展示 JPEG；
  - 未下原图点❤存缩略图，已下原图点❤存原图；后续加载原图时自动静默升级收藏画质；
  - 离线收藏夹永久保留并显示原文件名（`DSC01234.JPG`），临时缓存默认上限 2 GB 自动滚动淘汰。

详细需求与架构说明见 [docs/PRD.md](docs/PRD.md)。

## 编译与安装

```bash
./gradlew testDebugUnitTest assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```
