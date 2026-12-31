package com.shiroha.mmdskin.compat.vr;

import com.shiroha.mmdskin.bridge.runtime.NativeModelBridgePorts;
import com.shiroha.mmdskin.bonesync.PoseFrame;
import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.player.runtime.EntityAnimState;
import com.shiroha.mmdskin.renderer.runtime.model.MMDModelManager;
import com.shiroha.mmdskin.renderer.runtime.model.AbstractMMDModel;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemUseAnimation;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Map;
import java.util.WeakHashMap;
import java.util.ArrayList;
import java.lang.ref.WeakReference;

public final class DesktopPoseDriver {
    private static final Logger LOGGER = LogManager.getLogger();
    private static final float DEG_TO_RAD = (float) (Math.PI / 180);
    private static final Map<Player, Binding> bindings = new WeakHashMap<>();
    private static final float[] DISABLED = {0, 0, 0, 0, 0, 0, 1, Float.NaN, 0, 0, 0, 0, 0, 0};
    private static boolean missingNativeEntry;

    private DesktopPoseDriver() {}

    /** Cached model instances must not retain an active driver after a model switch. */
    public static void prepare(MMDModelManager.Model model, Player player) {
        Binding previous = bindings.get(player);
        if (previous != null && previous.handle != model.model.getModelHandle()) releasePlayer(player);
    }

    public static boolean update(MMDModelManager.Model model, Player player, float tickDelta,
                                 float worldUnitsPerModelUnit) {
        Binding binding = sampleInput(model, player, tickDelta, worldUnitsPerModelUnit, true);
        if (binding == null) return false;
        try {
            var port = NativeModelBridgePorts.modelPort();
            port.setVrMovementOptions(binding.handle, ConfigManager.isVRFlightAnimationEnabled(),
                    ConfigManager.isVRSwimmingAnimationEnabled(), ConfigManager.getVRFlightMaxTilt());
            port.setDesktopPose(binding.handle, binding.frame, true, binding.mode, binding.input);
            return true;
        } catch (UnsatisfiedLinkError unavailable) {
            missingNativeEntry(unavailable);
            return false;
        }
    }

    static PoseFrame.Desktop networkSample(MMDModelManager.Model model, Player player, float worldUnitsPerModelUnit) {
        Binding binding = bindings.get(player);
        if (binding == null || binding.handle != model.model.getModelHandle() || player.tickCount - binding.sampleTick > 1) {
            // A hidden first-person body may never enter the renderer. Sample the same input without drawing it.
            binding = sampleInput(model, player, 1, worldUnitsPerModelUnit, false);
        }
        if (binding == null) return null;
        return new PoseFrame.Desktop(model.getModelName(), binding.bodyYaw, binding.mode, binding.input,
                ConfigManager.isVRFlightAnimationEnabled(), ConfigManager.isVRSwimmingAnimationEnabled(),
                ConfigManager.getVRFlightMaxTilt());
    }

