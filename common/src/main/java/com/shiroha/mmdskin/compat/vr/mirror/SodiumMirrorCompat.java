package com.shiroha.mmdskin.compat.vr.mirror;

import com.shiroha.mmdskin.compat.iris.IrisCompat;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.joml.FrustumIntersection;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Queue;

/** Optional Sodium 0.6 view lists. Geometry/storage remain owned by the normal world renderer. */
public final class SodiumMirrorCompat {
    private static final Logger LOGGER = LogManager.getLogger();
    private static Bindings bindings;
    private static boolean resolved;
    private static RuntimeException unsupported;
    private static boolean reported;
    private static Scope active;
    private static WeakReference<Object> pendingOwner = new WeakReference<>(null);
    private static SodiumMirrorBuildQueue<Object> pending = new SodiumMirrorBuildQueue<>();

    private SodiumMirrorCompat() {}

    public static Scope begin() {
        Bindings api = resolve();
        if (api == null) return new Scope();
        if (active != null) throw new IllegalStateException("Nested Sodium mirror view");
        try {
            Object renderer = api.instance.invoke(null);
            if (renderer == null) throw new IllegalStateException("Sodium world renderer is unavailable");
            Object manager = api.manager.get(renderer);
            if (manager == null) throw new IllegalStateException("Sodium section manager is unavailable");
            Scope scope = new Scope(api, renderer, manager);
            api.entityCulling.setBoolean(renderer, false);
            active = scope;
            if (pendingOwner.get() != manager) {
                pendingOwner = new WeakReference<>(manager);
                pending = new SodiumMirrorBuildQueue<>();
            }
            return scope;
        } catch (ReflectiveOperationException | RuntimeException failure) {
            throw failure("Unable to scope Sodium mirror rendering", failure);
        }
    }

    /** Returns false when Sodium is absent, allowing the vanilla mirror collector to run. */
    public static boolean prepare(Camera camera, Frustum frustum) {
        Scope scope = active;
        if (scope == null) return false;
        Bindings api = scope.api;
        try {
            Vec3 eye = camera.getPosition();
            SectionPos cameraSection = SectionPos.of(camera.getBlockPosition());
            double distance = api.renderDistance.getInt(scope.manager) * 16.0;
            var visible = new VisibleSections(api, eye, frustum, distance, cameraSection);
            if (api.spatial != null) {
                Object manager = api.spatial.manager.get(scope.manager);
                for (Object region : (Collection<?>) api.spatial.loaded.invoke(manager)) {
                    int x = (int) api.regionX.invoke(region) * 128;
                    int y = (int) api.regionY.invoke(region) * 64;
                    int z = (int) api.regionZ.invoke(region) * 128;
                    if (!visible.intersects(x, y, z, 128, 64, 128)) continue;
                    boolean inside = regionInside(eye, frustum, distance, x, y, z)
                            && (visible.plane == null || visible.plane.frontOfPlane(new AABB(
                                    x - 1.125, y - 1.125, z - 1.125, x + 129.125, y + 65.125, z + 129.125), true));
                    Object[] sections = (Object[]) api.spatial.members.get(region);
                    for (int slot = 0; slot < sections.length; slot++) {
                        Object section = sections[slot];
                        if (section != null) visible.add(section, region, inside,
                                x + api.spatial.offsetX[slot], y + api.spatial.offsetY[slot], z + api.spatial.offsetZ[slot]);
                    }
                }
            } else {
                for (Object section : ((Map<?, ?>) api.sections.get(scope.manager)).values()) {
                    visible.add(section, null, false, (int) api.originX.invoke(section),
                            (int) api.originY.invoke(section), (int) api.originZ.invoke(section));
                }
            }
            visible.missing.sort(Comparator.comparingDouble(MissingSection::distance));
            for (MissingSection section : visible.missing) pending.offer(section.section);
            ArrayList<RegionList> sortedRegions = new ArrayList<>(visible.regions.values());
            sortedRegions.sort(Comparator.comparingInt(RegionList::distance));
            ObjectArrayList<Object> sorted = new ObjectArrayList<>(sortedRegions.size());
            int[] scratch = new int[api.regionSize];
            for (RegionList region : sortedRegions) {
                api.sort.invoke(region.list, cameraSection, scratch);
                sorted.add(region.list);
            }
            Object lists = api.sortedConstructor.newInstance(sorted);
            api.lists.set(scope.manager, lists);
            // This only marks sprites active; it does not advance animation, rebuild, or upload chunks.
            api.tickSprites.invoke(scope.manager);
            return true;
        } catch (ReflectiveOperationException | RuntimeException failure) {
            throw failure("Unable to prepare Sodium mirror visibility", failure);
        }
    }

