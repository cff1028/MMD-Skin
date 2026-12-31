package com.shiroha.mmdskin.compat.vr.mirror;

import com.mojang.blaze3d.platform.GlStateManager;
import com.shiroha.mmdskin.compat.vr.VrRenderState;
import com.shiroha.mmdskin.renderer.compat.IrisCompat;
import com.shiroha.mmdskin.renderer.pipeline.shader.SkinningComputeState;
import it.unimi.dsi.fastutil.objects.Object2ObjectMaps;
import net.minecraft.client.Minecraft;
import org.apache.logging.log4j.LogManager;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;

/** Routes a reflected world to its own Iris programs, render targets and temporal history. */
public final class IrisMirrorSceneCompat {
    private static Scope active;
    private static Bindings bindings;
    private static boolean creating;

    private IrisMirrorSceneCompat() {}

    /** Used only by the optional PipelineManager mixin; never replaces its cached dimension pipelines. */
    public static Object pipelineOverride() { return active == null ? null : active.pipeline; }
    public static boolean isIsolated() { return active != null; }
    public static boolean isShaded() { return active != null && active.shaded; }
    static boolean usesEyeClip() { return isShaded() && active.eyeClip; }
    public static boolean usesMirrorUniforms() { return creating || isShaded(); }
    public static boolean isCreatingMirrorPipeline() { return creating; }
    public static boolean canCropFinalPass() { return isShaded() && active.cropFinal; }

    public interface Source {
        Object mmdskin$mirrorPrograms();
    }

    static final class ShaderView {
        private Object programs, pipeline;
        private final IrisMirrorClip clip = new IrisMirrorClip();
        private boolean failed;
        private boolean cropFinal;
        private int frame;
        private long lastCapture;

        private boolean supports(NativeBindings api, Object main, Object source) throws IllegalAccessException {
            if (programs != source) {
                close();
                programs = source;
                cropFinal = source != null && IrisMirrorFinalPass.colorOnly(source);
            }
            // Let the dimension initialize its chunk format once on the main view.
            return !failed && source != null && api.blockIds.getBoolean(main);
        }

        private Object acquire(NativeBindings nativeApi, Object manager) throws ReflectiveOperationException {
            if (pipeline == null) {
                // Construct against the mirror target. The main view owns the chunk format and block ID maps.
                // Vivecraft also publishes the first shadow target on PipelineManager during construction.
                try (var settings = MirrorStateSnapshot.instance(nativeApi.settings);
                     var shadows = MirrorStateSnapshot.fieldsOfType(manager, nativeApi.shadowTargetType);
                     var flags = nativeApi.viveShaders == null ? null : MirrorStateSnapshot.staticBooleans(nativeApi.viveShaders)) {
                    creating = true;
                    try {
                        clip.beginLink(nativeApi.geometryHooks);
                        pipeline = nativeApi.constructor.newInstance(programs);
                        clip.finishLink();
                        nativeApi.blockIds.setBoolean(pipeline, true);
                    } finally { IrisMirrorClip.endLink(); creating = false; }
                }
            }
            nativeApi.bindStorage(pipeline);
            return pipeline;
        }

        private void beginFrame(NativeBindings api, Scope scope) throws IllegalAccessException {
            scope.eyeFrame = api.count.getInt(api.counter);
            scope.eyeDelta = api.delta.getFloat(api.timer);
            scope.clock = api;
            long now = System.nanoTime();
            if (lastCapture == 0) frame = scope.eyeFrame;
            else {
                frame = (frame + 1) % 720720;
                api.delta.setFloat(api.timer, Math.min(.25f, (now - lastCapture) * 1e-9f));
            }
            api.count.setInt(api.counter, frame);
            lastCapture = now;
        }

        boolean disable(Throwable failure) {
            if (failed || pipeline == null) return false;
            reject(failure);
            return true;
        }

        private void reject(Throwable failure) {
            failed = true;
            destroyPipeline();
            LogManager.getLogger().warn("Using standard world lighting for this mirror shader configuration", failure);
        }

