# 内置终端的来源与验证

## 构建来源

随行 10.1 使用 [termux/termux-app v0.119.0-beta.3](https://github.com/termux/termux-app/tree/e634d8f981f48b6b89202cf0e04533f0889e03b3)，固定提交 e634d8f981f48b6b89202cf0e04533f0889e03b3。

- tools/terminal_deps.py 从 Git 对象导出 terminal-emulator 与 terminal-view 的源码，在临时构建目录移除 AndroidX 的 NonNull、Nullable、RequiresApi 编译注解，保留终端处理逻辑。最低 Android API 为 26。用 aapt 生成 com.termux.view.R，将选择手柄和菜单资源一起打包。
- 完整版使用同一固定提交的 [termux.c](https://github.com/termux/termux-app/blob/e634d8f981f48b6b89202cf0e04533f0889e03b3/terminal-emulator/src/main/jni/termux.c)，由 tools/runtime_deps.py 用 NDK 编译 ARM64 的 libtermux.so，按 16 KB 内存页对齐。兼容版不打包任何原生库，禁止启动本机终端。
- 上游仓库声明 GPLv3-only，并说明部分代码来自 Apache 2.0 授权的 [Terminal Emulator for Android](https://github.com/jackpal/Android-Terminal-Emulator)。上游 [LICENSE.md](https://github.com/termux/termux-app/blob/e634d8f981f48b6b89202cf0e04533f0889e03b3/LICENSE.md) 随包保留在 assets/termux-LICENSE.md。当前构建用于个人设备。若需分发，应另行核对各组件许可证、声明及对应源码的提供方式。

## 代码边界

本机终端由 android/LocalTerminal.java 创建和管理。Main 保留一份终端会话，弹窗收起后可重新附着。终端通过伪终端设备连接系统交互式 Shell，Ctrl+C 向前台程序发送中断字符。结束按钮只针对本终端创建的 Shell，不负责终止独立运行的后台进程。终端本身不启动后台服务。浏览器的相机授权与可选的后台同步分别管理。

随行使用内置 Python 和 Android Shell，设备检查由 Android 接口完成。无需安装 Termux 或 Termux:API。

终端下方提供标准 Android 文本框。运行时读取当前编辑内容，拒绝空白、控制字符、多行和超过 2,048 个 UTF-8 字节的命令。逐键模式仍使用 TerminalView 的输入连接。整行模式下「粘贴」写入编辑框，逐键模式下粘贴直接送到终端，均不附加回车。终端与聊天草稿分开，仅点「放入草稿」并确认后才会插入聊天文字。

## 验证方法

1. PowerShell 执行 .\build.ps1。构建时在 JVM 运行 tests/TerminalSmoke.java，用真实的模拟器类检查逐字节接收中文、ANSI 转义、行覆盖、重排和粘贴。这个测试不启动 Android Shell。
2. 运行 python -X utf8 -m unittest discover -v。tests/test_apk.py 覆盖错误源码版本、原生库加载段对齐和兼容版内容和 APK 内的终端类、原生库与许可证。
3. 真机验证需在系统覆盖安装后执行。检查首页终端及聊天页入口。依次输入 pwd、echo $((6*7))、sleep 20，观察前两条结果。在 sleep 结束前点 Ctrl+C，再输入 echo OK。收起并返回，检查历史和聊天草稿。只把测试内容放入草稿，检查未自动发送。最后结束会话并确认可重开。
4. 返回对话，确认当前连接恢复，聊天草稿保持原样。