    private static Binding sampleInput(MMDModelManager.Model model, Player player, float tickDelta,
                                       float worldUnitsPerModelUnit, boolean rendered) {
        if (missingNativeEntry || player == null || model.model.getModelHandle() == 0
                || !Float.isFinite(worldUnitsPerModelUnit) || worldUnitsPerModelUnit <= 1.0e-6f) return null;
        long handle = model.model.getModelHandle();
        prepare(model, player);
        Binding binding = bindings.get(player);
        if (binding == null || binding.handle != handle) {
            binding = new Binding(handle, model);
            bindings.put(player, binding);
        }
        float partial = Mth.clamp(tickDelta, 0, 1);
        long frame = ((long) player.tickCount << 32) | (Float.floatToIntBits(partial) & 0xffffffffL);
        double x = Mth.lerp(partial, player.xo, player.getX());
        double y = Mth.lerp(partial, player.yo, player.getY());
        double z = Mth.lerp(partial, player.zo, player.getZ());
        float bodyYaw = Mth.rotLerp(partial, player.yBodyRotO, player.yBodyRot);
        int mode = DesktopPosePolicy.movementMode(player.onGround(), player.getAbilities().flying,
                player.isFallFlying(), player.isSwimming(), player.isInWater());
        var motion = binding.state.sample(frame, System.nanoTime(), x, y, z, bodyYaw * DEG_TO_RAD,
                worldUnitsPerModelUnit, mode, player.isCrouching(), Minecraft.getInstance().isPaused());
        if (binding.waterTick != player.tickCount || binding.wasInWater != player.isInWater()) {
            binding.waterTick = player.tickCount;
            binding.wasInWater = player.isInWater();
            binding.surfaceY = player.isInWater() ? sampleWater(player, x, y, z) : Double.NaN;
        }
        float headYaw = Mth.rotLerp(partial, player.yHeadRotO, player.yHeadRot);
        float[] input = binding.input;
        input[0] = motion.x(); input[1] = motion.y(); input[2] = motion.z(); input[3] = motion.turn();
        input[4] = Mth.clamp(Mth.wrapDegrees(bodyYaw - headYaw), -80, 80) * DEG_TO_RAD;
        input[5] = Mth.clamp(Mth.lerp(partial, player.xRotO, player.getXRot()), -90, 90) * DEG_TO_RAD;
        input[6] = 1.0f / worldUnitsPerModelUnit;
        input[7] = Double.isFinite(binding.surfaceY) ? (float) ((binding.surfaceY - y) / worldUnitsPerModelUnit) : Float.NaN;
        input[8] = input[9] = 1;
        if (rendered) {
            EntityAnimState.State hand = model.entityData.stateLayers[1];
            if (hand == EntityAnimState.State.ItemLeft || hand == EntityAnimState.State.SwingLeft) input[8] = 0;
            if (hand == EntityAnimState.State.ItemRight || hand == EntityAnimState.State.SwingRight) input[9] = 0;
        } else {
            // The item animation layer is selected during rendering; it may be stale when the body is hidden.
            InteractionHand action = player.isUsingItem() ? player.getUsedItemHand() : player.swinging ? player.swingingArm : null;
            if (action == InteractionHand.OFF_HAND) input[8] = 0;
            if (action == InteractionHand.MAIN_HAND) input[9] = 0;
        }
        if (player.isUsingItem() && (player.getUseItem().getUseAnimation() == ItemUseAnimation.BOW
                || player.getUseItem().getUseAnimation() == ItemUseAnimation.CROSSBOW)) input[8] = input[9] = 0;
        input[10] = motion.dt(); input[11] = player.onGround() ? 1 : 0;
        input[12] = player.isCrouching() ? 1 : 0; input[13] = 0;
        binding.frame = frame;
        binding.mode = mode;
        binding.bodyYaw = bodyYaw;
        binding.sampleTick = player.tickCount;
        return binding;
    }

    public static void stop(long handle, Player player) {
        Binding binding = bindings.get(player);
        if (binding != null && binding.handle == handle) bindings.remove(player);
        if (!missingNativeEntry && handle != 0) {
            try {
                NativeModelBridgePorts.modelPort().setDesktopPose(handle, 0, false, VrMovementMode.DISABLED, DISABLED);
            } catch (UnsatisfiedLinkError unavailable) {
                missingNativeEntry(unavailable);
            }
        }
    }

    public static void releasePlayer(Player player) {
        Binding binding = bindings.remove(player);
        if (binding == null) return;
        var model = binding.model.get();
        // A disposed native model has already cleared its handle. Never pass its
        // former handle back into JNI just to clean up a Java cache entry.
        if (model != null && model.model.getModelHandle() == binding.handle
                && model.model instanceof AbstractMMDModel runtime && runtime.isDesktopPoseActive()) {
            stop(binding.handle, player);
            runtime.setDesktopPoseActive(false);
            model.entityData.invalidateStateLayers();
        }
    }

    public static void reset() {
        for (Player player : new ArrayList<>(bindings.keySet())) releasePlayer(player);
        bindings.clear();
    }

    private static void missingNativeEntry(UnsatisfiedLinkError unavailable) {
        if (!missingNativeEntry) {
            missingNativeEntry = true;
            LOGGER.warn("Desktop procedural pose needs the matching native model library; keeping ordinary animation", unavailable);
        }
    }

    private static double sampleWater(Player player, double x, double y, double z) {
        var level = player.level();
        var pos = new BlockPos.MutableBlockPos();
        return DesktopWaterSurface.sample((cx, cy, cz) -> {
            pos.set(cx, cy, cz);
            if (!level.hasChunkAt(pos)) return Double.NaN;
            var fluid = level.getFluidState(pos);
            return fluid.is(FluidTags.WATER) ? fluid.getHeight(level, pos) : Double.NaN;
        }, x, y, z, player.getBbWidth(), player.getBbHeight(), level.getMinY(), level.getMaxY());
    }

    private static final class Binding {
        final long handle;
        final WeakReference<MMDModelManager.Model> model;
        final DesktopPoseState state = new DesktopPoseState();
        final float[] input = new float[14];
        int sampleTick, mode;
        float bodyYaw;
        long frame;
        int waterTick = Integer.MIN_VALUE;
        boolean wasInWater;
        double surfaceY = Double.NaN;
        Binding(long handle, MMDModelManager.Model model) {
            this.handle = handle;
            this.model = new WeakReference<>(model);
        }
    }
}