        private void destroyPipeline() {
            Object old = pipeline;
            pipeline = null;
            clip.forget();
            if (old == null) return;
            try (var state = new VrRenderState()) {
                var retained = IrisMirrorGpuResources.capture(old);
                try { bindings.nativeApi.destroy.invoke(old); }
                finally { retained.releaseRemaining(); }
            } catch (ReflectiveOperationException | RuntimeException failure) {
                LogManager.getLogger().warn("Could not release an Iris mirror pipeline", failure);
            }
        }

        void close() {
            destroyPipeline();
            forget();
        }

        void forget() { programs = pipeline = null; clip.forget(); failed = false; lastCapture = 0; }
    }

    static Scope begin(ShaderView view, VrMirrorEyeFrame frame) {
        if (!IrisCompat.isIrisShaderActive()) return null;
        if (active != null) throw new IllegalStateException("Nested Iris mirror scene");
        try {
            if (bindings == null) bindings = new Bindings();
            Bindings api = bindings;
            Object manager = api.getManager.invoke(null);
            Object main = api.getPipeline.invoke(manager);
            List<MirrorStateSnapshot> snapshots = new ArrayList<>();
            snapshots.add(MirrorStateSnapshot.instance(api.capturedState));
            snapshots.add(MirrorStateSnapshot.staticBooleans(api.immediateState));
            // Iris also keeps a renderLevel-local pipeline in a field on LevelRenderer.
            snapshots.add(MirrorStateSnapshot.fieldsOfType(Minecraft.getInstance().levelRenderer, api.pipelineType));
            Scope scope = new Scope(api.pipeline, snapshots);
            active = scope;
            try {
                // Fail before entering renderLevel if either optional routing hook is unavailable.
                // With a supported hook preparePipeline is intercepted before any cache/reload work.
                if (api.getPipeline.invoke(manager) != scope.pipeline
                        || ((Optional<?>) api.getOptionalPipeline.invoke(manager)).orElse(null) != scope.pipeline
                        || api.prepare.invoke(manager, api.getDimension.invoke(null)) != scope.pipeline)
                    throw new UnsupportedOperationException("Iris mirror pipeline routing hooks unavailable");
                if (view != null && main instanceof Source source && api.nativeApi != null) {
                    try {
                        var nativeApi = api.nativeApi;
                        if (!view.supports(nativeApi, main, source.mmdskin$mirrorPrograms())) return scope;
                        snapshots.add(MirrorStateSnapshot.statics(nativeApi.shadowRenderer));
                        int slots = nativeApi.storageSlots(main);
                        // The constructor also clears the first 16 slots when the pack declares no SSBOs.
                        scope.storage = SkinningComputeState.preserveStorage(view.pipeline == null ? Math.max(16, slots) : slots);
                        Object shader = view.acquire(nativeApi, manager);
                        scope.eyeClip = view.clip.compatible() && !nativeApi.rendersDistantTerrain();
                        view.clip.apply(scope.eyeClip ? frame.windowPlane() : null);
                        view.beginFrame(nativeApi, scope);
                        scope.pipeline = shader;
                        scope.shaded = true;
                        scope.cropFinal = view.cropFinal;
                    } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                        IrisMirrorClip.endFrame();
                        view.reject(failure);
                    }
                }
                return scope;
            } catch (ReflectiveOperationException | RuntimeException failure) {
                try { scope.close(); }
                catch (RuntimeException restoreFailure) { failure.addSuppressed(restoreFailure); }
                throw failure;
            }
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Unable to isolate Iris mirror scene", failure);
        }
    }

    public static final class Scope implements AutoCloseable {
        private Object pipeline;
        private SkinningComputeState storage;
        private NativeBindings clock;
        private int eyeFrame;
        private float eyeDelta;
        private boolean shaded;
        private boolean eyeClip;
        private boolean cropFinal;
        private final List<MirrorStateSnapshot> snapshots;
        private boolean closed;
        private Scope(Object pipeline, List<MirrorStateSnapshot> snapshots) {
            this.pipeline = pipeline; this.snapshots = snapshots;
        }
        @Override public void close() {
            if (closed) return;
            closed = true;
            RuntimeException failure = null;
            try {
                for (int i = snapshots.size() - 1; i >= 0; i--) {
                    try { snapshots.get(i).close(); }
                    catch (RuntimeException problem) {
                        if (failure == null) failure = problem; else failure.addSuppressed(problem);
                    }
                }
            } finally {
                if (active == this) active = null;
                try {
                    if (clock != null) {
                        clock.count.setInt(clock.counter, eyeFrame);
                        clock.delta.setFloat(clock.timer, eyeDelta);
                    }
                } catch (IllegalAccessException problem) {
                    throw new IllegalStateException("Unable to restore the Iris frame clock", problem);
                } finally {
                    IrisMirrorClip.endFrame();
                    if (storage != null) storage.close();
                }
            }
            if (failure != null) throw failure;
        }
    }

    /** Creating a vanilla pipeline would change shared chunk formats and trigger a rebuild. */
    static Object createPipeline(Class<?> type, Runnable bindTarget, Object notifier) {
        return Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            return switch (method.getName()) {
                case "toString" -> "MMD isolated mirror scene";
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == args[0];
                case "beginLevelRendering" -> { bindTarget.run(); yield null; }
                // No frame counter, history flip, shadow map, compute, deferred or final passes.
                case "renderShadows", "addDebugText", "setPhase", "setOverridePhase", "onSetShaderTexture",
                     "beginHand", "beginTranslucents", "finalizeLevelRendering", "finalizeGameRendering",
                     "destroy", "setIsMainBound", "onBeginClear" -> null;
                case "getForcedShadowRenderDistanceChunksForDisplay" -> OptionalInt.empty();
                case "getTextureMap" -> Object2ObjectMaps.emptyMap();
                case "getPhase" -> enumValue(method, "NONE");
                case "getCloudSetting" -> enumValue(method, "DEFAULT");
                case "getParticleRenderingSettings" -> enumValue(method, "MIXED");
                case "getCurrentNormalTexture", "getCurrentSpecularTexture" -> 0;
                case "getSunPathRotation" -> 0f;
                case "getSodiumPrograms", "getDHCompat" -> null;
                case "getFrameUpdateNotifier" -> notifier;
                case "shouldRenderUnderwaterOverlay", "shouldRenderVignette", "shouldRenderSun",
                     "shouldRenderWeather", "shouldRenderWeatherParticles", "shouldRenderMoon",
                     "shouldRenderStars", "shouldRenderSkyDisc" -> true;
                case "shouldDisableVanillaEntityShadows", "shouldDisableDirectionalShading",
                     "shouldDisableFrustumCulling", "shouldDisableOcclusionCulling",
                     "shouldWriteRainAndSnowToDepthBuffer", "allowConcurrentCompute", "hasFeature" -> false;
                default -> throw new UnsupportedOperationException("Unsupported Iris mirror pipeline method: " + method);
            };
        });
    }

    private static Object enumValue(Method method, String name) throws ReflectiveOperationException {
        return method.getReturnType().getField(name).get(null);
    }

    private static final class Bindings {
        final NativeBindings nativeApi;
        final Class<?> pipelineType, immediateState;
        final Method getManager, getDimension, getPipeline, getOptionalPipeline, prepare;
        final Object capturedState, pipeline;
        Bindings() throws ReflectiveOperationException {
            Class<?> iris = Class.forName("net.irisshaders.iris.Iris");
            ClassLoader loader = iris.getClassLoader();
            pipelineType = Class.forName("net.irisshaders.iris.pipeline.WorldRenderingPipeline", false, loader);
            getManager = iris.getMethod("getPipelineManager");
            getDimension = iris.getMethod("getCurrentDimension");
            getPipeline = getManager.getReturnType().getMethod("getPipelineNullable");
            getOptionalPipeline = getManager.getReturnType().getMethod("getPipeline");
            prepare = getManager.getReturnType().getMethod("preparePipeline", getDimension.getReturnType());
            Class<?> captured = Class.forName("net.irisshaders.iris.uniforms.CapturedRenderingState", false, loader);
            capturedState = captured.getField("INSTANCE").get(null);
            immediateState = Class.forName("net.irisshaders.iris.vertices.ImmediateState", false, loader);
            Object notifier = pipelineType.getMethod("getFrameUpdateNotifier").getReturnType().getConstructor().newInstance();
            pipeline = createPipeline(pipelineType, () -> {
                Minecraft.getInstance().getMainRenderTarget().bindWrite(true);
                GlStateManager._glUseProgram(0);
            }, notifier);
            NativeBindings nativeBindings;
            try { nativeBindings = new NativeBindings(loader); }
            catch (ReflectiveOperationException | LinkageError unsupported) {
                LogManager.getLogger().warn("Iris mirror shader views unavailable on this renderer", unsupported);
                nativeBindings = null;
            }
            nativeApi = nativeBindings;
        }
    }

    private static final class NativeBindings {
        final boolean geometryHooks;
        final Constructor<?> constructor;
        final Field blockIds, storage, buffers;
        final Class<?> shadowRenderer, shadowTargetType, viveShaders;
        final Method destroy, bindStorage, distantTerrain;
        final Object settings, counter, timer;
        final Field count, delta;

        NativeBindings(ClassLoader loader) throws ReflectiveOperationException {
            geometryHooks = hook(loader, "ShaderCreator", IrisMirrorClip.GeometryHook.class)
                    && hook(loader, "SodiumPrograms", IrisMirrorClip.TerrainHook.class);
            Method dh = null;
            try {
                Class.forName("com.seibel.distanthorizons.api.DhApi", false, loader);
                dh = Class.forName("net.irisshaders.iris.compat.dh.DHCompat", false, loader).getMethod("hasRenderingEnabled");
            } catch (ClassNotFoundException absent) {  }
            distantTerrain = dh;
            Class<?> type = Class.forName("net.irisshaders.iris.pipeline.IrisRenderingPipeline", false, loader);
            Class<?> programs = Class.forName("net.irisshaders.iris.shaderpack.programs.ProgramSet", false, loader);
            constructor = type.getConstructor(programs);
            destroy = type.getMethod("destroy");
            blockIds = type.getDeclaredField("initializedBlockIds");
            blockIds.setAccessible(true);
            storage = type.getDeclaredField("shaderStorageBufferHolder");
            storage.setAccessible(true);
            bindStorage = storage.getType().getMethod("setupBuffers");
            buffers = storage.getType().getDeclaredField("buffers");
            buffers.setAccessible(true);
            shadowRenderer = Class.forName("net.irisshaders.iris.shadows.ShadowRenderer", false, loader);
            shadowTargetType = type.getDeclaredField("shadowRenderTargets").getType();
            Class<?> helper;
            try { helper = Class.forName("org.vivecraft.mod_compat_vr.shaders.ShadersHelper", false, loader); }
            catch (ClassNotFoundException absent) { helper = null; }
            viveShaders = helper;
            Class<?> time = Class.forName("net.irisshaders.iris.uniforms.SystemTimeUniforms", false, loader);
            counter = time.getField("COUNTER").get(null);
            timer = time.getField("TIMER").get(null);
            count = counter.getClass().getDeclaredField("count");
            delta = timer.getClass().getDeclaredField("lastFrameTime");
            count.setAccessible(true);
            delta.setAccessible(true);
            settings = Class.forName("net.irisshaders.iris.shaderpack.materialmap.WorldRenderingSettings", false, loader)
                    .getField("INSTANCE").get(null);
        }

        void bindStorage(Object pipeline) throws ReflectiveOperationException {
            Object holder = storage.get(pipeline);
            if (holder != null) bindStorage.invoke(holder);
        }

        private static boolean hook(ClassLoader loader, String name, Class<?> marker) {
            try { return marker.isAssignableFrom(Class.forName("net.irisshaders.iris.pipeline.programs." + name, false, loader)); }
            catch (ClassNotFoundException | LinkageError missing) { return false; }
        }

        boolean rendersDistantTerrain() {
            if (distantTerrain == null) return false;
            try { return (boolean)distantTerrain.invoke(null); }
            catch (ReflectiveOperationException | RuntimeException failure) { return true; }
        }

        int storageSlots(Object pipeline) throws IllegalAccessException {
            Object holder = storage.get(pipeline);
            return holder == null ? 0 : java.lang.reflect.Array.getLength(buffers.get(holder));
        }
    }
}
