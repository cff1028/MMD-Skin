# 项目致谢

## 项目来源

感谢 [shiroha-233](https://github.com/shiroha-233) 开发 [MmdSkin](https://modrinth.com/mod/mmdskin) 并开放[原作源码](https://github.com/shiroha-233/MC-MMD-rust)。本项目在原作的 Minecraft 模型替换、动画与 Rust 引擎基础上继续开发，重点是 VR 角色追踪、空间交互和多人体验。

早期的 [KAIMyEntity](https://github.com/kjkjkAIStudio/KAIMyEntity) 将 MMD 模型引入 Minecraft 实体渲染。[KAIMyEntity-C](https://github.com/Gengorou-C/KAIMyEntity-C) 在此基础上继续改进，也是原作 MmdSkin 的前身。感谢 kjkjkAIStudio、Gengorou-C、asuka-mio、tarsin 及相关社区贡献者。

## 动画、骨骼与物理

| 项目 | 对本项目的贡献 |
| --- | --- |
| [mmd-rs](https://github.com/aankor/mmd-rs) | 解析 PMX 模型数据 |
| [Bullet](https://github.com/bulletphysics/bullet3) | 为 PMX 刚体、碰撞和弹簧约束提供物理计算 |
| [babylon-mmd](https://github.com/noname0310/babylon-mmd) | 刚体与骨骼的双向同步以及关节构建逻辑的移植参考 |
| [Saba](https://github.com/benikabocha/saba) | MMD 坐标系转换、刚体偏移和关节角度约定 |
| [mdanceio](https://github.com/ReaNAiveD/mdanceio) | VMD 动画轨道、分层播放、贝塞尔插值和镜头变换 |
| [nphysics](https://github.com/dimforge/nphysics) | 骨骼父子层级、变换传播和约束求解的设计参考 |
| [UniVRM](https://github.com/vrm-c/UniVRM) | VRM 约束、视线、表情、第一人称可见性与弹簧骨骼的实现参考 |

## VR 与渲染生态

[Vivecraft](https://github.com/Vivecraft/VivecraftMod) 提供头显、控制器和双眼视图的接入点。[Iris](https://github.com/IrisShaders/Iris) 与 [Sodium](https://github.com/CaffeineMC/sodium) 分别为光影合成和镜面地形可见性提供适配接口。[LWJGL](https://github.com/LWJGL/lwjgl3) 的 NanoVG 绑定支持空间菜单与虚拟键盘的绘制。

感谢原作贡献者、模型与动作作者，以及参与不同设备和加载器测试的玩家。模型、贴图与动作的分享范围由各自作者的授权决定。
