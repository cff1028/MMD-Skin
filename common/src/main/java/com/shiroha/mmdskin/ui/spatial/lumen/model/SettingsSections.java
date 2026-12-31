package com.shiroha.mmdskin.ui.spatial.lumen.model;

import java.util.Locale;

public final class SettingsSections {
    private SettingsSections() {}

    public static String minecraft(String key) {
        // Minecraft 1.21.4 OptionsScreen and its native sub-screen option lists.
        // Shared controls have one primary home; IDs and native value callbacks remain unchanged.
        String lower = key.toLowerCase(Locale.ROOT);
        if (lower.startsWith("soundcategory.")) return "音乐和声音";
        return switch (lower) {
            case "options.fov" -> ""; // The native options overview has the FOV slider directly.
            case "options.directionalaudio", "options.audiodevice" -> "音乐和声音";
            case "options.sensitivity", "options.invertmouse", "options.mousewheelsensitivity",
                    "options.discrete_mouse_scroll", "options.touchscreen", "options.rawmouseinput" -> "控制 / 鼠标设置";
            case "key.sneak", "key.sprint", "options.autojump", "options.operatoritemstab" -> "控制";
            case "options.mainhand" -> "皮肤自定义";
            case "options.forceunicodefont", "options.japaneseglyphvariants" -> "语言 / 字体设置";
            case "options.realmsnotifications", "options.allowserverlisting" -> "在线选项";
            case "options.telemetry.button" -> "遥测数据";
            case "options.chat.visibility", "options.chat.color", "options.chat.links", "options.chat.links.prompt",
                    "options.chat.opacity", "options.accessibility.text_background_opacity", "options.chat.scale",
                    "options.chat.line_spacing", "options.chat.delay_instant", "options.chat.width",
                    "options.chat.height.focused", "options.chat.height.unfocused", "options.autosuggestcommands",
                    "options.hidematchednames", "options.reduceddebuginfo", "options.onlyshowsecurechat" -> "聊天设置";
            case "options.graphics", "options.renderdistance", "options.prioritizechunkupdates", "options.simulationdistance",
                    "options.ao", "options.frameratelimit", "options.vsync", "options.inactivityfpslimit", "options.guiscale",
                    "options.attackindicator", "options.gamma", "options.renderclouds", "options.fullscreen", "options.particles",
                    "options.mipmaplevels", "options.entityshadows", "options.screeneffectscale", "options.entitydistancescaling",
                    "options.foveffectscale", "options.autosaveindicator", "options.glintspeed", "options.glintstrength",
                    "options.accessibility.menu_background_blurriness", "options.viewbobbing", "options.biomeblendradius" -> "视频设置";
            case "options.narrator", "options.showsubtitles", "options.accessibility.high_contrast",
                    "options.accessibility.text_background", "options.notifications.display_time", "options.darknesseffectscale",
                    "options.damagetiltstrength", "options.hidelightningflashes", "options.darkmojangstudiosbackgroundcolor",
                    "options.accessibility.panorama_speed", "options.hidesplashtexts", "options.accessibility.narrator_hotkey",
                    "options.rotatewithminecart", "options.accessibility.high_contrast_block_outline" -> "辅助功能设置";
            default -> "其他选项";
        };
    }

