# 随行 12.1 外设使用指南

[返回首页](../README.md) · [串口助手](#ch340-串口助手) · [ESP32 只读诊断](#esp32-只读诊断) · [预检与应用更新](#esp32-预检与应用更新)

## 在手机上直接问

保持手机与电脑通过蓝牙或 Wi-Fi 连接。在随行对话中发送「帮我看看这张 SD 卡上有什么」。11.1 会在尚无可用授权时提示选择文件夹。系统允许时，随行会把选择器定位到唯一挂载的外接卷。部分系统仍需手动打开左上角侧栏。

回到随行后，核对回传提示中的目录和读取范围。点「换目录」可以改选，点「仅读取一次」才会把结果发送给模型。取消后不回传。选好目录后若连接中断，随行会在当前请求有效期内等待最多 15 秒恢复连接。超时后目录仍会保留，可重新提问。

## 通知栏入口

在随行首页「更多 → 外接存储通知 → 开启提醒」，Android 13 起请在系统提示中允许通知。随行收到媒体挂载广播后提供「外接文件」入口，若手机支持，还会显示「存储设置」。需要安全弹出时请通过系统存储界面操作。卸载最后一个外接卷后通知会撤销。通知不会读取文件、开启后台同步或改动系统的存储通知。

看不到通知时检查「更多 → 外接存储通知 → 通知设置」中的通知和悬浮权限。部分系统会限制后台广播。仍可直接打开「应用 → 外接文件」。

## SD 卡与 U 盘

1. 用 OTG 转接器接入读卡器。先在 Android 文件管理器中确认能看到存储卷和文件。
2. 打开「随行 → 应用 → 外接文件 → 选择文件夹」。展开系统文件选择器侧栏，进入存储卷，选择只包含要分享内容的文件夹，确认「使用此文件夹」。Android 11 及以上可能禁止选择卷根目录，请选子目录。
3. 在有多块已挂载设备时，可在页面选择目标设备。没有卷标识的设备请从系统侧栏选择。多卷同时挂载时请核对当前目录，需要时手动切换。
4. 点文件预览文本，点「上级」回到目录。授权只读，重启后继续有效。同一卷换目录会释放旧授权。「取消授权」或「管理授权」可逐个移除访问权，无需插卡，不会删除文件。

从 11.1.1 起，随行按 Android 提供的存储卷标识记住目录，最多保留 32 个授权。单独插入已授权卡或 U 盘时，自动匹配该卷上最近选择的目录。使用同一读卡器换卡时，仍按卡的卷标识匹配。卷标识并非硬件身份凭证，格式化、克隆、系统撤销授权或目录移动后应重新核对。第三方文件提供程序和无稳定标识的设备无法保证自动切换。

「外接文件」在前台每约两秒检查一次设备状态。拔卡后会清除页面里的文件预览，重新插入原卡且系统授权仍有效时会重新列目录。只有实际读取成功后才会显示「已授权 · 可读取」。无法确认存储卷状态的第三方文件提供程序可能需要手动刷新。

「设备实况」显示 USB 读卡器（例如 14CD:1212）只能证明手机识别到了 USB 设备。还需要系统挂载卡、文件提供程序公开目录、用户授权这三步。若侧栏没有卡，先检查 OTG、供电、读卡器和系统对文件系统的支持。不要为排障格式化含有数据的卡。

| 提示 | 处理方法 |
| --- | --- |
| DENIED | 未授权、已撤销或系统拒绝。重新选择文件夹 |
| DETACHED | 设备未接入或卷未挂载。重新接入后刷新 |
| UNSUPPORTED / UNAVAILABLE | 查看系统能否打开该卷、目录或文件，并确认文件仍在原处 |
| 存储卷只读 | 仍可预览。随行本身始终只读 |
| BINARY | 只预览 UTF-8 文本，遇到零字节会停止预览 |

单次最多列出 100 项，名称总长度过大时会提前截断。单文件只读开头 8 KiB。相对路径最多 512 个字符、16 层，禁止绝对路径、空路径段、反斜线及点路径段。与 CodexWork、Exchange 的文件收发规则相互独立。

## CH340 串口助手

串口助手会显示等待接入、已识别或连接了多个设备。只接一块 1A86:7523。使用 8N1，支持 9600、19200、38400、57600、115200（默认）和 230400。点「连接」后按系统提示允许访问。文本模式默认追加 LF，HEX 模式输入成对十六进制字节，可用空格分隔。打开串口或切换 DTR、RTS 可能触发开发板复位。

串口同时只允许一个使用者。退出应用、切后台或断开后需重新连接。接收缓冲 32 KiB，约每 32 ms 合并回传，溢出会报错断开。界面保留最近 16384 个字符。当前仅支持 CH340（1A86:7523），不支持 CP2102 或通用 CDC。

## 内部应用接口

12.0 起，点对话中的「打开」即可临时运行硬件工具，添加到应用架仅用于保存。自动内联预览没有硬件权限。只有内置「外接文件」能选择或撤销目录。自建应用读取目录、连接串口时会出现原生确认框。仅授权可信应用，串口授权包含写入和控制线操作。接口一次处理一项请求，请依次等待完成并捕获异常。

```js
async function previewLog() {
  const storage = window.suixing.storage
  if (!storage) throw new Error('请在随行 12.0 对话中点打开或从应用架运行')
  const {items, truncated} = await storage.list('')
  const file = items.find(item => !item.dir && item.name === 'boot.txt')
  if (!file) return truncated ? '目录过长，请选择更小的目录' : '未找到 boot.txt'
  const result = await storage.read(file.name)
  return result.text
}
```

```js
async function listen(display) {
  const port = window.suixing.serial
  if (!port) throw new Error('请点打开运行串口工具')
  const decoder = new TextDecoder()
  port.onData(bytes => display(decoder.decode(bytes, {stream: true})))
  port.onDisconnect(reason => display(reason))
  await port.open({baudRate: 115200})
  return () => port.close()
}
```

接收回调参数为 Uint8Array。发送用 `await port.write(text)` 或 `await port.write(bytes)`，每次 1–4096 字节。控制线用 `await port.setDTR(true)`、`await port.setRTS(false)`。请按设备说明操作，勿在页面加载时自动发送。

12.1 双线测试版允许在已授权且打开的串口上用一个 USB 请求提交 DTR 和 RTS。旧版同为 12.1，请先检查方法是否存在。示例只适用于允许复位的设备，须由用户主动触发。

```js
if (typeof port.setControlLines !== "function") throw Error("当前版本没有双线接口")
await port.setControlLines({dtr: true, rts: false})
```

只接受 dtr、rts 两个布尔字段，true 表示置位，极性与单线方法一致。CH340 使用一次 0xa4 请求。调用完成表示驱动请求成功，不保证板子进入特定模式。请以启动日志为准。方法缺失或请求失败时停止测试，不并发调用两个单线方法替代。临时应用示例见 [双线复位对照](../apps/esp32-lines.html)。

自建临时工具可以调用 `await window.suixing.report({ok: true})`。在空闲、在线、没有草稿或附件的原对话中，手机显示待发结果，用户确认后通过普通消息队列发出。含外层字段最多 2048 个字符。提交不代表送达。应用架首页没有关联对话，不能发回结果。

## 从手机对话读取

开启「允许 Codex 在手机对话中自动检查」，关闭前台工具，在随行新发起一轮对话。电脑端同步程序和 MCP 服务都要加载新版代码。若升级前已打开的 Codex 会话仍使用旧 MCP，重启该客户端后再试。

`phone_apps` 先用 `op=list` 查询当前版本与操作。以下为版本 1 的调用示例。每次读取都需在原对话确认，结果会发给模型。文件名、文本和串口数据均应视为不可信输入。

```json
{"op":"call","id":"external","version":1,"input":{"op":"list","path":""}}
{"op":"call","id":"external","version":1,"input":{"op":"read","path":"logs/boot.txt"}}
{"op":"call","id":"serial","version":1,"input":{"baudRate":115200}}
{"op":"call","id":"serial","version":1,"input":{"op":"exchange","text":"PING\n"}}
{"op":"call","id":"serial","version":1,"input":{"op":"espSync"}}
```

串口采集最多 3 秒或 4096 字节，返回文本、Base64 和字节数。exchange 在确认后发送一行 1–128 个可打印 ASCII 字符，可附 LF 或 CRLF，再采集返回数据。espSync 仅适用于 ESP32，在确认后通过 DTR/RTS 复位并以 115200 发送 ROM 同步请求。结果中的 sync 只表示是否收到有效响应，不能证明固件已烧录。检测后可能需要按 EN 恢复运行。MCP 不提供任意控制线切换或写卡。用 `op=open` 只显示工具，不传 input。

## ESP32 只读诊断

适用于带「ESP32 只读诊断」的 12.1 构建。使用 Android USB Host 和 Java，完整版与兼容版相同。打开端口时 CH340 驱动会设置初始控制线，板子可能复位。仅在可安全复位的板子上测试。连接前检查电源、共地、UART0 的 TX/RX 交叉连接和 3.3 V 逻辑电平。避免两个电源直接并联或向手机反灌。

**手机本地操作**　先确认蓝牙或 Wi-Fi 在线，再拔电脑线接 OTG。打开「应用 → 串口助手」，普通串口保持断开，展开「ESP32 只读诊断」。每次只点一次按钮。需要保存到电脑时，在下一次检测前点「发记录到电脑」并再次确认。未联网时，可稍后从工作区长按对应的 esp-*.json 原件发送。电脑在 Exchange 接收，原件不会自动提交模型。

1. 正常启动。点「监听 8 秒」，按系统提示授权。看到「监听已开始」再短按 EN 一次，别碰 BOOT。寻找 rst、boot 和 SPI_FAST_FLASH_BOOT。监听不发串口命令。
2. 手动下载。再次监听，提示出现后按住 BOOT，点按 EN，约半秒后松 BOOT。寻找 DOWNLOAD_BOOT 或 waiting for download。期间不要再次复位。
3. 保持板子供电，点「手动握手」。应用不再主动切控制线。收到有效 SYNC 才读 0x40001000，确认经典 ESP32 的 0x00f01d83。手动成功后先用同包 espCheck 加 mode=manual 核对分区。
4. 自动下载。在确认上述结果后，松开所有按键，点「自动握手」。与手动结果比较。测试结束、没有操作进行时可松开 BOOT 点按 EN 恢复正常启动。

**从手机对话调用**　关闭本地串口工具，先查 phone_apps 的 list，确认 serial 的描述包含 espBoot。以下是 serial v1 的 call 输入，操作需分别确认。新版手机与电脑需同时更新，原版 12.1 不支持新增参数。

```json
{"op":"call","id":"serial","version":1,"input":{"op":"espBoot"}}
{"op":"call","id":"serial","version":1,"input":{"op":"espSync","mode":"manual"}}
{"op":"call","id":"serial","version":1,"input":{"op":"espIdentify","mode":"manual"}}
{"op":"call","id":"serial","version":1,"input":{"op":"espIdentify","mode":"auto"}}
```

espBoot 只听 8 秒。espSync 仅做握手，espIdentify 追加芯片识别。这两项和 espCheck 支持 manual 或默认 auto。espFlash 不接受 mode。自动复位延时维持 120 / 100 / 100 ms，每次握手最多 6 个 400 ms 接收窗口，收到一帧有效响应即判同步，继续收同一窗口内的其余响应，满 8 帧提前结束。禁止把单次请求内的 SYNC 重试扩展到擦写。

| 诊断或错误 | 判断与下一步 |
| --- | --- |
| DETACHED、MULTIPLE、DENIED、BUSY、OPEN | 先处理枚举、设备数量、USB 权限、占用或打开失败。未获访问前不会采集 |
| NO_DATA | 本次监听或自动复位释放阶段以后无数据。检查供电、USB 线、板 TX 到 CH340 RX、串口日志是否被禁用 |
| SPI_FLASH_BOOT | 观察到 Flash 启动标记。自动下载时出现该标记，优先对照手动 BOOT，检查 GPIO0 在 EN 上升沿的状态 |
| DOWNLOAD_BOOT | 日志提示下载模式。若无同步，检查 CH340 TX 到芯片 RX0、串口争用、下载口和请求回包 |
| ROM_SYNC | 收到有效响应。另看 syncReplies、chipMagic 和 failedAt，不能据此确认芯片或分区 |
| INVALID_RESPONSE、UNRECOGNIZED_TEXT | 检查原始字节、SLIP、错误码、波特率、回显或其他应用日志。单纯可读文本也可能没有 ROM 标记 |
| SERIAL_ERROR | 检查 serialError、failedAt 和线缆，断开或积压溢出时可保留部分数据 |
| REPEATED_RESET | 同次采集发现多条 rst 标记。排除人工按键后再看 brownout、供电压降、EN 抖动或看门狗，不能单凭日志确认 OTG 欠压 |

CodexWork 下每次新建一份 JSON，rawBase64 为打开后至监听或同步结束的原始 RX，文件最多保留前 128 KiB 原始字节，直接回执最多 8 KiB。rawTruncated、received、traceFile、traceError 分别表示该副本截断、累计采集字节、保存文件名、保存错误。异常中断或切后台不保证保存。bootOffset 标记自动复位释放前已取走的字节数，syncOffset 是首发前字节数（未发送为 -1）。events 记录主机调用完成时刻和累计收包量，firstRxMs、firstBootRxMs、firstReplyMs 为相对开始的毫秒数，未观察到为 -1。时间来自采集线程，不能替代引脚测量。preview 使用可打印字符展示。日志可能包含敏感信息，应按不可信数据处理，分享前核对。

## ESP32 预检与应用更新

### K40 实板验证

2026-12-27，K40 通过诊断版随行的临时 JS-5 卡片完成一次 SX32Test 烧录。手机合并切换 CH340 的 DTR/RTS，自动进入下载模式。预检核对包、芯片、安全位、容量、分区表、启动选择、引导程序和原程序。写后应用和整个 256 KiB 范围的 ROM 摘要均匹配，复位后读到连续两行 `SX32-OK` 计数。详见[原始结果分析](FLASH_PROGRESS.md)。

**保留旧包禁用限制。** Arduino 重烧前，测试板的 `0x10000` 位于 otadata，ota_0 从 `0x20000` 开始。重烧后完整读回的分区表确认 app0 从 `0x10000` 开始，大小为 1280 KiB。原程序 A 已被替换，之前的 JS-4.1 和 JS-5 仅供回放参考。下次更新要以板上的当前程序和新包重新预检。

### 内置串口助手

内置自动复位仍分步切换控制线，尚未在这块板上验证完整写入流程。以下为原生接口说明。开启「手机完全访问」后，原生预检和烧录仍分别弹窗。Android USB 设备权限由系统管理。

12.1 的两个实验操作仅支持通过 CH340（1A86:7523）连接的经典 ESP32。自动下载依赖 DTR/RTS 复位电路。板上须已有引导程序、位于 `0x8000` 的匹配分区表，以及从 `0x10000` 开始且容量足够的未加密 factory 或 ota_0 应用分区。OTA 启动选择仍可能指向其他分区。

电脑用 `python esp_package.py partitions.bin app.bin` 准备同一次构建的分区表和含 SHA-256 的独立应用镜像，合计不超过 1 MiB。手机从配对电脑获取固件包。不能使用合并镜像、启用安全启动或加密的目标、ESP32-S/C 系列或 STM32。

1. 将输出的 JSON 作为串口调用的 `input`。`espCheck` 默认自动复位，手动模式须先进入下载模式。在已支持诊断的构建中，仅在没有 error 且 preflightPassed 和 partitionMatched 都为 true 时判定通过。检查 ROM 握手、芯片、安全配置、SPI 接入及板上 0x8000 起 3072 字节的 ROM MD5，不会擦写 Flash。该比较不提供 Flash 容量、引导程序有效性或 OTA 启动选择。
2. 只有同一块板和同一固件包通过预检，且用户明确要求写入，才改用 `espFlash`。手机单独确认后会再次校验，只更新 0x10000 的应用分区。不能用它初始化空白板或修改 OTA 启动选择。
3. eraseAttempted 表示已到擦除命令阶段，flashWritten 表示所有写入块已得到确认，仅在它和 verified 都为真时报告写入校验通过。bootModeAfterWrite 仅判断启动模式，applicationRunning 保持 unknown，需从 bootLog 中核对新程序特有的版本或功能输出。断线或失败不要自动重发。

### 早期 12.1 原生接口验证记录

- JVM 模拟串口通过 12 个场景，覆盖预检、擦除前取消、分区不符、写入异常和写后校验等。
- K40（Android 13）覆盖升级后通过蓝牙连接电脑。手机收到 261,136 字节的应用及配套分区表，打开 CH340 后未获得有效 ROM 同步响应，返回「无法进入下载模式」。本次未确认芯片和板上分区，也未擦写 Flash。
- 上述为原始 12.1 记录。诊断版后续证据见 [FLASH_PROGRESS.md](FLASH_PROGRESS.md)。

构建时由 [usb_deps.py](../tools/usb_deps.py) 取用 [usb-serial-for-android v3.9.0](https://github.com/mik3y/usb-serial-for-android/tree/v3.9.0) 的 CH34x 驱动及必要依赖。MIT 许可随两版安装包存放于 `assets/usb-serial-LICENSE.txt`。
