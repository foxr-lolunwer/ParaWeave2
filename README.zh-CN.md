# ParaWeave2

[English](README.md) · [EFDF Wiki](https://github.com/foxr-lolunwer/ParaWeave2/wiki)

ParaWeave2 是一套用 Kotlin/JVM 实现的 EFDF 工具链。EFDF 是面向 Paradox 游戏模组的数据语言。引擎可以将 EFDF 编译为 PDX 文本或 HOI4 本地化 YML，也可以将已有的 PDX 文件提升为 EFDF。

> **初步开发阶段。** EFDF 目前处于实验阶段，不适合立即用于正在开发的模组。语法和工具行为仍可能变化。

| 模块 | 用途 |
| --- | --- |
| [`engine`](engine/) | EFDF 编译器、PDX 提升器、命令行工具和 JVM API |
| [`jetbrains-plugin`](jetbrains-plugin/) | 提供 EFDF 编辑、预览和编译功能的 IntelliJ Platform 插件 |

## 构建引擎

使用 JDK 21，在仓库根目录运行以下命令。

```powershell
.\gradlew.bat :engine:test :engine:installDist :engine:distZip
.\engine\build\install\paraweave\bin\paraweave.bat --version
```

Linux 和 macOS 可运行 `sh gradlew :engine:test :engine:installDist :engine:distZip`，启动器位于 `engine/build/install/paraweave/bin/paraweave`。发行 ZIP 位于 `engine/build/distributions/`。

下面的命令假设 `paraweave` 已加入 `PATH`，也可以直接使用启动器的完整路径。

```sh
paraweave lift original.gui -o original.gui.efdf
paraweave compile original.gui.efdf -o out/original.gui
paraweave compile-all src/a.txt.efdf src/b.txt.efdf --root src --jobs 2 -o out
```

运行 `paraweave --help` 可查看完整选项。Kotlin 和 Java 调用方可以依赖 `:engine` 模块，调用 `dev.foxr.paraweave2.ParaWeaveEngine` 处理内存中的输入和输出。

EFDF 统一使用 `=` 赋值。局部覆盖文件写入 `&modifier_file = "original.gui"`，然后调用 `compile` 或 `compileAll`。

## 构建 JetBrains 插件

使用 Gradle Wrapper 运行 `:jetbrains-plugin:buildPlugin`，安装 ZIP 位于 `jetbrains-plugin/build/distributions/`。在 IDE 的插件设置中从磁盘安装 ZIP，再打开 **ParaWeave** 工具窗口。可通过 `-PparaweaveIdePath=<path>` 指定本机 IDE。插件声明兼容 IntelliJ Platform 构建 `252` 至 `262.*`。

编译预览和底稿提升结果在 IDE 的只读编辑器标签中打开，诊断显示在工具窗口。[预览与底稿操作](docs/EFDF.md#jetbrains-插件)

## 文档

[EFDF Wiki](https://github.com/foxr-lolunwer/ParaWeave2/wiki) 包含基础语法、进阶语法、示例、编写规范，以及引擎和插件的使用方法。仓库中还提供了 [语法参考](docs/EFDF.md) 和 [模组信息模板](xxx.mod.efdf)。
