package com.shiroha.mmdskin.ui.spatial.lumen.model;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class SettingsTreeTest {
    @Test void preservesEveryDynamicSettingAndAllowsDirectRowsBesideSubgroups() {
        Setting flight = setting("flight", "MMD Skin", "VR 联动 / 运动动画", "飞行动画", "速度");
        Setting basic = setting("basic", "MMD Skin", "VR 联动", "联动", "追踪");
        Setting unknown = setting("future", "未来插件", "新分组", "新选项", "动态发现");
        Setting swim = setting("swim", "MMD Skin", "VR 联动 / 运动动画", "游泳动画", "水中");
        List<Setting> input = List.of(flight, basic, unknown, swim);
        SettingsTree tree = new SettingsTree(input);
        assertEquals(List.of("MMD Skin", "未来插件"), tree.root().children().stream().map(SettingsTree.Node::title).toList());
        assertEquals(input, tree.root().allSettings());
        assertEquals(4, tree.root().settingCount());
        var vr = tree.node(List.of("MMD Skin", "VR 联动"));
        assertEquals(List.of(basic), vr.settings());
        assertEquals(1, vr.children().size());
        assertEquals(List.of(flight, basic, swim), vr.allSettings());
        assertEquals(List.of(flight, swim), vr.children().getFirst().settings());
        assertEquals(List.of("未来插件", "新分组"), tree.pathFor("future"));
    }

    @Test void normalizesSectionSeparatorsWithoutCollapsingSingleChildNodes() {
        Setting value = setting("value", "MMD Skin", " / 当前模型 // 手持物品 / 旋转 / ", "俯仰", "角度");
        SettingsTree tree = new SettingsTree(List.of(value));
        assertEquals(List.of("MMD Skin", "当前模型", "手持物品", "旋转"), tree.pathFor("value"));
        assertEquals("当前模型", tree.root().children().getFirst().children().getFirst().title());
        assertEquals(1, tree.node(tree.pathFor("value")).settingCount());
        SettingsTree categoryOnly = new SettingsTree(List.of(setting("flat", "新来源", " / ", "选项", "")));
        assertEquals(List.of("新来源"), categoryOnly.pathFor("flat"));
    }

    @Test void removedModelGroupsResolveToTheNearestSurvivingAncestor() {
        SettingsTree tree = new SettingsTree(List.of(setting("basic", "MMD Skin", "当前模型 / 基础", "模型", "")));
        assertEquals(List.of("MMD Skin", "当前模型"),
                tree.node(List.of("MMD Skin", "当前模型", "手持物品", "旋转")).path());
        assertSame(tree.root(), tree.node(List.of("uninstalled", "options")));
        assertEquals(List.of(), tree.pathFor("removed-id"));
        assertEquals(0, new SettingsTree(List.of()).root().settingCount());
    }

    @Test void searchesAcrossSourcesAndMatchesWordsAcrossTheBreadcrumbAndDescription() {
        Setting minecraft = setting("mc", "Minecraft", "画面 / 视角", "视场角", "Camera FOV");
        Setting vr = setting("vr", "Vivecraft", "镜像与摄影", "相机位置", "Camera offset");
        Setting flight = setting("flight", "MMD Skin", "VR 联动 / 运动动画", "飞行", "实时腿部");
        SettingsTree tree = new SettingsTree(List.of(minecraft, vr, flight));
        assertEquals(List.of(minecraft, vr), tree.search("CAMERA"));
        assertEquals(List.of(vr), tree.search("vivecraft offset"));
        assertEquals(List.of(flight), tree.search("运动动画 腿部"));
        assertTrue(tree.search("camera 不存在").isEmpty());
        assertEquals(tree.root().allSettings(), tree.search("  "));
    }

    @Test void snapshotsAreImmutableAndDoNotRetainTheCallersList() {
        var input = new ArrayList<>(List.of(setting("one", "Minecraft", "画面", "亮度", "")));
        SettingsTree tree = new SettingsTree(input);
        input.clear();
        assertEquals(1, tree.root().settingCount());
        assertThrows(UnsupportedOperationException.class, () -> tree.root().children().clear());
        assertThrows(UnsupportedOperationException.class, () -> tree.root().allSettings().clear());
        assertThrows(UnsupportedOperationException.class, () -> tree.pathFor("one").clear());
        assertThrows(UnsupportedOperationException.class, () -> tree.node(tree.pathFor("one")).settings().clear());
        assertThrows(UnsupportedOperationException.class, () -> tree.search("亮度").clear());
    }

    @Test void menuPlacesEachBindingInExactlyOneGroupAndKeepsSourceSearchTerms() {
        var inputs = new ArrayList<>(SettingsCatalog.all());
        var future = setting("plugin.new", "插件", "工具 / 高级 / 通道", "频道", "动态发现");
        inputs.add(future);
        var menu = SettingsTree.forMenu(inputs);
        assertEquals(List.of("Minecraft", "Vivecraft", "MMD Skin", "插件"),
                menu.root().children().stream().map(SettingsTree.Node::title).toList());
        assertEquals(inputs.size(), menu.root().children().stream().flatMap(source -> source.children().stream())
                .flatMap(topic -> topic.children().stream()).mapToInt(group -> group.settings().size()).sum());
        for (Setting entry : inputs) {
            assertEquals(3, menu.pathFor(entry.id()).size());
            assertTrue(menu.node(menu.pathFor(entry.id())).settings().contains(entry));
        }
        assertEquals(List.of("MMD Skin", "空间菜单与指针", "菜单位置与大小"), menu.pathFor("ui.panelDistance"));
        assertEquals(List.of("插件", "工具", "高级 · 通道"), menu.pathFor(future.id()));
        assertTrue(menu.search("界面 panelDistance").contains(SettingsCatalog.find("ui.panelDistance")));
        assertTrue(menu.search("空间菜单 面板距离").contains(SettingsCatalog.find("ui.panelDistance")));
    }

    @Test void liveNativeFoldersAndActionsSharePracticalTopics() {
        var settings = List.of(
                setting("vive.SEATED_HMD", "Vivecraft", SettingsSections.vivecraft("SEATED_HMD"), "坐姿移动", ""),
                setting("native.vive.keyboard_layouts", "Vivecraft", SettingsSections.nativeAction("native.vive.keyboard_layouts", ""), "键盘布局", ""),
                setting("mc.options.renderDistance", "Minecraft", SettingsSections.minecraft("options.renderDistance"), "视距", ""),
                setting("native.video", "Minecraft", SettingsSections.nativeAction("native.video", ""), "视频设置", ""),
                setting("calibration.delete", "MMD Skin", "VR 模型校准 / 校准配置管理", "删除校准", ""),
                setting("model.vrRightThumb.tipCurlScale", "MMD Skin", "手指追踪 / 右拇指", "弯曲", ""));
        var tree = SettingsTree.forMenu(settings);
        assertEquals(List.of("Minecraft", "画面与性能", "显示与视野"), tree.pathFor("native.video"));
        assertEquals("视距与帧率", tree.pathFor("mc.options.renderDistance").getLast());
        assertEquals(List.of("Vivecraft", "移动与舒适", "自由移动与舒适度"), tree.pathFor("vive.SEATED_HMD"));
        assertEquals("键盘与快捷命令", tree.pathFor("native.vive.keyboard_layouts").getLast());
        assertEquals("校准配置管理", tree.pathFor("calibration.delete").getLast());
        assertEquals("右拇指", tree.pathFor("model.vrRightThumb.tipCurlScale").getLast());
        assertEquals("显示与视野", tree.node(List.of("Minecraft", "画面与性能")).children().getFirst().title());
    }

    @Test void masterVolumeIsReachableFirstRegardlessOfNativeRegistrationOrder() {
        var music = setting("mc.soundCategory.music", "Minecraft", "音乐和声音", "音乐", "");
        var blocks = setting("mc.soundCategory.block", "Minecraft", "音乐和声音", "方块", "");
        var master = setting("mc.soundCategory.master", "Minecraft", "音乐和声音", "主音量", "");
        var tree = SettingsTree.forMenu(List.of(blocks, music, master));
        assertEquals(List.of(master, music, blocks), tree.node(tree.pathFor(master.id())).settings());
    }

    @Test void relatedDisplayRowsShareAGroupAndOnlyTheFovHasHelp() {
        var tree = SettingsTree.forMenu(SettingsCatalog.all());
        var rows = tree.node(tree.pathFor("mc.gamma")).rows();
        assertEquals(List.of("mc.gamma", "mc.fov", "mc.bobView"), rows.stream().map(row -> row.setting().id()).toList());
        assertEquals(List.of(false, true, false), rows.stream().map(SettingsTree.Row::dividerBefore).toList());
        assertEquals(List.of(true, false, true), rows.stream().map(row -> row.help().isEmpty()).toList());
        var nativeFov = setting("mc.options.fov", "Minecraft", "", "视场角", "调整视场角。");
        var fullscreen = setting("mc.options.fullscreen", "Minecraft", "视频设置", "全屏", "");
        var bobbing = setting("mc.options.viewBobbing", "Minecraft", "视频设置", "视角摇晃", "");
        var nativeTree = SettingsTree.forMenu(List.of(fullscreen, bobbing, nativeFov));
        assertEquals(List.of(nativeFov, bobbing, fullscreen), nativeTree.node(nativeTree.pathFor(nativeFov.id())).settings());
        assertTrue(nativeTree.node(nativeTree.pathFor(nativeFov.id())).rows().getFirst().help().contains("头显"));
        assertEquals(List.of(nativeFov), nativeTree.search("头显"));
        assertTrue(tree.node(tree.pathFor("mc.masterVolume")).rows().stream().noneMatch(SettingsTree.Row::dividerBefore));
    }

    private static Setting setting(String id, String category, String section, String title, String description) {
        return new Setting(id, category, section, title, description, Setting.Kind.TOGGLE,
                0, 1, 1, true, List.of(), "test:" + id);
    }
}
