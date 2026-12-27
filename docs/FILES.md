# 项目文件索引

[首页](../README.md) · [使用手册](USAGE.md) · [硬件接口](HARDWARE.md) · [实板记录](FLASH_PROGRESS.md) · [清理边界](#清理边界)

路径从项目根目录算起。源码按功能分组，运行时生成的同类文件用通配符表示。Windows 启动器、Python 导入、MCP 配置和测试会读取固定路径，移动入口文件时需同步更新引用。

## Windows 入口和消息流

| 文件 | 作用 |
| --- | --- |
| `安装随行.cmd`、`pc/app/install_phone.py` | 识别 USB 目标、API 和 ABI，选择根目录 APK，按版本安装或打开，选择手机配置 |
| `启动随行.cmd`、`pc/app/desktop.pyw` | 查找 adb，启动 Windows 窗口，选择配置和连接方式，管理配对、同步及手机提问开关 |
| `随行 K40 蓝牙.lnk` | 本机快捷方式，路径依赖当前电脑，不随 Git 分发 |
| `pc/bridge/sync.py` | 查找 adb 和设备，管理配对密钥，只读查询 Codex 会话，生成手机可见的消息快照 |
| `pc/bridge/live.py` | 维持加密连接，收发增量会话、任务与设备请求，处理断线重连 |
| `pc/bridge/jobs.py` | 手机请求队列、去重、取消、状态和加密回执 |
| `pc/codex/codex_rpc.py` | 在电脑上与 Codex app-server 通信，管理会话请求、工具和公开回复事件 |
| `pc/bridge/shared_thread.py` | 将手机消息交给已打开该会话的桌面进程，跟踪是否送达与完成 |
| `pc/bridge/handoff.py`、`pc/app/mirror.py` | 前者管理对话主控权，后者显示电脑端共享对话、草稿和接管按钮 |
| `pc/codex/desktop_mcp.py` | 桌面 MCP 入口，校验当前会话、回合和手机请求，串行转交工具调用 |
| `pc/codex/phone_tools.py` | 定义手机工具、校验参数和权限，关联请求与设备回执 |
| `pc/bridge/exchange.py` | 处理 `Exchange/` 原件收发、大小限制、同名保护和校验 |
| `pc/esp/esp_package.py` | 把同一次构建的分区表和应用镜像打成 `.sxf`，输出原生 `espCheck` 参数，仅在电脑上打包 |
| `build.ps1`、`.gitignore` | 前者构建、自测、签名、验签并回收临时目录，后者排除本机数据、密钥、安装包和缓存 |

**排查手机工具调用**　先检查手机是否从当前对话发出请求，再看 `pc/codex/desktop_mcp.py` 的绑定、`pc/codex/phone_tools.py` 的参数校验、手机端 `android/apps/DeviceActions.java` 与 `android/apps/PhoneApps.java` 的权限和执行结果。蓝牙连通只能证明连接状态。

## Android 客户端

以下文件按功能分组位于 [android/](../android/)。

| 文件 | 作用 |
| --- | --- |
| `AndroidManifest.xml`、`app/Main.java` | 版本、权限、组件声明与 Android 主界面、生命周期 |
| `link/Pair.java`、`link/Link.java`、`link/SyncService.java` | 首次配对、手机端加密传输、前台或用户开启的后台同步 |
| `app/Composer.java`、`link/Outbox.java` | 消息编辑和提交、加密保存待发消息及重连核对 |
| `chat/ChatAccess.java`、`apps/DeviceActions.java` | 当前对话授权状态、手机请求分发、系统授权及确认弹窗 |
| `app/ReplyText.java`、`chat/ChatMedia.java`、`chat/Photo.java` | 回复排版、对话图片缓存与照片处理 |
| `app/Workspace.java`、`link/Exchange.java`、`link/ProjectCheck.java` | 工作区界面、原件传输、项目文件名和 SHA-256 检查 |
| `apps/PhoneChecks.java`、`apps/DeviceMonitor.java` | 前者响应只读设备查询，后者为内置设备实况页提供动态数据 |
| `chat/WebUi.java`、`chat/WebPolicy.java` | 载入对话页面、传递消息、区分预览和手动打开，识别代码块与网页来源 |
| `chat/Browser.java`、`chat/CameraPage.java` | 打开网页或离线演示，为相机页面提供临时本机服务 |
| `apps/CanvasShelf.java`、`apps/AppRegistry.java`、`apps/PhoneApps.java` | 应用架、应用元数据与版本管理、对话内的应用查询和调用 |
| `hardware/Hardware.java` | 处理当前页面的目录读取、USB 权限、串口访问、结果回传与页面关闭 |
| `hardware/Drives.java`、`hardware/DriveNotice.java`、`hardware/ExternalFiles.java` | 外接卷与设备发现、挂载提醒、在用户选择的目录内列出和读取文件 |
| `esp/SerialLink.java` | CH340 设备选择、串口独占、数据缓冲、控制线以及原生串口操作参数检查 |
| `esp/EspSession.java`、`esp/EspProbe.java` | 协调一次授权会话、复位、诊断、握手和启动日志。原生自动复位时序在这里 |
| `esp/EspSync.java`、`esp/EspFlash.java` | 前者封装 ROM 同步协议，后者检查应用包和分区、发送写入命令并校验 |
| `runtime/PhoneRuntime.java`、`runtime/PhoneRun.java`、`runtime/JobSlot.java` | 准备解释器和工作目录，执行非交互任务，限制并发和排队 |
| `runtime/LinuxKit.java`、`runtime/LocalTerminal.java`、`runtime/ShellLine.java` | 内置 Linux 工具、交互终端、单行 Shell 输入校验 |

### 页面与原生组件

| 路径 | 作用 |
| --- | --- |
| `android/res/raw/conversation.html` | 对话、应用卡片、工具页面容器和 `window.suixing` 接口。网页请求由 Android 宿主核准 |
| `android/res/raw/external.html`、`serial.html` | 外接文件浏览器和串口助手页面 |
| `android/res/raw/pendulum.html`、`swing.py` | 单摆实验页面和计算后端 |
| `android/res/raw/camera.html` | 调用摄像头并提交照片的本机网页 |
| `android/res/drawable/mark.xml`、`android/res/xml/network.xml` | 图标资源和网络安全配置 |
| `native/python.c`、`native/guard.c`、`native/linux.c` | CPython 命令入口、非交互任务超时与取消、随 APK 安装的 Linux 程序入口 |

## ESP32 实验与构建工具

| 路径 | 作用 |
| --- | --- |
| `apps/esp32-diagnostic.html` | JS-1，观察启动日志、ROM 同步和芯片魔数 |
| `apps/esp32-timing.html` | JS-2，对比控制线调用时序 |
| `apps/esp32-lines.html` | JS-3，比较合并和分步切换 DTR/RTS 的成功率 |
| `apps/esp32-preflight.html` | JS-4.1，读取指定包并检查板上状态，执行时会复位，预期原程序为 A |
| `examples/SX32Test/SX32Test.ino` | 经典 ESP32 串口示例，每 250 ms 输出一次 `SX32-OK` 和计数 |
| `tools/sx32_stage.py` | 校验本次 Arduino 分区表和应用，生成 43 个 Base64 文本分片。目标目录已存在时停止 |
| `tools/sx32_writer.py` | 从 JS-4.1 模板在内存中生成 JS-5。生成器本身不访问设备，卡片的原 A 条件已不适用于当前板子 |
| `tools/usb_deps.py` | 固定 USB 串口库版本，在构建副本中加入 CH340 双线合并控制 |
| `tools/terminal_deps.py` | 准备固定版本的终端源码、资源和许可文件 |
| `tools/runtime_deps.py` | 校验 Android ARM64 Python 归档，编译原生组件，生成运行环境 |
| `tools/linux_deps.py`、`tools/debian12.json` | 根据固定来源和摘要提取 Debian 工具、库和许可 |
| `tools/__init__.py` | Python 工具包入口 |

原生路径使用 `pc/esp/esp_package.py` 生成的单文件包。JS-5 实板实验使用 `tools/sx32_stage.py` 生成的分片。两种入口有各自的传输方法和预检条件，不能把任意旧包当成本次输入。

## 测试

以下文件位于 [tests/](../tests/)。常用命令见[项目维护](../README.md#项目维护)。

| 文件 | 检查内容 |
| --- | --- |
| `__init__.py`、`test_apk.py`、`test_media.py` | 选择待验 APK，检查原生库、页面与源码一致性、照片历史和长消息分片 |
| `test_bridge.py`、`test_device_link.py` | 任务排队、断线、回执与合成数据的回环通信 |
| `test_handoff.py`、`test_shared_mcp.py` | 手机和电脑间主控权切换、桌面工具与当前手机回合绑定 |
| `test_apps.py`、`test_phone_checks.py` | 应用目录、调用参数、只读设备查询和权限限制 |
| `test_exchange.py`、`test_esp_package.py`、`test_portability.py` | 原件收发、固件打包、安装版型和多手机配置 |
| `registry_smoke.py` | 使用测试存储验证应用目录迁移、按需加载、版本和移除 |
| `conversation_web_smoke.py`、`camera_web_smoke.py` | 在浏览器模拟对话界面和相机流程 |
| `esp_js_smoke.py`、`esp_timing_smoke.py` | 在 APK 的对话页模拟 JS-1 至 JS-3，可传诊断 APK 路径。JS-1 回放还用到 `Exchange/` 原始记录 |
| `esp_preflight_smoke.py` | 用诊断 APK、分片、A 备份和模拟 ROM 验证 JS-4.1，传 `--writer` 验证 JS-5。不会发起 USB 连接 |
| `EspFlashSmoke.java`、`EspProbeSmoke.java` | 原生 ROM 预检、写入、诊断和出错停止 |
| `ControlLinesSmoke.java`、`stubs/android/hardware/usb/UsbDeviceConnection.java` | 用模拟 USB 连接检查 CH340 控制请求和失败处理，测试桩不进入 APK |
| `ProjectCheckSmoke.java`、`TerminalSmoke.java`、`WebSmoke.java`、`WorkSmoke.java` | 构建时检查项目文件、终端、网页策略和任务队列 |

用本机诊断版对话页回放 JS-1、JS-2 和 JS-3 时，在项目根目录执行以下两条命令。它们使用 Edge、Playwright 和模拟串口，可能更新 `out/` 下的截图。

```powershell
python -B -X utf8 tests/esp_js_smoke.py out/Suixing121-esp-diag.apk
python -B -X utf8 tests/esp_timing_smoke.py out/Suixing121-esp-diag.apk
```

## 清理边界

| 本机路径 | 保留或清理依据 |
| --- | --- |
| `private/`、`private/phone-*/`、`private/jobs/` | 设备配置、配对密钥、签名、任务队列和回执。不要清理、上传或提交 |
| `Exchange/` | 用户原件和历史设备记录，按文件核对来源和备份 |
| 根目录与 `out/` 的 `*.apk`、`*.apk.idsig` | 安装包及对应的增量安装签名，区分普通版和诊断版。历史构建在 `out/previous-apks/` |
| `out/py66/`、`out/linux/`、`out/term64/`、`out/usbserial/`、`out/android-json.jar` | 构建与测试依赖。保留下载缓存以便复用，重建前不要误删离线工具链 |
| `out/sx32-build/`、`out/SX32Test/`、`out/sx32-previous-A/` | 成功测试对应的编译产物、43 片包和旧程序备份。重新编译可能改变摘要，另选输出目录 |
| `out/esp-js-*.json`、`out/esp-js-4-before-status.html` | 手机回执和旧解析器复现样本。成功回执为 `out/esp-js-5-c3bbabdc.json` |
| `out/esp-pc-*`、`out/esp-en-*/`、`out/esp-lines-*`、`out/esp-*.bin` | 电脑侧串口实验、复位时序记录、历史分区表。仅供比对，勿用作待写镜像 |
| `out/reset-refs/`、`out/local-checks-121/`、`out/esp-verify/` | 固定版本的上游参考源码、本机核验脚本和 Java 验证源码 |
| `out/frozen-android-js.sha256`、`out/usb-lines-build*.log`、`out/*.png` | 对照摘要、构建日志、模拟界面截图。截图不能替代手机回执 |
| `__pycache__/`、`*.pyc`、临时 Java 测试类、Arduino 的 `.o` 和 `.d` | 确认没有构建或测试占用后可清理。不要递归删除整个 `out/` |

## 文档

- [README](../README.md) 介绍安装、当前验证结果、构建和测试命令。[使用手册](USAGE.md) 包含日常操作和常见问题。
- [HARDWARE.md](HARDWARE.md) 说明外设权限和接口。[FLASH_PROGRESS.md](FLASH_PROGRESS.md) 按时间保留诊断过程和实板结果。[TERMINAL.md](TERMINAL.md) 说明终端来源、构建和许可。
- 历史验收记录按版本保留：[10.0](QA-10.0.md)、[9.0](QA-9.0.md)、[8.1](QA-8.1.md)、[8.0](QA-8.0.md)、[7.0](QA-7.0.md)。当前实现以对应源码和最新实测记录为准。
