# 经典 ESP32 手机烧录进度

**2026-12-27 首次实板烧录成功。** K40 通过 CH340 将 SX32Test 写入 app0，写后两项 ROM 摘要匹配，复位后收到连续的 `SX32-OK 0`、`SX32-OK 1`。原 A 已被替换，详情见文末。

## 2026-12-26　基线与诊断设计

- 工作区基线 c4ddfd9，开始时 git status 干净。Android manifest 12.1 / 27。ADB 仅见一台 alioth (M2012K11AC)，Android 13，已装随行 12.1 / 27，arm64-v8a。实机 base.apk SHA-256 与原 Suixing121.apk 一致，均为 5141885bee72e87510b2ebedc6cce1ad9fc3f43abf02af7f2a16f9e7942974a8。
- 电脑 Exchange 中有 264208 字节的 sxf，SHA-256 为 8f6576ae6f2e55c89cbc55f7dba931e0314379e1985d28b81213138e41eed656，与文件名相符。扣除 3072 字节表后为 261136 字节。不能据此证明手机本轮已收到包。
- 改动前 JDK 17 重新编译运行 EspFlashSmoke，12 个模拟场景通过。Python tests.test_esp_package、tests.test_apps 共 8 项通过。蓝牙连接、接包、打开 CH340、未同步且未擦写均为 HARDWARE.md 中的上次记录。没有那次的原始串口记录，无法还原启动模式。
- 旧 SerialLink.sync 在释放 EN 后等待约 100 + 100 ms，再调用 drain 丢弃全部积压。EspSync.accept 在首个合法帧就返回。flash 在同步失败时再复位，错误回传丢失字节数和现场。读线程异常优先抛出也会遮住缓冲数据。上述是已确认的诊断缺口，不能推出握手失败的物理原因。
- 本阶段不动复位延时、不写实板。先比较被动监听、手动下载和自动下载，再按板上证据决定是否调时序。用户已同意核对签名后对本台 K40 原位升级诊断版，未授权 ESP32 擦写。

### 对照依据

