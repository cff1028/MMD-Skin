package com.shiroha.mmdskin.renderer.integration.player;

import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.achievement.StatsScreen;
import net.minecraft.client.gui.screens.advancements.AdvancementsScreen;
import net.minecraft.client.gui.screens.inventory.*;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import static com.shiroha.mmdskin.renderer.integration.player.HeldItemUiState.ScreenKind.*;

/** Use screen ownership to determine visibility because multiplayer menus leave the game running. */
public final class HeldItemUiClassifier {
    private HeldItemUiClassifier(){}

    public static HeldItemUiState.ScreenKind classify(Screen screen, boolean nativeMenuSession){
        if(screen==null)return NONE;
        return classifyType(screen.getClass(),screen.isPauseScreen(),nativeMenuSession);
    }

    static HeldItemUiState.ScreenKind classifyType(Class<?> type, boolean pauses, boolean nativeMenuSession){
        if(type==null)return NONE;
        // Books/command-block editors can inherit isPauseScreen()==true. They remain in-world UI.
        if(MenuAccess.class.isAssignableFrom(type)||AbstractContainerScreen.class.isAssignableFrom(type)
                ||ChatScreen.class.isAssignableFrom(type)||DeathScreen.class.isAssignableFrom(type)||BookViewScreen.class.isAssignableFrom(type)
                ||BookEditScreen.class.isAssignableFrom(type)||AbstractSignEditScreen.class.isAssignableFrom(type)
                ||AbstractCommandBlockEditScreen.class.isAssignableFrom(type)||JigsawBlockEditScreen.class.isAssignableFrom(type)
                ||StructureBlockEditScreen.class.isAssignableFrom(type))return GAMEPLAY;
        if(PauseScreen.class.isAssignableFrom(type)||OptionsScreen.class.isAssignableFrom(type)
                ||OptionsSubScreen.class.isAssignableFrom(type)||StatsScreen.class.isAssignableFrom(type)
                ||AdvancementsScreen.class.isAssignableFrom(type)||nativeMenuSession||pauses)return MENU;
        for(Class<?> ancestor=type;ancestor!=null;ancestor=ancestor.getSuperclass()){
            String name=ancestor.getName();
            if(name.startsWith("com.shiroha.mmdskin.ui.")
                    ||name.startsWith("org.vivecraft.client.gui.settings.")
                    ||name.equals("org.vivecraft.client.gui.framework.screens.GuiVROptionsBase"))return MENU;
        }
        return GAMEPLAY;
    }
}
