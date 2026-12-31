# 仓库协作指南

本项目是 shiroha-233/mmdskin 的非官方续作，面向 Minecraft 1.21.4 的 Fabric 与 NeoForge。开发重点是 VR 追踪、空间交互和多人体验，同时保持桌面模式可用。以下约定适用于整个仓库。

## 选择修改位置

| 范围 | 职责 |
| --- | --- |
| `common` | 两个加载器共用的模型、渲染、输入、菜单、配置、网络协议及 Java 测试 |
| `fabric`、`neoforge` | 平台入口、事件、按键、网络注册、Mixin 与打包配置 |
| `rust_engine` | 模型与动画解析、姿态解算、蒙皮、物理和 JNI 接口 |
| `gradle`、`scripts` | 原生库构建与校验、打包规则、跨语言和兼容性测试 |
| `docs` | 模块能力、使用限制与开发方向 |

共享行为放在 `common`。修改平台事件或网络注册时，对照两个加载器的实现。`rust_engine/deps` 包含随仓库分发的 Bullet 和 mmd-rs 源码，更新时保留上游声明并同步核对第三方许可。

## 维护关键行为

- **渲染与追踪**　每个逻辑帧只推进一次角色动画和物理模拟。双眼和镜面复用同一姿态，分别使用各自的相机与投影。预览结束后恢复渲染状态，避免覆盖世界中的角色姿态。
- **兼容性**　Vivecraft、Iris 和 Sodium 保持可选。检查扩展缺失时的桌面路径、镜面回退与专用服务器启动，避免服务端加载客户端图形类。
- **原生接口**　修改 `NativeFunc.java` 时核对 `jni_bridge/native_func.rs` 的导出名和签名。跨语言传递数组、指针或直接缓冲区时，明确长度、字节布局、所有权和释放时机。
- **联机**　区分姿态同步、服务器转发与玩家上传授权。保持模型共享默认关闭，接收资源时校验大小和完整性，换模与断开连接时清理过期状态。
- **界面与文档**　新增界面文案时同步 `en_us`、`ja_jp` 和 `zh_cn` 的键与占位符。代码注释使用简明英文，保留设计原因、单位、边界条件和安全约束。文档使用中文，避免个人路径、调试流水和提交记录。

## 构建与验证

从仓库根目录执行命令。桌面构建需要 JDK 21、稳定版 Rust、Cargo 和可编译 Bullet 的 C++ 工具链。脚本使用 Python 3.10 或更高版本。Windows PowerShell 下将 `./gradlew` 换成 `.\gradlew.bat`。

按修改范围选用下列检查。只改文档时，核对链接、引用关系和命令参数即可。

```sh
cargo test --manifest-path rust_engine/Cargo.toml --lib --locked --no-default-features
python scripts/build-android-native.py --verify-only
python scripts/test-android-native.py
./gradlew :common:test :fabric:build :neoforge:build -PmmdskinGlTests=false
```

- Gradle 自动编译当前桌面平台的原生库，并校验随包分发的 Android 引擎。渲染改动应在有图形驱动的环境中用 `-PmmdskinGlTests=true` 运行 OpenGL 测试。
- 修改 VRM 材质或 JNI 数据布局后，先完成桌面构建，再运行 `python scripts/test-vrm-material-jni.py --work-dir build/vrm-jni`。默认使用 Windows 动态库，其他平台通过 `--library` 指定对应的动态库，并设置 `JAVA_HOME`。
- 修改 Vivecraft 适配时，用 `python scripts/test-vivecraft-mixin.py --help` 核对所需的桌面和 Quest 测试依赖。自动化检查、游戏内验证和头显实测分别说明，列出尚未覆盖的环境。

## Android ARM64 引擎

源码校验覆盖 `rust_engine` 下的 Rust、C/C++ 源码与头文件、TOML 和锁文件，包括测试代码及随附依赖。保持这些文件的 LF 换行。校验输入变化后，在 Gradle 打包前用 NDK r27 或更新版本重建引擎。设置 `ANDROID_NDK_HOME` 后执行以下命令。

```sh
rustup target add aarch64-linux-android
python scripts/build-android-native.py
python scripts/build-android-native.py --verify-only
python scripts/test-android-native.py
```

将生成的 `libmmd_engine.so` 与 `build-info.json` 一起更新，保留脚本生成的校验值。提交前检查差异，排除桌面动态库、构建缓存、运行实例、个人配置和测试产物。
