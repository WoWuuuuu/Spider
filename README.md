# Spider

Spider 是一个基于 **sing-box 内核**与 **NekoBox 架构骨架**的高性能 Android 代理客户端。项目最大的特色是自研了原生自绘的 **Topology 拓扑可视化引擎**，直观展示实时流量从入站应用、分流规则到出站节点的流转状态。

---

## ✨ 核心特性

- 🌐 **Topology 拓扑可视化**：基于纯原生 Canvas 自绘（非 WebView / 非 Compose），提供流畅的 60fps 动态连线与光流粒子动效，实时呈现连接、规则匹配与节点流向。
- ⚡ **高性能核心**：由 Go 语言编写的 sing-box 内核驱动（neko fork，版本 `1.12.19-neko-1`），通过 `libcore.aar` 本地编译集成，兼具低功耗与高并发表现。
- 🛡️ **全面协议支持**：Shadowsocks, VMess, VLESS, Trojan, Hysteria 2, TUIC, WireGuard, SSH 等主流现代通用代理协议。
- 🔀 **精细分流与规则管理**：内置基于 GeoIP / GeoSite 与自定义规则的智能分流系统，支持针对单应用的代理配置。
- 📊 **Clash API 实时透传**：通过本地 `:9090` Clash API 回读活跃连接与规则命中数据，与拓扑图双向联动。

---

## 🏗️ 架构概览

```
Spider (Android)
├── UI 界面层 (View / XML)
│   ├── TopologyFragment / TopologyView (自绘拓扑图 + 独立粒子层)
│   └── 设置 / 规则管理 / 应用代理
├── 业务逻辑层 (Kotlin)
│   └── 订阅解析 · 节点管理 (Room + Kryo) · VpnService 后台服务
├── JNI 桥接层 (NativeInterface)
└── 内核层 (libcore.aar)
    └── sing-box (neko fork) 源码链接编译
```

详细的架构分层、数据流图及拓扑实现机制请参阅 [docs/spider-architecture.md](file:///d:/workspace/Spider/docs/spider-architecture.md)。

---

## 🛠️ 构建指南

### 环境要求
- **Android SDK**：API Level 34+ (支持 Android 8.0+)
- **JDK**：OpenJDK 17
- **Go**：Go 1.23+（仅在重新编译内核 `libcore.aar` 时需要）

### 编译 Android APK
```powershell
cd Spider-android

# 编译日常调试包
.\gradlew.bat :app:assembleOssDebug

# 产物位置：Spider-android/app/build/outputs/apk/oss/debug/
```

### 编译/更新 Go 内核 (libcore)
如果需要同步修改 Go 内核代码或升级 sing-box 版本：
```bash
cd Spider-android/libcore

# 编译内核并自动更新产物至 app/libs/libcore.aar
./build.sh
```

---

## 📜 品牌与设计规范

- 软件应用名称严格固定为 `Spider`；
- 图标采用自研的品牌启动图标（包含各密度适配），禁止任意替换。

---

## 📄 开源与致谢

Spider 汲取并继承了优秀的开源社区项目：
- [sing-box](https://github.com/SagerNet/sing-box) - SagerNet 出品的高性能通用代理平台
- [NekoBoxForAndroid](https://github.com/MatsuriDayo/NekoBoxForAndroid) - Android 客户端通用框架