    private record VisibleSections(Bindings api, Vec3 eye, Frustum frustum, double distance, SectionPos cameraSection,
                                   VrMirrorGeometry plane,
                                   IdentityHashMap<Object, RegionList> regions, ArrayList<MissingSection> missing) {
        VisibleSections(Bindings api, Vec3 eye, Frustum frustum, double distance, SectionPos cameraSection) {
            this(api, eye, frustum, distance, cameraSection, VrMirrorScenePass.terrainPlane(), new IdentityHashMap<>(), new ArrayList<>());
        }

        boolean intersects(int x, int y, int z, int width, int height, int length) {
            // Include the same vertex overhang in both levels of the hierarchy.
            if (!withinDistance(eye, x, y, z, width, height, length, distance)) return false;
            var bounds = new AABB(x - 1.125, y - 1.125, z - 1.125,
                    x + width + 1.125, y + height + 1.125, z + length + 1.125);
            return (plane == null || plane.frontOfPlane(bounds, false)) && frustum.isVisible(bounds);
        }

        void add(Object section, Object region, boolean inside, int x, int y, int z) throws ReflectiveOperationException {
            if ((!inside && !intersects(x, y, z, 16, 16, 16)) || (boolean) api.disposed.invoke(section)) return;
            Object update = api.pendingUpdate.invoke(section);
            if (update != null && SodiumMirrorBuildQueue.isGeometryUpdate(((Enum<?>) update).name())
                    && api.token.invoke(section) == null) {
                missing.add(new MissingSection(section, eye.distanceToSqr(x + 8, y + 8, z + 8)));
            }
            if ((int) api.flags.invoke(section) == 0) return;
            if (region == null) region = api.region.invoke(section);
            RegionList list = regions.get(region);
            if (list == null) {
                int rx = (int) api.regionX.invoke(region), ry = (int) api.regionY.invoke(region), rz = (int) api.regionZ.invoke(region);
                int order = Math.abs(rx - (cameraSection.x() >> 3)) + Math.abs(ry - (cameraSection.y() >> 2))
                        + Math.abs(rz - (cameraSection.z() >> 3));
                // The live region's render list belongs to the main eye.
                list = new RegionList(api.listConstructor.newInstance(region), order);
                regions.put(region, list);
            }
            api.add.invoke(list.list, section);
        }
    }

    /** Called at normal Sodium updateChunks HEAD, after its own view/task lists have been prepared. */
    public static void queueMissing(Object manager) {
        if (active != null || manager == null || bindings == null) return;
        var level = Minecraft.getInstance().level;
        if (level == null || !VrMirrorController.isEnabled() || VrMirrorRenderer.effectiveMode() != VrMirrorController.Mode.HIGH
                || pendingOwner.get() != manager || unsupported != null) {
            clearPending();
            return;
        }
        if (IrisCompat.isRenderingShadows()) return;
        Bindings api = bindings;
        try {
            Map<?, ?> tasks = (Map<?, ?>) api.tasks.get(manager);
            pending.drain(level.getGameTime(), System::nanoTime, section -> {
                try {
                    if ((boolean) api.disposed.invoke(section) || api.token.invoke(section) != null) return false;
                    Object type = api.pendingUpdate.invoke(section);
                    // Preserve Sodium's existing build priority; never trigger a new sort or promote work.
                    if (type == null || !SodiumMirrorBuildQueue.isGeometryUpdate(((Enum<?>) type).name())) return false;
                    Queue<?> queue = (Queue<?>) tasks.get(type);
                    if (queue == null || queue.size() >= (int) api.maximumQueue.invoke(type)) return false;
                    // Sodium accepts a null pending type when consuming a queue: duplicate entries
                    // could therefore submit the same section twice after the first clears its type.
                    for (Object existing : tasks.values()) if (((Queue<?>) existing).contains(section)) return false;
                    return true;
                } catch (ReflectiveOperationException failure) {
                    throw new IllegalStateException(failure);
                }
            }, section -> {
                try {
                    Object type = api.pendingUpdate.invoke(section);
                    @SuppressWarnings("unchecked") Queue<Object> queue = (Queue<Object>) tasks.get(type);
                    queue.add(section);
                } catch (ReflectiveOperationException failure) {
                    throw new IllegalStateException(failure);
                }
            });
        } catch (ReflectiveOperationException | RuntimeException failure) {
            // Never throw out of the main eye's update. Future HIGH passes fail into its LOW fallback.
            unsupported = failure("Unable to queue missing Sodium mirror geometry", failure);
        }
    }

