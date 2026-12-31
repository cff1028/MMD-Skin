package com.shiroha.mmdskin.ui.spatial.lumen.model;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

final class SettingsLayout {
    private static final String MC = "Minecraft", VR = "Vivecraft", MMD = "MMD Skin";
    private static final List<String> SOURCES = List.of(MC, VR, MMD);

    private enum Topic {
        VIDEO(MC, "画面与性能", "显示与视野"),
        AUDIO(MC, "声音与辅助", "音量与设备"),
        INPUT(MC, "操作与交流", "按键与鼠标"),
        WORLD(MC, "世界与资源", "世界与联机"),
        MOVE(VR, "移动与舒适", "空间与姿态"),
        HANDS(VR, "控制与交互", "控制器与轮盘"),
        CAMERA(VR, "画面与相机", "头显与镜像"),
        HUD(VR, "界面与提示", "HUD 与菜单"),
        RUNTIME(VR, "运行与设备", "启动与运行"),
        AVATAR(MMD, "角色与动作", "当前模型"),
        RENDER(MMD, "渲染与性能", "光照与材质"),
        TRACK(MMD, "追踪与校准", "联动与姿态"),
        ITEMS(MMD, "手持物品", "显示与隐藏"),
        MENU(MMD, "空间菜单与指针", "菜单位置与大小");

        final String source, title, firstGroup;
        Topic(String source, String title, String firstGroup) {
            this.source = source;
            this.title = title;
            this.firstGroup = firstGroup;
        }
        List<String> group(String name) { return List.of(source, title, name); }
        List<String> first() { return group(firstGroup); }
    }

    static int order(List<String> parent, String name) {
        if (parent.isEmpty()) {
            int index = SOURCES.indexOf(name);
            return index < 0 ? SOURCES.size() : index;
        }
        for (Topic topic : Topic.values()) {
            if (!parent.getFirst().equals(topic.source)) continue;
            if (parent.size() == 1 && name.equals(topic.title)) return topic.ordinal();
            if (parent.size() == 2 && parent.getLast().equals(topic.title) && name.equals(topic.firstGroup)) return 0;
        }
        return Integer.MAX_VALUE;
    }

    /**
     * Put common adjustments ahead of auxiliary options discovered by reflection. Ties keep native
     * order.
     */
    private static int rowOrder(Setting setting) {
        return switch (setting.id().toLowerCase(Locale.ROOT)) {
            case "mc.gamma", "mc.options.gamma", "mc.renderdistance", "mc.options.renderdistance",
                    "mc.mastervolume", "mc.soundcategory.master", "vive.world_scale", "vive.worldscale",
                    "model.modelscale", "mmd.physicsenabled", "mmd.toonrenderingenabled", "mmd.vrenabled",
                    "vr.enabled", "ui.paneldistance", "native.minecraft", "vive.vr_enabled" -> 0;
            case "mc.fov", "mc.options.fov", "mc.simulationdistance", "mc.options.simulationdistance",
                    "mc.musicvolume", "mc.soundcategory.music", "vive.play_mode_seated", "ui.panelscale" -> 1;
            default -> 2;
        };
    }

    static List<String> path(Setting setting) {
        List<String> parts = Arrays.stream(setting.section().split("/")).map(String::strip).filter(s -> !s.isEmpty()).toList();
        String group = parts.isEmpty() ? "" : parts.getFirst();
        String detail = parts.size() < 2 ? "" : parts.get(1);
        String id = setting.id();
        return switch (setting.category().strip()) {
            case MC -> minecraft(id, group);
            case VR -> id.startsWith("model.") || id.startsWith("vr.") || id.startsWith("pointer.")
                    ? mmd(id, group, detail) : vivecraft(id, group, detail);
            case MMD, "界面" -> mmd(id, group, detail);
            default -> List.of(setting.category().isBlank() ? "其他" : setting.category().strip(),
                    group.isEmpty() ? "通用设置" : group, detail.isEmpty() ? "常规选项" : String.join(" · ", parts.subList(1, parts.size())));
        };
    }

    static List<SettingsTree.Row> rows(List<Setting> settings) {
        if (settings.isEmpty()) return List.of();
        var families = new LinkedHashMap<String, List<Setting>>();
        settings.stream().sorted(Comparator.comparingInt(SettingsLayout::rowOrder)).forEach(setting ->
                families.computeIfAbsent(family(setting, key(setting)), unused -> new ArrayList<>()).add(setting));
        List<SettingsTree.Row> rows = new ArrayList<>(settings.size());
        for (var related : families.values()) {
            boolean divider = !rows.isEmpty();
            for (var setting : related) {
                rows.add(new SettingsTree.Row(setting, help(setting), divider));
                divider = false;
            }
        }
        return List.copyOf(rows);
    }

