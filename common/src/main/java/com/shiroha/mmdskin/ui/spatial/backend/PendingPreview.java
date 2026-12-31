package com.shiroha.mmdskin.ui.spatial.backend;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;

/** The render thread either takes the result or arranges for the worker to dispose of it. */
final class PendingPreview<T> {
    private final Executor worker;
    private final Consumer<T> discard;
    private CompletableFuture<T> future;
    private volatile boolean cancelled;

    PendingPreview(Executor worker, Function<BooleanSupplier, T> load, Consumer<T> discard) {
        this.worker = worker;
        this.discard = discard;
        future = CompletableFuture.supplyAsync(() -> cancelled ? null : load.apply(() -> cancelled), worker);
    }

    T takeReady() {
        if (future == null || !future.isDone()) return null;
        var completed = future;
        future = null;
        return completed.getNow(null);
    }

    void cancel() {
        cancelled = true;
        if (future != null) {
            future.thenAcceptAsync(result -> { if (result != null) discard.accept(result); }, worker);
            future = null;
        }
    }
}
