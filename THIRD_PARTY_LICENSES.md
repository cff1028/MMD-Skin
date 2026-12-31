# 第三方组件与许可

本项目沿用原作 [MC-MMD-rust](https://github.com/shiroha-233/MC-MMD-rust) 的 MIT 许可。下表区分随模组打包的组件、引擎依赖、运行环境和实现参考。各组件保留各自的许可与版权声明。

## Java 与原生资源

| 组件 | 版本 | 许可 | 集成方式 |
| --- | --- | --- | --- |
| [Architectury API](https://github.com/architectury/architectury-api) | 15.0.3 | LGPL-3.0 | 两个加载器分别内嵌对应版本 |
| [Cloth Config](https://github.com/shedaniel/cloth-config) | 16.0.143 | LGPL-3.0 | 两个加载器分别内嵌配置界面库 |
| [JLayer](https://repo.maven.apache.org/maven2/javazoom/jlayer/1.0.1/jlayer-1.0.1.pom) | 1.0.1 | GNU LGPL | 打包时重定位 Java 包名，供舞台解码 MP3 |
| [LWJGL NanoVG](https://github.com/LWJGL/lwjgl3/tree/3.3.3) | 3.3.3 | BSD-3-Clause | 内嵌 Java 绑定和桌面原生库 |
| [Bullet](https://github.com/bulletphysics/bullet3) | 3.27 | zlib | 从随附的 C++ 源码编译，静态链接到 Rust 引擎 |
| [mmd-rs](https://github.com/aankor/mmd-rs) | 0.0.6 | BSD-2-Clause | 以 Rust 包 `mmd` 编译，负责 PMX 数据解析 |

空间菜单的底层绘制组件包括 NanoVG 与 FontStash（zlib）、stb_truetype（MIT）和 [Bjoern Hoehrmann 的 UTF-8 解码器](https://bjoern.hoehrmann.de/utf-8/decoder/dfa/)（MIT）。对应声明随模组分发。菜单使用操作系统提供的字体。

桌面端的 LWJGL 核心、OpenGL 和 GLFW 由游戏或启动器提供。Android 端的 NanoVG 原生库由启动器提供，独立于本项目的 Android ARM64 引擎。

## Rust 引擎

以下版本取自项目锁定的默认引擎依赖、Windows 依赖和构建工具。独立查看器与 VR 演示程序使用可选依赖。

| 组件 | 版本 | 许可 | 用途 |
| --- | --- | --- | --- |
| [glam](https://github.com/bitshifter/glam-rs) | 0.29.3 | MIT 或 Apache-2.0 | 矩阵、向量与四元数 |
| [vek](https://github.com/yoanlcq/vek) | 0.17.2 | MIT 或 Apache-2.0 | 数学类型与数据转换 |
| [jni-rs](https://github.com/jni-rs/jni-rs) | 0.21.1 | MIT 或 Apache-2.0 | Java 与 Rust 互操作 |
| [gltf](https://github.com/gltf-rs/gltf) | 1.4.1 | MIT 或 Apache-2.0 | VRM 的 glTF 场景、网格与材质 |
| [serde_json](https://github.com/serde-rs/json) | 1.0.151 | MIT 或 Apache-2.0 | VRM 扩展与材质元数据 |
| [image](https://github.com/image-rs/image) | 0.25.10 | MIT 或 Apache-2.0 | 纹理解码与图像处理 |
| [rayon](https://github.com/rayon-rs/rayon) | 1.12.0 | MIT 或 Apache-2.0 | 并行蒙皮计算 |
| [encoding_rs](https://github.com/hsivonen/encoding_rs) | 0.8.40 | (Apache-2.0 OR MIT) AND BSD-3-Clause | 字符编码与 WHATWG 映射数据 |
| [byteorder](https://github.com/BurntSushi/byteorder) | 1.5.0 | Unlicense 或 MIT | 二进制读写 |
| [flate2](https://github.com/rust-lang/flate2-rs) | 1.1.10 | MIT 或 Apache-2.0 | FBX 数组解压 |
| [bitflags](https://github.com/bitflags/bitflags) | 2.13.1 | MIT 或 Apache-2.0 | 骨骼等状态标志 |
| [thiserror](https://github.com/dtolnay/thiserror) | 2.0.20 | MIT 或 Apache-2.0 | 引擎错误类型 |
| [log](https://github.com/rust-lang/log) | 0.4.34 | MIT 或 Apache-2.0 | 日志接口 |
| [once_cell](https://github.com/matklad/once_cell) | 1.21.4 | MIT 或 Apache-2.0 | 延迟初始化 |
| [windows](https://github.com/microsoft/windows-rs) | 0.52.0 | MIT 或 Apache-2.0 | Windows 文本服务与输入法 |
| [cc](https://github.com/rust-lang/cc-rs) | 1.4.5 | MIT 或 Apache-2.0 | 构建时编译 Bullet 与 C 接口 |

### Android ARM64

随模组分发的 Android 引擎使用 NDK 27.0.12077973、API 26 构建。LLVM libc++ 和 libc++abi 静态链接到引擎并隐藏其 C++ 符号。Android 系统的 libc、libm、libdl 保持动态链接。

[LLVM 运行库](https://github.com/llvm/llvm-project/blob/main/libcxx/LICENSE.TXT) 采用 Apache-2.0 WITH LLVM-exception，并保留适用的上游历史许可。随包的 NDK 汇总声明包含工具链中其他组件的说明，实际引擎依赖以构建清单为准。

## 游戏环境与可选兼容

[Fabric Loader](https://github.com/FabricMC/fabric-loader) 配合 [Fabric API](https://github.com/FabricMC/fabric-api)，或使用 [NeoForge](https://github.com/neoforged/NeoForge)。[Vivecraft](https://github.com/Vivecraft/VivecraftMod)、[Iris](https://github.com/IrisShaders/Iris) 和 [Sodium](https://github.com/CaffeineMC/sodium) 由玩家按需安装。它们分别提供 VR 输入与双眼视图、光影和地形渲染能力。

## 项目沿革与实现参考

| 来源 | 许可 | 关系 |
| --- | --- | --- |
| [KAIMyEntity](https://github.com/kjkjkAIStudio/KAIMyEntity) 与 [KAIMyEntity-C](https://github.com/Gengorou-C/KAIMyEntity-C) | MIT | 原作 MmdSkin 的早期项目沿革 |
| [UniVRM](https://github.com/vrm-c/UniVRM/blob/master/LICENSE.txt) | MIT | VRM 运行时与 MToon 相关逻辑 |
| [babylon-mmd](https://github.com/noname0310/babylon-mmd) | MIT | MMD 刚体、关节和物理同步实现 |
| [Saba](https://github.com/benikabocha/saba) | MIT | 坐标与关节变换约定 |
| [mdanceio](https://github.com/ReaNAiveD/mdanceio) | MIT | 动画轨道、插值、相机与分层播放 |
| [nphysics](https://github.com/dimforge/nphysics) | Apache-2.0 | 骨骼层次和约束求解设计 |

这些来源涉及项目沿革、算法参考或逻辑移植。PMX 的物理运算由 Bullet 执行，VRM 的弹簧骨骼由 Rust 运行时计算。