    private static String key(Setting setting) {
        // Prototype and native bindings spell the same options differently.
        return setting.id().toLowerCase(Locale.ROOT).replace("mc.options.", "mc.").replace("_", "");
    }

    private static String family(Setting setting, String key) {
        if (setting.kind() == Setting.Kind.ACTION) return "actions";
        if (key.startsWith("mc.soundcategory.")) return "volume";
        if (key.startsWith("model.vreyeoffset")) return "eye anchor";
        if (key.startsWith("model.vrarm")) return "arm tracking";
        if (key.startsWith("mmd.toonoutline")) return "outline";
        if (key.startsWith("mmd.vrkeyboarddrag")) return "keyboard following";
        if (key.startsWith("vive.fovreduction")) return "comfort vignette";
        if (key.startsWith("vive.teleport") || key.equals("vive.limitteleport")) return "teleport";
        return switch (key) {
            case "mc.gamma" -> "brightness";
            case "mc.fov", "mc.bobview", "mc.viewbobbing", "mc.foveffectscale" -> "camera";
            case "mc.fullscreen", "mc.guiscale" -> "display";
            case "mc.renderdistance", "mc.simulationdistance", "mc.entitydistancescaling", "mc.prioritizechunkupdates" -> "distance";
            case "mc.frameratelimit", "mc.vsync", "mc.inactivityfpslimit" -> "frame rate";
            case "mc.mastervolume", "mc.musicvolume" -> "volume";
            case "mc.glintspeed", "mc.glintstrength" -> "glint";
            case "pointer.leftenabled", "pointer.rightenabled" -> "pointer hands";
            case "ui.paneldistance", "ui.panelscale" -> "panel transform";
            default -> setting.section();
        };
    }

    static String help(Setting setting) {
        String key = key(setting);
        // These bindings can have only a generic native caption, even when their scope or units matter.
        return switch (key) {
            case "mc.fov" -> "调整桌面视场角。佩戴头显时，双眼视场由 VR 运行时决定。";
            case "mc.simulationdistance" -> "设置玩家周围实体和方块继续更新的区块半径。渲染距离单独控制能看多远。";
            case "mc.entitydistancescaling" -> "调整实体可见距离的倍率。区块渲染距离仍单独设置。";
            case "mc.biomeblendradius" -> "决定草地、树叶等在相邻生物群系之间混合颜色时采样的范围。";
            case "mc.ao" -> "根据周围方块的遮挡，在角落和接缝处形成柔和的明暗过渡。";
            case "mc.mipmaplevels" -> "为远处的纹理使用逐级缩小的贴图，减少移动时的闪烁。较高等级会占用更多显存。";
            case "mc.prioritizechunkupdates" -> "决定哪些区块优先重绘。优先更新更多区块可以更快看到方块变化，也会增加每帧的工作量。";
            case "vive.worldrotationincrement" -> "每次转向旋转的角度。设为 0 时使用平滑转向。";
            case "vive.worldscale" -> "改变头显中世界相对身体的大小。服务器可以限制可用的倍率。";
            case "vive.renderscalefactor" -> "调整双眼画面的渲染像素数。提高倍率会增加显卡负担。";
            case "vive.fovreduction", "vive.usefovreduction" -> "自由移动时逐渐收窄周边视野，减弱移动画面带来的不适。";
            case "vive.mixedrealityalphamask" -> "为混合现实画面生成透明遮罩，供录制软件合成游戏和摄像机画面。";
            case "vr.armikstrength", "mmd.vrarmikstrength" -> "控制手臂跟随手柄位置的强度，同时受当前模型的手臂 IK 倍率影响。";
            case "model.vrarmikstrength" -> "为当前模型调整手臂跟随手柄的强度，与全局手臂 IK 强度相乘。";
            case "model.vrarmlengthscale" -> "将实际伸手距离映射到模型的动作范围，模型骨长保持原值。";
            case "model.vreyeoffsetx", "model.vreyeoffsety", "model.vreyeoffsetz" -> "以米为单位移动模型的头部追踪锚点。头显相机的位置由实际追踪决定。";
            case "vive.stencilon", "vive.shaderpatching", "vive.inertiafactor", "vive.keyhole",
                    "pointer.pressbinding", "pointer.visibility", "pointer.presseddotradiusview", "model.eyemaxangle",
                    "mmd.gpuskinningenabled", "mmd.gpumorphenabled", "mmd.vrmmaterialsenabled", "mmd.mmdshaderenabled",
                    "mmd.experimentalavatarlightingenabled", "mmd.physicsmaxsubstepcount", "mmd.physicsinertiastrength",
                    "mmd.desktopmirrordirectinteraction", "mmd.desktopvrposeenabled", "mmd.helditemuihidemode",
                    "mmd.helditemheadfadeenabled", "mmd.texturecachebudgetmb", "mmd.vrmodelaboveui", "ui.paneldistance" -> authoredHelp(setting);
            default -> key.startsWith("model.vrleftthumb.") || key.startsWith("model.vrrightthumb.")
                    || key.startsWith("mmd.vrkeyboard") || key.startsWith("calibration.") ? authoredHelp(setting) : "";
        };
    }

