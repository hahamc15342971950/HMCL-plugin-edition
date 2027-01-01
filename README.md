# HMCL（插件化改造版）

> 基于 [HMCL - Hello Minecraft! Launcher](https://github.com/HMCL-dev/HMCL) 3.18 源码的插件式改造版本：在保持原有启动器功能完整可用的前提下，新增了一套**插件系统**，无需修改启动器源码即可通过独立 JAR 为启动器添加页面、监听生命周期事件、干预游戏启动参数。

- 原项目：HMCL（Hello Minecraft! Launcher）
- 最低 Java 版本：17（构建脚本使用 Gradle 9.9.3 Wrapper，建议使用 JDK 21 或更高版本，本仓库在 JDK 25 上验证通过）
- 许可证：GPL-3.0-or-later WITH AdditionRef-HMCL（详见 [LICENSE](LICENSE)）

---

## 目录

- [一、插件系统能做什么](#一插件系统能做什么)
- [二、快速体验](#二快速体验)
- [三、插件存放位置与插件管理](#三插件存放位置与插件管理)
- [四、插件包格式](#四插件包格式)
- [五、插件开发指南](#五插件开发指南)
- [六、事件列表](#六事件列表)
- [七、随附插件（示例插件与多线程下载插件）](#七随附插件示例插件与多线程下载插件)
- [八、源码结构与实现说明](#八源码结构与实现说明)
- [九、构建与测试](#九构建与测试)
- [十、已知限制与安全提示](#十已知限制与安全提示)

---

## 一、插件系统能做什么

| 能力 | 说明 |
| --- | --- |
| 添加功能页面 | 插件可以注册一个或多个页面，启动器会自动把它们加入左侧边栏的「插件」分类，并接入页面导航 |
| 订阅启动器事件 | 启动器 UI 就绪、游戏准备启动、游戏进程启动、游戏退出、启动器即将关闭等时机都会向插件派发事件 |
| 修改启动参数 | 监听 `GameLaunchEvent` 可追加 JVM 参数、游戏参数、Java Agent，或修改游戏进程的环境变量 |
| 接管文件下载 | 插件可通过 `registerDownloadInterceptor` 接管启动器发起的 HTTP(S) 下载（MOD、游戏本体、依赖库、资源、整合包等），自行完成传输；校验、缓存与落盘仍由启动器负责 |
| 私有数据目录 | 每个插件拥有独立的 `plugins/data/<插件 id>` 目录，用于保存配置与用户数据 |
| 插件管理 | 启动器内置「插件管理」页面：查看已安装插件及状态、启用/禁用、打开插件目录、重新加载插件 |
| 故障隔离 | 单个插件描述错误、初始化异常、事件回调抛错都只会被记录为该插件失败，不会影响启动器或其他插件启动 |
| 依赖声明与顺序 | 插件可声明对其他插件 id 的依赖，启动器会按依赖顺序初始化并检测缺失依赖与循环依赖 |
| 版本约束 | 插件可通过 `minLauncherVersion` 声明所需的最低启动器版本 |
| 状态持久化 | 禁用状态保存在 `plugins/disabled.txt`，重启后保持；被禁用的插件启动时不会被加载 |
| 内置多线程下载 | **不装任何插件**也生效：启动器核心自带多线程分段下载，自动接管 MOD、游戏本体、依赖库、资源等文件下载；可在「设置 → 下载」中开关与调整线程数 |
| 自动下载必需前置 | 通过启动器下载 MOD 时，自动解析并下载该 MOD 在当前游戏版本与加载器下所需的**必需前置依赖**（`required` 依赖，含传递依赖），已安装的前置自动跳过 |
| 窗口最大化按钮 | 主窗口标题栏新增「最大化 / 还原」按钮，全屏与最大化状态自动切换图标，不支持最大化的平台自动隐藏 |
| 可选前置勾选 | 下载的 MOD 带有可选前置依赖（`optional`）时，会弹出勾选对话框，每个可选前置前有复选框，勾选后才会一并下载 |
| 光影包管理 | 「实例管理」侧边栏新增「光影包管理」页面：浏览、添加、删除、打开光影包（`.zip` 与文件夹），并可直接跳转到光影包下载页面 |
| GitHub / Gitee 模组源 | 「下载 → MOD」的下载源下拉框新增 GitHub、Gitee；下载后自动（默认开启）使用 Gradle 编译源码并安装生成的 jar 到 mods 目录 |
| 自动选择下载源与 CurseForge | 「下载 → MOD」新增「自动选择」与 CurseForge 源（默认自动选择，按 Modrinth → CurseForge → GitHub 探测可用性）；无 CurseForge API Key 时自动使用国内 MCIM 镜像接口与下载加速 |

---

## 二、快速体验

1. 构建示例插件（或已有插件 JAR）：

   ```bash
   ./gradlew :HMCLSamplePlugins:packagePlugin
   # 产物：HMCLSamplePlugins/build/plugins/hmcl-sample-plugin.jar
   ```

2. 把插件 JAR 复制到启动器的插件目录（默认是 HMCL 本地目录下的 `plugins`，例如 `<启动器工作目录>/.hmcl/plugins`）。

3. 启动启动器，左侧边栏会出现「插件」分类，其中包含「插件管理」以及插件注册的页面（示例插件为「启动笔记」）。

4. 打开「插件管理」可以：
   - 查看已安装插件列表（名称、版本、状态、作者、描述、来源 JAR、失败原因）；
   - 用开关启用/禁用插件（即时生效并持久化）；
   - 点击「打开插件目录」；
   - 点击「重新加载插件」重新扫描插件目录（新增 JAR 无需重启）。

---

## 三、插件存放位置与插件管理

### 插件目录

插件目录为 `HMCL_LOCAL_HOME/plugins`，由以下规则确定：

1. 若设置了 JVM 系统属性 `-Dhmcl.plugins.dir=<路径>`，则使用该路径（优先级最高）；
2. 否则取 `HMCL_LOCAL_HOME`（由 `-Dhmcl.dir=...` 或环境变量 `HMCL_LOCAL_HOME` 指定）；
3. 否则默认为启动器当前工作目录下的 `.hmcl`（即 `./.hmcl/plugins`）。

### 目录结构

```text
plugins/
├── some-plugin.jar        # 插件包（支持 .jar 与 .hmp 后缀，本质都是 JAR/ZIP）
├── another-plugin.jar
├── disabled.txt           # 启动器维护：已禁用插件的 id，每行一个
└── data/
    └── <插件 id>/         # 插件私有数据目录（首次访问 getDataDirectory() 时创建）
```

### 插件管理页面

入口：左侧边栏「插件」→「插件管理」。

- **已安装插件**：每一行是一个插件，显示 `名称 版本`，副标题包含启用状态、作者、描述、失败原因（若有）以及 JAR 文件名。
- **开关**：切换启用/禁用。禁用的插件会立即从侧边栏隐藏其页面、停止接收事件，并把 id 写入 `disabled.txt`；重新启用时若之前已加载则直接激活，若启动时就是禁用状态则按需初始化。
- **重新加载插件**：禁用所有插件、关闭其类加载器、重新扫描插件目录并重新加载全部插件。
- **加载失败的插件**：开关被禁用（不可切换），副标题会显示具体失败原因（如缺少描述文件、JSON 格式错误、id 非法、缺少依赖、入口类不存在、`onLoad` 抛出异常等）。

---

## 四、插件包格式

插件是一个 JAR（ZIP）文件，需满足：

1. **描述文件**：JAR 根目录包含 `hmcl-plugin.json`（也兼容放在 `META-INF/hmcl-plugin.json`，UTF-8 编码）。
2. **入口类**：描述文件 `entry` 字段指定的类，必须实现 `org.jackhuang.hmcl.plugin.api.HmclPlugin`，且具备 `public` 无参构造器。
3. **依赖库**：插件自身代码和资源直接打进 JAR；启动器类、插件 API、JavaFX、Gson、JetBrains Annotations 等由启动器提供（父优先加载），**无需**也不建议把启动器已有依赖重新打包进插件。

### `hmcl-plugin.json` 字段

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `id` | 是 | 插件唯一标识，需匹配 `[a-z0-9][a-z0-9_.-]*`，重复 id 的插件会被拒绝加载 |
| `entry` | 是 | 插件入口类全限定名，必须实现 `HmclPlugin` |
| `name` | 否 | 显示名称，缺省等于 `id` |
| `version` | 否 | 插件版本字符串，缺省 `0.0.0` |
| `author` | 否 | 作者 |
| `description` | 否 | 功能描述 |
| `minLauncherVersion` | 否 | 要求的最低启动器版本，按数字分段比较（例如 `3.18`、`3.18.2`）。开发版启动器（版本号不含数字，如 `@develop@`）视为满足任意版本要求 |
| `dependencies` | 否 | 依赖的插件 id 数组；启动器会先初始化被依赖的插件，缺失或失败的依赖会导致本插件加载失败，存在循环依赖时相关插件都会被标记失败 |

示例：

```json
{
  "id": "sample.notes",
  "name": "示例插件：启动笔记",
  "version": "1.0.0",
  "author": "HMCL Plugin SDK",
  "description": "演示插件页面、事件订阅、启动参数注入和插件数据目录。",
  "entry": "org.jackhuang.hmcl.plugin.sample.SamplePlugin",
  "minLauncherVersion": "3.18"
}
```

### 加载规则

- 扫描插件目录下的 `*.jar` / `*.hmp` 普通文件，按文件名排序后依次读取描述文件。
- 每个插件使用独立的 `PluginClassLoader`（`URLClassLoader`，父加载器为启动器类加载器），采用**父优先**委派，保证插件 API 类型在启动器与所有插件之间保持唯一类型标识。
- 启动器在 JavaFX 界面创建之前完成插件扫描与 `onLoad`/`onEnable`；插件页面内容工厂则在用户打开页面时才在 JavaFX 线程调用。

---

## 五、插件开发指南

### 1. 引入插件 API

插件 API 位于独立子模块 `HMCLPluginAPI`（包名 `org.jackhuang.hmcl.plugin.api`），只包含稳定的接口、事件与页面描述类。

如果插件作为本仓库的子模块开发，在 `build.gradle.kts` 中：

```kotlin
dependencies {
    // 启动器在运行时已提供 API、HMCLCore、JavaFX、Gson、Annotations，因此用 compileOnly
    compileOnly(project(":HMCLPluginAPI"))
}
```

如果是独立工程，可将 `HMCLPluginAPI` 的源码/构建产物加入 `compileOnly` 依赖（同样不要把 HMCL 的类打进插件包）。

资源目录放置描述文件 `src/main/resources/hmcl-plugin.json`，直接执行 `jar` 任务得到的 JAR 即为插件包。

### 2. 最小插件示例

```java
package com.example.hello;

import javafx.scene.control.Label;
import javafx.scene.layout.VBox;
import org.jackhuang.hmcl.plugin.api.HmclPlugin;
import org.jackhuang.hmcl.plugin.api.PluginContext;
import org.jackhuang.hmcl.plugin.api.PluginPage;
import org.jackhuang.hmcl.plugin.api.event.GameLaunchEvent;

public final class HelloPlugin implements HmclPlugin {

    private PluginContext context;

    @Override
    public void onLoad(PluginContext context) {
        this.context = context;

        // 1. 注册一个侧边栏页面（标题、图标、内容工厂）
        context.registerPage(PluginPage.builder("home", "Hello 插件", () -> {
            VBox box = new VBox(8);
            box.getChildren().add(new Label("Hello from plugin!"));
            return box;
        }).icon("EXTENSION").order(0).build());

        // 2. 监听游戏启动事件，追加一个 JVM 参数
        context.subscribe(GameLaunchEvent.class, event ->
                event.addJvmArgument("-Dhello.plugin=enabled"));

        context.getLogger().info("HelloPlugin 已加载");
    }

    @Override
    public void onEnable() {
        // 插件被启用（首次加载成功，或用户重新启用）
    }

    @Override
    public void onDisable() {
        // 插件被禁用或启动器即将退出，释放外部资源
    }
}
```

对应的 `hmcl-plugin.json`：

```json
{
  "id": "example.hello",
  "name": "Hello 插件",
  "version": "1.0.0",
  "entry": "com.example.hello.HelloPlugin"
}
```

### 3. 生命周期

| 阶段 | 调用时机 | 说明 |
| --- | --- | --- |
| `onLoad(PluginContext)` | 插件实例化后调用一次 | 通常在此注册页面、订阅事件。注册项属于该插件，整个生命周期内只需注册一次 |
| `onEnable()` | `onLoad` 成功后调用；已被禁用的插件被重新启用时也会调用 | 可重复调用，用于恢复插件自身的后台活动 |
| `onDisable()` | 用户禁用插件或启动器关闭（`Launcher.stop`）时调用 | 异常会被记录并忽略；插件通过 `context` 注册的页面和监听器会自动失效，无需手动注销 |

> 生命周期方法抛出的异常会被捕获：插件被标记为「加载失败」，已注册的页面与监听器被清理，类加载器被关闭，不会影响启动器启动。

### 4. `PluginContext` API

| 方法 | 说明 |
| --- | --- |
| `getPluginInfo()` | 返回 `PluginInfo`：`id`、`name`、`version`、`author`、`description`、`source`（来源 JAR 路径） |
| `getDataDirectory()` | 返回插件私有数据目录 `plugins/data/<id>`，首次调用时自动创建 |
| `getLogger()` | 返回 `PluginLogger`（`info`/`warn`/`error`），消息带 `[Plugin:<id>]` 前缀写入启动器日志 |
| `registerPage(PluginPage)` | 注册一个页面；同一插件内页面 id 不能重复，重复注册会抛 `IllegalArgumentException` |
| `registerDownloadInterceptor(DownloadInterceptor)` | 注册下载拦截器：启动器每个 HTTP(S) 文件下载在收到最终响应头后、读取响应体前都会询问插件是否接管；返回 `Subscription`，`close()` 可取消注册；插件禁用时自动失效 |
| `subscribe(Class<E>, Consumer<? super E>)` | 订阅事件，返回 `Subscription`，调用 `close()` 可取消订阅 |
| `runOnUiThread(Runnable)` | 切到 JavaFX 线程执行；若 JavaFX 尚未启动则排队，待界面就绪（`LauncherReadyEvent` 之前）执行 |

### 5. 注册页面：`PluginPage`

```java
PluginPage.builder("notes", "我的页面", () -> new MyPageContent()) // 内容工厂，在 JavaFX 线程调用
        .icon("EDIT")   // 可选：HMCL 内置 SVG 图标枚举名（org.jackhuang.hmcl.ui.SVG），缺省或无法识别时使用 EXTENSION 图标
        .order(10)      // 可选：同一插件内多个页面的排序值，越小越靠前；不同插件间按插件 id 排序
        .build();
```

- 内容工厂返回任意 `javafx.scene.layout.Region`。
- 若返回的不是 `ScrollPane`，启动器会自动在内容外层加 10px 内边距并包一层宽度自适应的纵向 `ScrollPane`；若返回 `ScrollPane` 则直接使用，由插件自行控制滚动与布局。
- 内容工厂抛异常时页面显示「无法创建插件页面」及原因，不会导致启动器崩溃。
- 页面标题同时用于侧边栏条目文案与页面顶栏标题。

### 6. 改造启动参数：`GameLaunchEvent`

```java
context.subscribe(GameLaunchEvent.class, event -> {
    event.addJvmArgument("-Dmy.plugin=true");          // 追加 JVM 参数
    event.addGameArgument("--demo");                   // 追加游戏参数
    event.addJavaAgent("/path/to/agent.jar");          // 添加 -javaagent
    event.getEnvironmentVariables().put("MY_VAR", "1");// 注入环境变量
    event.getOptions();                                // 也可直接操作 LaunchOptions.Builder
    event.getInstanceId();                             // 被启动的游戏实例 id
    event.getGameDirectory();                          // 当前游戏目录
});
```

事件在游戏启动流程的后台线程派发；监听器抛出的异常会被记录并忽略，不会中断游戏启动。

### 7. 接管文件下载：`DownloadInterceptor`

适用于把启动器发起的下载（MOD、游戏本体 `client.jar`、依赖库、资源文件、整合包、Java 运行时等）改为自定义传输方式（例如多线程分段下载、镜像替换）。接口位于 `org.jackhuang.hmcl.plugin.api.download`：

```java
context.registerDownloadInterceptor(downloadContext -> {
    long size = downloadContext.getContentLength();          // 服务器声明的字节数，未知时为 -1
    if (!autoEnabled || size < 0 || size < 64 * 1024) {
        return false;                                         // 不接管：交给下一个拦截器或启动器内置下载
    }
    String url = downloadContext.getUrl();                    // 已跟随重定向的最终 URL
    String fileName = downloadContext.getFileName();          // 启动器建议的文件名（可能为 null）
    byte[] data = downloadMyWay(url, progress -> {
        if (downloadContext.isCancelled()) throw new IllegalStateException("cancelled");
        downloadContext.reportProgress(progress[0], progress[1]);   // 可选：驱动启动器的进度与速度
    });
    downloadContext.write(data, 0, data.length);              // 必须按顺序写入全部字节
    return true;                                              // 已完整写完；启动器随后做校验、缓存和落盘
});
```

规则与语义：

- 启动器在拿到最终响应（重定向已解析、状态码 200、未压缩的 identity 编码）后、创建常规下载上下文后调用拦截器；按 `range` 续传的响应不会交给插件。
- 返回 `false` 表示放弃接管，此时不得写入任何字节；返回 `true` 表示资源已按顺序全部通过 `DownloadContext.write(...)` 写入，且字节数等于 `getContentLength()`（当该值非负）。
- 拦截器抛异常，或写了部分数据后返回 `false`：启动器记录日志、丢弃已写内容并**自动回退**到内置下载器，不会导致下载失败。
- `DownloadContext.reportProgress(downloaded, total)` 会更新启动器下载任务的进度条与总速度；`isCancelled()` 表示用户取消了该下载任务，拦截器应及时停止。
- 拦截器运行在启动器的下载工作线程上，可以阻塞；**不要**在拦截器里直接操作 JavaFX 控件。
- 通过 `context.registerDownloadInterceptor(...)` 注册（返回 `Subscription`）；插件被禁用期间拦截器不会被调用，插件卸载/重载时自动移除注册。

核心实现：`HMCLCore` 的 `org.jackhuang.hmcl.task.DownloadHooks`（全局注册表）与 `FetchTask.downloadHttp` 中的挂接点（`DownloadInterceptor` / `DownloadInterceptContext`），宿主在 `PluginContextImpl.registerDownloadInterceptor` 中把插件 API 的 `DownloadInterceptor` 适配到核心注册表。

---

## 六、事件列表

所有事件类位于 `org.jackhuang.hmcl.plugin.api.event`，通过 `context.subscribe(事件类, 监听器)` 订阅。监听器在插件**启用**状态下才会收到派发。

| 事件 | 触发时机 | 线程 | 可修改内容 |
| --- | --- | --- | --- |
| `LauncherReadyEvent` | 主窗口、导航、样式表初始化完成，插件页面可从侧边栏打开 | JavaFX 线程 | — |
| `GameLaunchEvent` | 启动参数即将定型、游戏进程创建前 | 后台任务线程 | 追加 JVM/游戏参数、Java Agent，修改环境变量 |
| `GameProcessStartedEvent` | 游戏进程启动成功（生成启动脚本模式不会触发） | 后台任务线程 | —（`getInstanceId()`、`getProcessId()`、`getGameDirectory()`） |
| `GameExitedEvent` | 游戏进程退出 | 进程监听线程 | —（`getInstanceId()`、`getExitCode()`、`getExitType()`） |
| `ApplicationStoppingEvent` | 启动器即将关闭，发生在各插件 `onDisable()` 之前 | JavaFX 线程 | — |

> 除 `LauncherReadyEvent` / `ApplicationStoppingEvent` 外，事件可能不在 UI 线程派发，更新界面请使用 `context.runOnUiThread(...)`。

---

## 七、随附插件（示例插件与多线程下载插件）

### 7.1 多线程下载插件（`HMCLMultiDownloadPlugin`）

模块 `HMCLMultiDownloadPlugin` 打包出插件「多线程下载器」1.2.0（id：`tools.multidownload`，JAR 名 `hmcl-multi-download-plugin.jar`），在侧边栏「插件」分类下提供「多线程下载」页面，包含**自动接管**与**手动下载**两种用法。

**一、自动接管 MOD / 游戏本体下载（默认开启）**

插件通过 `context.registerDownloadInterceptor(...)` 向启动器注册下载拦截器：启动器发起的每一个 HTTP(S) 文件下载（MOD、游戏本体 `client.jar`、依赖库、资源文件、Java 运行时、整合包等）都会先交给插件判断；命中后由插件用多线程引擎下载到插件数据目录的临时文件夹，再顺序写回启动器提供的下载上下文，**启动器原有的 SHA-1 校验、缓存、目标路径和进度速度显示全部保留**；插件任何一步失败都会自动回退到启动器内置下载。

- 默认设置：每个文件 8 线程、同时接管 8 个文件、最小接管大小 **1 KB**（1.2.0 起几乎接管所有真实文件：MOD、依赖库、游戏本体、资源文件、版本 JSON 等；仅几百字节的极小文件仍走内置下载；设为 0 表示全部接管）；
- 页面顶部可开关「自动接管启动器发起的下载」并调整线程数（1–32）、同时接管文件数（1–32）、最小文件大小（KB），修改即时生效并保存到 `plugins/data/tools.multidownload/config.properties`；
- **1.2.0 新增可见诊断**：页面上方实时显示「启动器共发起 N 次文件下载：已接管 A 个（X MB）；跳过 B 个（自动接管关闭 / 小于最小大小 / 已取消或无法接管）；失败回退 C 个」以及「最近一次：…」（例如 `跳过：icon.png（小于最小接管大小（400 B < 1.0 KB））`、`已接管 mod.jar（…）`、`失败并回退内置下载：…`）；所有判断同时写入 `plugins/data/tools.multidownload/auto-log.txt`（超过 512 KB 自动轮转为 `auto-log.old.txt`），启动器日志中也会出现 `[Plugin:tools.multidownload] 已向启动器注册下载拦截器…`、`已自动接管下载：…`、`自动接管下载失败，回退到启动器内置下载：…`；
- **1.2.0 兼容性修正**：请求的 `User-Agent` 改为直接使用启动器设置的 `http.agent`（即 `HMCL/<版本>`，与内置下载器完全一致，避免部分镜像节点/CDN 对 UA 的特殊处理导致接管失败）；`HttpClient` 显式使用 HTTP/1.1（避免对 HTTP 代理、简单 CDN/镜像节点的 h2c 兼容问题）并复用启动器通过 `Authenticator.setDefault(...)` 安装的**代理认证**信息（1.1.0 未传 authenticator，使用带用户名密码的代理时会被 407 拒绝并回退内置下载）；
- 配置文件新增 `config.version=2`：从 1.1.0 升级时若旧配置里仍是旧默认值 `auto.minSizeKB=64`，会自动迁移为新默认值 1 KB，无需手动改；
- **注意**：被启动器缓存命中（SHA-1 已存在）或 ETag 未变化（304）的文件不会重新下载，因此也不会触发接管；只有真正发起的网络下载才会进入拦截器；
- 同时接管文件数用信号量限流，避免开太多连接；等待槽位时可被启动器取消；关闭/禁用插件时正在接管的任务会被取消并清理临时文件；
- 服务器支持 `Range` 时按线程数分段并发；不支持分段或大小未知时自动回退为单线程流式下载。

**二、手动下载（粘贴链接）**

页面下半部分仍可粘贴任意 http/https 链接、选择保存目录（默认 `<插件数据目录>/downloads`）与线程数（1–32，默认 8），点击「开始下载」；实时显示进度条、已下载/总大小与百分比、下载速度与使用线程数、带时间戳的日志，可随时「取消」。

**下载引擎（`MultiThreadDownloader`）特性**

- 先用 `Range: bytes=0-0` 探测资源，服务器返回 `206 Partial Content` 时按线程数把文件切成连续区间，多个线程并发写入 `.part` 临时文件的对应偏移位置；服务器忽略 `Range`（返回 `200`）或大小未知时回退单线程流式下载；
- 每个分段独立重试（默认最多 5 次、退避递增），从已写入的位置续传；500/502/503/504/429 等错误按规则区分是否可重试；
- 取消时立即关闭活动连接、停止所有工作线程并清理 `.part` 临时文件；下载完成后才把 `.part` 原子重命名为最终文件；目标已存在同名文件时重命名为 `名称 (1).扩展名`，不覆盖已有文件；
- 文件名解析优先 `Content-Disposition`（支持 `filename*` RFC 5987），其次 URL 路径末段并清理非法字符，兜底 `download.bin`；跟随 HTTP 重定向（`HttpClient.Redirect.NORMAL`）；请求的 `User-Agent` 取自系统属性 `http.agent`（启动器为 `HMCL/<版本>`），未设置时使用 `HMCL`，与启动器内置下载器一致。

打包与安装：

```bash
./gradlew :HMCLMultiDownloadPlugin:test :HMCLMultiDownloadPlugin:packagePlugin
# 输出：HMCLMultiDownloadPlugin/build/plugins/hmcl-multi-download-plugin.jar
```

把该 JAR 放入插件目录并启动启动器即可：无需任何手动操作，安装/更新 MOD、游戏版本、整合包时会自动生效；在「插件管理」中禁用该插件即可立即恢复启动器原始下载方式。

核心实现为纯 JDK 的 `MultiThreadDownloader`（`java.net.http.HttpClient` + `FileChannel` 定位写入，不依赖 JavaFX，可单独测试）、`AutoDownloadHandler`（自动接管决策、并发限流、回填启动器上下文、临时文件清理）与 `MultiDownloadPlugin`（插件入口、页面 UI、配置持久化、统计）。单元测试：`MultiThreadDownloaderTest` 8 个用例（多线程分段、无 Range 回退、瞬时错误重试、`Content-Disposition` 与防覆盖、重定向、取消清理、参数校验、文件名清理），`AutoDownloadHandlerTest` 7 个用例（分段多线程接管并校验字节一致并核对统计/最近一次决策、无 Range 单线程接管、开关关闭/低于阈值拒绝并核对拒绝计数与监听回调、已取消拒绝、服务器 404 不写入、默认 1 KB 阈值接管 4 KB 文件而 400 B 文件跳过、设置裁剪）；另有无界面冒烟验证（1.2.0 插件 + 真实启动器 JAR）：本地 300 KB 与 10 KB 文件均被接管（后者单线程）、400 B 文件被跳过并在 `auto-log.txt` 记录原因；真实 Modrinth CDN（sodium.jar 2.12 MB）与 Fabric Maven（fabric-loader.jar 1.35 MB）均被 8 线程接管且 SHA-256 校验一致；真实 GUI（Xvfb）启动日志确认插件 1.2.0 加载并输出「已向启动器注册下载拦截器…」。

### 7.2 内置功能：多线程下载、自动下载前置、最大化按钮（无需安装插件）

以下三项直接内置在启动器本体中，即使插件目录为空也会生效。

**一、内置多线程下载**

- 启动时在 `Launcher.main()` 中自动注册 `BuiltinMultiThreadDownloadInterceptor`（`DownloadHooks.setBuiltin(...)`），与插件的下载拦截器共用同一套扩展点；**优先级：插件拦截器 > 内置拦截器 > 原始单线程下载**；
- 默认设置：每个文件 8 线程、同时下载 8 个文件、最小接管大小 1 KB（设为 0 表示全部接管）；可用「设置 → 下载 → 内置多线程下载」实时开关并调整，修改即时生效；
- 配置文件：`<HMCL 本地目录>/builtin-download.properties`（键 `enabled`、`threads`、`concurrent`、`minSizeKB`），临时分块文件位于 `<HMCL 本地目录>/multithread-tmp`；
- 启动日志会输出 `Built-in multi-threaded downloader: enabled (8 threads, 8 concurrent files, minimum 1 KB)`；设置页同步显示本次启动的统计：已接管文件数 / 字节数、跳过数（关闭 / 小于阈值 / 其他）、失败回退数；
- 服务器支持 `Range` 时分段并发下载，不支持或大小未知时自动回退单线程；任何异常都会丢弃临时数据并回退到原始下载，不会产生损坏文件；
- 禁用或卸载多线程下载插件后，内置多线程依然工作；若同时安装并启用了 1.2.0 插件，则由插件优先接管。

**二、下载 MOD 时自动下载必需前置**

- 在「下载 → MOD」页面选择一个 MOD 并点击安装时，除主文件外还会查询该项目（Modrinth / CurseForge，取决于所选下载源）的依赖关系，只处理 `required`（必需）依赖，忽略 `optional` / `incompatible` / `embedded`；
- 依赖解析（`AddonDependencyResolver`）按广度优先递归展开传递依赖（最多 64 个，带环路检测）；每个依赖自动选择与当前实例游戏版本、加载器（Fabric / Forge / NeoForge / Quilt，Quilt 实例兼容 Fabric 模组）匹配的最佳版本（Release 优先于 Beta 优先于 Alpha，同类型取最新发布时间）；
- 已安装在当前实例 `mods` 目录中的前置会跳过且不再展开其依赖；已存在于目标目录的同名文件不会重复下载；
- 主文件下载完成后继续下载前置，全部完成后弹出提示 `已自动下载必需前置：…`；若个别前置缺失兼容版本或下载失败，会列出具体项目/版本文件名（`部分必需前置未能解析，请手动下载：…` / `部分前置下载失败：…`），主 MOD 仍正常安装；主文件本身下载失败时保持原有错误对话框，不会继续下载依赖。
- **可选前置勾选**：解析依赖时如果该 MOD（或其必需前置）声明了 `optional`（可选）依赖，在填写文件名后、开始下载前会弹出「可选前置」对话框，每个可选前置占一行，**行首带一个复选框（默认不勾选）**；勾选表示下载这个可选前置，点击确定后与主 MOD、必需前置一起下载到实例 `mods` 目录（被勾选可选前置自身的必需依赖也会一并下载）；一个都不勾选则只下载主 MOD 与必需前置；点击取消 / Esc 则取消本次下载；可选前置若没有与当前实例兼容的版本或已安装则不会出现在列表中。

**三、主窗口标题栏最大化 / 还原按钮**

- `MainWindowPane` 在「最小化」和「关闭」之间新增最大化按钮（`SVG.MAXIMIZE` 方框图标 / `SVG.RESTORE_WINDOW` 双叠方块图标）；
- 点击调用 `Decorator.toggleMaximizeWindow()`：最大化与还原切换；若当前处于全屏则先退出全屏；平台不支持最大化（如 macOS 透明窗口）时按钮自动隐藏；
- 窗口最大化状态或全屏状态变化时（`Decorator.updateWindowDecoration`）自动刷新按钮图标与无障碍文本。

### 7.3 光影包管理（实例管理）

在「实例管理」页面左侧边栏新增「光影包管理」标签（位于「资源包管理」之后，`ShaderPackListPage`），用于管理当前实例 `shaderpacks` 目录中的光影包：

- 列表同时识别光影包压缩包（`.zip`）与已解压的光影包文件夹，按名称排序，显示名称、文件名与压缩包大小；
- 工具栏：刷新、添加光影包（文件选择器选择 `.zip`，支持拖拽 `.zip` 文件或光影包文件夹到页面导入，同名自动重命名为 `名称 (1)`）、打开光影包文件夹、下载光影包（跳转到「下载 → 光影」并自动关联当前实例）、搜索；
- 选中一个或多个光影包后，工具栏切换为 删除（带确认对话框）、全选、取消；每行右侧有「在文件管理器中显示」按钮；
- 操作在后台执行，失败会弹出错误对话框并记录日志。

### 7.4 GitHub / Gitee 模组下载源与自动 Gradle 编译

「下载 → MOD」页面的下载源下拉框提供 **自动选择**（默认）、Modrinth、CurseForge、GitHub 与 Gitee；「设置 → 下载 → 附加内容默认下载源」可以选择固定来源或保持自动。

- **自动选择**：选择「自动选择」时，按 Modrinth → CurseForge → GitHub 顺序探测接口是否可达并缓存结果（60 秒），使用第一个可用来源；默认配置 `defaultAddonSource` 为 `auto`。
- **CurseForge**：没有配置 `hmcl.curseforge.apikey` 时自动改用 MCIM 国内镜像 `https://mod.mcimirror.top/curseforge`（接口与官方一致，`edge.forgecdn.net` 下载链接自动改写为镜像加速）；配置了 API Key 时仍走官方 `api.curseforge.com`。
- **搜索**：GitHub 使用 `api.github.com/search/repositories`（自动附加 `minecraft mod` 与当前游戏版本关键词）；Gitee 使用 `so.gitee.com` 的公开搜索接口（与其搜索页 `https://so.gitee.com/?q=...` 同源，无需令牌，返回 `owner/repo`、描述、Star、最近推送时间），源码包地址为 `https://gitee.com/{owner}/{repo}/repository/archive/{branch}.zip`；仓库以 `owner/repo` 作为标识。
- **版本列表**：读取仓库 Releases（`/repos/{id}/releases`），每个 `.jar` 附件作为一个可下载版本（自动忽略 `-sources.jar`、`-javadoc.jar`），版本类型按 prerelease 显示为 Beta 或 Release。
- **一键下载**：GitHub / Gitee 的版本在下载页点击安装后立即开始下载，不弹出文件名确认框；源码构建版本直接进入下载 + Gradle 编译流程。
- **源码自动编译（默认开启）**：若仓库没有带 jar 附件的 Release，会显示「源码构建 (分支名)」版本，下载仓库源码 zip 后自动执行 Gradle 编译：
  1. 启动器把源码包下载到实例目录下 `.hmcl-gradle-build/` 临时目录并解压；
  2. 优先使用项目自带的 Gradle Wrapper（`gradlew` / `gradlew.bat`），没有 Wrapper 时调用系统 PATH 中的 `gradle` 命令，执行 `build -x test --no-daemon --console=plain`（自动设置 `JAVA_HOME` 为启动器所用 Java）；
  3. 编译成功后把 `build/libs` 下可用的 jar（排除 sources、javadoc、dev、shadow、`original-` 前缀）复制到实例 `mods` 目录并清理临时目录；失败时保留构建目录与 `gradle-build.log` 并在错误对话框中给出日志尾部。
  - 开关位置：「设置 → 下载 → GitHub/Gitee 模组下载后自动 Gradle 编译」，对应配置项 `githubGiteeGradleBuild`，默认 `true`。关闭后下载源码 zip 会按普通文件处理（不会得到可加载的 mod）。
  - 编译依赖本机 Java 与 Gradle 可用（有 Wrapper 的项目会自动下载对应 Gradle 版本，需要能访问 services.gradle.org；国内网络可在系统 PATH 中提供 gradle，或给 Gradle Wrapper 配置镜像）。
- **令牌（可选）**：GitHub 匿名 API 每小时仅 60 次，可通过环境变量 `GITHUB_TOKEN` 或 JVM 参数 `-Dhmcl.github.token=<token>` 提供令牌；Gitee 搜索无需令牌（Release/仓库详情接口仍支持可选的 `GITEE_TOKEN` / `-Dhmcl.gitee.token=<token>`）。
- 相关代码：`HMCLCore/.../addon/repository/GitHubRemoteAddonRepository.java`、`GiteeRemoteAddonRepository.java`、`HMCLCore/.../addon/GradleSourceBuilder.java`、`ui/download/DownloadPage.java`（`startGradleSourceBuild`）、`ui/main/DownloadSettingsPage.java`、`setting/LauncherSettings.java`。

### 7.5 示例插件「启动笔记」（`HMCLSamplePlugins`）

`HMCLSamplePlugins` 模块包含示例插件「启动笔记」（id：`sample.notes`），演示了：

- 注册页面并绘制 JavaFX 界面（笔记使用 `TextArea`，点击「保存笔记」写入插件数据目录 `notes.txt`，重启后仍在）；
- 订阅 `LauncherReadyEvent`、`GameLaunchEvent`、`GameProcessStartedEvent`、`GameExitedEvent` 并在页面上实时显示最近一次游戏事件；
- 在 `GameLaunchEvent` 中为游戏 JVM 追加 `-Dhmcl.sample.plugin=true`。

打包：

```bash
./gradlew :HMCLSamplePlugins:packagePlugin
# 输出：HMCLSamplePlugins/build/plugins/hmcl-sample-plugin.jar
```

把该 JAR 放入插件目录并启动启动器即可在侧边栏「插件」分类中看到「启动笔记」页面，在「插件管理」中可以看到并启用/禁用/重新加载它。

---

## 八、源码结构与实现说明

### 新增模块

```text
HMCLPluginAPI/                         # 插件 API（插件开发者编译期依赖）
└── src/main/java/org/jackhuang/hmcl/plugin/api/
    ├── HmclPlugin.java                # 插件入口接口（onLoad / onEnable / onDisable）
    ├── PluginContext.java             # 宿主上下文：注册页面、订阅事件、数据目录、日志、UI 线程调度
    ├── PluginInfo.java                # 插件元数据 record
    ├── PluginLogger.java              # 插件日志接口
    ├── PluginPage.java                # 页面描述（id、标题、图标、排序、内容工厂）
    ├── Subscription.java              # 可取消的订阅句柄
    ├── download/
    │   ├── DownloadContext.java       # 下载接管上下文：URL、文件名、长度、顺序写入、进度上报、取消状态
    │   └── DownloadInterceptor.java   # 下载拦截器接口（返回 true 表示已完整接管）
    └── event/
        ├── LauncherReadyEvent.java
        ├── ApplicationStoppingEvent.java
        ├── GameLaunchEvent.java
        ├── GameProcessStartedEvent.java
        └── GameExitedEvent.java

HMCL/src/main/java/org/jackhuang/hmcl/plugin/   # 插件系统宿主实现
├── PluginManager.java                 # 扫描、校验、依赖排序、生命周期、事件派发、启用/禁用/重载/关闭
├── PluginClassLoader.java             # 每个插件独立的 URLClassLoader（父优先）
├── PluginContextImpl.java             # PluginContext 实现、插件日志、下载拦截器适配
├── PluginDescriptor.java              # hmcl-plugin.json 的 Gson 映射
├── LoadedPlugin.java                  # 插件运行时记录与状态机（LOADED/ENABLED/DISABLED/FAILED）
├── PluginLoadException.java
└── RegisteredPage.java                # (pluginId, PluginPage)

HMCL/src/main/java/org/jackhuang/hmcl/ui/plugin/
├── PluginManagerPage.java             # 「插件管理」页面（列表、开关、打开目录、重新加载）
└── PluginPageContainer.java           # 把插件注册的页面包装为 DecoratorPage 接入导航

HMCLSamplePlugins/                     # 示例插件模块（hmcl-sample-plugin.jar）
HMCLMultiDownloadPlugin/               # 多线程下载插件模块（hmcl-multi-download-plugin.jar）
├── src/main/java/org/jackhuang/hmcl/plugin/multidownload/
│   ├── MultiDownloadPlugin.java       # 插件入口、自动接管开关/诊断统计/日志、配置持久化与页面 UI
│   ├── AutoDownloadHandler.java       # 自动接管处理器：阈值判断、并发信号量、并行下载并回填启动器上下文
│   └── MultiThreadDownloader.java     # 纯 JDK 分段并发下载引擎（Range、重试、取消、文件名解析）
└── src/test/java/org/jackhuang/hmcl/plugin/multidownload/
    ├── MultiThreadDownloaderTest.java # 下载引擎单元测试（8 个用例）
    └── AutoDownloadHandlerTest.java   # 自动接管单元测试（7 个用例）

HMCLCore/src/main/java/org/jackhuang/hmcl/task/   # 核心下载挂接点（不依赖插件模块）
├── DownloadInterceptor.java           # 核心侧拦截器接口
├── DownloadInterceptContext.java      # 顺序字节写入 + 进度上报 + 取消状态
├── DownloadHooks.java                 # 线程安全注册表（按 ownerId 管理、异常隔离；含内置拦截器槽位）
├── BuiltinMultiThreadDownloadInterceptor.java # 内置多线程下载拦截器（开关、线程数、并发数、最小大小、统计、配置持久化）
├── MultiThreadDownloader.java         # 启动器内置的分段并发下载引擎（纯 JDK，Range 分段、重试、取消）
├── FetchTask.java                     # downloadHttp 中调用拦截器；失败/部分写入时丢弃并回退内置下载
└── FileDownloadTask.java              # 覆写 getSuggestedFileName() 把目标文件名传给拦截器

HMCLCore/src/main/java/org/jackhuang/hmcl/addon/
└── AddonDependencyResolver.java       # MOD 必需前置依赖解析（版本/加载器匹配、传递依赖、BFS、环路检测、上限 64）

HMCLCore/src/test/java/org/jackhuang/hmcl/task/
├── DownloadHooksTest.java             # 接管、回退、顺序、中断、按 owner 移除（5 个用例）
└── BuiltinMultiThreadDownloadInterceptorTest.java # 内置多线程接管、禁用/阈值跳过、失败回退、配置持久化、插件优先（5 个用例）

HMCLCore/src/test/java/org/jackhuang/hmcl/addon/
└── AddonDependencyResolverTest.java   # 前置版本选择、兼容性、传递依赖与环、可选依赖、已安装跳过、上限（5 个用例）

HMCL/src/test/java/org/jackhuang/hmcl/plugin/
├── PluginManagerTest.java             # 插件系统单元测试（8 个用例）
└── TestPlugin.java                    # 测试用插件入口
```

### 接入原有启动器的位置

| 位置 | 改动 |
| --- | --- |
| `Launcher.main()` | 在 `SettingsManager.init()` 之后、JavaFX 启动之前调用 `PluginManager.getInstance().loadAll()`，保证界面创建时已能列出插件页面；并调用 `initBuiltinDownloader()` 注册内置多线程下载器（配置 `builtin-download.properties`，临时目录 `multithread-tmp`） |
| `Launcher.stop()` | 退出流程最先调用 `PluginManager.getInstance().shutdown()`：派发 `ApplicationStoppingEvent`、逐个 `onDisable()`、关闭类加载器 |
| `DownloadSettingsPage` | 「设置 → 下载」新增内置多线程下载设置区：开关、每文件线程数、同时下载文件数、最小接管大小、本次启动统计 |
| `ui/download/DownloadPage` | 从「下载 → MOD」安装时，主文件下载完成后自动解析并下载必需前置依赖；完成/部分失败以提示（toast）展示依赖摘要 |
| `ui/decorator/Decorator`、`MainWindowPane`、`ui/SVG` | 主窗口标题栏新增最大化/还原按钮（`MAXIMIZE` / `RESTORE_WINDOW` 图标，`toggleMaximizeWindow()`、`updateWindowButtons()`） |
| `ui/instances/GameInstancePage`、`ShaderPackListPage` | 「实例管理」新增「光影包管理」侧边栏标签与页面（列表、添加/拖拽导入、删除、打开文件夹、搜索、跳转光影下载） |
| `ui/download/DownloadPage` | 新增 `showShaderDownloads()` 供光影包管理页跳转到光影下载；`prepareModDownload` / `promptOptionalDependencies` 实现可选前置勾选对话框 |
| `Controllers.initialize()` | 在主场景与样式表就绪后调用 `PluginManager.getInstance().fireLauncherReady()`，并执行此前排队的 UI 动作 |
| `RootPage` | 侧边栏末尾新增「插件」分类及「插件管理」入口；监听 `PluginManager.getActivePages()` 动态增删插件页面条目（启用/禁用/重载后即时同步）；按 `icon` 名称解析内置 `SVG` 图标 |
| `LauncherHelper.launch0()` | 在 `launchOptionsBuilder.create()` 前调用 `fireGameLaunch(...)`；游戏进程启动成功后调用 `fireGameProcessStarted(...)`；`HMCLProcessListener.onExit` 中调用 `fireGameExited(...)` |
| `LaunchOptions.Builder`（HMCLCore） | 新增 `getEnvironmentVariables()`，使 `GameLaunchEvent` 能修改游戏进程环境变量 |
| `FetchTask.downloadHttp()`（HMCLCore） | 在取得最终 200 响应并创建常规下载上下文后、读取响应体前调用 `DownloadHooks.tryIntercept(...)`；接管成功直接 `finish()`（保留 SHA-1 校验/缓存/落盘），部分写入或失败则丢弃上下文并重建后回退内置下载 |
| `AdvancedListBox.indexOf(Node)` | 修复对直接子节点（如 `AdvancedListItem`）返回 -1 的问题，用于把插件页面条目插入到「插件管理」之后 |
| 多语言资源 | `I18N.properties`、`I18N_zh_Hans.properties`、`I18N_zh_Hant.properties` 新增 `plugin.*` 文案（已通过 `checkTranslations` 校验） |
| `HMCL/build.gradle.kts` | 增加 `implementation(project(":HMCLPluginAPI"))`；`shadowJar.minimize` 排除 `HMCLPluginAPI`，防止插件 API 被裁剪 |
| `settings.gradle.kts` | 新增 `HMCLPluginAPI`、`HMCLSamplePlugins`、`HMCLMultiDownloadPlugin` 子模块 |

### 插件状态机

```text
发现 JAR ──读取/校验描述文件失败──────────────► FAILED（记录原因）
   │
   ├─ 在 disabled.txt 中 ──────────────────────► DISABLED（不实例化、不加载类）
   │
   └─ 校验通过 ─► LOADED（onLoad）─► ENABLED（onEnable）
                                      │  ▲
                        禁用/重新启用  ▼  │
                                   DISABLED
```

- 启用/禁用状态写入 `plugins/disabled.txt`；
- `PluginManager.reloadAll()` 会先停用全部插件并关闭其类加载器，再重新扫描加载；
- 事件监听器、页面注册记录、下载拦截器按插件 id 归属，插件被禁用或加载失败时自动失效/清理（卸载时从核心注册表移除）。

---

## 九、构建与测试

### 环境要求

- JDK 17 及以上（本仓库使用 Gradle Wrapper 9.9.3，在 JDK 25 下验证；构建过程会自动下载依赖）
- 网络可访问 Maven Central / Gradle 插件仓库（或提前配置镜像与缓存）

### 常用命令

```bash
# 编译启动器与插件 API
./gradlew :HMCLPluginAPI:compileJava :HMCL:compileJava

# 运行全部插件系统测试
./gradlew :HMCL:test --tests "org.jackhuang.hmcl.plugin.*"

# 运行下载挂接点与插件测试 / 代码风格检查
./gradlew :HMCLCore:test --tests "org.jackhuang.hmcl.task.DownloadHooksTest" :HMCLMultiDownloadPlugin:test :HMCLMultiDownloadPlugin:checkstyleMain :HMCLMultiDownloadPlugin:checkstyleTest

# 运行内置多线程下载与前置依赖解析测试
./gradlew :HMCLCore:test --tests "org.jackhuang.hmcl.task.BuiltinMultiThreadDownloadInterceptorTest" --tests "org.jackhuang.hmcl.addon.AddonDependencyResolverTest"

# 代码风格检查（Checkstyle）
./gradlew :HMCLPluginAPI:checkstyleMain :HMCL:checkstyleMain :HMCL:checkstyleTest :HMCLSamplePlugins:checkstyleMain

# 多语言键一致性检查
./gradlew :HMCL:checkTranslations

# 打包示例插件
./gradlew :HMCLSamplePlugins:packagePlugin

# 打包多线程下载插件（含单元测试；输出 build/plugins/hmcl-multi-download-plugin.jar）
./gradlew :HMCLMultiDownloadPlugin:test :HMCLMultiDownloadPlugin:packagePlugin

# 打包启动器可执行 JAR
./gradlew :HMCL:jar

# 直接运行启动器（需要图形界面环境）
./gradlew :HMCL:run
```

### 单元测试覆盖（`PluginManagerTest`）

- 合法插件：发现、启用、页面注册、事件派发、`GameLaunchEvent` 注入 JVM 参数、`runOnUiThread` 在 JavaFX 未启动时排队、关闭时 `onDisable` 与页面清理；
- 非法插件：缺少描述文件、JSON 格式错误、非法 id、入口类不存在均标记为 FAILED 且不影响其他插件；
- `onLoad` 抛异常：标记 FAILED、错误信息可读、不遗留已注册页面；
- 重复 id、缺失依赖被拒绝，依赖插件仍按顺序加载；
- 禁用状态持久化（`disabled.txt`）：重启后不实例化，重新启用时按需初始化；
- `reloadAll()` 重新扫描并识别新增 JAR；
- 事件监听器抛异常被隔离；
- 版本号分段比较规则。

### 单元测试覆盖（下载接管）

- `DownloadHooksTest`（HMCLCore）：注册的拦截器接管 `FileDownloadTask` 并被调用（携带最终 URL、目标文件名、Content-Length）；拦截器返回 `false` 时回退服务器内容；写了部分数据后抛异常时丢弃部分输出并回退，最终文件等于服务器内容；多个拦截器按注册顺序调用，抛异常的被跳过，成功接管后不再调用后续拦截器；`removeAll(ownerId)` 只移除指定 owner 的注册；`clear()` 清空。
- `AutoDownloadHandlerTest`（插件）：支持 Range 的服务器被多线程分段接管且写入字节与源文件逐字节一致、进度上报非空、临时文件清理干净；不支持 Range 的服务器回退单线程接管；关闭开关或低于最小大小阈值时拒绝且不写入；已取消的上下文直接拒绝；服务器返回 404 时抛异常且不写入；设置值裁剪。
- `BuiltinMultiThreadDownloadInterceptorTest`（内置）：本地支持 Range 的 HTTP 服务器被内置拦截器并行分段接管并逐字节校验；关闭开关或低于最小大小阈值时拒绝并计数；服务器 404 时抛异常、不写入并计失败；设置持久化到 `builtin-download.properties` 并可重新加载；插件拦截器优先于内置，`DownloadHooks.clear()` 只清插件、保留内置。
- `AddonDependencyResolverTest`：版本选择（Release 优先、同类型取最新、游戏版本精确匹配、加载器匹配、Quilt 实例兼容 Fabric 模组）；无兼容版本返回未解析；传递依赖展开、环路终止、可选依赖不计入必需依赖列表；已安装前置跳过；最大依赖数量上限；`resolve()` 单独收集兼容且未安装的可选依赖（含必需前置的可选依赖，去重、忽略不兼容/已安装/查询失败的可选依赖）；可选依赖数量上限。

---

## 十、已知限制与安全提示

- **插件拥有与启动器相同的权限**，可以执行任意 Java 代码。请只安装来源可信的插件；插件系统不是安全沙箱。
- 插件与启动器运行在同一 JVM 中：插件对启动器内部类（`org.jackhuang.hmcl.*`）的反射访问不受限制，但修改启动器内部状态属于未受支持的行为，升级启动器后可能失效。
- `PluginClassLoader` 采用父优先委派，插件无法覆盖启动器已提供的依赖版本（例如自带的 Gson、JavaFX 不会生效）；如需新库，请使用启动器未包含的包名。
- 「重新加载插件」会创建全新的类加载器并重新调用 `onLoad`，插件此前在内存中的状态（不含磁盘数据）会丢失；插件注册的后台线程等资源应在 `onDisable()` 中释放。
- 事件派发线程与事件说明一致，UI 相关操作请使用 `context.runOnUiThread(...)`；在 `onLoad` 中不要直接创建或操作 JavaFX 控件（页面内容请在 `PluginPage` 的内容工厂中创建）。
- 下载拦截器仅接管**新的、状态码 200 且未压缩（identity）**的 HTTP(S) 响应；使用 `Range` 断点续传的响应、非 HTTP 协议（如本地文件）以及 `Content-Encoding: gzip` 的响应仍走启动器内置下载。
- 拦截器写入的数据最终仍由启动器执行校验、缓存与落盘；若拦截器写入的字节数与 `Content-Length` 不一致或中途失败，启动器会丢弃并回退内置下载，因此不会产生损坏的 MOD/游戏文件。
- 本仓库为 HMCL 的修改版本，遵循 GPL-3.0-or-later WITH AdditionRef-HMCL；再分发时请遵守原项目许可证及名称/版本区分要求。
