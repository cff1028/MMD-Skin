package com.shiroha.mmdskin.ui.spatial.backend;

import com.shiroha.mmdskin.ui.spatial.lumen.model.MenuBackend;
import com.shiroha.mmdskin.ui.spatial.lumen.model.Setting;
import org.junit.jupiter.api.Test;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class SettingsResetTest {
    @Test void defaultResetSnapshotsOnlyRequestedEditableRowsAndFlushesOnce() {
        var catalog = new ArrayList<>(List.of(setting("one", false), setting("two", false),
                setting("locked", false), setting("action", true), setting("unselected", false)));
        List<String> reset = new ArrayList<>();
        AtomicInteger flushed = new AtomicInteger();
        MenuBackend backend = (MenuBackend)Proxy.newProxyInstance(MenuBackend.class.getClassLoader(),
                new Class<?>[]{MenuBackend.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "settings" -> catalog;
                    case "enabled" -> !args[0].equals("locked");
                    case "set" -> { reset.add((String)args[0]); catalog.clear(); yield null; }
                    case "flush" -> { flushed.incrementAndGet(); yield null; }
                    default -> InvocationHandler.invokeDefault(proxy, method, args);
                });
        assertTrue(backend.canReset("one"));
        assertFalse(backend.canReset("locked"));
        assertFalse(backend.canReset("action"));
        assertFalse(backend.canReset("removed"));
        backend.resetSettings(List.of("one", "one", "two", "locked", "action", "removed"));
        assertEquals(List.of("one", "two"), reset);
        assertEquals(1, flushed.get());
    }

    @Test void realBackendUsesNativeResetCallbacksAndSurvivesCatalogMutation() {
        List<SettingBinding> selected = new ArrayList<>();
        List<String> reset = new ArrayList<>();
        AtomicInteger flushed = new AtomicInteger();
        selected.add(binding("native-default", false, true, () -> { reset.add("native-conversion"); selected.clear(); }));
        selected.add(binding("second", false, true, () -> reset.add("second")));
        selected.add(binding("locked", false, false, () -> fail("Disabled setting reset")));
        selected.add(binding("action", true, true, () -> fail("Action was invoked")));
        selected.add(binding("items.scope", false, true, () -> fail("Held-item scope must keep its editing semantics")));
        selected.add(binding("items.value0", false, true, () -> fail("Held-item values use their own editor actions")));
        GameMenuBackend.resetBindings(selected, flushed::incrementAndGet);
        assertEquals(List.of("native-conversion", "second"), reset);
        assertEquals(1, flushed.get());
    }

    @Test void genericResetEligibilityMatchesMeaningfulBackendCallbacks() {
        assertTrue(GameMenuBackend.canResetBinding(binding("model.modelScale", false, true, () -> {})));
        assertFalse(GameMenuBackend.canResetBinding(binding("items.value0", false, true, () -> {})));
        assertFalse(GameMenuBackend.canResetBinding(binding("items.scope", false, true, () -> {})));
        assertFalse(GameMenuBackend.canResetBinding(binding("native.model", true, true, () -> {})));
        assertFalse(GameMenuBackend.canResetBinding(binding("model.modelScale", false, false, () -> {})));
        assertFalse(GameMenuBackend.canResetBinding(null));
    }

    @Test void aFailingNativeResetStillFlushesEarlierChangesOnce() {
        AtomicInteger flushed = new AtomicInteger();
        assertThrows(IllegalStateException.class, () -> GameMenuBackend.resetBindings(List.of(
                binding("broken", false, true, () -> { throw new IllegalStateException("unavailable"); })),
                flushed::incrementAndGet));
        assertEquals(1, flushed.get());
    }

    private static SettingBinding binding(String id, boolean action, boolean enabled, Runnable reset) {
        return new SettingBinding(setting(id, action), () -> false,
                ignored -> fail("Generic write must not replace the native reset callback"), () -> "", () -> enabled, reset);
    }

    private static Setting setting(String id, boolean action) {
        return new Setting(id, "test", "group", id, "", action ? Setting.Kind.ACTION : Setting.Kind.TOGGLE,
                0, 1, 1, action ? "" : true, List.of(), "test:" + id);
    }
}