    private static String authoredHelp(Setting setting) {
        String text = setting.description().strip();
        return text.startsWith("调整" + setting.title() + "。") || text.startsWith(setting.title() + "；修改后实时预览")
                ? "" : text;
    }

    private static List<String> minecraft(String id, String group) {
        String key = id.toLowerCase(Locale.ROOT);
        if (key.equals("mc.fov") || key.equals("mc.options.fov")) return Topic.VIDEO.first();
        return switch (group) {
            case "视频设置", "画面与世界" -> {
                String option = key.substring(key.lastIndexOf('.') + 1);
                yield switch (option) {
                    case "renderdistance", "simulationdistance", "frameratelimit", "vsync", "inactivityfpslimit",
                            "prioritizechunkupdates", "entitydistancescaling", "biomeblendradius" -> Topic.VIDEO.group("视距与帧率");
                    case "gamma", "fov", "guiscale", "fullscreen", "viewbobbing", "bobview", "foveffectscale", "video" -> Topic.VIDEO.first();
                    default -> Topic.VIDEO.group("画质与特效");
                };
            }
            case "音乐和声音", "声音与无障碍" -> key.endsWith("showsubtitles") ? Topic.AUDIO.group("无障碍与字幕") : Topic.AUDIO.first();
            case "辅助功能设置" -> Topic.AUDIO.group("无障碍与字幕");
            case "语言" -> Topic.AUDIO.group("语言与字体");
            case "控制" -> Topic.INPUT.first();
            case "聊天设置" -> Topic.INPUT.group("聊天与命令");
            case "存档管理", "在线选项", "遥测数据" -> Topic.WORLD.first();
            case "皮肤自定义", "资源包" -> Topic.WORLD.group("皮肤与资源包");
            default -> Topic.WORLD.group("完整设置与其他选项");
        };
    }

    private static List<String> vivecraft(String id, String group, String detail) {
        if (group.equals("全部设置")) {
            return switch (id) {
                case "vive.MIRROR_DUAL_SWAP", "vive.MIRROR_DUAL_CROP", "vive.STENCIL_BUFFER_DISABLE" -> Topic.CAMERA.first();
                case "vive.VR_TOGGLE_BUTTON_VISIBLE", "vive.VR_SETTINGS_BUTTON_VISIBLE", "vive.VR_SETTINGS_BUTTON_POSITION",
                        "vive.MODIFY_PAUSE_MENU", "vive.SEARCH_TYPE", "vive.PHYSICAL_GUI" -> Topic.HUD.first();
                case "vive.OSC_TRACKER_PORT", "vive.HRTF_SELECTION", "vive.RENDER_DEBUG_ALL_PASSES",
                        "vive.NULLVR_HAPTICS", "vive.NULLVR_IPD", "vive.NULLVR_EYE_ANGLE", "vive.NULLVR_FOV" -> Topic.RUNTIME.group("设备与调试");
                case "vive.VR_PLUGIN", "vive.VR_ENABLED", "vive.VR_CLOSE_WITH_RUNTIME", "vive.VR_REMEMBER_ENABLED",
                        "vive.FULL_RELOAD_ON_INIT", "native.vive.all", "native.vive.blacklist" -> Topic.RUNTIME.first();
                default -> Topic.RUNTIME.group("其他选项");
            };
        }
        return switch (group) {
            case "" -> Topic.MOVE.first();
            case "移动与舒适度" -> id.equals("vive.reverseHands") ? Topic.HANDS.first() : Topic.MOVE.first();
            case "空间与显示" -> id.equals("vive.worldScale") ? Topic.MOVE.first()
                    : id.equals("vive.hudOpacity") ? Topic.HUD.first() : Topic.CAMERA.first();
            case "站立移动选项", "就座选项" -> Topic.MOVE.group(switch (detail) {
                case "自由移动选项" -> "自由移动与舒适度";
                case "传送选项" -> "传送与限制";
                default -> "站立与坐姿操作";
            });
            case "控制器选项", "扇形菜单选项" -> Topic.HANDS.first();
            case "动作识别交互选项" -> Topic.HANDS.group(switch (detail) {
                case "武器碰撞设置" -> "武器与碰撞";
                case "背包动作设置", "拟真攀爬设置" -> "背包与攀爬";
                default -> "动作识别";
            });
            case "相机和画面渲染选项" -> Topic.CAMERA.group(switch (detail) {
                case "混合现实设置" -> "混合现实";
                case "预处理设置", "着色器兼容设置" -> "特效与着色器";
                default -> Topic.CAMERA.firstGroup;
            });
            case "玩家模型设置" -> Topic.CAMERA.group("玩家模型");
            case "HUD及GUI选项" -> detail.equals("键盘设置") ? Topic.HUD.group("键盘与快捷命令") : Topic.HUD.first();
            case "快捷命令" -> Topic.HUD.group("键盘与快捷命令");
            case "聊天和准心选项" -> Topic.HUD.group("聊天与准心");
            case "调试设置" -> Topic.RUNTIME.group("设备与调试");
            default -> Topic.RUNTIME.group("其他选项");
        };
    }

