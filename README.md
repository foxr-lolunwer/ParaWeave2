# ParaWeave2

[简体中文](README.zh-CN.md) · [EFDF Wiki (Chinese)](https://github.com/foxr-lolunwer/ParaWeave2/wiki)

ParaWeave2 is a Kotlin/JVM toolchain for EFDF, a data language for Paradox game mods. It compiles EFDF into PDX text or HOI4 localization YML and converts existing PDX files into EFDF through an operation called lifting.

> **Early development.** EFDF is experimental and is unsuitable for immediate use in active mod projects. Expect changes to the syntax and tooling.

| Module | Purpose |
| --- | --- |
| [`engine`](engine/) | EFDF compiler, PDX lifter, command-line tool, and JVM API |
| [`jetbrains-plugin`](jetbrains-plugin/) | IntelliJ Platform plugin for EFDF editing, previews, and compilation |

## Build the engine

Use JDK 21 to build from the repository root.

```powershell
.\gradlew.bat :engine:test :engine:installDist :engine:distZip
.\engine\build\install\paraweave\bin\paraweave.bat --version
```

On Linux and macOS, run `sh gradlew :engine:test :engine:installDist :engine:distZip` and use `engine/build/install/paraweave/bin/paraweave`. The distribution ZIP is written to `engine/build/distributions/`.

The examples below use `paraweave` on `PATH`. You can also invoke the launcher by its full path.

```sh
paraweave lift original.gui -o original.gui.efdf
paraweave compile original.gui.efdf -o out/original.gui
paraweave compile-all src/a.txt.efdf src/b.txt.efdf --root src --jobs 2 -o out
```

Use `paraweave --help` for the full list of options. Kotlin and Java callers can depend on the `:engine` module and call `dev.foxr.paraweave2.ParaWeaveEngine` with in-memory input and output.

Use `=` for EFDF assignments. For overlays, declare `&modifier_file = "original.gui"` and compile with `compile` or `compileAll`.

## Build the JetBrains plugin

Run `:jetbrains-plugin:buildPlugin` with the Gradle wrapper. The task builds an installation ZIP in `jetbrains-plugin/build/distributions/`. Install it from disk in the IDE's plugin settings and open the **ParaWeave** tool window. You can pass `-PparaweaveIdePath=<path>` to build against a local IDE installation. The plugin declares compatibility with IntelliJ Platform builds `252` through `262.*`.

Compiled and lifted-base previews open in read-only editor tabs. The tool window displays diagnostics. [Preview and base file workflow (Chinese)](docs/EFDF.md#jetbrains-插件)

## Documentation

The [EFDF Wiki](https://github.com/foxr-lolunwer/ParaWeave2/wiki) covers basic and advanced syntax, examples, writing conventions, and the engine and plugin workflows. The repository also contains a [syntax reference](docs/EFDF.md) and a [mod metadata template](xxx.mod.efdf).