    public static String mmd(String prefix, String name) {
        // Match ModConfigScreen, ModelSettingsScreen, VrModelSettingsScreen and VrPointerSettingsScreen.
        if (prefix.startsWith("model.vrLeftThumb")) return "手指追踪 / 左拇指";
        if (prefix.startsWith("model.vrRightThumb")) return "手指追踪 / 右拇指";
        if (prefix.equals("model.")) return name.startsWith("heldItem") ? "手持物品配置 / 参数编辑"
                : name.contains("Tracking") && name.startsWith("vr") ? "手指追踪 / 模式"
                : name.startsWith("vr") ? "VR 模型校准 / 视角与模型"
                : name.startsWith("eye") ? "模型独立设置 / 眼球追踪" : "模型独立设置 / 模型显示";
        if (prefix.equals("pointer.")) return switch (name) {
            case "visibility", "pressBinding", "leftEnabled", "rightEnabled", "dotEnabled", "hideCrosshairMode" -> "辅助瞄准 / 基本";
            case "rayColor", "dotColor", "pressedRayColor", "pressedDotColor", "rayAlpha", "dotAlpha" -> "辅助瞄准 / 颜色";
            case "rayWidth", "maxDistance", "dotRadiusView", "pressedDotRadiusView" -> "辅助瞄准 / 尺寸";
            case "leftTriggerInteraction" -> "辅助瞄准 / 交互";
            default -> "辅助瞄准 / 动画";
        };
        if (prefix.equals("ui.")) return "空间菜单";
        if (prefix.equals("stage.")) return "舞台 / 播放";
        if (prefix.equals("mmd.") && name.equals("vrmMaterialsEnabled")) return "渲染设置";
        if (prefix.equals("mmd.") && name.equals("desktopMirrorDirectInteraction")) return "渲染设置 / 镜子";
        if (prefix.equals("mmd.") && name.startsWith("heldItem"))
            return "手持物品配置 / 显示与隐藏";
        if (name.startsWith("vr") || name.equals("desktopVrPoseEnabled")) return "VR 联动设置";
        if (name.equals("physicsLodMaxDistance") || name.equals("maxPhysicsModelsPerFrame")) return "物理引擎设置（Bullet3） / 物理预算与 LOD";
        if (name.startsWith("physics")) return "物理引擎设置（Bullet3）";
        if (name.startsWith("toon")) return "3渲2设置";
        if (name.equals("debugHudEnabled")) return "调试设置";
        if (name.contains("Lod") || name.startsWith("performance") || name.equals("maxVisibleModelsPerFrame")) return "性能设置 / 运行时预算与 LOD";
        if (name.startsWith("gpu") || name.equals("maxBones") || name.contains("Cache") || name.contains("Pool")) return "性能设置";
        return "渲染设置";
    }

    public static String heldItem(String id) {
        String group = switch (id) {
            // The three tabs of HeldItemSettingsScreen.
            case "scope", "target", "rule", "mainHand", "offHand", "heldTag", "priority", "save" -> "选择配置对象";
            case "value0", "value1", "value2", "value3", "value4", "value5", "value6", "delete", "cancel" -> "参数编辑";
            default -> "复制与管理";
        };
        return "手持物品配置 / " + group;
    }

