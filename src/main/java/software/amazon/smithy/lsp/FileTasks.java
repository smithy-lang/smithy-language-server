/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package software.amazon.smithy.lsp;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/**
 * Container for tracking asynchronous tasks by file, allowing for cancellation of an ongoing
 * task if a new task needs to be started.
 */
final class FileTasks {
    private final Map<String, CompletableFuture<Void>> tasks = new HashMap<>();
    private final Map<String, AtomicLong> rebuildVersions = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> reloadVersions = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<Void>> rebuilds = new ConcurrentHashMap<>();

    CompletableFuture<Void> getTask(String uri) {
        return tasks.get(uri);
    }

    void cancelTask(String uri) {
        if (tasks.containsKey(uri)) {
            CompletableFuture<Void> task = tasks.get(uri);
            if (!task.isDone()) {
                task.cancel(true);
                tasks.remove(uri);
            }
        }
    }

    /**
     * Starts a new rebuild of the given file.
     *
     * @param uri The URI of the file being rebuilt
     * @return A check that returns {@code true} once a later rebuild of the same file has started
     */
    BooleanSupplier startRebuild(String uri) {
        AtomicLong latest = rebuildVersions.computeIfAbsent(uri, k -> new AtomicLong());
        long version = latest.incrementAndGet();
        return () -> latest.get() != version;
    }

    /**
     * Marks the project with the given root as reloaded.
     *
     * @param projectRoot The root of the project that was reloaded
     */
    void reload(String projectRoot) {
        reloadVersions.computeIfAbsent(projectRoot, k -> new AtomicLong()).incrementAndGet();
    }

    /**
     * Unlike {@link #startRebuild}, a later rebuild of a file doesn't change the check's result.
     *
     * @param projectRoot The root of a project
     * @return A check that returns {@code true} once the project with the given root has been reloaded
     */
    BooleanSupplier reloadCheck(String projectRoot) {
        AtomicLong latest = reloadVersions.computeIfAbsent(projectRoot, k -> new AtomicLong());
        long version = latest.get();
        return () -> latest.get() != version;
    }

    /**
     * Tracks a rebuild of the given file, which keeps running when its task is cancelled.
     *
     * @param uri The URI of the file being rebuilt
     * @param rebuild The rebuild
     */
    void putRebuild(String uri, CompletableFuture<Void> rebuild) {
        rebuilds.put(uri, rebuild);
        rebuild.whenComplete((unused, e) -> rebuilds.remove(uri, rebuild));
    }

    Map<String, CompletableFuture<Void>> rebuilds() {
        return Collections.unmodifiableMap(rebuilds);
    }

    void putTask(String uri, CompletableFuture<Void> future) {
        tasks.put(uri, future);
    }

    void putOrComposeTask(String uri, CompletableFuture<Void> future) {
        if (tasks.containsKey(uri)) {
            tasks.computeIfPresent(uri, (k, v) -> v.thenCompose((unused) -> future));
        } else {
            tasks.put(uri, future);
        }
    }

    void waitForAllTasks() throws ExecutionException, InterruptedException {
        for (CompletableFuture<Void> task : tasks.values()) {
            if (!task.isDone()) {
                task.get();
            }
        }
    }

    void waitForAllRebuilds() throws ExecutionException, InterruptedException {
        for (CompletableFuture<Void> rebuild : rebuilds.values()) {
            try {
                rebuild.get();
            } catch (ExecutionException e) {
                if (!(e.getCause() instanceof CancellationException)) {
                    throw e;
                }
            }
        }
    }
}
