# 随行 · Codex 12.1

随行让 Android 手机和 Windows 电脑共用 Codex 对话。电脑运行 Codex、保存会话并编译固件。手机可以拍照、收发文件、运行本机工具，通过 OTG 访问外接存储和 CH340 串口。

[使用手册](docs/USAGE.md) · [项目文件索引](docs/FILES.md) · [外设与权限](docs/HARDWARE.md) · [ESP32 实板记录](docs/FLASH_PROGRESS.md) · [终端来源与许可](docs/TERMINAL.md)

## 开始使用

**已配对的手机**　打开手机上的随行，电脑双击 [启动随行.cmd](启动随行.cmd)，沿用原配置建立连接。要在手机上接 OTG 外设，先确认蓝牙或 Wi-Fi 已连通，再拔电脑数据线。无需重新安装或配对。

**第一次安装**

1. Windows 上准备已登录的 Codex、Android SDK Platform Tools、带 Tk 的 Python 3.10+ 和 `pythonw.exe`。在项目根目录运行 `python -m pip install pywin32 cryptography`。找不到 adb 时可将 `SUIXING_ADB` 设为 adb.exe 的完整路径。
2. 确认根目录有适用的 APK。只连接目标手机，开启并允许 USB 调试，退出旧同步窗口，双击 [安装随行.cmd](安装随行.cmd)。遇到签名冲突请保留原应用和数据。
3. 新设备在电脑端点「首次 USB 配对」，勾选「允许手机新建、续聊和收发原件」，再点「建立实时连接」。在手机对话发一条消息，确认两端能看到同一条回复。

多手机配置、应用创建、照片、浏览器、文件传输和故障处理见[使用手册](docs/USAGE.md)。每个手机配置有自己的配对密钥，所有配置共享电脑会话和 `Exchange/`。

## 安装包与版本

Android 8.0 及以上，应用 ID 为 `local.suixing.codex`，当前源码版本 12.1（27）。APK 由本地构建，Git 不分发安装包。

| 本机文件 | 用途 |
| --- | --- |
| `Suixing121.apk` | 安装助手使用的 ARM64 完整版，包含终端、Python 和 Shell |
| `Suixing121-portable.apk` | 安装助手使用的兼容版，适合 32 位或 x86 设备，不含本机运行环境 |
| `out/Suixing121-esp-diag.apk` | K40 实板验证所用的完整版，含 CH340 双线合并控制 |
| `out/Suixing121-esp-diag-portable.apk` | 同一诊断功能的兼容版，已做构建验证 |

**本机根目录两包早于双线修复。** 安装助手按版本号决定是否安装，同版本会直接打开。诊断版与根目录包的版本号相同，不能仅凭“12.1”判断功能。K40 成功记录对应的完整包 SHA-256 以 `fed2afee` 开头。可用 `Get-FileHash .\out\Suixing121-esp-diag.apk` 核对[构建记录](docs/FLASH_PROGRESS.md)。

## ESP32 当前状态

2026-12-27，K40 经 OTG 和 CH340 以 115200 波特率更新了一块经典 ESP32 v3.0。手机写入 [SX32Test](examples/SX32Test/SX32Test.ino) 的 254 块数据，共 259744 字节。应用和含填充的整个写入范围均通过 ROM 摘要校验，复位后收到了 `SX32-OK 0` 和 `SX32-OK 1`。

| 入口 | 已验证的范围 |
| --- | --- |
| 原对话中的 JS-5 临时卡片 | 在该板完成免按键预检、写入、校验和启动。无需添加到应用架。现有卡片要求板上仍是原程序 A，不能在已更新的板上重跑 |
| 内置串口助手的 `espCheck` 和 `espFlash` | 有原生接口，自动复位仍分步切换控制线。尚未在这块板上验证原生全流程，开启「手机完全访问」仍需单独确认硬件操作 |

这块板经 Arduino 重烧后，`app0` 起点为 `0x10000`。旧记录中的 `0x20000` 只适用于重烧前的布局。**旧包禁用。** 新任务须重新核对实际分区、当前程序和目标包。写入中保持供电和前台，失败或回执缺失时先确认板上状态，避免重复擦写。