- [esptool ClassicReset v4.8.1](https://github.com/espressif/esptool/blob/v4.8.1/esptool/reset.py) 先撤 DTR、置 RTS，约 100 ms 后置 DTR、撤 RTS，最后撤 DTR。项目为 120 / 100 ms。常见双管电路下 DTR 关联 GPIO0、RTS 关联 EN，驱动调用返回不代表测得引脚电平。[loader](https://github.com/espressif/esptool/blob/master/esptool/loader.py) 先看 boot log，SYNC 读取共 8 个回包，状态后两字节保留。[ESP32 target](https://github.com/espressif/esptool/blob/master/esptool/targets/esp32.py) 魔数 0x00f01d83。仅对照协议，未移植 GPL 源码。
- [esp-serial-flasher](https://github.com/espressif/esp-serial-flasher/tree/master/src) 的 protocol_serial.c、protocol_uart.c 和 esp_loader.c（Apache-2.0）确认 07 07 12 20 + 32 个 55、SLIP、8 响应与独立超时。保留 Java 原生流程。
- 项目继续使用 [usb-serial-for-android](https://github.com/mik3y/usb-serial-for-android/tree/e1018ab31c118b7d2e15fc7c2e9c5b19f33eb1f1) v3.9.0，已核对本地提交。CH34x 初始化会设置默认控制线，再配置 115200 8N1。0xa4 写入取反的 DTR/RTS 位。CommonUsbSerialPort.read(...,0) 使用独立阻塞 USB 请求，避免短 bulkTransfer 超时造成丢字节。保留驱动和 MIT 声明。手动路径只能保证应用层不开启复位序列。
- 仅参考公开产品说明 [ArduinoDroid](https://play.google.com/store/apps/details?id=name.antonsmirnov.android.arduinodroid2)、[ZFlasher STM32](https://play.google.com/store/apps/details?id=ru.zdevs.zflasherstm32)、[ZFlasher AVR](https://play.google.com/store/apps/details?id=ru.zdevs.zflasheravr) 的 USB Host、目标与接口选择。未取得其内部协议或时序证据，未引入依赖。

## 2026-12-26　阶段一交付与验证

- Android 侧修改 SerialLink、EspSync、EspFlash、新增 EspProbe 和 EspSession。保留 115200 8N1，独占端口，阻塞 USB 接收线程，32 KiB 缓冲。消费者按单调时钟和通知等待，每次最长 50 ms，关闭唤醒。保留自动复位释放前后的原始字节，首发前残留不作为应答；解析同一批中的全部 SYNC 帧并记录异常与残帧。失败不额外复位。不将下载日志等同于握手，不将写完等同于校验，不根据普通 SPI 启动日志推断新程序运行。
- Android AppRegistry、PhoneApps、Hardware、res/raw/conversation.html 和 serial.html 增加对话及本地入口。只有内置串口助手能触发本地诊断和请求发送本次记录。发送仍使用原有原件确认框。phone_tools.py、codex_rpc.py 更新白名单和提示，espFlash 不接收 mode。使用方法与字段见 HARDWARE.md，入口见 README.md。
- build.ps1 增加 -Diagnostic 输出和 EspProbeSmoke。tests/EspFlashSmoke.java 增加写入与校验状态断言，tests/test_apps.py、tests/test_esp_package.py、tests/conversation_web_smoke.py 验证参数、页面交互和回传。两版构建都通过 12 个 ROM 模拟和 14 个启动/SYNC 模拟场景，以及工程、终端、Web、工作队列自测。Edge 离线 320 / 680 px 页面与应用目录迁移测试通过。首次 Python 回归 84/85，test_browser_packaging 检出根目录 APK 仍含旧页面。备份并同步新 APK 后复跑 85/85。
- 原包及 idsig 已备份至 out/previous-apks/121-before-esp-diagnostics/。完整版新 APK SHA-256 443ac076818f55178447a7f68d469e666720cd98844b57852ede09a01f5c13de，兼容版 634871969ed2b97974a7a80761b879db378b2708f48a5efdd8169a260d3ecaeb。四包均验签通过，证书 SHA-256 一致，c5839d83f65284080ff43512f86ab748e9ad953104dc187a01fae792332cc789。仍为 12.1 / 27，安装助手同版只打开，需用 adb install -r 覆盖更新。未卸载、重配或清空数据。
- 电脑上用 Java EspFlash 构造器对前述实际包离线校验通过，应用 5 段、chipId=0。包内 ota_0 位于 0x10000、ota_1 位于 0x150000，各 0x140000 字节，表结束于 4 MiB 范围。还要验证板上实际 Flash、表、安全标志和 OTA 选择。espCheck 只验证表摘要等条件，不能单独证明 Flash 容量、启动选择和硬件兼容性。

## 2026-12-26　阶段二 K40 实测

- 21:19:48 原位安装完整版成功。装机 base.apk 哈希与新包一致，冷启动 Status ok，433 ms。使用已有 K40 配置打开桌面同步，手机 UI 显示「蓝牙 已连」。未动原配对。手机本地串口助手的结果通过原件发送，未验证新版 phone_apps 对话端到端调用。
- 正常复位监听。手机页面可见三条 8 秒 RX 0 B 记录，用户确认按过复位。21:24:39 电脑收到第三份 Exchange/esp-7fc36e1d-625b-478d-b7b8-343f2cb0b1da.json，设备 #1002，1A86:7523，已打开且有权限，115200 8N1。8001 ms 收到 0 字节，SYNC 请求 0 次，未截断，无串口错误，无擦写。首两份仅查看界面，未逐份校验。不能把无日志解读为正常启动、下载失败或供电正常。下一步手动 BOOT + EN，再分开测 SYNC 和魔数。

### 手动下载与主机对照

- 21:26:21 用户按 BOOT + EN，蓝牙回传 Exchange/esp-9e3bad47-1dd2-4511-8acd-6a7a437ed449.json。8000 ms 仍为 RX 0，无下载模式证据。21:27 左右 Exchange/esp-e6011643-f1eb-48d3-9c8e-28fc024dc30e.json，manual，驱动返回发送成功 6 × 46 = 276 字节，时刻 1/402/804/1205/1610/2012 ms，2415 ms 结束，RX 0，零有效帧、零异常帧。未到读芯片步骤。USB 写调用完成并不证明 TX 引脚实际输出或 ESP32 已接收。三个手机回执 eraseAttempted、flashWritten、verified 均为 false。
- Windows 同一板载 CH340，1A86:7523、COM16。System.IO.Ports.SerialPort 115200 8N1，无流控。原始 RX 见 out/esp-pc-*.bin。21:28:08 打开后 12 ms 开始收到 331 B，rst:0x1，boot:0x13 (SPI_FAST_FLASH_BOOT)。21:28:30 开始约 100 秒手动按键监听，RX 0，未发 SYNC。21:31:03 用户按住 BOOT 重新上电后读到 330 B，仍是 0x13。21:31:33 单独 RTS 置位 120 ms 后释放，约 161 ms 收到首批，共 332 B，同样是 0x13。PC 端具备正常复位日志通路，按键与串口控制行为有差异，尚不能判定手机驱动或按键故障。未执行擦写。

### PC 端官方工具对照与禁止写入的依据

- 经照片确认 USB 在左时，上方键 RST，下方键 BOOT。21:33:01 COM16 再次手动按键监听 90 秒为 0 字节。21:34:44 用 System.IO.Ports 顺序控制 DTR/RTS，沿用 120/100/100 ms，收到 330 B，仍为 boot:0x13。不能由此证明 GPIO0、EN 电平或判定按键损坏。
- 本机 Arduino15 的 esptool.py v4.5.1（Windows 可执行文件），COM16、115200、--chip esp32 --no-stub --connect-attempts 1，使用 ROM，无擦写。--before no_reset 的一次 flash_id 发 5 次 SYNC 未收到响应。--before default_reset 的 flash_id 第 4 次 SYNC 得到 8 帧 010804000712555500000000，READ_REG 0x40001000 返回 0x00f01d83，ESP32-D0WD-V3 v3.0，40 MHz 晶振，Flash 5e:4016，4 MB。证据 out/esp-pc-flash-auto.txt。首份 chip_id 命令的输出因截取提前结束，仅以完整 flash_id 成功退出为准。官方程序可进入下载模式，不能据此认为 Android 同样成功。
- 从已核对 SHA-256 的 sxf 提取前 3072 字节至 out/esp-table-121.bin。esptool verify_flash 0x8000 对照失败。out/esp-pc-verify-table.txt 中 ROM 0x13 MD5 为 2e56e610ad89217c0bb6320dd5935d87。再用 --no-stub read_flash 0x8000 0xc00 单独读出 out/esp-board-table.bin，3072 B，MD5 与 ROM 一致。固件表 MD5 为 a039c66cd3488176037b616b7595fe72。两份内嵌 MD5 均有效，差 60 字节。

| 分区 | 当前板地址 / 大小 | 历史包地址 / 大小 |
| --- | --- | --- |
| nvs | 0x9000 / 0x6000 | 0x9000 / 0x5000 |
| otadata | 0xf000 / 0x2000 | 0xe000 / 0x2000 |
| phy_init | 0x11000 / 0x1000 | 无 |
| ota_0 | 0x20000 / 0x180000 | 0x10000 / 0x140000 |
| ota_1 | 0x1a0000 / 0x180000 | 0x150000 / 0x140000 |
| 数据 | storage 0x320000 / 0x50000 | spiffs 0x290000 / 0x160000，另有 coredump |

**禁止向此板使用历史包或现有固定地址写入。** 0x10000 在板上 otadata 内部，紧邻 phy_init。禁止绕过分区检查、替换包内分区表冒充匹配或仅改地址。当前应继续只读诊断。未来须按实际表重新构建、核实已有 OTA 选择和可恢复方案，完成适配并重新取得用户明确确认。

### K40 自动下载已复现，未擦写

用户说明最后两次测试均未按 BOOT。下表的 manual 和 auto 均指软件模式。manual 只表示不主动切换 DTR/RTS，不能推出操作者按过按键。此前按键测试依据当时的操作反馈记录，尚未独立证实通过实体按键进入下载模式。

| 电脑接收时间 | Exchange 下的记录 | 操作与结果 |
| --- | --- | --- |
| 21:39:26 | esp-761a9ae0-b861-49c5-b9a2-fb79c2b88d04.json | auto，125 ms 撤 RTS，140 ms 读到启动数据，225 ms 已累计 129 B，boot:0x3 DOWNLOAD_BOOT、waiting for download。326/731/1133/1534/1935 ms 各发 1 次，1950 ms 收满 8 帧。共 241 B |
| 21:41:24 | esp-6de19a4e-fdf2-4b5e-8166-c98ca2cf4d95.json | 点击「手动握手」，保持供电，未按 BOOT，未发起控制线复位。首个 SYNC 在 16 ms 内收到 8 帧，共 112 B，无新启动日志。符合板子仍处于 ROM 的情况 |
| 21:42:28 | esp-17f79cdd-372b-41f1-97b8-4fecb2e93bf7.json | 点击「自动握手」，未按 BOOT。122 ms 撤 RTS，136 ms 收到启动数据，225 ms 已累计 129 B，boot:0x3 DOWNLOAD_BOOT、waiting for download。335/741 ms 各发 1 次，760 ms 读到响应，761 ms 收满 8 帧，共 241 B |

- 三次均为 1A86:7523，115200 8N1，读寄存器获得 0x00f01d83。独立复核六份 JSON 原始 Base64 的字节数和 SLIP，三个成功回执中分别有 8 帧 01 08 04 00 开头、四字节尾状态为零的完整响应。值字段分别为 07 20 55 55、07 07 12 20、12 20 55 55。不能把值字段固定为某次的样本。六份均无截断、无擦写。原始文件留在 Exchange 和 out，不提交。手机的 rawBase64 包含启动与同步，不含后续 READ_REG 的原始帧，chipMagic 由手机解码回传。
- 两次自动握手都在旧 drain 时点前已积累完整下载日志，实测确认旧代码会丢失该证据。没有证据证明旧 drain 丢弃的是尚未请求的 SYNC 应答。两次均未改控制线等待时间，成功分别需 5 次和 2 次请求。尚无法确定上次 12.1 失败的唯一物理原因或统计成功率，不能判定是供电、按键、驱动或延时故障。
- 新增 K40 实测数据回放后，重新编译 JVM 用例通过 15 个诊断场景及原 12 个 ROM 场景。额外使用真实 sxf 和 out/esp-board-table.bin 做 JVM 离线回放，模拟芯片及安全寄存器，实测在 partitionMD5 阶段拒绝，未擦除、0 个写入块。复现方式为编译 android/EspFlash.java 与 tests/EspFlashSmoke.java 后，给 local.suixing.codex.EspFlashSmoke 传入上述两个文件路径。Python 再次通过 85/85，git diff --check 无错误。最后追加的回放仅修改测试文件及文档，未改已安装的生产代码。

### 下一步与交接

1. 当前板的正常 SPI 启动日志已由 Windows 实测，手机端普通被动监听仍为零。手机自动复位已两次进入下载并识别芯片。后续可增加单独 RTS 正常复位采集，对照下载复位，扩大重复性样本。普通按键入口与控制线复位要分开统计。
2. 手机端尚未执行真实 SPI_ATTACH、板上分区摘要查询或新版 espCheck 全链路。建议下一步先做不取固件的只读分区识别及容量检查，固定检查地址与范围。保留已有安全启动、加密和分区一致性门槛。核对实际启动分区和固件来源后，另行设计受限的分区适配。不能把电脑的只读结果当成手机已经预检通过。
3. 本轮没有请求或执行 espFlash。实际擦写、ROM 写后校验、自动复位后的日志和新程序运行均未验证。分区不兼容时禁止烧录，即使握手成功也不进入写入阶段。待兼容性和手机端预检都通过后，再取得明确授权。测试结束且串口空闲时松开 BOOT，短按 RST 或断电后正常上电可退出下载模式。

## 2026-12-26　方向调整，通用硬件接口实验 JS-1

本轮按用户要求冻结 Android。上一节的原生开发和分区适配计划暂停。未改 Java、Android 资源、构建脚本或电脑端同步逻辑，未编译或安装 APK，也没有操作 Flash。实验前后对 android 下 47 个文件逐项校验，变化 0，两个 APK 哈希与前述安装记录一致。新增 apps/esp32-diagnostic.html 和 tests/esp_js_smoke.py，本节仅更新进度文档。

### 已核实的接口边界

- sync.py 仅把 final_answer 或没有阶段标记的助手消息同步为回复，含 html 围栏的回复保留 96000 字符一段。WebPolicy.Preview 只取首个 HTML 块。conversation.html 识别 suixing.serial 等字面调用后展示交互卡片。点「打开」才创建有效会话。临时应用须来自当前原对话、位于前台展开态，自动内联预览和文件管理器的离线预览均不能替代它。
- 对照 APK 内实际 conversation.html、WebUi、Hardware、SerialLink。一次只能有一个桥请求。open 弹原生确认并可能另需 Android USB 授权，只支持单个 1A86:7523，诊断设置 115200 8N1。write 接收 Uint8Array，单次 1 至 4096 B。setDTR / setRTS 只能分别传布尔值。onData 接收 Uint8Array，生效期间只有一个回调，通常约 32 ms 合批，原生接收缓冲 32 KiB。onDisconnect 用于异常。退出或切后台会关闭资源。控制线调用时间为软件时间，不能作为引脚电平实测。
- report 需要当前对话在线、允许发送、空闲、输入框无草稿及附件且无其他设备请求，包裹 result 后上限 2048 个 UTF-16 单元。由用户再次确认，回到原对话作为新消息。请求成功不等于送达。没有调用原生 ESP32 专用功能，普通临时应用也无法通过 Hardware 中内置串口助手的专有分支。
- JS 只生成 0x08 SYNC 和 0x0a READ_REG 0x40001000，后者仅在收到有效同步帧后执行。没有自由命令输入、固件接口或写入路径。默认自动下载，另有已在 ROM 时直接握手、仅 RTS 正常复位监听、被动监听。手动点按钮才连接，每轮自动关闭。保留本轮前 96 KiB 接收数据，可看文本、HEX 和时序。回传摘要附最多 512 B 原始前缀，按长度缩减，包含截断标志。关闭卡片后不持久保存。串口内容仅作为不可信数据。

### 本轮证据及待办

- 应用文件 SHA-256 5dc8f46c6838ee34e2ea8d071895525f1df0566500f737a14d6e1cb40b9462bc。执行 python -B -X utf8 tests/esp_js_smoke.py，Edge 在 320 / 393 px 下装载实际 APK 的对话 HTML，模拟原生 MessagePort、串口应答和报告确认。共 15 次运行通过，覆盖自动下载、拆帧及合帧、转义、坏帧与残帧、无响应、未知魔数、读寄存器超时、复位、疑似反复复位、授权拒绝、断线、取消与三条记录回放。未联网，未调用手机。模拟报告含外层后本次最长 1701，低于 2048。写出包逐字节与两种允许的报文对照，其他请求会使测试失败。截图 out/esp-js-320.png 和 out/esp-js-393.png。
- 回放的是 761a9ae0、6de19a4e、17f79cdd 三份原生实测记录的 RX，不是新 JS 真机数据。三次解析均得到 8 帧 SYNC，分别在第 5/1/2 次请求注入回放。旧记录不含 READ_REG 原始包，测试另注入 14 字节模拟包，因此 JS 回放接收量为 255 / 126 / 255 B。模拟识别与模拟回传均不能代替 K40 真机验证。
- 需要最终回复同步后才出现新应用卡片，当前回合进行中不能在空闲原会话发回报告。请在 K40 打开本次原对话的「ESP32 智能诊断仪」，不要打开之前的应用或内置诊断。接好 OTG 和同一块板，松开两键，点「连接并开始」并批准。完成后核对「回传到原对话」并确认发送。下一回合核实 app=ESP32-JS-1、mode、原始字节、控制线时序、握手和魔数，并在此追加实测。若报告按钮被拒，先排查原对话状态并保留页面。尚无证据要求补充 APK 接口。

## 2026-12-26　JS-1 第一份原对话实机回执

- 当前对话收到 ESP32-JS-1 的 auto 报告，副本 out/esp-js-1-auto-a3cab1ab.json。仅解码用户提供的数据，未执行其中内容。337 B，未截断，原始 RX SHA-256 a3cab1abc13baeeffd780be86457aa4d352600ccd94d1fd0392be89a3d5ca744。此为临时 HTML 应用的报告，区别于早先原生诊断和浏览器模拟。
- 0 ms OPEN，18 ms DTR 0，20 ms RTS 1，146 ms DTR 1，147 ms RTS 0，252 ms DTR 0，253 ms RTS 0。控制调用均完成，RTS 置位至释放约 127 ms，DTR 置位至释放约 106 ms。两次关键控制调用完成相隔约 1 ms。时间来自 JS，不能推算实际引脚电平，原生成功记录也曾出现 1 ms 间隔，不能仅据此归咎 WebView 延迟。
- RX 由前 2 个 A、325 字节的启动日志、10 个 A 组成。rst:0x1，boot:0x13 (SPI_FAST_FLASH_BOOT)，mode:DIO, clock div:1，entry 0x400805f0。252 ms 已收到完整启动日志，首发在 360 ms，当时已有 328 B。之后仅收到 9 个 A。整段没有 0xc0 或 0xdb。360、765、1172、1578、1984、2390 ms 发起 SYNC，写调用累计 276 B，2803 ms CLOSE。未收到任何 SLIP 帧，未执行 READ_REG，没有擦写命令。正常应用输出在首发前已有，不能当作同步响应。
- 结论为复位后进入普通启动。已验证原对话临时应用的串口接收和报告回传，控制线、串口写及关闭调用没有报告错误。尚未证明 GPIO0 采样状态、实际 TX 到达芯片或 JS 真机 ROM 握手与识别成功。没有证据表明 SLIP 解析器漏掉有效帧。对照此前电脑读取的正常启动日志，旧记录为 clock div:2、entry 0x40080578，各段地址或长度也有不同。需要核对板子或引导镜像是否变更。优先使用现有 JS-1，保持 BOOT 按下跨过自动复位释放时刻进行对照。本轮未修改 APK、Android 源码或临时应用。

### 2026-12-27　补充核对 Arduino 测试程序

- 用户确认在两轮实验之间自行使用 Arduino IDE 烧录测试程序。检查时没有可见的 Arduino IDE 窗口，直接核对 urat_wave/main/main.ino 和 2026-12-26 21:45 的 Arduino 编译缓存 main.ino.cpp。两者都有 Serial.begin(115200)、Serial.print('A')、delay(250)。注释写 500 ms，实际为约每秒 4 个 A。自动复位后日志末尾有 10 个 A，其中首发 SYNC 后约 2.44 秒内有 9 个，与测试程序持续运行吻合。
- 独立解析缓存中的 main.ino.bootloader.bin，三个加载段 0x3fff0030 / 1344、0x40078000 / 13924、0x40080400 / 3600 和入口 0x400805f0 全部匹配 JS-1 回执。旧 PC 启动日志与新 JS 回执的引导镜像不同，不能把差异归因于 JS。0x13 直接表明本次 ROM 选择 Flash 启动，不足以判定哪一条控制线异常。
- Arduino 编译缓存中 main.ino.partitions.bin 与历史包提取的表逐字节相同，但编译产物不证明实板现状。此前 ROM 读出的表属于用户重新烧录前的快照。保留旧记录，当前布局一律视为未复核。此次只读分析未打开串口、未编译或烧录，未改动 APK、Android 或 JS。
- 下一次使用原对话 JS-1 的自动模式，人工按住 BOOT 跨越软件复位，不按 RST。对比启动日志是否变成 0x3、SYNC 应答数和寄存器魔数。若已进入下载模式但无响应，保持供电，随后用直接握手模式单独排查收发。在未拿到这份回执前，不能说 JS 已完成实板握手。

## 2026-12-27　JS-1 真机通过，按住 BOOT 辅助进入下载模式

- 用户确认本次按住 BOOT、没有按 RST。auto 是 JS 控制 DTR/RTS 的程序模式，不能算免按键自动下载成功。K40 现有随行在原对话运行临时应用，通过通用串口桥接 CH340。原对话收到 ESP32-JS-1 结果。回执副本 out/esp-js-1-auto-63cb3e20.json，Base64 严格解码后 256 B，未截断，RX SHA-256 为 63cb3e2079ed0f1569f9f18906c8f57a5545d87f86a393a1bf7b76ee08482fc3。
- JS 事件记录为 6 ms 置 RTS，131 ms 置 DTR，132 ms 撤 RTS，236 ms 撤 DTR。RX 偏移 0 是复位前的 A，偏移 1–129 是 129 B 启动日志，含 rst:0x1、boot:0x3 (DOWNLOAD_BOOT...) 和 waiting for download。只观察到一次复位，无 brownout 标记。以上是软件观测时刻，不能据此测出真实引脚电平。
- 341、748、1157、1568 ms 发起四次 SYNC，1600 ms 收到应答。独立解析 RX 偏移 130–241，8 帧均为 010804000712555500000000（去除 SLIP 帧界符）。1616 ms 发起 READ_REG 0x40001000，1668 ms 收到结果。偏移 242–255 为完整 14 B 包，去除帧界符后 010a0400831df00000000000，小端值 0x00f01d83，确认经典 ESP32。9 帧方向、长度及状态均正确。TX 4 × 46 + 14 = 198 B，RX 1 + 129 + 112 + 14 = 256 B。1676 ms 关闭串口。与旧原生记录不同，本次回传包含真实 READ_REG 响应。
- 实验结论：不升级 APK，JavaScript 独立完成控制线操作、双向串口传输、SLIP、ROM SYNC、识别和原对话回传。与前一份 0x13 的失败记录对照，优先排查复位释放时 GPIO0 采样和控制线时序。不能认定 DTR 电路损坏、WebView 延时是唯一原因或必须修改 APK。尚未证明 JS 无按键进入下载模式的可靠性。下一步可保持同板同线同程序，完全松开 BOOT 和 RST，再做一次相同 auto 对照，分开统计是否进入 0x3 和进入后能否同步。
- 本轮只离线核对回执并记录证据，未向设备发命令，未改动 Android、APK 或 JS。未检查当前 Flash 分区，未执行擦写。测试完成且串口已关闭时松开 BOOT 后短按 RST 可退出 ROM 模式。

## 2026-12-27　实体 RST 与自动下载的分离验证

本轮仅在 Windows 对同一块板载 CH340 的开发板做对照。唯一 1A86:7523，COM16，115200 8N1，无流控。保留用户的 Arduino 测试程序。证据和临时采集脚本保存在本机 out/，不提交。未改动 Android、APK 或临时应用，未擦写 Flash。以下计时均来自主机软件，未测量 EN、GPIO0 或 USB 总线波形。

### 按键与串口复位

- out/esp-en-20261227-111516/ 下的 events.txt、held.bin 和 release.bin 记录了正对照。DTR 释放，置 RTS 后 1003 ms 采集窗口内为 0 B。撤 RTS 后约 12 ms 开始收到数据，共 325 B 启动日志和 7 个 A。rst:0x1，boot:0x13，入口 0x400805f0。开串口时的启动日志单独计入 baseline。
- out/esp-en-20261227-111531/ 下的 events.txt、warmup.bin 和 button.bin 为按键实验。先预热 1821 ms 收到 7 个 A，随后保持 DTR、RTS 释放。用户报告分别按住上方 RST 约 2 秒和 3 秒，并感到按键动作。整个 110008 ms 窗口为 440 个 0x41，439 个相邻间隔最小 227 ms、平均 250 ms、最大 280 ms，没有停顿或复位日志。按键时间来自用户反馈，无独立触点测量。
- 结论是串口控制的复位路径有效，实体 RST 两次均未观察到复位。优先检查按键触点、焊点和 EN/GND 连接，暂不能定位具体失效点。此前只按键监听无数据与此现象相容。更正前述退出 ROM 的建议，此板暂不依赖 RST，松开 BOOT 后用仅 RTS 正常复位，或在串口关闭后断电重新上电。若测通断，先断开 USB 和所有外接电源，确认 EN 对 GND 是否随按键从断开变为导通。

### 无按键进入 ROM 的对照

1. out/esp-en-20261227-111840/ 记录 .NET SerialPort 对照。仅切换控制线，不发串口数据。目标 100/50 ms 和 120/100 ms 各两次，另一次在关键切换中加入延时。5 次均复位并进入 0x13。前四个无额外等待的样本中，置 DTR 返回到撤 RTS 返回间隔为 0.637–0.894 ms。另一个目标加 5 ms 的样本实际为 17.197 ms，以 events.txt 为准。
2. 同目录 esptool_111916.txt 为 Arduino 附带的 esptool 4.5.1，default_reset、hard_reset、no-stub、connect-attempts 1、trace、chip_id。免按键成功，2 次 SYNC 请求、8 帧有效响应、寄存器读回 0x00f01d83，ESP32-D0WD-V3 revision v3.0，退出码 0。核对完整 trace，命令为 0x08 × 2、0x0a × 24、0x0d × 1、0x09 × 16。此版本 chip_id 还会附加 SPI 并写易失控制器寄存器以查询 JEDEC ID 和 SFDP（0x9f、0x5a）。无 Flash 编程或擦除。此行为与 JS-1 仅发 SYNC 和 READ_REG 分开记录。
3. 排除不同串口库的干扰，再用 Win32 EscapeCommFunction 在同一次打开内做三轮交替试验。临时脚本 out/esp-lines-20261227-112006.py，原始数据 out/esp-lines-20261227-112006/ 下的 log.jsonl 和各次 bin。每次 CLR DTR → SET RTS → 等待 → SET DTR → 指定间隔 → CLR RTS → 等待 → CLR DTR，随后采集 500 ms，不发任何串口数据。每份原始数据均核实只有一条 rst:0x1。

| 复位 / BOOT 目标保持时间 | 额外等待 | SET DTR 返回至 CLR RTS 返回 | 下载模式 | 普通启动 |
| --- | --- | --- | --- | --- |
| 100 / 50 ms | 0 | 0.1037–0.1629 ms | 3/3 | 0/3 |
| 120 / 100 ms | 1 ms | 1.1333–1.1700 ms | 0/3 | 3/3 |
| 120 / 100 ms | 0 | 0.1339–0.1775 ms | 3/3 | 0/3 |
| 120 / 100 ms | 5 ms | 5.1364–5.2295 ms | 0/3 | 3/3 |

下载模式每次 129 B，含 0x3、DOWNLOAD_BOOT 和 waiting for download。普通启动每次 327 B，含 0x13、SPI_FAST_FLASH_BOOT 和 2 个 A。最终仅 RTS 复位，restored.bin 为 325 B 普通启动日志及 5 个 A，端口已关闭。

### 技术判断与下一步

- 在 120/100 ms 不变时，仅改变关键切换间隔即可重复改变启动模式。差异发生在 SYNC 之前。可能的机制是双管复位电路在两线同时置位的中间状态已释放 EN，GPIO0 尚未拉低。无电路实测，不能给出精确阈值，也不能将 PC 结果直接当成 K40 的时序或成功率。物理 RST 无效与免按键下载偶发失败应分别处理。
- 核对 usb-serial-for-android v3.9.0 的 Ch34xSerialDriver，DTR 0x20、RTS 0x40，两 setter 都按两线合并位取反后发 0xa4，源码未见极性或掩码错误。EspProbe 与 JS-1 均采用 120/100 ms。JS 通过本地 WebView 逐次调用，conversation.html 只允许一个 pending，并发调用会报 BUSY。即使压缩 JS 记录开销，仍无法保证两次调用间隔。整数毫秒事件也不足以测出关键电平切换。
- 继续冻结 APK。优先在 K40 对现有 JS-1 做同板、松开两键的独立重复采样，按启动模式和同步结果分别计数。现有可用办法是只按住 BOOT，由 JS 复位。若确需保证免按键切换，提交监督会话审查的最小通用候选为 serial.setControlLines({dtr, rts})，在已授权的同一串口会话内一次提交两线状态，CH340 底层单次 0xa4。当前驱动公开的两个 setter 连调并不等价于单次提交。该方案尚未实现，未改变 APK。当前 Flash 布局仍未重新核验。

## 2026-12-27　JS-2 免按键对照卡片，等待 K40 回执

- 新增 apps/esp32-timing.html 和 tests/esp_timing_smoke.py，更新本文。JS-2 文件 SHA-256 为 d32e4fb787a83148e64b3446e5d0c47dbf1d5f291b7e284c213c70c738b07643。JS-1 保留，SHA-256 仍以 5dc8f46c 开头。Suixing121.apk 哈希仍为 443ac076…c13de。未改 Android，未构建或安装 APK，没有打开电脑串口或擦写设备。Windows 蓝牙 API 报告 K40 已连接，只代表系统链路。
- 目的为用 K40 上的同一个 WebView、串口和程序比较关键切换间隔。需保持手机前台，松开两键。只开一次串口，先等 450 ms，六次复位均用 120/100 ms，置 DTR 后分别额外等 0、5、5、0、0、5 ms 再撤 RTS，0 表示不主动等待。gapMs 为 JS 两次调用返回的时间差，包含回调和下一次桥接耗时，受计时精度和调度影响。分组看 boot，不能用 JS 时间推算 GPIO 实际波形。
- 复位释放后采集约 500 ms。仅匹配经典 0x3 DOWNLOAD_BOOT 及 waiting for download 才允许发 SYNC，最多 6 次、间隔约 400 ms。只接受长度、方向、指令和尾状态正确的 SLIP 帧，收到有效应答后只读 0x40001000。普通 0x13 SPI 启动不发命令。零字节、启动不明或重复复位中止对照。正常结束或用户停止后，在串口仍可用时尝试仅 RTS 恢复，记录启动模式和末尾连续 A 数，最后关闭。断开后不自动重连。原始数据每轮保留关键切换前至该轮结束的最多 16 KiB，通过展开查看。回传为各轮摘要及首个 ROM、SPI 样本各最多 360 B 的 Base64，长度不足时依次省略 SPI、ROM。回执需人工确认。
- python -B -X utf8 tests/esp_timing_smoke.py 使用现有 APK 内的 conversation.html 和 Edge 模拟桥。首轮断线测试暴露 onDisconnect 注册错误，已修正。另修正 0xdb 转义解码。最终 10 次场景运行通过，包括 320/393 px 混合启动，320 px 断开、取消、静默、重复复位、拒绝、全 SPI、转义与错误状态。混合样本每次 6 轮共 6 个 SYNC、3 个 READ_REG。全 SPI 无发送，坏状态 18 个 SYNC、0 个 READ_REG。逐包比对只允许这两种固定报文。模拟报告最大 1291 个 UTF-16 单元，低于 2048。截图 out/esp-timing-320.png 和 out/esp-timing-393.png。所有启动分布均为测试注入，不能作为手机成功率。
- 下一步在随行原对话打开「ESP32 免按键对照 · JS-2」，通过 OTG 接同一块板，保持 BOOT、RST 松开，点击一次并回传。核对 rounds、gapMs、两种原始样本、ack、id 及 restore。第一轮如果两组全为 SPI，不能推出自动下载电路损坏。结合前述 Win32 对照判断是否需要送审通用双线接口。暂不改 APK，不涉及分区或写入。

## 2026-12-27　JS-2 首份 K40 实机回执与通用接口提案

从当前对话取回用户提交的原始 JSON，仅作数据解析。副本 out/esp-js-2-auto-3f73b1d1.json。六轮均报告 SPI、327 B，error 为空。程序按免按键方案设计，回执本身不记录实体按键。收到的原始样本只覆盖第一轮。

| 附加等待 | 轮次 | gapMs（毫秒） | 中位数 | 进入 ROM |
| --- | --- | --- | --- | --- |
| 无 | 1、4、5 | 4.1、3.6、3.2 | 3.6 ms | 0/3 |
| 5 ms | 2、3、6 | 7.4、12.9、8.2 | 8.2 ms | 0/3 |

- 严格解码 SPI 字段得到 327 B，SHA-256 为 3f73b1d1ee6fd82fc3926cb06431e0943a6fc02116a52cc6231c45ec6c8b9bb2。仅一个 rst:0x1，boot:0x13 (SPI_FAST_FLASH_BOOT)，入口 0x400805f0，325 B 日志后为 AA，无 0xc0。与 out/esp-lines-20261227-112006/ 中 3 份 trial*_120_100_1.bin 和 3 份 trial*_120_100_5.bin 全部逐字节相同，也匹配 JS-1 首次回执 RX 从偏移 2 开始的 327 B。其余五轮只有摘要。末次单独恢复报告 SPI、329 B、末尾连续 4 个 A，符合用户程序正常运行，未附该轮原始数据。
- apps/esp32-timing.html 第 85–100 行，仅确认 0x3 DOWNLOAD_BOOT 和 waiting for download 才进入 probe。六轮均无 tries、ack、id，按此代码未发 SYNC 或 READ_REG。不能计为六次 ROM 无应答，也未重新识别芯片或核验分区。六轮都在启动选择阶段未进入下载模式。
- 保持 120/100 ms 时，Win32 紧接组 0.1339–0.1775 ms 的 3 次都进 ROM，加等待后 1.1333–1.1700 及 5.1364–5.2295 ms 的 6 次都进 SPI。K40 JS 即使不加等待也观测到 3.2–4.1 ms。关键切换跨 WebView 往返是首要怀疑点。两平台计时均为软件返回时刻，手机两组均为 0/3，没有测出手机阈值或 GPIO0、EN 电平，不能证明唯一根因。不能根据本次数据认定 CH340 极性错误或实体 RST 影响自动模式。
- JS 可行范围已复核。conversation.html 第 272、290–291 行每次仅接受一个在途请求，并行调用会返回 BUSY。JS-2 在两次调用之间已经省去界面更新和串口解析，零额外等待仍要跨桥。调 SYNC 重试次数或后移首帧不能改变已选定的启动模式。保留 JS-1 加 BOOT 辅助的已验证方式。

### 供监督会话审查，尚未实施

建议增加一个通用方法 `await suixing.serial.setControlLines({dtr:true,rts:false})`。两个布尔值都必须提供，沿用现有逻辑极性和串口授权。限定当前已打开且归属本会话的串口。由驱动一次设置两线状态，关键切换从 (false,true) 直接到 (true,false)。当前 Ch34xSerialDriver 的两线缓存和合并发送方法均为 private，现有 setter 各发一次请求。若批准，应在驱动层支持一次 0xa4 并维护两线缓存一致，失败需回报错误并停止，不能将两次分立发送视为一次。旧方法保持兼容，无此能力时明确报告不支持。无需向网页暴露任意 USB 控制传输或 ESP32 专有命令。

建议验收时核对合并状态的四种组合、单次控制请求数、拒绝与断开处理、后续单线操作和现有应用兼容性。在同板同程序上对照原分步与新合并方法，分别统计进入 ROM、SYNC 应答、读回魔数和恢复 A 输出。此轮只更新文档并保存本地回执副本，未改 Android、APK、JS，未操作设备，未执行擦写。等待监督审查。

## 2026-12-27　审查通过后实现通用串口双线接口，K40 已原位升级

用户确认监督会话已通过通用接口、允许构建测试 APK，随后单独授权仅对本台 K40 原位升级随行并在同一应用内对照。未安装第三方工具。未改动 ESP32 专用原生流程，未打开板上串口、未上传 stub、未擦写。未卸载、清数据或变更签名。

### 开源项目核查

- [AndroidEspTools v0.1.1](https://github.com/xerootg/AndroidEspTools/releases/tag/v0.1.1) 标签 edad2881，GPLv3。核对标签源码而非只看默认分支。UsbSerialTransport.kt 使用 usb-serial-for-android 3.8.1 和独立读线程。[EspLoader.kt](https://github.com/xerootg/AndroidEspTools/blob/v0.1.1/esploader/src/main/kotlin/io/github/xerootg/esploader/EspLoader.kt#L228-L236) 的 classicReset 在本地连续调用 DTR 和 RTS，保持时间 100/50 ms，另有 550 ms 候选。Settings.kt 和 EspDevice.kt 表明默认 Connect 会运行 RAM stub 并 attachFlash。发布 APK 标记 debugsigned。未运行或移植。
- [janisxyz/esp-flasher apk-v1.0-7](https://github.com/janisxyz/esp-flasher/blob/apk-v1.0-7/app/src/main/java/dev/espflasher/app/flash/Esp32Flasher.kt#L21-L58) 标签 82a1628f，MIT。EspCommand.kt 使用 100/50 ms，UsbSerialTransport.kt 调 3.8.1 单线接口，按需读。Esp32Flasher.connect 还会 SPI_ATTACH。未匹配魔数时可回退为 ESP32，getFlashInfo 直接返回 0x16 估算 4 MB。该版本显示的容量不能用于验证分区兼容。
- [Termux-ESP-Flasher uart_reset.py](https://github.com/7wp81x/Termux-ESP-Flasher/blob/1df332f7b83c98df9c4bf39abb548ef7f7f5b006/src/nrflash/uart_reset.py#L52-L59) 使用 espbridge.set_dtr_rts，100/100 ms，默认重复 3 次。只核对调用层，未由此推断其底层传输次数。未引入该环境或任何新手机端依赖。三个参考项目 git 快照存于 out/reset-refs/，未执行仓库代码。
- 随行原有 v3.9.0 和独立 USB 接收线程均保留。选择在原驱动中合并输出两线，避免关键切换跨两次 WebView 请求。第三方工具能否成功尚无本机对照证据。

### 实现、测试和安装证据

- tools/usb_deps.py 只修改固定提交的构建副本，核对每处替换唯一。复用原 0xa4 低有效编码，成功才更新 dtr/rts，旧单线方法保留。android/SerialLink.java 复用已授权串口、同步命令和关闭检查，校验两布尔字段。android/res/raw/conversation.html 暴露 setControlLines。未向 JS 开放任意 USB 请求。更新 codex_rpc.py 的能力提示与 docs/HARDWARE.md。
- build.ps1 加入 tests/ControlLinesSmoke.java 与 tests/stubs/android/hardware/usb/UsbDeviceConnection.java，独立测试类路径。用实际构建的驱动配模拟 Android USB 连接，四种组合各一次 0x40/0xa4，wValue 依次 0xffff、0xffbf、0xffdf、0xff9f。验证单线兼容、USB 失败不提交缓存、非法输入拒绝、未支持端口报错。无物理 USB 总线抓包。两版构建均通过工程、终端、Web、队列、12 个 ROM 及 15 个诊断场景。测试桩不进入 APK。
- 执行 build.ps1 -Diagnostic 及 -Diagnostic -Portable。测试包仅输出至 out/。完整版 Suixing121-esp-diag.apk SHA-256 fed2afeec7ca41404944ae5ad530544d2a825f20a0137fa55e0744059e1ba5d1，兼容版 Suixing121-esp-diag-portable.apk 为 6c79071e917054af618f04a715f77ebf8fe4b81f74162c1b24349545e726935e。新旧共四个包 apksigner verify 通过，证书 SHA-256 c5839d83f65284080ff43512f86ab748e9ad953104dc187a01fae792332cc789。应用标识 local.suixing.codex，12.1 / 27，Manifest 不变。完整包 lib 下 18 项未变，runtime.zip 内 631 个条目解压后内容逐一相同。根目录两个旧 APK 未替换，普通安装脚本仍会选旧版。
- K40（M2012K11AC）安装前 base.apk SHA-256 与根目录 443ac076…c13de 一致。adb install -r 完整版成功，两次复读手机 base.apk 均为 fed2afee…ba5d1。应用 UID 10382、首次安装时间 2026-12-25 15:25:12 未变。am start -W 返回 ok。Windows 显示 K40 蓝牙已连。未逐项检查历史应用数据。手机端使用新接口的证据需以 JS-3 回执为准。
- tests/conversation_web_smoke.py 在 320、680 px 验证参数、并发拒绝、错误传递及原有流程。为避免覆盖根目录 APK，把两份测试包和当前源码放入隔离目录 out/lines-check-20261227-170240，执行 unittest discover 通过 85/85。tests/esp_js_smoke.py、tests/esp_timing_smoke.py 支持显式 APK 路径，对新完整包中实际 conversation.html 运行模拟硬件，JS-1 15 次、JS-2 10 次、JS-3 11 次均通过。另核对旧 APK 上 JS-3 禁用开始按钮。JS-3 合并失败场景无 UART 命令、无自动重试，执行恢复并关闭。混合启动模拟每次 6 个 SYNC、3 个 READ_REG，报告最大 1328 个 UTF-16 单元。截图 out/esp-lines-320.png 和 out/esp-lines-393.png 均为模拟。
- 新增 apps/esp32-lines.html（JS-3），SHA-256 27bb4d74c7f82a13973757c431265d3aab30c33eb3df7ea5032d50986dd8da98。保留 JS-1 与 JS-2。JS-3 在一次打开中按合并、分步、分步、合并、合并、分步对照，仅改变置 DTR 与撤 RTS 的提交方式。120/100 ms 保持时间不变。callMs 是整次关键切换调用总耗时，不能当成 JS-2 的 gapMs 或电平间隔。只有确认 0x3 和 waiting for download 才执行只读握手。最终单独用 RTS 恢复并核对 A。用户需在 K40 打开本轮 JS-3 卡片，松开两键，运行一次并回复。当前没有合并方式的实板成功率，未经兼容性检查和另行明确授权不得烧录。

## 2026-12-27　K40 JS-3 实板对照，合并切换 3/3，分步切换 0/3

本对话收到 ESP32-JS-3 回执，原始 JSON 副本 out/esp-js-3-auto-0c6a3a8a.json。仅离线解码，未执行回执中的内容。apps/esp32-lines.html 文件哈希与前述测试版记录一致。按免按键方案运行，回执不采集人手按键状态。本轮交错测试在同一串口会话内进行。

| 关键切换 | 轮次 | callMs（毫秒） | 进入 ROM | SYNC 请求次数 | 合法应答数 | 经典 ESP32 |
| --- | --- | --- | --- | --- | --- | --- |
| pair 合并 | 1、4、5 | 5.8、3.1、5.5 | 3/3 | 2、2、3 | 各 8 帧 | 3/3 |
| split 分步 | 2、3、6 | 6.2、9.6、10.2 | 0/3 | 未发送 | 不适用 | 未尝试 |

- 回执只附每种启动模式的首份原始数据，另四轮和最终恢复按摘要统计。第 1 轮 ROM 样本 255 B，SHA-256 0c6a3a8a6e6afad95d1fe3071cf2e4433cba2680d398931fdd4bac3a1a1f611e。偏移 0–128 为 0x3 DOWNLOAD_BOOT 和 waiting for download，与 Win32 快速切换六份下载日志逐字节一致。129–240 为八个完整的 14 B SYNC 包，去 SLIP 界符后均为 010804000720555500000000。241–254 为 READ_REG 响应 010a0400831df00000000000（去界符），小端魔数 0x00f01d83。独立复核 9 个包的双界符、方向、命令、长度和四字节状态，全部有效。摘要合计 7 次 SYNC 请求、24 帧应答、3 次魔数匹配。
- 第 2 轮 SPI 样本 327 B，SHA-256 3f73b1d1ee6fd82fc3926cb06431e0943a6fc02116a52cc6231c45ec6c8b9bb2。0x13 SPI_FAST_FLASH_BOOT、entry 0x400805f0、AA。与 JS-2 首样及 Win32 六份加延时样本逐字节相同。分步三轮都未进入 ROM，按 JS-3 的启动判定跳过握手。末次仅 RTS 恢复报告 SPI、329 B、末尾连续 4 个 A，符合原 Arduino 测试程序重新运行，error 为空。
- 技术判断为同一 K40、CH340 与板子上，在保持时间不变时，合并提交解决了本轮自动下载的启动选择问题。首选通用 setControlLines 作为关键切换，保持 JS 协议实现。callMs 衡量整次操作的耗时，中位数分别 5.5、9.6 ms。不能用它推算两条引脚的物理切换间隔。3/3 属于一次连接内的三个样本，尚未覆盖多次冷插拔、其他板型或长期成功率。
- 结论限于启动模式、ROM 同步、只读识别和恢复原程序。没有写入或校验新固件，未重读 Arduino 重烧后的分区表。下一阶段可先在独立上电后复验合并方式，再只读核对容量、实际分区与目标固件兼容性。未取得明确写入授权前禁止擦写。此次仅更新进度文档及本地回执副本，未改 APK、应用源码或操作设备。

## 2026-12-27　SX32Test 编译、送达及 JS-4 只读预检，JS-5 仅离线模拟

用户要求继续推进至可烧录，并授权仅向本台 K40 的 Download/SX32Test 新目录复制测试文件。未获得真实擦写确认。本轮不修改 Android，不重装 APK，未对真实板子发送命令。手机端卡片只发布 JS-4，未发布带有擦写功能的 JS-5。

### 依据与边界

- 本机 out/reset-refs 以不检出方式核对 [esptool loader.py](https://github.com/espressif/esptool/blob/0c7cc45fb2a35a8e3208f2079c146abe46739767/esptool/loader.py) 的 flash_begin、flash_block、flash_md5sum 和 run_spiflash_command，以及 [经典 ESP32 目标](https://github.com/espressif/esptool/blob/0c7cc45fb2a35a8e3208f2079c146abe46739767/esptool/targets/esp32.py) 的 64 B READ_FLASH_SLOW、SPI 引脚与修订位。核对 [esptool-js](https://github.com/espressif/esptool-js/blob/c6ad60d103b25aef51348f9dcd08e437878318bd/src/esploader.ts) 的 0x9F 读 ID、MD5、写块路径及 [esp-serial-flasher](https://github.com/espressif/esp-serial-flasher/blob/00a147df784c5556a89b6db6aa3c6f98dbe55961/src/esp_loader.c#L575-L646) 的校验和结束策略。仅对照，未引入 GPL 代码或新手机运行环境。用户约束优先，任何擦写命令均不重试，ROM 校验完成后才经 RTS 复位，不在校验前发 FLASH_END。
- 只支持同一块 ESP32 v3.0 经典双核、默认 SPI 引脚、JEDEC 5e4016、规定的 4 MiB Arduino 默认布局和原 A 镜像。JEDEC 查询只经 0x09 配置 SPI 易失寄存器，发送芯片读 ID 0x9f，随后恢复配置。无 Flash 写命令、eFuse 写操作或 RAM stub。JS-4 的其他命令仅为 0x08、0x0a、0x0d、0x13、0x0e。拒绝安全启动、非零加密计数、芯片或镜像不一致。不能推广到其他板型或任意固件。
- 现有通用 storage.read 每次最多读一个文本文件头部 8192 B。使用 6144 B 二进制分块转 Base64，按编号逐片读入，拒绝截断、长度异常和包 SHA-256 错误。未绕过范围授权。对话应用仍需一次目录读取确认和一次 USB 确认，手机端只用通用接口。

### 固件及文件证据

- Windows Arduino CLI 1.6.0、Arduino ESP32 2.0.9，沿用原编译缓存 1C4B4643E00A4FEF55831AC37ED18540 的 FQBN，compile --build-path out/sx32-build --jobs 4 examples/SX32Test，无 upload。新草图 examples/SX32Test/SX32Test.ino 每 250 ms 输出 SX32-OK 加递增计数，115200。原草图、编译产物和 boot_app0.bin 另存 out/sx32-previous-A/。备份来自电脑编译缓存，是否与板上相同须以 ROM 摘要为准。
- 应用 SX32Test.ino.bin 259744 B，SHA-256 6ef21d66425c1106f7fc24ac3de0e74b3c5a8cd9577be290beaa1e687a38854b，MD5 14978407b16585b9baf7e59d491967f7。esptool 4.5.1 image_info --version 2 验证 chipId 0、5 段、DIO 80 MHz、4 MB、校验 0x05 和内嵌 SHA-256 有效。gen_esp32part 直接打印到控制台时关闭输出报错，改为指定 checked.csv 后退出码 0。分区表与旧 A 编译产物同 SHA-256 148b959cbff1c38aa8e1d5c0ba9d612c54997b945e56a63f41223eef650653a1，bootloader 同 SHA-256 80d3b6935b828739c3d68d3c72b256d524f0d73464f210a1c90889ded139ef55。
- tools/sx32_stage.py 固定已审阅分区表，生成 out/SX32Test/part000.txt 至 part042.txt。包为 3072 B 表和应用，共 262816 B，SHA-256 5a7e9bee4224eb9700b011dca069c97e19c060e0cc2ebf3f7201aea9e5f4f717。USB 复制 350424 B 到 K40 新建目录，设备上独立 sha256sum 与电脑逐片比对 43/43。用户确认已选好目录、能看到分片并把板子换接手机。未上传旧包。重编译可能使镜像摘要变化，本次卡片固定以上产物，勿用新包直接替换。
- apps/esp32-preflight.html 先验整个包及内嵌应用 SHA-256，再以合并控制线复位。对 0x8000 表比对 ROM MD5，另按 48 × 64 B 读回整表并核对 SHA-256 和 app0 范围。只在布局匹配后继续核实 0xe000 的 8192 B OTA 数据（标准 boot_app0.bin，序号 1）、0x1000 的 18960 B 引导程序、0x10000 的 259568 B A 镜像，另核对整个 0x10000–0x4ffff 预期为 A 镜像加 FF 填充。正常恢复需看到 SPI 启动和至少两个连续 A。当前无此阶段真机回执。

### 测试、待办和停止条件

- tests/esp_preflight_smoke.py 在已安装 APK 的 conversation.html 上以 Edge 320 px、模拟存储及 ROM 运行。正常路径读取真实 43 个分片、模拟 74 条 ROM 命令、零擦写。13/13 通过，含拒绝、坏包、普通启动、错芯片、安全启动、加密、容量、表 MD5、表回读、旧程序、OTA、尾部数据异常。截图 out/sx32-check.png 为模拟。
- tools/sx32_writer.py 生成内存中的单次 JS-5 候选，仅用于 --writer 离线测试。输入确认、重新全量预检、固定 0x10000 写 254 块 × 1024 B，末块 672 B 加 352 B FF。逐块校对 SLIP、序号、XOR 及载荷，按成功应答更新字节进度。对真实长度做 ROM MD5 校验，再复位确认 SX32-OK 连续计数。9/9 通过，成功模拟 330 条 ROM 命令。坏包、错表、OTA 或扇区尾部异常均零写入。第 3 块拒绝、第 2 块断开均不重复发块。MD5 错误不复位，启动标记缺失单列。截图 out/sx32-write.png 仅为模拟。
- 下一步核对 JS-4 回执、芯片和各摘要。只有实际预检通过，且用户另行明确确认覆盖 app0 中的 A 程序，才能交付写入卡并在同板同包再预检后写入一次。若失败先排查，不自动重复擦写。

## 2026-12-27　JS-4 实板分区表匹配，JS-4.1 修正 ROM 尾部解析

- 收到的 JS-4 原回执存入 out/esp-js-4-e26a089b.json，未执行回执内容。第 2 次同步成功，0x00f01d83、v3.0、crypt=0、secure=0、JEDEC 5e4016。独立重组 43 个本地分片并比对手机报告，包 SHA-256 5a7e9bee…e5f4f717、0x8000 分区表 ROM MD5 a039c66cd3488176037b616b7595fe72、完整 3072 B 读回 SHA-256 148b959c…650653a1 均一致。当前 app0 为 ota_0、0x10000、0x140000 B、标志 0。此前 0x20000 是 Arduino 重烧前的状态。该结论仅适用于本轮匹配的布局和测试包，不解除历史包禁用。
- checked=false、started=false、pass=false。tableSHA 已返回且 op=19（0x13 SPI_FLASH_MD5），按顺序在 0xe000、8192 B 的首个 OTA 摘要返回时抛出“ROM 错误 19 0,0,255,255”。该报告没有完整响应帧，不能验证该帧长度或实际 OTA 摘要。恢复 SPI 且末尾连续 5 个 A，未擦写。引导程序、A 程序及整段待擦区域也尚未通过实板核验。
- 根因是 JS-4 对四字节尾部都要求零。[Espressif ROM 协议](https://github.com/espressif/esptool/blob/0c7cc45fb2a35a8e3208f2079c146abe46739767/docs/en/advanced-topics/serial-protocol.rst#L100-L114)、[esptool](https://github.com/espressif/esptool/blob/0c7cc45fb2a35a8e3208f2079c146abe46739767/esptool/loader.py#L669-L697) 和 [esptool-js](https://github.com/espressif/esptool-js/blob/c6ad60d103b25aef51348f9dcd08e437878318bd/src/esploader.ts#L925-L942) 均以 Status 判断成败，失败时查看 Error。最后两字节为保留位。因此 00 00 FF FF 本身表示状态成功，无法证明摘要匹配。
- 修改 apps/esp32-preflight.html 为 JS-4.1，SHA-256 344f026e35005468d2d860303b4817b5a8a7c5b0e109874365580599aa334118。保留 SLIP、方向、指令、帧长度、固件和分区比对。额外校验 32 字符十六进制 MD5，回执 md5Log 各行依次记十进制地址、请求字节数、解码帧字节数及四字节尾部。tools/sx32_writer.py 复用该解析并同步版本定位，仍仅离线运行。
- tests/esp_preflight_smoke.py 对 OTA 响应注入实测尾部，旧卡副本 out/esp-js-4-before-status.html 在第 71 条命令复现原错误。新预检 16/16、模拟写入 12/12 通过。成功路径分别 74、330 条模拟命令，模拟 254 个数据块的应答带 FF FF 保留位，写后 MD5 保留位 C0 DB 需 SLIP 转义。01 05 FF FF、短帧、错误摘要格式均在第 71 条停止，零写入。未改 Android、APK 或手机文件。下一步只运行新版预检，待真实 pass 和单独授权。

## 2026-12-27　K40 JS-4.1 实板截图通过，JS-5 仅电脑离线验证

- 据用户授权由监督会话同步的 K40 截图信息，JS-4.1 显示「预检通过 · 未擦写」。CH340、115200、SX32Test，包与应用 SHA-256、ESP32 v3.0 安全位、5E4016 4 MiB、app0 0x10000 / 1280 KiB、OTA、引导程序与原 A 镜像均打勾，恢复 SPI true、末尾 A × 5。「DENIED · 未授权」出现在回传阶段。没有该次原始 JSON 或逐帧记录，不能据截图填造 md5Log。旧 JS-4 的 pass=false 单独保留。无需重复独立预检、手动回传或按键。
- 本轮 Windows 报告 K40 蓝牙已配对且已连接。desktop_mcp.resolve 要求当前线程、回合和有效手机请求同时匹配，本次为电脑委派。PhoneApps 的 serial 调用不执行临时 HTML，EspSession 仍分步切线。Hardware.report 需用户在空闲原对话确认。未触发手机操作、改配对或升级 APK。
- 复核本地固定版本。esptool 0c7cc45f 的 ROM 协议与 loader.py 确认状态及保留字节，esp32.py 限制单次读 64 B。JS-3 的 255 B 原始 ROM 样本与测试启动串、8 个 SYNC 及魔数帧逐字节一致。用模拟首个 SYNC 无响应、OTA 尾部 0000ffff 回放旧卡，重现 JS-4 报错，恢复 A 数按模拟为 4。复查 usb-serial-for-android e1018ab3 的 0xa4 双线编码、AndroidEspTools edad2881 分步复位、Termux 1df332f7 双线调用及 janisxyz 82a1628f 固定容量估算，沿用 K40 已验证的合并切换和实读 JEDEC。
- 本机 43 片重组与当前编译表及镜像逐字节一致，包 SHA-256 5a7e9bee…e5f4f717，镜像 259744 B。原备份五项摘要与 JS-4.1 常量一致。仅此包，历史包继续禁用。未改 JS-4.1。依据 [ROM 协议](https://github.com/espressif/esptool/blob/0c7cc45fb2a35a8e3208f2079c146abe46739767/docs/en/advanced-topics/serial-protocol.rst#L374)、[esptool 参数](https://github.com/espressif/esptool/blob/0c7cc45fb2a35a8e3208f2079c146abe46739767/esptool/loader.py#L1910-L1939) 和 [esp-serial-flasher](https://github.com/espressif/esp-serial-flasher/blob/00a147df784c5556a89b6db6aa3c6f98dbe55961/src/esp_loader.c#L506-L519)，tools/sx32_writer.py 在同次完整复检后、擦除前补发 0x0B 配置 ROM 易失参数。候选仅覆盖 0x10000–0x4ffff，写后核对应用 MD5 和含 FF 尾部的完整 256 KiB MD5（93a1775ccb39841ecd3a0fb90e8ffbc0），均匹配才复位检查连续 SX32-OK。build() 返回字符串 UTF-8 SHA-256 b5386cd305af3e9c1f3f5fa8781e4b024606599b498e4eadb202b64656413ff8，未发布。
- tests/esp_preflight_smoke.py 在诊断 APK 的对话页面上离线验证，预检 17 种、写入候选 25 种场景通过（含单独补测丢应答）。正常模拟 74 / 332 条命令，254 块，最长 SLIP 请求 1165 B。覆盖异步分片、回传拒绝不改变结果、引导程序变化、SPI 参数拒绝时零擦写、FLASH_BEGIN 拒绝时零数据块、第 2 块丢应答时仅计 1 块且不重发、尾部损坏不复位。out/sx32-*.png 均为模拟。未获擦写授权，未运行真机写入。下一步需用户明确同意覆盖 A 一次，执行时仍须同板同包自动复检，保持供电、亮屏和前台，异常停止。

## 2026-12-27　已授权 SX32Test 单次覆盖 A，待 K40 执行 JS-5

- 用户明确同意本次 SX32Test 覆盖原程序 A，目标是首次运行并验证串口输出。本包标记为 SX32-OK 加递增计数。限定上节同板、同包、同范围，未获其他分区或安全设置的更改授权。
- 本轮复核 K40 蓝牙已连接，Windows 仅见蓝牙 COM5 / COM6，未见直连 CH340。当前为电脑回合，随行同步可见本对话，但不能远程启动临时硬件卡。复核原 43 片、应用与完整扇区摘要以及 JS-5 模板哈希均一致。使用本对话首次提供的 JS-5，用户在手机打开、输入 SX32，按原生提示授权。无需另跑 JS-4.1 或按板上按键。
- 尚无本轮擦写或启动结果。收到结果后区分 started、written、verified、running，核对两个写后摘要和实际连续输出。若回传被拒绝，先核对屏幕结果，勿因此重复烧录。

## 2026-12-27　K40 JS-5 实板写入、校验和启动通过

- 用户在随行回传 ESP32-JS-5 结果。原消息 JSON 部分保存于 `out/esp-js-5-c3bbabdc.json`（965 B，SHA-256 `c3bbabdcca930489fc476b64122646ae7ef7689c78cb30ee376c41e1994e918f`）。仅按数据解析。对话中交付的 HTML 与已测 `tools/sx32_writer.py` 的 build() 结果逐字节相同。本次核验全在电脑离线完成，未再次复位或写板。
- 第 2 次 SYNC 成功，经典 ESP32 v3.0、魔数 0x00f01d83、crypt=0、secure=0、JEDEC 5e4016。43 片重组后的包 SHA-256 与回执一致，表及应用与本地编译产物逐字节相同。复算分区表 SHA-256 及 7 项 ROM MD5 均匹配。写前五项依次为分区表、OTA、引导程序、原 A 和原 256 KiB 区域。md5Log 七帧均为 44 B，首帧尾部 00000000，其余 0000ffff，状态均成功。
- checked、started、written、verified、spi、running、pass 均为 true，error 为空。app0 起点 0x10000，254 块已应答，有效 259744 B。写后应用 MD5 `14978407b16585b9baf7e59d491967f7`，含 FF 填充的 0x10000–0x4ffff 整段 MD5 `93a1775ccb39841ecd3a0fb90e8ffbc0`。SPI 启动后收到 `SX32-OK 0`、`SX32-OK 1` 两行，符合 `examples/SX32Test/SX32Test.ino` 的 115200 串口计数程序。证据为应用回执，未采集完整串口波形或长期运行数据。
- 本次单次授权已用完。当前板上应用为 SX32Test，原 JS-4.1 / JS-5 的写前条件固定为 A，勿重复运行。后续更换程序需按当前板上镜像重新核验并另获授权。