    private static List<String> mmd(String id, String group, String detail) {
        if (id.startsWith("model_sharing.")) return List.of(MMD, group, detail);
        if (id.startsWith("ui.")) return id.equals("ui.highContrast") || id.equals("ui.reducedMotion")
                ? Topic.MENU.group("外观与交互") : Topic.MENU.first();
        if (id.startsWith("mmd.vrKeyboard")) return Topic.MENU.group("虚拟键盘");
        if (id.equals("mmd.vrModelAboveUi")) return Topic.MENU.group("外观与交互");
        if (id.equals("pointer.hideOriginalCrosshair")) return Topic.MENU.group("指针与交互");
        if (id.startsWith("mmd.firstPerson")) return Topic.AVATAR.group("第一人称视角");
        if (id.equals("native.animations")) return Topic.AVATAR.group("动作、表情与舞台");
        if (id.startsWith("pointer.")) {
            if (group.equals("指针与交互")) group = SettingsSections.mmd("pointer.", id.substring("pointer.".length())).split(" / ")[1];
            else group = detail;
            return Topic.MENU.group(switch (group) {
                case "颜色", "尺寸" -> "射线与光点样式";
                case "动画" -> "指针动画";
                default -> "指针与交互";
            });
        }
        if (id.startsWith("items.") || group.equals("手持物品配置") || id.startsWith("model.heldItem"))
            return Topic.ITEMS.group(detail.isEmpty() ? "参数编辑" : detail);
        if (id.startsWith("model.vrLeftThumb.")) return Topic.TRACK.group("左拇指");
        if (id.startsWith("model.vrRightThumb.")) return Topic.TRACK.group("右拇指");
        if (group.equals("手指追踪") || group.equals("手指与拇指")) return Topic.TRACK.group("手指追踪");
        if (id.startsWith("calibration.")) return Topic.TRACK.group("校准配置管理");
        if (group.equals("VR 模型校准") || id.startsWith("model.vr")) return Topic.TRACK.group("头部与手臂校准");
        return switch (group) {
            case "VR 联动设置", "MMD 追踪与校准" -> Topic.TRACK.first();
            case "动作轮盘", "表情轮盘", "舞台" -> Topic.AVATAR.group("动作、表情与舞台");
            case "模型独立设置", "当前模型" -> Topic.AVATAR.first();
            case "物理引擎设置（Bullet3）", "物理与动态" -> Topic.RENDER.group("物理模拟");
            case "性能设置", "调试设置", "资源与诊断" -> Topic.RENDER.group("性能与预算");
            case "3渲2设置" -> Topic.RENDER.group("卡通与描边");
            case "渲染设置", "渲染与风格" -> id.startsWith("mmd.toon") ? Topic.RENDER.group("卡通与描边")
                    : id.startsWith("mmd.gpu") ? Topic.RENDER.group("性能与预算")
                    : detail.equals("镜子") ? Topic.MENU.group("外观与交互") : Topic.RENDER.first();
            default -> id.equals("native.mmd") ? Topic.AVATAR.first() : Topic.AVATAR.group("其他模型设置");
        };
    }
}
