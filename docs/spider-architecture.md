# Spider 综合技术与架构指南

> 版本：2026-09-20 整合终版  
> 范围：工作区根目录 + Android 子工程（`Spider-android/`）+ Go 内核层（`libcore/`、`sing-box-matsuri/`）  
> 读者：维护者 / Reviewer / 开发者 / AI 编码助手  
> 状态：**唯一权威技术真相来源（Single Source of Truth）**，已全面整合历史架构、拓扑可视化实现、内核依赖与升级手册。

---

## 1. 项目定位与血统演进

Spider 是一个基于 **sing-box 内核**的高性能 Android 代理客户端。项目自研了原创的 **Topology 拓扑可视化 NewUI**，底层架构经历了重要演进。

```
官方 sing-box（SagerNet，Go 内核，本身无 UI）
│
├── 内核线 A：官方 SagerNet/sing-box
│     └── 客户端 SFA（sing-box-for-android）
│           包名 io.nekohasekai.sfa · Jetpack Compose · 扁平 Profile
│           ← Spider 第一代基于此（≤ 2026-08-27 上午，已废除）
│
└── 内核线 B：MatsuriDayo/sing-box（neko fork）
      │   相对官方多出：nekoutils 钩子 / boxapi / command_clash_mode
      └── 客户端 NekoBox for Android（NB4A）
            包名 io.nekohasekai.sagernet · View/XML · ProxyEntity Bean · Kryo
            ← Spider 第二代基于此（2026-08-27 晚整体切换，当前稳定基线）
```

### 1.1 决定性演进历史
- **2026-08-27 提交 `76b4e2d`**：
  将 Android 代码库整体迁移至 **NekoBox v1.4.2**，全面清除旧版 SFA（Compose）代码，确立了当前基于 **View/XML + Kryo + libcore.aar** 的工程基线。