详见[诊断与烧录接口](docs/HARDWARE.md#esp32-预检与应用更新)和[实板回执分析](docs/FLASH_PROGRESS.md)。当前电脑会话不能借用其他手机回合的工具权限。

## 在哪里改代码

| 任务 | 入口 |
| --- | --- |
| 电脑连接、配对、同步 | [desktop.pyw](pc/app/desktop.pyw)、[sync.py](pc/bridge/sync.py)、[live.py](pc/bridge/live.py) |
| 手机消息、工具调用、权限 | [jobs.py](pc/bridge/jobs.py)、[desktop_mcp.py](pc/codex/desktop_mcp.py)、[phone_tools.py](pc/codex/phone_tools.py)、[PhoneApps.java](android/apps/PhoneApps.java) |
| Android 界面与内置工具 | [android/](android/)、[页面资源](android/res/raw/)、[native/](native/) |
| ESP32 原生协议与实板实验 | [EspSession.java](android/esp/EspSession.java)、[EspFlash.java](android/esp/EspFlash.java)、[apps/](apps/)、[tools/](tools/) |
| 构建与验证 | [build.ps1](build.ps1)、[tests/](tests/)、[逐文件说明](docs/FILES.md) |

## 项目维护

在项目根目录的 PowerShell 中执行。只运行电脑端无需 JDK 或 NDK。构建 Android 需要 JDK 17、Android SDK 35、Build Tools 35.0.0、Git、curl 和 Python，完整版还需要 NDK r23c。先核对 [build.ps1](build.ps1) 顶部的 JDK、SDK 路径。NDK 可用 `ANDROID_NDK_HOME` 指定。

### 检查与构建

```powershell
python -B -X utf8 pc/bridge/sync.py check          # 只读检查电脑会话
.\build.ps1 -CheckOnly                   # 编译、自测、签名、验签，不替换现有 APK
.\build.ps1 -Diagnostic                  # 输出诊断完整版到 out/
.\build.ps1 -Diagnostic -Portable        # 输出诊断兼容版到 out/
```

各命令可单独使用。首次构建可能下载依赖并创建本机签名。若要保留曾验证的诊断包，请在重建前备份对应 APK 和 `.idsig`。仅在准备发布时运行 `.\build.ps1` 或 `.\build.ps1 -Portable`，它们会分别覆盖根目录的安装包。构建不会自动安装到手机。

### 运行测试

当前源码对应诊断版。在本机已有两份诊断 APK 时，使用下列命令即可就地验证，不用复制整个仓库。

```powershell
$env:SUIXING_TEST_APKS = 'diagnostic'
try {
    python -B -X utf8 -m unittest discover -q
} finally {
    Remove-Item Env:SUIXING_TEST_APKS -ErrorAction SilentlyContinue
}
```

默认的 `python -B -X utf8 -m unittest discover -q` 检查根目录两包。保留旧包时，`test_browser_packaging` 会报告内置网页与源码不一致。诊断选项只改变测试读取的 APK，保留相同断言。下列检查按需运行。

```powershell
python -B -X utf8 tests/registry_smoke.py          # JDK、android-json
python -B -X utf8 tests/conversation_web_smoke.py  # JDK、Edge、Playwright
python -B -X utf8 tests/camera_web_smoke.py        # Edge、Playwright、模拟相机
python -B -X utf8 tests/esp_preflight_smoke.py ok  # 离线模拟预检
python -B -X utf8 tests/esp_preflight_smoke.py --writer ok  # 离线模拟写入
```

ESP32 模拟依赖本机的诊断包、固件和原程序备份，省略末尾 `ok` 可跑全套场景。测试不连接开发板。依赖清单与参考命令见[文件索引](docs/FILES.md)。

## 本地数据与清理

- **保留 `private/`**。包含配对、连接配置、任务回执和签名材料。不要提交、分享或随构建缓存删除。丢失签名会影响已有手机的覆盖升级。
- **保留 `Exchange/`**。这里是手机和电脑交换的明文原件，部分历史回放也会读取其中的记录。
- **不要整目录清空 `out/`**。其中有依赖缓存、历史 APK、实板证据、编译产物和固件备份。可再生成的文件与需保留的文件见[清理边界](docs/FILES.md#清理边界)。