    /** Mirror release/world teardown drops auxiliary requests without touching Sodium's own queues. */
    public static void clearPending() {
        if (pendingOwner.get() == null && pending.pendingCount() == 0) return;
        pendingOwner = new WeakReference<>(null);
        pending = new SodiumMirrorBuildQueue<>();
    }

    static boolean withinDistance(Vec3 eye, int x, int y, int z, double distance) {
        return withinDistance(eye, x, y, z, 16, 16, 16, distance);
    }

    /**
     * Accept a whole region only if all children pass both tests. Custom frusta can override the
     * clipping volume.
     */
    static boolean regionInside(Vec3 eye, Frustum frustum, double distance, int x, int y, int z) {
        if (frustum.getClass() != Frustum.class) return false;
        double dx = Math.max(Math.abs(eye.x - x), Math.abs(eye.x - (x + 128)));
        double dz = Math.max(Math.abs(eye.z - z), Math.abs(eye.z - (z + 128)));
        double dy = Math.max(Math.abs(eye.y - y), Math.abs(eye.y - (y + 64)));
        return dx * dx + dz * dz < distance * distance && dy < distance
                && frustum.cubeInFrustum(new BoundingBox(x - 2, y - 2, z - 2, x + 130, y + 66, z + 130))
                == FrustumIntersection.INSIDE;
    }

    static boolean withinDistance(Vec3 eye, int x, int y, int z, int width, int height, int length, double distance) {
        double dx = Math.max(x - eye.x, Math.max(0, eye.x - (x + width)));
        double dy = Math.max(y - eye.y, Math.max(0, eye.y - (y + height)));
        double dz = Math.max(z - eye.z, Math.max(0, eye.z - (z + length)));
        return dx * dx + dz * dz < distance * distance && dy < distance;
    }

    public static final class Scope implements AutoCloseable {
        private final Bindings api;
        private final Object renderer, manager, originalLists;
        private final boolean originalCulling;
        private boolean closed;

        private Scope() { api = null; renderer = manager = originalLists = null; originalCulling = false; }
        private Scope(Bindings api, Object renderer, Object manager) throws IllegalAccessException {
            this.api = api; this.renderer = renderer; this.manager = manager;
            originalLists = api.lists.get(manager);
            originalCulling = api.entityCulling.getBoolean(renderer);
        }

        @Override public void close() {
            if (closed || api == null) return;
            closed = true;
            Throwable error = null;
            try { api.lists.set(manager, originalLists); }
            catch (ReflectiveOperationException | RuntimeException problem) { error = problem; }
            try { api.entityCulling.setBoolean(renderer, originalCulling); }
            catch (ReflectiveOperationException | RuntimeException problem) {
                if (error == null) error = problem; else error.addSuppressed(problem);
            } finally { if (active == this) active = null; }
            if (error != null) throw failure("Unable to restore Sodium main view", error);
        }
    }

    private static Bindings resolve() {
        if (unsupported != null) throw unsupported;
        if (resolved) return bindings;
        resolved = true;
        Class<?> world;
        try { world = Class.forName("net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer"); }
        catch (ClassNotFoundException absent) { return null; }
        catch (LinkageError problem) { throw unsupported = failure("Unable to load optional Sodium mirror support", problem); }
        try { return bindings = new Bindings(world); }
        catch (ReflectiveOperationException | RuntimeException | LinkageError problem) {
            throw unsupported = failure("This Sodium version does not expose the supported mirror view layout", problem);
        }
    }

    private static RuntimeException failure(String message, Throwable problem) {
        if (!reported) { reported = true; LOGGER.warn("{}; HIGH mirror must fall back to LOW", message, problem); }
        return new IllegalStateException(message, problem);
    }

    private record RegionList(Object list, int distance) {}
    private record MissingSection(Object section, double distance) {}