    /**
     * Follow Vivecraft 1.21.4-1.3.15's native settings screens. Give shared options one primary location
     * and keep unrecognized options accessible.
     */
    public static String vivecraft(String name) {
        return switch (name) {
            case "WORLD_SCALE", "WORLD_ROTATION", "PLAY_MODE_SEATED", "VR_HOTSWITCH", "RESET_ORIGIN" -> "";
            case "HUD_HIDE", "HUD_LOCK_TO", "HUD_SCALE", "HUD_DISTANCE", "HUD_OCCLUSION", "HUD_OPACITY",
                    "RENDER_MENU_BACKGROUND", "TOUCH_HOTBAR", "MENU_ALWAYS_FOLLOW_FACE", "GUI_APPEAR_OVER_BLOCK",
                    "HUD_WRIST_OFFSET", "FORCE_GUI_TO_HUD" -> "HUD及GUI选项";
            case "DOUBLE_GUI_RESOLUTION", "GUI_MIPMAPS", "GUI_SCALE", "GUI_ANISOTROPIC_FILTERING", "HUD_MAX_GUI_SCALE" -> "HUD及GUI选项 / GUI 渲染设置";
            case "PHYSICAL_KEYBOARD", "KEYBOARD_PRESS_BINDS", "AUTO_OPEN_KEYBOARD", "AUTO_CLOSE_KEYBOARD",
                    "PHYSICAL_KEYBOARD_SCALE", "PHYSICAL_KEYBOARD_THEME", "KEYBOARD_SHOW_LAYOUT_SELECT" -> "HUD及GUI选项 / 键盘设置";
            case "MENU_WORLD_SELECTION", "MENU_WORLD_FALLBACK" -> "HUD及GUI选项 / 主菜单背景世界选项";
            case "CROSSHAIR_SCALE", "RENDER_CROSSHAIR_MODE", "RENDER_BLOCK_OUTLINE_MODE", "MENU_CROSSHAIR_SCALE",
                    "CROSSHAIR_OCCLUSION", "CROSSHAIR_SCALES_WITH_DISTANCE", "CHAT_NOTIFICATIONS", "CHAT_NOTIFICATION_SOUND",
                    "SHOW_UPDATES", "UPDATE_TYPE", "SHOW_PLUGIN", "SHOW_PLUGIN_MISSING", "CHAT_MESSAGE_STENCIL",
                    "SHOW_SERVER_VR_CHANGES" -> "聊天和准心选项";
            case "RENDER_SCALEFACTOR", "MIRROR_DISPLAY", "FSAA", "STENCIL_ON", "HANDHELD_CAMERA_RENDER_SCALE",
                    "HANDHELD_CAMERA_FOV", "MIRROR_SCREENSHOT_CAMERA", "RELOAD_EXTERNAL_CAMERA", "MONO_FOV",
                    "MIRROR_CENTER_SMOOTH", "MIRROR_EYE", "MIRROR_CROP", "MIRROR_OFF_TEXT", "MIRROR_GUI" -> "相机和画面渲染选项";
            case "MIXED_REALITY_UNITY_LIKE", "MIXED_REALITY_RENDER_HANDS", "MIXED_REALITY_ALPHA_MASK",
                    "MIXED_REALITY_KEY_COLOR", "MIXED_REALITY_FOV", "MIXED_REALITY_RENDER_CAMERA_MODEL",
                    "MIXED_REALITY_GUI", "MIXED_REALITY_UNDISTORTED" -> "相机和画面渲染选项 / 混合现实设置";
            case "LOW_HEALTH_INDICATOR", "HIT_INDICATOR", "WATER_EFFECT", "PORTAL_EFFECT", "FREEZE_EFFECT",
                    "PUMPKIN_EFFECT", "SLEEP_EFFECT" -> "相机和画面渲染选项 / 预处理设置";
            case "SHADER_SLOW", "SHADER_PATCHING", "SHADER_GUI_RENDER", "SHADER_SHADOW_MODEL_LIMB_SCALE" -> "相机和画面渲染选项 / 着色器兼容设置";
            case "WALK_UP_BLOCKS", "VEHICLE_ROTATION", "WALK_MULTIPLIER", "WORLD_ROTATION_INCREMENT", "BCB_ON",
                    "FEET_BODY_POSITION", "WORLD_ROTATION_X_SENSITIVITY", "ALLOW_STANDING_ORIGIN_OFFSET",
                    "FORCE_STANDING_FREE_MOVE" -> "站立移动选项";
            case "FREEMOVE_MODE", "FREEMOVE_FLY_MODE", "FOV_REDUCTION", "INERTIA_FACTOR", "MOVEMENT_MULTIPLIER",
                    "SPRINT_MOVEMENT_MULTIPLIER", "AUTO_SPRINT", "AUTO_SPRINT_THRESHOLD", "ANALOG_MOVEMENT",
                    "DIGITAL_MOVEMENT_DEADZONE", "FOV_REDUCTION_MIN", "FOV_REDUCTION_OFFSET" -> "站立移动选项 / 自由移动选项";
            case "SIMULATE_FALLING", "LIMIT_TELEPORT", "TELEPORT_UP_LIMIT", "TELEPORT_DOWN_LIMIT", "TELEPORT_HORIZ_LIMIT" -> "站立移动选项 / 传送选项";
            case "X_SENSITIVITY", "Y_SENSITIVITY", "KEYHOLE", "SEATED_HUD_XHAIR", "SEATED_FREE_MOVE" -> "就座选项";
            case "SEATED_HMD" -> "就座选项 / 自由移动选项";
            case "REALISTIC_JUMP", "REALISTIC_SNEAK", "REALISTIC_ROW", "REALISTIC_SWIM", "BOW_MODE", "ALLOW_CRAWLING",
                    "REALISTIC_DISMOUNT", "REALISTIC_BLOCK_INTERACT", "REALISTIC_ENTITY_INTERACT" -> "动作识别交互选项";
            case "WEAPON_COLLISION", "FEET_COLLISION", "BLOCK_COLLISION", "ENTITY_COLLISION", "REALISTIC_OPENING",
                    "SWORD_BLOCK_COLLISION", "ONLY_SWORD_COLLISION", "REDUCED_PLAYER_REACH", "ALLOW_BREAKING_CLIMBABLE" -> "动作识别交互选项 / 武器碰撞设置";
            case "BACKPACK_SWITCH", "BACKPACK_SWITCH_MAIN_HAND", "BACKPACK_SWITCH_OFFHAND" -> "动作识别交互选项 / 背包动作设置";
            case "REALISTIC_CLIMB", "REALISTIC_CLIMB_AUTOGRAB", "VANILLA_CLIMBING" -> "动作识别交互选项 / 拟真攀爬设置";
            case "REVERSE_HANDS", "REVERSE_BOW", "INGAME_BINDINGS_IN_GUI", "ALLOW_ADVANCED_BINDINGS", "RIGHT_CLICK_DELAY",
                    "AIM_DEVICE", "THIRDPERSON_ITEMTRANSFORMS", "THIRDPERSON_ITEMTRANSFORMS_CUSTOM" -> "控制器选项";
            case "RADIAL_NUMBER" -> "扇形菜单选项";
            case "RADIAL_MODE_HOLD", "RADIAL_REPEAT" -> "扇形菜单选项 / 扇形菜单设置";
            case "SHOW_PLAYER_MODEL", "PLAYER_MODEL_TYPE", "SHOW_PLAYER_MODEL_ARMS", "PLAYER_MODEL_ARMS_SCALE",
                    "SHOW_PLAYER_HANDS", "PLAYER_MODEL_BODY_SCALE", "PLAYER_LIMBS_CONNECTED", "PLAYER_MODEL_LEGS_SCALE",
                    "PLAYER_LIMBS_LIMIT", "PLAYER_WALK_ANIM", "PLAYER_ARM_ANIM", "APPLY_PLAYER_WORLDSCALE" -> "玩家模型设置";
            case "RENDER_DEBUG_HEAD_HITBOX", "RENDER_DEBUG_DEVICE_AXES", "RENDER_DEBUG_PLAYER_AXES", "RENDER_DEBUG_TRACKERS",
                    "MAIN_PLAYER_DATA", "RENDER_DEBUG_GAMEPLAY_TRACKER", "GAMEPLAY_TRACKER_TO_RENDER", "CONTROLLER_TRANSFORM" -> "调试设置";
            default -> "全部设置 / 其他选项";
        };
    }

