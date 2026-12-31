# MC-MMD-rust

**本项目是 [shiroha-233/mmdskin](https://modrinth.com/mod/mmdskin) 的非官方续作，专注于 VR 方向的开发。**

在 Minecraft 中使用自己的 PMX 或 VRM 角色。戴上头显后，角色会跟着你转头、抬手和握持物品。只用头显和两只手柄，也能让角色在行走、游泳和飞行时做出相应的全身动作。

支持 **Minecraft 1.21.4** 的 **Fabric** 和 **NeoForge**。VR 功能通过 Vivecraft 接入，桌面模式也能使用模型、动画、菜单和随身镜。

## 主要功能

- **动作追踪**　通过 T 姿势校准视点和手臂可达范围。设备提供手指骨骼数据时，还能分别驱动左右手的弯曲和张开。
- **空间交互**　在游戏内切换角色、调整握持位置和旋转角度，用随身镜检查姿态。HIGH 模式还能反射周围场景，并可配合 Iris 光影使用。
- **模型与动画**　支持 VRM 0.x 和 1.0 材质、VMD 动作、VPD 表情，以及头发和衣物的物理模拟。
- **多人联机**　同步选模、动作、表情和实时姿态，支持多人舞台。服务器转发与个人模型上传默认关闭，玩家可自行决定是否共享模型。

## 开发方向

优先改善不同身材模型的动作校准、双手与物品的贴合度，以及双眼渲染和多人场景中的姿态一致性。

[原作源码](https://github.com/shiroha-233/MC-MMD-rust) · [VR 交互](docs/VR.md) · [联机与共享](docs/MULTIPLAYER.md) · [镜面渲染](docs/HIGH_MIRROR_IRIS_RENDERING.md) · [模块与测试](docs/BUILD_AND_TEST.md)

[MIT 许可证](LICENSE) · [项目致谢](ACKNOWLEDGMENTS.md) · [第三方组件](THIRD_PARTY_LICENSES.md)