- **2026-09 提交 `6f8c1d3` ~ `05a29af`**：
  落地原创 **Topology 拓扑图 NewUI**，彻底移除旧版左侧抽屉（`DrawerLayout`）、旧版底部 FAB 纸飞机与顶部仪表盘，主页由 [TopologyFragment](file:///d:/workspace/Spider/Spider-android/app/src/main/java/io/nekohasekai/sagernet/ui/TopologyFragment.kt) 全权接管。

### 1.2 当前架构实证
| 维度 | 实际实现 | 说明 |
| :--- | :--- | :--- |
| **代码包名** | `io.nekohasekai.sagernet` | 源码位于 `Spider-android/app/src/main/java/io/nekohasekai/sagernet` |
| **Application 类** | [SagerNet.kt](file:///d:/workspace/Spider/Spider-android/app/src/main/java/io/nekohasekai/sagernet/SagerNet.kt) | 应用单例入口、初始化及生命周期管理 |
| **应用 ID** | `moe.nb4a`（调试包为 `moe.nb4a.newui`） | 配置于 `nb4a.properties` 与 `app/build.gradle.kts` |
| **UI 架构** | **View/XML + 自绘 Canvas** | **零 Compose 依赖**，主页为高性能自绘 `TopologyView` |
| **数据持久化** | **Room + Kryo** 序列化 | 代理节点以 `ProxyEntity` 存储，复杂协议由 Kryo 二进制序列化 |
| **内核接入** | `libcore.aar` 动态桥接 | 通过 [NativeInterface.kt](file:///d:/workspace/Spider/Spider-android/app/src/main/java/moe/matsuri/nb4a/NativeInterface.kt) 与 Go JNI 交互 |

---

## 2. 整体分层架构

```mermaid
flowchart TB
    subgraph UI_LAYER["界面层 (Android View / XML)"]
        TOPO["Spider 原创拓扑可视化<br/>(TopologyView · 自绘 Canvas + 独立粒子层)"]
        SETTINGS["设置面板 / 路由管理 / 应用分流<br/>(SettingsPreferenceFragment / RouteSettings)"]
    end

    subgraph BIZ_LAYER["业务逻辑层 (NekoBox v1.4.2 骨架)"]
        BIZ["订阅解析 · 节点调度 · 状态监控<br/>(GroupUpdater · ProfileManager · SagerDatabase)"]
    end

    subgraph BRIDGE_LAYER["JNI 桥接层"]
        BRIDGE["NativeInterface (Kotlin ↔ Go)<br/>(moe.matsuri.nb4a.NativeInterface)"]
    end

    subgraph CORE_LAYER["内核层 (libcore.aar)"]
        CORE["sing-box 引擎 (neko fork, 1.12.19-neko-1)<br/>(nekoutils 钩子 · boxapi · clashapi)"]
    end

    subgraph OS_LAYER["系统底层"]
        VPN["Android VpnService<br/>(TUN 虚拟网卡 · 流量截获与路由)"]
    end

    TOPO <-->|"Clash API (:9090 回读实时连接/规则)"| CORE
    TOPO --> BIZ
    SETTINGS --> BIZ
    BIZ --> BRIDGE
    BRIDGE --> CORE
    CORE --> VPN
```

---

## 3. 核心功能：Spider Topology 拓扑可视化引擎

拓扑主页（[TopologyFragment](file:///d:/workspace/Spider/Spider-android/app/src/main/java/io/nekohasekai/sagernet/ui/TopologyFragment.kt)）是 Spider 最核心的差异化自研功能。它采用**纯原生自绘**方案（无 WebView、无 Compose、无第三方图表库），在真机上实现了 60fps 流畅渲染。

### 3.1 模块职责矩阵
| 模块 | 文件 | 职责说明 |
| :--- | :--- | :--- |
| **交互编排** | [TopologyFragment.kt](file:///d:/workspace/Spider/Spider-android/app/src/main/java/io/nekohasekai/sagernet/ui/TopologyFragment.kt) | 顶栏状态、分组下拉、出口弹窗、手势分发、配置重载 |
| **主绘制层** | [TopologyView.kt](file:///d:/workspace/Spider/Spider-android/app/src/main/java/io/nekohasekai/sagernet/ui/topology/TopologyView.kt) | 重写 `onDraw`：绘制三层背景、层标签、静态贝塞尔连线、卡片 |
| **独立粒子层** | [TopologyParticleView.kt](file:///d:/workspace/Spider/Spider-android/app/src/main/java/io/nekohasekai/sagernet/ui/topology/TopologyParticleView.kt) | **独立 View 浮层**：专职每帧更新光流粒子，避免触发卡片文字重排测量 |
| **数据装配** | [TopologyModel.kt](file:///d:/workspace/Spider/Spider-android/app/src/main/java/io/nekohasekai/sagernet/ui/topology/TopologyModel.kt) | 将 Clash API 实时连接与 Room 数据库合并为 `TopologySnapshot` |
| **规则串重建** | [RuleSignature.kt](file:///d:/workspace/Spider/Spider-android/app/src/main/java/io/nekohasekai/sagernet/ui/topology/RuleSignature.kt) | 在读侧复刻内核规则序列化，将 `/connections` 流量反查归属到具体规则 |
| **几何布局** | [TopologyLayout.kt](file:///d:/workspace/Spider/Spider-android/app/src/main/java/io/nekohasekai/sagernet/ui/topology/TopologyLayout.kt) | 纯 Kotlin 布局预计算（`placeScattered` / `placeArc`） |
| **连线走廊** | [TopologyEdges.kt](file:///d:/workspace/Spider/Spider-android/app/src/main/java/io/nekohasekai/sagernet/ui/topology/TopologyEdges.kt) | 贝塞尔曲线平滑、走廊防遮挡变道及入口避障计算 |
| **Clash 客户端** | [ClashApiClient.kt](file:///d:/workspace/Spider/Spider-android/app/src/main/java/io/nekohasekai/sagernet/ui/topology/ClashApiClient.kt) | 轮询内核 `:9090/connections` 与 `/rules`，密封接口不抛异常 |
| **设计配色** | [TopologyColors.kt](file:///d:/workspace/Spider/Spider-android/app/src/main/java/io/nekohasekai/sagernet/ui/topology/TopologyColors.kt) | 三层语义配色与暗色主题规范 |

### 3.2 端到端数据与渲染流水线
```
 1. 数据获取 (IO 调度器)
    内核 Clash API (:9090)  ──>  /connections (当前活跃连接、传输量、规则标签)
    Room 数据库 (DAO)       ──>  allRules() 规则表 + proxyDao 全部节点

 2. 装配快照 (Default 调度器)
    TopologyRepository.load()
      ├─ 按 host 聚合连接 ──────> ① 入站芯片 (最多 22 个)
      ├─ 过滤有效规则 ──────────> ② 规则卡片 (最多 5 张，溢出折叠)
      ├─ 解析当前出口节点 ──────> ③ 出站卡片 (最多 3 张)
      └─ RuleSignature 匹配 ───> 构建 ① → ② 映射关系
      ==> 生成不可变的 TopologySnapshot

 3. 布局预计算 (主线程，单次执行)
    TopologyView.setSnapshot()  ──>  relayout() (绝对不放在 onDraw 中计算！)
      ├─ 计算卡片与芯片物理位置 (基于标准 Unit(w/366f, h/820f))
      ├─ 计算贝塞尔连接路径并生成曲线段
      └─ 将路径段推给 TopologyParticleView

 4. 双层渲染
    底层 TopologyView        ──> 绘制层背景、标签、连线与文本卡片 (静态 DisplayList)
    顶层 TopologyParticleView ──> 仅 invalidate 粒子坐标 (高刷新率，极低 CPU/GPU 开销)
```

### 3.3 关键设计约束
1. **统一标尺单位**：所有坐标使用 `TopologyLayout.Unit(w/366f, h/820f)` 相对比例换算，禁止在局部硬编码绝对像素。
2. **粒子分层隔离**：由于卡片包含 `TextUtils.ellipsize` 文字测量，粒子动画必须由独立叠加的 View 渲染，确保卡片层不发生无谓重绘。
3. **读侧重建规则**：Clash API 的规则回读文本不带数据库 ID，通过 `RuleSignature.kt` 在读取侧精确模拟内核的规则字段拼接，实现零侵入反查。

---

## 4. 内核层与 neko Fork 依赖

### 4.1 构建依赖链
工程不依赖任何外部预编译黑盒，内核完全通过本地 Go 源码链接并由 gomobile 打包：

```
sing-box-matsuri/  (neko fork, 1.12.19-neko-1)  ─┐
libneko/           (网络与测速工具库)             ─┼─ replace ─→ libcore/ ──gomobile bind──→ libcore.aar
gomobile-src/      (Go 跨平台绑定链)              ─┘                              ↓
                                                                      app/libs/libcore.aar
                                                                               ↓
                                                                      Gradle 打包 → APK
```

`Spider-android/libcore/go.mod` 中的关键 `replace` 配置：
```go
replace github.com/matsuridayo/libneko => ../../libneko
replace github.com/sagernet/sing-box   => ../../sing-box-matsuri
replace github.com/sagernet/gomobile   => ../../gomobile-src
```

### 4.2 neko 相对官方内核的改动点与 Spider 实际使用情况
| neko 改动点 | 涉及源码 | Spider 实际使用情况 |
| :--- | :--- | :--- |
| **selector 节点切换钩子** | `nekoutils/callback.go`<br/>`protocol/group/selector.go` | ✅ **深度在用**：在 [NativeInterface.kt:84-104](file:///d:/workspace/Spider/Spider-android/app/src/main/java/moe/matsuri/nb4a/NativeInterface.kt#L84-L104) 中响应切换、重置连接并广播通知 |
| **geoip/geosite 规则通道** | `nekoutils/srs.go`<br/>`route/rule/rule_set_local.go` | ✅ **深度在用**：`libcore/geoip.go`、`geosite.go` 规则源注入 |
| **boxapi 流量与测速** | `boxapi/` (自建模块) | ✅ **深度在用**：测速服务及后台流量循环轮询 |
| **DoNotSelectInterface** | `common/dialer/default.go` | ✅ **在用**：`libcore/box.go:32` 强制指定防环路标志 |
| **command_clash_mode** | `experimental/libbox/command_clash_mode.go` | ❌ **未被使用**：Kotlin 端与 libcore 均零引用 |

---

## 5. 内核升级操作手册

> **核心原则**：内核升级本质是**切换 `sing-box-matsuri/` 的 Git commit/分支**，**不要修改** `libcore/go.mod` 中的版本号占位符（`v1.0.0 // replaced`）。

### 5.1 升级执行步骤
```bash
# 1. 进入内核源码目录，拉取并切换至 neko 最新的稳定分支
cd /d/workspace/Spider/sing-box-matsuri
git fetch origin
git checkout 1.12.x
git pull
git log -n 3 --oneline        # 确认目标版本 (如 x.y.z-neko-1)

# 2. 同步 libneko 依赖库 (若有对应更新)
cd ../libneko
git fetch origin
git pull

# 3. 重新编译内核 (产出 libcore.aar 并自动覆写到 app/libs/)
cd ../Spider-android/libcore
./init.sh                     # 首次构建或 gomobile 缓存失效时执行
./build.sh                    # 编译产物自动拷贝至 Spider-android/app/libs/libcore.aar

# 4. 回到 Android 工程打包
cd ..
./gradlew.bat :app:assembleOssDebug
```

### 5.2 配置格式版本兼容说明
升级内核跨越大版本时，需在 [ConfigBuilder.kt](file:///d:/workspace/Spider/Spider-android/app/src/main/java/io/nekohasekai/sagernet/fmt/ConfigBuilder.kt) 中核对配置字段变更：
- **DNS Server 格式**：1.12+ 采用 `address` / `port`；1.14+ 推荐使用 `domain_resolver` 及新版 DNS rule 语法。
- **Rule Set 格式**：新版优先使用独立 `rule_set` 结构体，替代旧版内嵌 inline 规则。

---

## 6. 品牌红线与开发规约

为保证软件的品牌一致性与稳定性，在任何日常维护、重构与功能迭代中，**绝对禁止**触碰以下红线：

1. **品牌名称字节级不变**：
   [strings.xml](file:///d:/workspace/Spider/Spider-android/app/src/main/res/values/strings.xml) 第 3 行必须保持：
   ```xml
   <string name="app_name" translatable="false">Spider</string>
   ```
   **各语言目录一致性**：`values` / `values-fa` / `values-ru` / `values-uk` 四处都有 `app_name`，
   必须全部带 `translatable="false"`（否则翻译会改掉品牌名）。
   `values-zh-rCN` / `values-zh-rTW` 故意不定义，直接回退到默认值。

   **调试包显示名**：`src/debug/AndroidManifest.xml` 把 `android:label` 覆盖为 `Spider New`，
   目的是让调试包在桌面上与正式包区分开。该文件只影响 debug 变体，release 不受影响。
   用清单属性而非 `src/debug/res/values/strings.xml` 的原因：资源覆盖只在默认语言下生效，
   波斯语 / 俄语 / 乌克兰语系统上会被语言目录再盖回去。
2. **启动器图标不可替换**：
   `res/mipmap-{hdpi,mdpi,xhdpi,xxhdpi,xxxhdpi}/ic_launcher.png` 与 `ic_launcher_round.png` 必须保持现有设计。
3. **架构边界约束**：
   - **UI 层**（`ui/`）：纯负责渲染与交互，禁止直接发起底层网络 I/O 或直接修改数据库；
   - **业务层**（`bg/`、`fmt/`）：禁止持有任何 UI Context 或 View 强引用；
   - **拓扑自绘隔离**：TopologyView 内部命中判定只响应点击对象，不向外滥发事件；粒子更新严禁引起卡片层重新布局。

---

## 7. 已下线功能：路由规则中的「按应用」条件

**决策**：路由页（`res/xml/route_preferences.xml`）不再提供「应用」字段，规则不再支持 `packages` 条件。

**原因**：内核侧只要**存在任意一条**带进程类条件（`package_name` / `user_id` / `process_*` / `user`）的规则，
就会把「进程查找」这个开关**全局打开**（`route/router.go:57` 的 `needFindProcess`），
此后**每个新连接**都要同步做一次 `ConnectivityManager.getConnectionOwnerUid()` 系统调用；
又因为 TUN 入站会先走一遍 `PreMatch` 再走 `RouteConnection`，实际是**每条连接查两次**。
而这个能力唯一的不可替代场景是「按 App 指定出口」，属于小众需求，不值得让所有连接背这个成本。

**替代方案**：需要按 App 分流，一律使用「分应用代理」页（`ui/AppManagerActivity`）——
它走 `VpnService.Builder.addAllowedApplication / addDisallowedApplication`，
由操作系统在隧道入口过滤，**零额外成本**。

**改动清单**：
- `res/xml/route_preferences.xml`：移除 `routePackages` 项
- `ui/RouteSettingsActivity.kt`：移除 `packages` 读写、`EXTRA_PACKAGE_NAME`、`init(packageName)`
- `fmt/ConfigBuilder.kt`：移除 `packages → user_id` 生成逻辑
- 删除 `ui/AppListActivity.kt`、`widget/AppListPreference.kt`、`res/layout/layout_app_list.xml`、
  `res/menu/app_list_menu.xml` 及 manifest 声明
- `Constants.ROUTE_PACKAGES` / `DataStore.routePackages` 移除

**⚠ 旧数据处理（重要）**：
`RuleEntity.packages` 数据库列**故意保留**（避免 Room 迁移与备份不兼容），但
`ConfigBuilder` 对 `packages` 非空的规则采取 **整条跳过 + 打日志**，而不是丢弃该条件。
原因：丢弃条件会把「只有这个 App 走代理」悄悄放大成「所有流量都走代理」，属于危险的行为变更。
用户若看到旧规则不再生效，需要在路由页删除后重建。

**文档边界**：本项改动不涉及内核，`sing-box-matsuri` 无需同步，升级内核时不需要重新适配。

---

## 8. 已知缺陷：WiFi 规则（`wifi_ssid` / `wifi_bssid`）在 Android 上永远不命中

**结论**：路由规则里的 WiFi 条件目前是**死功能**，永远拿不到 SSID，因此永不匹配。已确认，暂不修复。

**断链位置**（三处，缺一不可）：

1. 内核侧 `route/network.go:379` 的 `NetworkManager.WIFIState()` 返回的是**缓存字段** `r.wifiState`；
   该字段只在 `route/network.go:455`（默认网卡变化回调）里通过 `UpdateWIFIState()` 刷新。
2. Android 侧 `libcore/platform_box.go:87` 的 `CreateDefaultInterfaceMonitor()` 返回
   `interfaceMonitorStub{}`（`DefaultInterface()` 恒为 nil、**无任何回调**），
   所以第 1 步那个刷新点**永不触发**。
3. 内核确实留了逃生口 —— `experimental/libbox/service_pause.go:34` 的
   `BoxService.UpdateWIFIState()`，可以由客户端主动调用；
   但 Spider 用的包装层 `libcore.BoxInstance`（`libcore/box.go:70`）**没有暴露这个方法**，
   且 `app/libs/libcore.aar` 只导出 `libcore` 包（不含 `libbox`），应用侧拿不到 `BoxService` 句柄。
   → 应用**无法**自行触发刷新。

**修复代价**：需要在 `libcore/box.go` 给 `BoxInstance` 加一个转发方法，
再重新执行 `gomobile-matsuri bind` 生成 `libcore.aar`（整条内核构建链，非增量编译）。
属于内核侧改动，每次升级 sing-box 都要重新适配。

**决策：不修**（2026-09-20 确认）。理由是该功能当前无人使用（用户手机上的 10 条规则均无 WiFi 条件），
修复成本与收益不匹配。**除非产品明确需要 WiFi 分流，否则不要重启这项修复。**

**排查时注意**：`libcore/platform_box.go:30` 的 `ReadWIFIState()` 会把
`intfBox.WIFIState()` 的返回值按 `,` 切成两段取 `[0]`/`[1]`，
而 `NativeInterface.wifiState()`（`app/.../moe/matsuri/nb4a/NativeInterface.kt:71`）
返回 `"${ssid},${bssid}"` —— 若 SSID 本身含逗号会切错位，属于次要隐患。
