# Spider — AI Agent 开发与协作规范

> 本文档是 AI 编程助手（如 Antigravity / Claude / Cursor 等）参与 Spider 项目开发时的**最高指令准则**。请务必完整阅读并严格遵守。

---

## 1. 真实项目定位（重要 · 拒绝幻想）

- **技术栈**：**Android 原生工程**（Kotlin 1.9+、Android View/XML 布局、Room 数据库、Kryo 序列化、Goroutine/JNI）。
- **零 Flutter 代码**：请勿生成任何 Dart、Flutter、Riverpod、Hive 代码，本项目是 100% Android 原生工程。
- **内核**：sing-box neko fork（Go 1.23+），通过 `Spider-android/libcore/` 使用 `gomobile` 编译产出 `app/libs/libcore.aar`。
- **UI 架构**：Android View/XML 架构（**零 Jetpack Compose**）。主界面由自研 Canvas 自绘组件 `TopologyView` 驱动。

---

## 2. 核心代码树索引

```
Spider-android/app/src/main/java/
├── io/nekohasekai/sagernet/
│   ├── SagerNet.kt              # Application 入口
│   ├── bg/                      # 后台服务层 (VpnService, BaseService, 流量监控)
│   ├── database/                # 数据库层 (Room, SagerDatabase, ProxyEntity, Kryo)
│   ├── fmt/                     # 协议生成器与配置解析 (ConfigBuilder.kt, 各协议 Bean)
│   └── ui/                      # 界面层
│       ├── MainActivity.kt      # 单 Activity 宿主
│       ├── TopologyFragment.kt  # 拓扑主页 (事件分发、浮层、顶栏控制)
│       ├── topology/            # ★ 拓扑可视化引擎核心
│       │   ├── TopologyView.kt          # 自绘主 Canvas (背景、连线、卡片、命中检测)
│       │   ├── TopologyParticleView.kt  # 独立粒子动效 View (高帧率刷新，隔离卡片重绘)
│       │   ├── TopologyModel.kt         # 拓扑快照数据结构 (TopologySnapshot)
│       │   ├── TopologyLayout.kt        # 几何坐标预计算 (Unit 换算)
│       │   ├── TopologyEdges.kt         # 贝塞尔连线与避障算法
│       │   ├── RuleSignature.kt         # 读侧复刻内核规则，反查流量归属
│       │   └── ClashApiClient.kt        # 轮询 :9090 Clash API 实时连接与规则
│       └── SettingsPreferenceFragment.kt # 设置面板
└── moe/matsuri/nb4a/
    └── NativeInterface.kt       # JNI 桥接层 (Kotlin ↔ Go 内核通信)
```

---

## 3. 开发约束与红线规范

### 3.1 品牌约束（字节级不变）
- [strings.xml](file:///d:/workspace/Spider/Spider-android/app/src/main/res/values/strings.xml) 中的 `app_name` 必须保持为 `"Spider"`。
- 启动图标（`mipmap-*/ic_launcher*.png`）为项目品牌资产，禁止覆盖或移除。

### 3.2 拓扑自绘引擎原则
1. **统一标尺换算**：所有物理坐标必须使用 `TopologyLayout.Unit(w/366f, h/820f)` 统一换算，禁止硬编码像素值。
2. **禁止在 `onDraw` 中计算布局**：所有卡片和连线坐标必须在 `relayout()` 中一次性算好，`onDraw` 只负责绘制静态 DisplayList。
3. **粒子必须是独立 View**：卡片包含文字测量，粒子动效只能在 [TopologyParticleView.kt](file:///d:/workspace/Spider/Spider-android/app/src/main/java/io/nekohasekai/sagernet/ui/topology/TopologyParticleView.kt) 自身重绘，严禁让粒子触发主图重绘。
4. **读侧规则匹配**：严禁侵入内核修改配置标记，所有规则反查统一通过 [RuleSignature.kt](file:///d:/workspace/Spider/Spider-android/app/src/main/java/io/nekohasekai/sagernet/ui/topology/RuleSignature.kt) 完成。

### 3.3 模块分层与整洁代码
- UI 交互代码禁止直接发起阻塞型底层 I/O；
- 业务层禁止持有 Activity 或 View 的强引用；
- 修改配置文件生成逻辑（[ConfigBuilder.kt](file:///d:/workspace/Spider/Spider-android/app/src/main/java/io/nekohasekai/sagernet/fmt/ConfigBuilder.kt)）时，必须确保向前兼容，不得破坏旧协议结构。

---

## 4. 常用构建与验证命令

```powershell
# 进入 Android 工程目录
cd Spider-android

# 编译验证 Kotlin 代码
.\gradlew.bat :app:compileOssDebugKotlin

# 打包日常调试 APK
.\gradlew.bat :app:assembleOssDebug
```
