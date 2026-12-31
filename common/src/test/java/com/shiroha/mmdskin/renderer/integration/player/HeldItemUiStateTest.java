package com.shiroha.mmdskin.renderer.integration.player;

import com.shiroha.mmdskin.config.HeldItemUiHideMode;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.*;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.shiroha.mmdskin.renderer.integration.player.HeldItemUiState.ScreenKind.*;

class HeldItemUiStateTest {
    @Test void policyMatrixSeparatesMenusFromGameplayAndStandaloneKeyboard(){
        var none=HeldItemUiState.of(NONE,false,false,false);
        var inventory=HeldItemUiState.of(GAMEPLAY,false,false,false);
        var pause=HeldItemUiState.of(MENU,false,false,false);
        var spatial=HeldItemUiState.of(NONE,true,false,false);
        var radial=HeldItemUiState.of(NONE,false,true,false);
        var keyboard=HeldItemUiState.of(NONE,false,false,true);
        for(var state:new HeldItemUiState[]{none,inventory,pause,spatial,radial,keyboard})assertFalse(state.hides(HeldItemUiHideMode.NEVER));
        assertFalse(none.hides(HeldItemUiHideMode.ALL_UI));
        for(var state:new HeldItemUiState[]{inventory,pause,spatial,radial,keyboard})assertTrue(state.hides(HeldItemUiHideMode.ALL_UI));
        for(var state:new HeldItemUiState[]{pause,spatial,radial})assertTrue(state.hides(HeldItemUiHideMode.MENU_UI));
        for(var state:new HeldItemUiState[]{none,inventory,keyboard})assertFalse(state.hides(HeldItemUiHideMode.MENU_UI));
        assertTrue(pause.hides(null));assertFalse(inventory.hides(null));
    }

    @Test void keyboardRadialAndStaleMenuSessionDoNotTurnContainersIntoMenus(){
        for(boolean spatial:new boolean[]{false,true})for(boolean radial:new boolean[]{false,true})for(boolean keyboard:new boolean[]{false,true}){
            var state=HeldItemUiState.of(GAMEPLAY,spatial,radial,keyboard);
            assertTrue(state.uiOpen());assertFalse(state.menuOpen());
        }
    }

    @Test void actualMinecraftGameplayTypesOverrideInheritedPauseAndNativeSessionFlags(){
        for(Class<?> type:new Class<?>[]{AbstractContainerScreen.class,InventoryScreen.class,CreativeModeInventoryScreen.class,
                ContainerScreen.class,ChatScreen.class,net.minecraft.client.gui.screens.DeathScreen.class,BookViewScreen.class,BookEditScreen.class,LecternScreen.class,
                AbstractSignEditScreen.class,AbstractCommandBlockEditScreen.class,JigsawBlockEditScreen.class,StructureBlockEditScreen.class}){
            for(boolean pauses:new boolean[]{false,true})assertEquals(GAMEPLAY,HeldItemUiClassifier.classifyType(type,pauses,true),type.getName());
        }
    }

    @Test void pauseAndSettingsAreMenusEvenWhenMultiplayerDoesNotPauseTheGame(){
        for(Class<?> type:new Class<?>[]{PauseScreen.class,OptionsScreen.class,OptionsSubScreen.class,
                com.shiroha.mmdskin.ui.selector.HeldItemSettingsScreen.class})
            assertEquals(MENU,HeldItemUiClassifier.classifyType(type,false,false),type.getName());
        assertEquals(NONE,HeldItemUiClassifier.classifyType(null,true,true));
        assertEquals(GAMEPLAY,HeldItemUiClassifier.classifyType(Screen.class,false,false));
        assertEquals(MENU,HeldItemUiClassifier.classifyType(Screen.class,true,false));
        assertEquals(MENU,HeldItemUiClassifier.classifyType(Screen.class,false,true));
    }
}
