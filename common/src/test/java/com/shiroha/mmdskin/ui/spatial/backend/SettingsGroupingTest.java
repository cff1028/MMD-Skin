package com.shiroha.mmdskin.ui.spatial.backend;

import com.shiroha.mmdskin.ui.spatial.lumen.model.Setting;
import com.shiroha.mmdskin.ui.spatial.lumen.model.SettingsSections;
import com.shiroha.mmdskin.ui.spatial.lumen.model.SettingsTree;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class SettingsGroupingTest {
    @Test void minecraftUsesNativePagesIncludingOverviewControlsAndMouseSubpage() {
        assertEquals("", SettingsSections.minecraft("options.fov"));
        assertEquals("控制", SettingsSections.minecraft("key.sneak"));
        assertEquals("控制 / 鼠标设置", SettingsSections.minecraft("options.rawMouseInput"));
        assertEquals("皮肤自定义", SettingsSections.minecraft("options.mainHand"));
        assertEquals("语言 / 字体设置", SettingsSections.minecraft("options.japaneseGlyphVariants"));
        assertEquals("音乐和声音", SettingsSections.minecraft("soundCategory.music"));
        assertEquals("聊天设置", SettingsSections.minecraft("options.accessibility.text_background_opacity"));
        assertEquals("视频设置", SettingsSections.minecraft("options.accessibility.menu_background_blurriness"));
        assertEquals("辅助功能设置", SettingsSections.minecraft("options.accessibility.high_contrast_block_outline"));
        assertEquals("其他选项", SettingsSections.minecraft("options.newModdedOption"));
    }

    @Test void vivecraftUsesOriginalScreensRatherThanInferringOwnershipFromEnumWords() {
        for (String main : List.of("WORLD_SCALE", "WORLD_ROTATION", "PLAY_MODE_SEATED", "VR_HOTSWITCH", "RESET_ORIGIN"))
            assertEquals("", SettingsSections.vivecraft(main), main);
        assertEquals("HUD及GUI选项 / GUI 渲染设置", SettingsSections.vivecraft("HUD_MAX_GUI_SCALE"));
        assertEquals("HUD及GUI选项 / 键盘设置", SettingsSections.vivecraft("PHYSICAL_KEYBOARD_SCALE"));
        assertEquals("聊天和准心选项", SettingsSections.vivecraft("CHAT_NOTIFICATIONS"));
        assertEquals("控制器选项", SettingsSections.vivecraft("THIRDPERSON_ITEMTRANSFORMS"));
        assertEquals("玩家模型设置", SettingsSections.vivecraft("PLAYER_MODEL_TYPE"));
        assertEquals("站立移动选项", SettingsSections.vivecraft("FORCE_STANDING_FREE_MOVE"));
        assertEquals("站立移动选项 / 自由移动选项", SettingsSections.vivecraft("FOV_REDUCTION"));
        assertEquals("就座选项 / 自由移动选项", SettingsSections.vivecraft("SEATED_HMD"));
        assertEquals("相机和画面渲染选项", SettingsSections.vivecraft("MONO_FOV"));
        assertEquals("相机和画面渲染选项 / 混合现实设置", SettingsSections.vivecraft("MIXED_REALITY_FOV"));
        assertEquals("全部设置 / 其他选项", SettingsSections.vivecraft("FUTURE_OPTION"));
    }

    @Test void mmdUsesClothTabsAndDedicatedEditorsWithoutInventingAnEmptyReplacementPage() {
        assertEquals("3渲2设置", SettingsSections.mmd("mmd.", "toonOutlineWidth"));
        assertEquals("性能设置 / 运行时预算与 LOD", SettingsSections.mmd("mmd.", "animationLodFarDistance"));
        assertEquals("物理引擎设置（Bullet3） / 物理预算与 LOD", SettingsSections.mmd("mmd.", "maxPhysicsModelsPerFrame"));
        assertEquals("VR 联动设置", SettingsSections.mmd("mmd.", "vrFlightAnimationEnabled"));
        assertEquals("模型独立设置 / 眼球追踪", SettingsSections.mmd("model.", "eyeMaxAngle"));
        assertEquals("模型独立设置 / 模型显示", SettingsSections.mmd("model.", "modelScale"));
        assertEquals("VR 模型校准 / 视角与模型", SettingsSections.mmd("model.", "vrEyeOffsetY"));
        assertEquals("手指追踪 / 左拇指", SettingsSections.mmd("model.vrLeftThumb.", "bend"));
        assertEquals("辅助瞄准 / 基本", SettingsSections.mmd("pointer.", "hideCrosshairMode"));
        assertEquals("辅助瞄准 / 动画", SettingsSections.mmd("pointer.", "fadeOutMs"));
        assertEquals("辅助瞄准 / 交互", SettingsSections.mmd("pointer.", "leftTriggerInteraction"));
        assertEquals("空间菜单", SettingsSections.mmd("ui.", "panelDistance"));
        assertEquals("手持物品配置 / 选择配置对象", SettingsSections.heldItem("heldTag"));
        assertEquals("手持物品配置 / 参数编辑", SettingsSections.heldItem("value5"));
        assertEquals("手持物品配置 / 复制与管理", SettingsSections.heldItem("copy"));
    }

    @Test void nativeActionsStayWithTheirControlsAndActionOnlySubpagesRemainNavigable() {
        String keyboard = SettingsSections.nativeAction("native.vive.keyboard", "legacy");
        assertEquals(SettingsSections.vivecraft("PHYSICAL_KEYBOARD"), keyboard);
        assertEquals(SettingsSections.minecraft("soundCategory.music"), SettingsSections.nativeAction("native.sound", "legacy"));
        String layouts = SettingsSections.nativeAction("native.vive.keyboard_layouts", "legacy");
        SettingsTree tree = new SettingsTree(List.of(
                setting("keyboard", "Vivecraft", keyboard, false),
                setting("layouts", "Vivecraft", layouts, true),
                setting("unknown", "Vivecraft", SettingsSections.vivecraft("FUTURE_OPTION"), false)));
        assertEquals(4, tree.pathFor("layouts").size());
        assertEquals(1, tree.node(tree.pathFor("layouts")).settingCount());
        assertEquals(List.of("Vivecraft", "全部设置", "其他选项"), tree.pathFor("unknown"));
        assertEquals(3, tree.root().settingCount());
        assertEquals("extension / preserved", SettingsSections.nativeAction("native.future", "extension / preserved"));
    }

    private static Setting setting(String id, String category, String section, boolean action) {
        return new Setting(id, category, section, id, "", action ? Setting.Kind.ACTION : Setting.Kind.TOGGLE,
                0, 1, 1, action ? "" : true, List.of(), id);
    }
}
