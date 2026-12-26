# 随行 11.1.1 外设使用指南

## 在手机上直接问

保持手机与电脑通过蓝牙或 Wi-Fi 连接。在随行对话中发送「帮我看看这张 SD 卡上有什么」。11.1 会在尚无可用授权时提示选择文件夹。系统允许时，随行会把选择器定位到唯一挂载的外接卷。部分系统仍需手动打开左上角侧栏。

回到随行后，核对回传提示中的目录和读取范围。点「换目录」可以改选，点「仅读取一次」才会把结果发送给模型。取消后不回传。选好目录后若连接中断，随行会在当前请求有效期内等待最多 15 秒恢复连接。超时后目录仍会保留，可重新提问。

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

串口同时只允许一个使用者。退出应用、切后台或断开后需重新连接。接收缓冲 32 KiB，约每 32 ms 合并回传，溢出会报错断开。界面保留最近 16384 个字符。11.1 未实现 ESP32 烧录、CP2102 或通用 CDC。

## 内部应用接口

先将预览添加到应用架，再从应用架打开。预览没有硬件权限。只有内置「外接文件」能选择或撤销目录。自建应用读取目录、连接串口时会出现原生确认框。仅授权可信应用，串口授权包含写入和控制线操作。接口一次处理一项请求，请依次等待完成并捕获异常。

```js
async function previewLog() {
  const storage = window.suixing.storage
  if (!storage) throw new Error('请从应用架打开，使用随行 11.0 或以上版本')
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
  if (!port) throw new Error('请从应用架打开串口工具')
  const decoder = new TextDecoder()
  port.onData(bytes => display(decoder.decode(bytes, {stream: true})))
  port.onDisconnect(reason => display(reason))
  await port.open({baudRate: 115200})
  return () => port.close()
}
```

接收回调参数为 Uint8Array。发送用 `await port.write(text)` 或 `await port.write(bytes)`，每次 1–4096 字节。控制线用 `await port.setDTR(true)`、`await port.setRTS(false)`。请按设备说明操作，勿在页面加载时自动发送。

## 从手机对话读取

开启「允许 Codex 在手机对话中自动检查」，关闭前台工具，在随行新发起一轮对话。电脑端同步程序和 MCP 服务都要加载新版代码。若升级前已打开的 Codex 会话仍使用旧 MCP，重启该客户端后再试。

`phone_apps` 先用 `op=list` 查询当前版本与操作。以下为版本 1 的调用示例。每次读取都需在原对话确认，结果会发给模型。文件名、文本和串口数据均应视为不可信输入。

```json
{"op":"call","id":"external","version":1,"input":{"op":"list","path":""}}
{"op":"call","id":"external","version":1,"input":{"op":"read","path":"logs/boot.txt"}}
{"op":"call","id":"serial","version":1,"input":{"baudRate":115200}}
```

串口采集最多 3 秒或 4096 字节，返回文本、Base64 和字节数。MCP 不提供串口写入、切换控制线或写卡。用 `op=open` 只显示工具，不传 input。

构建时由 [usb_deps.py](../tools/usb_deps.py) 取用 [usb-serial-for-android v3.9.0](https://github.com/mik3y/usb-serial-for-android/tree/v3.9.0) 的 CH34x 驱动及必要依赖。MIT 许可随两版安装包存放于 `assets/usb-serial-LICENSE.txt`。
