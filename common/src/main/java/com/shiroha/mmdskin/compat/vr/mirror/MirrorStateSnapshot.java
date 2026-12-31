package com.shiroha.mmdskin.compat.vr.mirror;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3d;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/** Restores Iris view-local uniforms even when the auxiliary scene exits exceptionally. */
final class MirrorStateSnapshot implements AutoCloseable {
    private static final ClassValue<Field[]> INSTANCES = layout(f -> !Modifier.isStatic(f.getModifiers()));
    private static final ClassValue<Field[]> STATICS = layout(f -> Modifier.isStatic(f.getModifiers()));
    private static final ClassValue<Field[]> FLAGS = layout(f -> Modifier.isStatic(f.getModifiers()) && f.getType() == boolean.class);
    private static final ClassValue<ConcurrentHashMap<Class<?>, Field[]>> TYPED = new ClassValue<>() {
        @Override protected ConcurrentHashMap<Class<?>, Field[]> computeValue(Class<?> owner) { return new ConcurrentHashMap<>(); }
    };
    private final Object owner;
    private final Field[] fields;
    private final Object[] values;
    private boolean closed;

    static MirrorStateSnapshot instance(Object owner) throws IllegalAccessException {
        return new MirrorStateSnapshot(owner, INSTANCES.get(owner.getClass()));
    }
    static MirrorStateSnapshot staticBooleans(Class<?> type) throws IllegalAccessException {
        return new MirrorStateSnapshot(null, FLAGS.get(type));
    }
    static MirrorStateSnapshot statics(Class<?> type) throws IllegalAccessException {
        return new MirrorStateSnapshot(null, STATICS.get(type));
    }
    static MirrorStateSnapshot fieldsOfType(Object owner, Class<?> fieldType) throws IllegalAccessException {
        Class<?> type = owner.getClass();
        Field[] fields = TYPED.get(type).computeIfAbsent(fieldType,
                wanted -> findFields(type, f -> !Modifier.isStatic(f.getModifiers()) && f.getType() == wanted));
        return new MirrorStateSnapshot(owner, fields);
    }

    private static ClassValue<Field[]> layout(Predicate<Field> include) {
        return new ClassValue<>() {
            @Override protected Field[] computeValue(Class<?> type) { return findFields(type, include); }
        };
    }

    private static Field[] findFields(Class<?> type, Predicate<Field> include) {
        var fields = new ArrayList<Field>();
        for (Class<?> current = type; current != Object.class && current != null; current = current.getSuperclass()) {
            for (Field field : current.getDeclaredFields()) {
                if (Modifier.isFinal(field.getModifiers()) || !include.test(field)) continue;
                field.setAccessible(true);
                fields.add(field);
            }
        }
        return fields.toArray(Field[]::new);
    }

    private MirrorStateSnapshot(Object owner, Field[] fields) throws IllegalAccessException {
        this.owner = owner;
        this.fields = fields;
        values = new Object[fields.length];
        for (int i = 0; i < fields.length; i++) {
            Object value = fields[i].get(owner);
            if (value instanceof Matrix4fc matrix) value = new Matrix4f(matrix);
            else if (value instanceof Vector3d vector) value = new Vector3d(vector);
            values[i] = value;
        }
    }
    @Override public void close() {
        if (closed) return;
        closed = true;
        RuntimeException failure = null;
        for (int i = 0; i < fields.length; i++) {
            try { fields[i].set(owner, values[i]); }
            catch (IllegalAccessException | RuntimeException problem) {
                if (failure == null) failure = new IllegalStateException("Unable to restore Iris mirror view state", problem);
                else failure.addSuppressed(problem);
            }
        }
        if (failure != null) throw failure;
    }
}
