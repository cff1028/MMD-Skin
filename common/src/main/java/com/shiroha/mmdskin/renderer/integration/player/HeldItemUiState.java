package com.shiroha.mmdskin.renderer.integration.player;

import com.shiroha.mmdskin.config.HeldItemUiHideMode;

/** A keyboard over an inventory still counts as gameplay UI. */
public record HeldItemUiState(boolean uiOpen, boolean menuOpen) {
    public enum ScreenKind { NONE, GAMEPLAY, MENU }

    public static HeldItemUiState of(ScreenKind screen, boolean spatialMenu, boolean radialMenu, boolean keyboard) {
        if(screen==ScreenKind.GAMEPLAY)return new HeldItemUiState(true,false);
        boolean menu=screen==ScreenKind.MENU||spatialMenu||radialMenu;
        return new HeldItemUiState(menu||keyboard,menu);
    }

    public boolean hides(HeldItemUiHideMode mode){
        return switch(mode==null?HeldItemUiHideMode.MENU_UI:mode){
            case NEVER -> false;
            case ALL_UI -> uiOpen;
            case MENU_UI -> menuOpen;
        };
    }
}
