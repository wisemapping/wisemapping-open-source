/*
 *    Copyright [2007-2025] [wisemapping]
 *
 *   Licensed under WiseMapping Public License, Version 1.0 (the "License").
 *   It is basically the Apache License, Version 2.0 (the "License") plus the
 *   "powered by wisemapping" text requirement on every single page;
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the license at
 *
 *       https://github.com/wisemapping/wisemapping-open-source/blob/main/LICENSE.md
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 */


package com.wisemapping.service;

import com.wisemapping.dao.MapContentMigrator;
import com.wisemapping.model.ContentLocation;
import com.wisemapping.model.Mindmap;
import com.wisemapping.storage.MapContentStore;
import com.wisemapping.storage.StorageProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Moves to the bucket, in the background, the maps that people open or edit while their content is still in the
 * database, so that the most used maps move first and without a job. Opening a map only puts its id in a queue: the
 * request does not wait.
 *
 * <p>The queue is in memory (a single API instance), bounded, and has each map once. A map that does not fit is
 * left for the next time it is opened, or for the migration job; a restart loses the queue, which is harmless, as
 * the move can be done again.
 */
@Component
public class MapContentMover {
    private static final Logger logger = LoggerFactory.getLogger(MapContentMover.class);

    private final MapContentStore store;
    private final MapContentMigrator migrator;
    private final StorageProperties.MapContent settings;
    private final BlockingQueue<Integer> queue;
    private final Set<Integer> queued = ConcurrentHashMap.newKeySet();
    private final Counter moved;
    private final Counter dropped;
    private ExecutorService workers;

    public MapContentMover(@NotNull MapContentStore store, @NotNull MapContentMigrator migrator,
            @NotNull StorageProperties properties, @NotNull ObjectProvider<MeterRegistry> meters) {
        this.store = store;
        this.migrator = migrator;
        this.settings = properties.getMapContent();
        this.queue = new ArrayBlockingQueue<>(Math.max(1, settings.getMove().getQueueSize()));
        final MeterRegistry registry = meters.getIfAvailable(SimpleMeterRegistry::new);
        this.moved = Counter.builder("map.content.moved").tag("source", "access")
                .description("Rows of the maps moved to the bucket").register(registry);
        this.dropped = Counter.builder("map.content.move.dropped")
                .description("Maps opened that did not fit in the queue of the moves").register(registry);
        Gauge.builder("map.content.move.queue.size", queue, BlockingQueue::size)
                .description("Maps waiting to be moved to the bucket").register(registry);
    }

    @PostConstruct
    void start() {
        if (!isOn()) {
            return;
        }
        final int threads = Math.max(1, settings.getMove().getThreads());
        workers = Executors.newFixedThreadPool(threads, Thread.ofPlatform().name("map-content-mover-", 0)
                .daemon(true).factory());
        for (int i = 0; i < threads; i++) {
            workers.execute(this::work);
        }
        logger.info("The maps still in the database move to the bucket when they are opened ({} threads)", threads);
    }

    @PreDestroy
    void stop() throws InterruptedException {
        if (workers != null) {
            workers.shutdownNow();
            workers.awaitTermination(10, TimeUnit.SECONDS);
        }
    }

    /**
     * The map was opened or saved: if any of its content is still in the database, it is moved in the background.
     *
     * @return whether it is queued now, or will be when the transaction commits
     */
    public boolean opened(@NotNull Mindmap mindmap) {
        if (!isOn() || mindmap.getContentLocation() == ContentLocation.S3) {
            return false;
        }
        final int id = mindmap.getId();
        if (!queued.add(id)) {
            return false;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            // Once the save that opens it is committed, so that the move reads what it wrote.
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status == STATUS_COMMITTED) {
                        enqueue(id);
                    } else {
                        queued.remove(id);
                    }
                }
            });
        } else {
            enqueue(id);
        }
        return true;
    }

    private void enqueue(int id) {
        if (!queue.offer(id)) {
            queued.remove(id);
            dropped.increment();
        }
    }

    /** How many maps wait to be moved. */
    public int waiting() {
        return queue.size();
    }

    private boolean isOn() {
        return settings.isMoveOnAccess() && store.writesToBucket();
    }

    private void work() {
        while (!Thread.currentThread().isInterrupted()) {
            final int id;
            try {
                id = queue.take();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            try {
                moved.increment(migrator.moveMap(id, "access").rows());
            } catch (RuntimeException e) {
                logger.warn("Map {} could not be moved to the bucket ({})", id, e.getClass().getSimpleName());
            } finally {
                // Once moved: opened again meanwhile, it is not queued twice.
                queued.remove(id);
            }
        }
    }
}
