package com.shiroha.mmdskin.renderer.integration.player;

import com.shiroha.mmdskin.compat.vr.VRArmHider;
import com.shiroha.mmdskin.compat.vr.VivecraftReflectionBridge;
import com.shiroha.mmdskin.compat.vr.pointer.VrUiVisibility;
import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.config.HeldItemUiHideMode;
import com.shiroha.mmdskin.renderer.compat.IrisCompat;
import com.shiroha.mmdskin.ui.spatial.SpatialMenuHost;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import java.util.function.Consumer;

/** A single local-player visibility sample shared by world, stereo, mirror and foreground UI draws. */
public final class HeldItemUiVisibility {
    private static final HeldItemFade FADE=new HeldItemFade();
    private static final HandItemPreview.Hand RIGHT = new HandItemPreview.Hand(), LEFT = new HandItemPreview.Hand();
    private static final PreviewItemBounds.Cache RIGHT_BOUNDS = new PreviewItemBounds.Cache(), LEFT_BOUNDS = new PreviewItemBounds.Cache();
    private static boolean gameplayHeadFade;
    private static boolean uiHidesItems;
    private static Object level, player;
    private static long frame, lastVrFrame=Long.MIN_VALUE;
    private static boolean sampled, wasVrFrame;
    private HeldItemUiVisibility(){}

    public static void beginFrame(){
        Minecraft mc=Minecraft.getInstance();
        if(mc.level==null||mc.player==null){reset();return;}
        if(level!=mc.level||player!=mc.player){reset();level=mc.level;player=mc.player;}
        // Every eye starts a fresh draw pass, even when both eyes share one fade sample.
        HeldItemFadeBuffer.discardWorld();
        boolean vr = VRArmHider.isLocalVrRuntimeActive();
        long vrFrame=vr?VivecraftReflectionBridge.getRenderFrameId():Long.MIN_VALUE;
        if(vrFrame!=Long.MIN_VALUE&&wasVrFrame&&vrFrame==lastVrFrame)return;
        wasVrFrame=vrFrame!=Long.MIN_VALUE;lastVrFrame=vrFrame;
        gameplayHeadFade = vr && ConfigManager.isHeldItemHeadFadeEnabled();
        var state=HeldItemUiState.of(HeldItemUiClassifier.classify(mc.screen,SpatialMenuHost.isNativeSession()),
                SpatialMenuHost.isMenuVisible(),VrUiVisibility.isRadialOpen(),VrUiVisibility.isKeyboardOpen());
        var mode = ConfigManager.getHeldItemUiHideMode();
        int duration = ConfigManager.getHeldItemFadeDurationMs();
        long now = System.nanoTime();
        uiHidesItems = state.hides(mode);
        FADE.sample(++frame, now, uiHidesItems, duration);
        HandItemPreview preview = vr ? SpatialMenuHost.handItemPreview() : null;
        int previewDuration = vr && mode != HeldItemUiHideMode.NEVER ? duration : 0;
        RIGHT.sample(preview != null && preview.arm() == HumanoidArm.RIGHT ? preview : null, frame, now, previewDuration);
        LEFT.sample(preview != null && preview.arm() == HumanoidArm.LEFT ? preview : null, frame, now, previewDuration);
        if (!hasPreview() && (FADE.alpha() <= 0 || FADE.alpha() >= 1 && !gameplayHeadFade)) {
            HeldItemFadeBuffer.releaseResources();
            RIGHT_BOUNDS.reset(); LEFT_BOUNDS.reset();
        }
        sampled=true;
    }

    static boolean sampleLocal(AbstractClientPlayer renderedPlayer){
        Minecraft mc=Minecraft.getInstance();
        if(renderedPlayer==null||renderedPlayer!=mc.player||InventoryEntityRenderScope.isRendering(renderedPlayer)
                ||IrisCompat.isRenderingShadows())return false;
        // Alternate VR world passes can bypass the vanilla render entry. A lazy frame check
        // still advances once, while subsequent eyes/hands/mirrors reuse the same sample.
        if(!sampled||level!=mc.level||player!=mc.player
                ||VRArmHider.isLocalVrRuntimeActive()&&VivecraftReflectionBridge.getRenderFrameId()!=lastVrFrame)beginFrame();
        return true;
    }

    static float realAlpha() { return FADE.alpha(); }
    static boolean hasPreview() { return RIGHT.item() != null || LEFT.item() != null; }
    static boolean gameplayHeadFade() { return gameplayHeadFade; }
    static PreviewItemBounds bounds(ItemStack item, ItemDisplayContext context, boolean left, int seed,
                                    Consumer<MultiBufferSource> drawAtOrigin) {
        return (left ? LEFT_BOUNDS : RIGHT_BOUNDS).get(item, context, seed,
                Minecraft.getInstance().getModelManager().getMissingModel(), frame, drawAtOrigin);
    }
    static HandItemPreview.Hand hand(HumanoidArm arm) { return arm == HumanoidArm.RIGHT ? RIGHT : LEFT; }
    static boolean replacesReal(HumanoidArm arm) { return hand(arm).replacesReal(uiHidesItems); }

    public static float alphaFor(AbstractClientPlayer renderedPlayer) {
        return sampleLocal(renderedPlayer) ? realAlpha() : 1;
    }

    public static float alphaFor(AbstractClientPlayer renderedPlayer, HumanoidArm arm) {
        if (!sampleLocal(renderedPlayer)) return 1;
        return replacesReal(arm) ? 0 : realAlpha();
    }

    private static void reset(){
        HeldItemFadeBuffer.discardWorld();
        HeldItemFadeBuffer.releaseResources();
        RIGHT_BOUNDS.reset(); LEFT_BOUNDS.reset(); gameplayHeadFade = false;
        FADE.reset(); RIGHT.reset(); LEFT.reset(); sampled=false;wasVrFrame=false;lastVrFrame=Long.MIN_VALUE;level=player=null;
    }
}