    public static String nativeAction(String id, String fallback) {
        return switch (id) {
            case "native.minecraft", "native.mmd" -> "";
            case "native.video" -> "视频设置";
            case "native.language" -> "语言";
            case "native.controls" -> "控制";
            case "native.skin" -> "皮肤自定义";
            case "native.chat" -> "聊天设置";
            case "native.accessibility" -> "辅助功能设置";
            case "native.sound" -> "音乐和声音";
            case "native.packs" -> "资源包";
            case "native.worlds" -> "存档管理";
            case "native.servers" -> "在线选项";
            case "native.model" -> "模型独立设置";
            case "native.animations" -> "模型独立设置 / 游戏动作映射";
            case "native.materials" -> "模型独立设置 / 材质显隐";
            case "native.action_wheel" -> "动作轮盘";
            case "native.morph_wheel" -> "表情轮盘";
            case "native.vr_calibration" -> "VR 模型校准 / 视角与模型";
            case "native.controller_debug" -> "VR 联动设置";
            case "native.vive.all" -> "全部设置";
            case "native.vive.controls" -> "控制器选项";
            case "native.vive.radial" -> "扇形菜单选项";
            case "native.vive.quick_commands" -> "快捷命令";
            case "native.vive.keyboard" -> "HUD及GUI选项 / 键盘设置";
            case "native.vive.keyboard_layouts" -> "HUD及GUI选项 / 键盘设置 / 启用键盘";
            case "native.vive.blacklist" -> "全部设置 / 服务器阻止列表";
            case "native.vive.notifications" -> "聊天和准心选项 / 聊天提示音";
            default -> fallback;
        };
    }
}