    private record SpatialRegions(Field manager, Method loaded, Field members, int[] offsetX, int[] offsetY, int[] offsetZ) {
        static SpatialRegions find(Class<?> managerType, Class<?> regionType, Class<?> sectionType) {
            try {
                Field manager = field(managerType, "regions"), members = field(regionType, "sections");
                if (members.getType().getComponentType() != sectionType) return null;
                Method loaded = manager.getType().getMethod("getLoadedRegions");
                if (!Collection.class.isAssignableFrom(loaded.getReturnType())) return null;
                Class<?> index = Class.forName("net.caffeinemc.mods.sodium.client.render.chunk.LocalSectionIndex", false, regionType.getClassLoader());
                int count = regionType.getField("REGION_SIZE").getInt(null);
                if (count != 8 * 4 * 8) return null;
                // Resolve Sodium's own slot layout once, including for negative region coordinates.
                Method pack = index.getMethod("pack", int.class, int.class, int.class);
                int[] dx = new int[count], dy = new int[count], dz = new int[count];
                boolean[] known = new boolean[count];
                for (int x = 0; x < 8; x++) for (int y = 0; y < 4; y++) for (int z = 0; z < 8; z++) {
                    int slot = (int) pack.invoke(null, x, y, z);
                    if (slot < 0 || slot >= count || known[slot]) return null;
                    known[slot] = true;
                    dx[slot] = x * 16; dy[slot] = y * 16; dz[slot] = z * 16;
                }
                return new SpatialRegions(manager, loaded, members, dx, dy, dz);
            } catch (ReflectiveOperationException | RuntimeException unsupported) {
                return null;
            }
        }
    }

    private static final class Bindings {
        final Method instance, originX, originY, originZ, disposed, built, flags, region, token, pendingUpdate;
        final Method add, sort, regionX, regionY, regionZ, tickSprites, maximumQueue;
        final Field manager, entityCulling, sections, lists, tasks, renderDistance;
        final Constructor<?> listConstructor, sortedConstructor;
        final int regionSize;
        final SpatialRegions spatial;

        Bindings(Class<?> world) throws ReflectiveOperationException {
            instance = world.getMethod("instanceNullable");
            manager = field(world, "renderSectionManager");
            entityCulling = field(world, "useEntityCulling");
            Class<?> managerType = manager.getType();
            sections = field(managerType, "sectionByPosition");
            lists = field(managerType, "renderLists");
            tasks = field(managerType, "taskLists");
            renderDistance = field(managerType, "renderDistance");
            tickSprites = managerType.getMethod("tickVisibleRenders");
            ClassLoader loader = world.getClassLoader();
            Class<?> section = Class.forName("net.caffeinemc.mods.sodium.client.render.chunk.RenderSection", false, loader);
            Class<?> regionType = Class.forName("net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion", false, loader);
            spatial = SpatialRegions.find(managerType, regionType, section);
            Class<?> list = Class.forName("net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderList", false, loader);
            Class<?> update = Class.forName("net.caffeinemc.mods.sodium.client.render.chunk.ChunkUpdateType", false, loader);
            originX = section.getMethod("getOriginX"); originY = section.getMethod("getOriginY"); originZ = section.getMethod("getOriginZ");
            disposed = section.getMethod("isDisposed"); built = section.getMethod("isBuilt"); flags = section.getMethod("getFlags");
            region = section.getMethod("getRegion"); token = section.getMethod("getTaskCancellationToken");
            pendingUpdate = section.getMethod("getPendingUpdate"); maximumQueue = update.getMethod("getMaximumQueueSize");
            listConstructor = list.getConstructor(regionType);
            add = list.getMethod("add", section); sort = list.getMethod("sortSections", SectionPos.class, int[].class);
            regionX = regionType.getMethod("getX"); regionY = regionType.getMethod("getY"); regionZ = regionType.getMethod("getZ");
            regionSize = regionType.getField("REGION_SIZE").getInt(null);
            if (regionSize != 256 || regionType.getField("REGION_WIDTH").getInt(null) != 8
                    || regionType.getField("REGION_HEIGHT").getInt(null) != 4
                    || regionType.getField("REGION_LENGTH").getInt(null) != 8)
                throw new IllegalStateException("Unexpected Sodium render region dimensions");
            sortedConstructor = lists.getType().getDeclaredConstructor(ObjectArrayList.class);
            sortedConstructor.setAccessible(true);
        }
    }

    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
}
