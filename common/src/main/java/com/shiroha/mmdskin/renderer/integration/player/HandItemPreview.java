package com.shiroha.mmdskin.renderer.integration.player;

import com.shiroha.mmdskin.config.HeldItemTransform;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemStack;
import org.joml.Vector3f;

public record HandItemPreview(HumanoidArm arm, ItemStack stack, HeldItemTransform transform) {
    /** Headset center in the same drawing coordinates as the item's final pose, before projection. */
    public record Head(Vector3f position, float worldScale) {}

    static final class Hand {
        private final HeldItemFade fade = new HeldItemFade();
        private HandItemPreview item;
        private boolean selected;

        void sample(HandItemPreview next, long frame, long now, int durationMs) {
            selected = next != null;
            if (item == null) {
                if (!selected) return;
                fade.reset();
                fade.sample(frame - 1, now, true, durationMs);
            }
            if (selected) item = next;
            fade.sample(frame, now, !selected, durationMs);
            if (!selected && fade.alpha() == 0) item = null;
        }

        HandItemPreview item() { return item; }
        float alpha() { return item == null ? 0 : fade.alpha(); }
        boolean replacesReal(boolean uiHidesItems) { return selected || (item != null && uiHidesItems); }

        void reset() {
            item = null;
            selected = false;
            fade.reset();
        }
    }
}
