package com.shiroha.mmdskin.ui.spatial.lumen.ui;

import com.shiroha.mmdskin.ui.spatial.lumen.model.Setting;
import com.shiroha.mmdskin.ui.spatial.lumen.model.SettingsTree;
import com.shiroha.mmdskin.ui.spatial.lumen.model.SettingsCatalog;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SettingsNavigationTest {
    private static final List<String> MMD = List.of("MMD Skin");
    private static final List<String> VR = List.of("MMD Skin", "VR 联动");
    private static final List<String> MOTION = List.of("MMD Skin", "VR 联动", "运动动画");
    private static final List<String> KEYBOARD = List.of("MMD Skin", "VR 联动", "虚拟键盘");
    private static final Setting FLIGHT = setting("mmd.flight", "MMD Skin", "VR 联动 / 运动动画", "飞行动画");
    private static final Setting SWIM = setting("mmd.swim", "MMD Skin", "VR 联动 / 运动动画", "游泳动画");
    private static final Setting KEYS = setting("mmd.keyboard", "MMD Skin", "VR 联动 / 虚拟键盘", "虚拟键盘");
    private static final Setting SOUND = setting("mc.sound", "Minecraft", "声音", "主音量");

    @Test void nestedGroupsRememberTheirOwnScrollAndFocus() {
        var nav = new SettingsNavigation();
        nav.capture(32, "settings.open.MMD Skin");
        nav.open(MMD);
        nav.capture(86, "settings.open.MMD Skin/VR 联动");
        nav.open(VR);
        nav.capture(170, "settings.open.MMD Skin/VR 联动/运动动画");
        nav.open(MOTION);
        nav.capture(264, "setting.mmd.swim");
        assertTrue(nav.back());
        assertLocation(nav, VR, "", 170, "settings.open.MMD Skin/VR 联动/运动动画");
        nav.open(KEYBOARD);
        assertLocation(nav, KEYBOARD, "", 0, "");
        assertTrue(nav.back());
        nav.open(MOTION);
        assertLocation(nav, MOTION, "", 264, "setting.mmd.swim");
        nav.jump(MMD);
        assertLocation(nav, MMD, "", 86, "settings.open.MMD Skin/VR 联动");
        assertTrue(nav.back());
        assertLocation(nav, List.of(), "", 32, "settings.open.MMD Skin");
        assertFalse(nav.back());
    }

    @Test void changingSearchResetsResultsButClearingRestoresTheBrowser() {
        var nav = new SettingsNavigation();
        nav.open(VR);
        nav.capture(120, "settings.open.MMD Skin/VR 联动/虚拟键盘");
        nav.search("动画");
        nav.capture(88, "settings.result.mmd.swim");
        nav.search("动画");
        assertLocation(nav, VR, "动画", 88, "settings.result.mmd.swim");
        nav.search("飞行");
        assertLocation(nav, VR, "飞行", 0, "");
        nav.search("  ");
        assertLocation(nav, VR, "", 120, "settings.open.MMD Skin/VR 联动/虚拟键盘");
    }

    @Test void resultBackRestoresResultsThenTheExactSearchOrigin() {
        var nav = new SettingsNavigation();
        nav.open(KEYBOARD);
        nav.capture(90, "setting.mmd.keyboard");
        nav.search("动画");
        nav.capture(176, "settings.result.mmd.swim");
        nav.openResult(MOTION, "setting.mmd.swim", 88);
        nav.capture(110, "setting.info.mmd.swim");
        assertTrue(nav.back());
        assertLocation(nav, KEYBOARD, "动画", 176, "settings.result.mmd.swim");
        nav.openResult(MOTION, "setting.mmd.flight", 0);
        assertTrue(nav.back());
        assertTrue(nav.back());
        assertLocation(nav, KEYBOARD, "", 90, "setting.mmd.keyboard");
    }

    @Test void breadcrumbAndExplicitGroupChoicesDiscardTheSearchReturn() {
        for (boolean breadcrumb : new boolean[]{true, false}) {
            var nav = new SettingsNavigation();
            nav.search("飞行");
            nav.openResult(MOTION, "setting.mmd.flight", 0);
            if (breadcrumb) nav.jump(VR); else nav.open(VR);
            assertTrue(nav.back());
            assertLocation(nav, MMD, "", 0, "");
            assertTrue(nav.back());
            assertFalse(nav.back());
        }
    }

    @Test void disappearingGroupFallsBackToRememberedAncestorWithoutItsOldFocus() {
        var nav = new SettingsNavigation();
        nav.open(VR);
        nav.capture(72, "settings.open.MMD Skin/VR 联动/运动动画");
        nav.open(MOTION);
        nav.capture(176, "setting.mmd.swim");
        nav.reconcile(new SettingsTree(List.of(KEYS, SOUND)));
        assertLocation(nav, VR, "", 72, "");
        // Reappearing groups must not resurrect stale controls or old offsets.
        nav.reconcile(new SettingsTree(List.of(FLIGHT, SWIM, KEYS, SOUND)));
        nav.open(MOTION);
        assertLocation(nav, MOTION, "", 0, "");
    }

    @Test void removedSettingClearsFocusInCurrentAndRememberedLocations() {
        for (String prefix : List.of("", "setting.", "setting.info.", "setting.value.")) {
            var nav = new SettingsNavigation();
            nav.open(MOTION);
            nav.capture(88, prefix + SWIM.id());
            nav.reconcile(new SettingsTree(List.of(FLIGHT, KEYS)));
            assertLocation(nav, MOTION, "", 88, "");
            nav.open(KEYBOARD);
            nav.open(MOTION);
            assertLocation(nav, MOTION, "", 88, "");
        }
    }

    @Test void missingSourceReconcilesSearchResultReturnAndOrigin() {
        var nav = new SettingsNavigation();
        nav.capture(24, "settings.open.MMD Skin");
        nav.open(VR);
        nav.search("动画");
        nav.capture(88, "settings.result.mmd.flight");
        nav.openResult(MOTION, "setting.mmd.flight", 0);
        nav.reconcile(new SettingsTree(List.of(SOUND)));
        assertLocation(nav, List.of(), "", 24, "");
        assertTrue(nav.back());
        assertLocation(nav, List.of(), "动画", 0, "");
        assertTrue(nav.back());
        assertLocation(nav, List.of(), "", 24, "");
        assertFalse(nav.back());
    }

    @Test void globalSearchKeepsAnExistingResultFromAnotherSource() {
        var nav = new SettingsNavigation();
        nav.open(VR);
        nav.search("音量");
        nav.capture(40, "settings.result.mc.sound");
        nav.reconcile(new SettingsTree(List.of(FLIGHT, SOUND)));
        assertLocation(nav, VR, "音量", 40, "settings.result.mc.sound");
        assertTrue(nav.back());
        assertLocation(nav, VR, "", 0, "");
    }

    @Test void snapshotsAreImmutableAndRootBackHasNoSideEffects() {
        var nav = new SettingsNavigation();
        assertFalse(nav.back());
        var path = new ArrayList<>(MOTION);
        var snapshot = nav.open(path);
        path.clear();
        nav.capture(100, "setting.mmd.flight");
        assertEquals(MOTION, snapshot.path());
        assertEquals(0, snapshot.scroll());
        assertThrows(UnsupportedOperationException.class, () -> snapshot.path().clear());
    }

    @Test void menuTopicsRememberTheOpenGroupAndAnExplicitCollapse() {
        var tree = SettingsTree.forMenu(SettingsCatalog.all());
        var view = tree.node(List.of("Minecraft", "画面与性能"));
        var audio = tree.node(List.of("Minecraft", "声音与辅助"));
        var distance = tree.pathFor("mc.renderDistance");
        var nav = new SettingsNavigation();
        assertEquals(view.children().getFirst().path(), nav.reconcile(tree).path());
        nav.open(distance);
        nav.capture(73, "setting.mc.renderDistance");
        nav.openTopic(audio);
        nav.openTopic(view);
        assertLocation(nav, distance, "", 73, "setting.mc.renderDistance");
        nav.open(view.path());
        nav.openTopic(audio);
        nav.openTopic(view);
        assertLocation(nav, view.path(), "", 0, "");
    }

    @Test void disappearingResultTopicStillReturnsToTheSearchAndItsOrigin() {
        var tree = SettingsTree.forMenu(List.of(FLIGHT, SOUND));
        var nav = new SettingsNavigation();
        nav.open(tree.pathFor(SOUND.id()));
        nav.search("飞行");
        nav.openResult(tree.pathFor(FLIGHT.id()), "setting." + FLIGHT.id(), 88);
        nav.reconcile(SettingsTree.forMenu(List.of(SOUND)));
        assertEquals(tree.pathFor(SOUND.id()), nav.current().path());
        assertTrue(nav.back());
        assertEquals("飞行", nav.current().query());
        assertTrue(nav.back());
        assertEquals(tree.pathFor(SOUND.id()), nav.current().path());
    }

    @Test void independentGroupsSurviveTopicChangesAndResultRoundTrips() {
        var tree = SettingsTree.forMenu(SettingsCatalog.all());
        var topic = tree.node(List.of("Minecraft", "画面与性能"));
        var display = topic.children().getFirst();
        var distance = tree.node(tree.pathFor("mc.renderDistance"));
        var both = List.of(display.title(), distance.title());
        var nav = new SettingsNavigation();
        nav.openTopic(topic);
        nav.toggleGroup(distance, 31, "setting.mc.gamma");
        assertEquals(both, nav.current().expandedGroups());
        nav.reconcile(tree);
        assertEquals("setting.mc.gamma", nav.current().focus());
        nav.openTopic(tree.node(List.of("Minecraft", "声音与辅助")));
        assertEquals(both, nav.openTopic(topic).expandedGroups());
        assertEquals(31, nav.current().scroll());
        nav.search("视场");
        nav.capture(9, "settings.result.mc.fov");
        nav.openResult(display.path(), "setting.mc.fov", 60);
        nav.toggleGroup(distance, 20, "");
        assertEquals(List.of(display.title()), nav.current().expandedGroups());
        assertTrue(nav.back());
        assertEquals("视场", nav.current().query());
        assertEquals(9, nav.current().scroll());
        assertTrue(nav.back());
        assertEquals(both, nav.current().expandedGroups());
        assertEquals(31, nav.current().scroll());
        nav.toggleGroup(display, 0, "");
        assertEquals(List.of(distance.title()), nav.current().expandedGroups());
        nav.toggleGroup(distance, 0, "");
        assertEquals(topic.path(), nav.current().path());
        assertTrue(nav.current().expandedGroups().isEmpty());
    }

    @Test void liveCatalogRemovalKeepsOtherOpenGroupsAndValidFocus() {
        var tree = SettingsTree.forMenu(SettingsCatalog.all());
        var topic = tree.node(List.of("Minecraft", "画面与性能"));
        var first = topic.children().getFirst();
        var distance = tree.node(tree.pathFor("mc.renderDistance"));
        var nav = new SettingsNavigation();
        nav.openTopic(topic);
        nav.toggleGroup(distance, 22, "settings.reset." + String.join("/", first.path()));
        var reduced = SettingsTree.forMenu(first.settings());
        var result = nav.reconcile(reduced);
        assertEquals(first.path(), result.path());
        assertEquals(List.of(first.title()), result.expandedGroups());
        assertEquals("settings.reset." + String.join("/", first.path()), result.focus());
    }

    private static void assertLocation(SettingsNavigation navigation, List<String> path, String query, float scroll, String focus) {
        assertEquals(new SettingsNavigation.Location(path, query, scroll, focus), navigation.current());
    }

    private static Setting setting(String id, String category, String section, String title) {
        return new Setting(id, category, section, title, "测试选项", Setting.Kind.TOGGLE,
                0, 1, 1, true, List.of(), "test:" + id);
    }
}
