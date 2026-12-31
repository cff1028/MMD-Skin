package com.shiroha.mmdskin.ui;

import com.shiroha.mmdskin.ui.selector.ModelSelectorServices;
import com.shiroha.mmdskin.ui.selector.application.ModelSelectionApplicationService;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

public final class QuickModelSwitcher {
    private static final ModelSelectionApplicationService SERVICE = ModelSelectorServices.modelSelection();

    private QuickModelSwitcher() {}

    public static void switchToSlot(int slot) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;

        ModelSelectionApplicationService.QuickSwitchResult result = SERVICE.switchToSlot(slot);
        switch (result.status()) {
            case UNBOUND -> mc.gui.getChat().addMessage(
                    Component.translatable("message.mmdskin.quick_model.unbound", slot + 1));
            case RESET_TO_DEFAULT -> mc.gui.getChat().addMessage(
                    Component.translatable("message.mmdskin.quick_model.reset"));
            case SWITCHED -> mc.gui.getChat().addMessage(
                    Component.translatable("message.mmdskin.quick_model.switched", result.targetModelName()));
        }
    }
}
