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


package com.wisemapping.storage;

import com.wisemapping.model.ContentVersion;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.annotation.PostConstruct;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Where the content of the maps is written and read: the only code that reaches the bucket. The repository decides
 * what is written; this decides where ({@code app.storage.map-content.type}), and checks what it reads.
 *
 * <p>A content in the bucket is never overwritten: each write is a new key, which a row of the database then points
 * to, so the change happens when the transaction commits. An object written in a transaction that rolls back is
 * deleted right away; one that a row stops pointing to goes to {@code map_content_garbage}, for the sweep.
 */
@Component
public class MapContentStore implements ContentReader {
    private static final Logger logger = LoggerFactory.getLogger(MapContentStore.class);

    private final StorageProperties.MapContent settings;
    private final MapBucket bucket;
    private final StorageKeys keys;
    private final ContentCache cache;
    private final MeterRegistry meters;
    private final Counter integrityFailures;
    private final Counter fallbacks;

    public MapContentStore(@NotNull StorageProperties properties, @NotNull ObjectProvider<MapBucket> bucket,
                           @NotNull ObjectProvider<MeterRegistry> meters) {
        this.settings = properties.getMapContent();
        this.bucket = bucket.getIfAvailable();
        this.keys = new StorageKeys(properties.getS3().getPrefix());
        this.cache = new ContentCache(settings.getCacheSize());
        this.meters = meters.getIfAvailable(SimpleMeterRegistry::new);
        this.integrityFailures = Counter.builder("map.content.integrity.failures")
                .description("Contents read from the bucket that are not what the database says")
                .register(this.meters);
        this.fallbacks = Counter.builder("map.content.fallbacks")
                .description("Contents served from the copy of the database, as the bucket could not give them")
                .register(this.meters);
    }

    @PostConstruct
    void register() {
        if (settings.getType() == StorageProperties.Type.S3 && bucket == null) {
            throw new IllegalStateException("app.storage.map-content.type is s3, and no bucket is set up "
                    + "(app.storage.s3.bucket)");
        }
        MapContents.use(this);
        logger.info("New map contents are kept in the {}", writesToBucket() ? "bucket" : "database");
    }

    /** Whether new contents go to the bucket. */
    public boolean writesToBucket() {
        return settings.getType() == StorageProperties.Type.S3 && bucket != null;
    }

    /** Whether contents can be read from a bucket, even if new ones go to the database. */
    public boolean hasBucket() {
        return bucket != null;
    }

    @NotNull
    public StorageKeys keys() {
        return keys;
    }

    /** Writes a new object with the content, and gives its key. */
    @NotNull
    public String put(@NotNull ContentOrigin origin, @NotNull byte[] zipped) {
        final String key = keys.create(origin.mapHash(), origin.kind());
        timed("put", () -> bucket().put(key, zipped, origin.metadata()));
        cache.put(key, zipped);
        deleteOnRollback(key);
        logger.debug("Content of map {} written to {}", origin.mapId(), key);
        return key;
    }

    /** Copies an object to a new one, as a version of the history, and gives its key. */
    @NotNull
    public String copy(@NotNull String fromKey, @NotNull ContentOrigin origin) {
        keys.check(fromKey);
        final String key = keys.create(origin.mapHash(), origin.kind());
        timed("copy", () -> bucket().copy(fromKey, key, origin.metadata()));
        final byte[] cached = cache.get(fromKey);
        if (cached != null) {
            cache.put(key, cached);
        }
        deleteOnRollback(key);
        return key;
    }

    /**
     * The content of an object, if it is what its row says. When the bucket can not give it, or gives something
     * else, the copy that the row may still have in its column is served instead, as long as it is the same version.
     */
    @NotNull
    @Override
    public byte[] read(@NotNull String key, @NotNull String expectedVersion, @NotNull Supplier<byte[]> columnOf) {
        try {
            return fetch(key, expectedVersion);
        } catch (RuntimeException e) {
            final byte[] column = columnOf.get();
            if (column.length > 0 && ContentVersion.ofZipped(column).equals(expectedVersion)) {
                fallbacks.increment();
                logger.warn("The content of a map is served from the database: the bucket could not give it", e);
                return column;
            }
            throw e;
        }
    }

    /** The content of an object, checked; it fails if it can not be read or is not what is expected. */
    @NotNull
    public byte[] fetch(@NotNull String key, @NotNull String expectedVersion) {
        final byte[] cached = cache.get(key);
        if (cached != null) {
            return cached;
        }
        final byte[] content = fetchFromBucket(key, expectedVersion);
        cache.put(key, content);
        return content;
    }

    /** The object as the bucket has it now, checked, and not from the cache: what is compared before a release. */
    @NotNull
    public byte[] fetchFromBucket(@NotNull String key, @NotNull String expectedVersion) {
        final String mapHash = keys.mapHashOf(key)
                .orElseThrow(() -> new IllegalArgumentException("Not a key of the content of a map"));
        final MapBucket.StoredObject object = timed("get", () -> bucket().get(key))
                .orElseThrow(() -> integrityFailure(mapHash, "is not in the bucket"));
        if (!mapHash.equals(object.metadata().get(ContentOrigin.MAP_HASH))) {
            throw integrityFailure(mapHash, "is another one in the bucket: its metadata is of another map");
        }
        if (!expectedVersion.equals(ContentVersion.ofZipped(object.content()))) {
            throw integrityFailure(mapHash, "is another one in the bucket: it is not the version of its row");
        }
        return object.content();
    }

    /** Deletes the objects. Only the sweep calls it, for keys no row points to. */
    public void delete(@NotNull Collection<String> storageKeys) {
        if (storageKeys.isEmpty()) {
            return;
        }
        storageKeys.forEach(keys::check);
        timed("delete", () -> bucket().delete(storageKeys));
        storageKeys.forEach(cache::remove);
    }

    /** Forgets what was read: the next read of each key goes to the bucket, and checks it again. */
    public void clearCache() {
        cache.clear();
    }

    @NotNull
    public MapBucket.Page list(@NotNull Optional<String> after, int limit) {
        return timed("list", () -> bucket().list(keys.root(), after, limit));
    }

    /** Whether the bucket answers. */
    public void check() {
        timed("check", () -> bucket().check());
    }

    @NotNull
    private MapBucket bucket() {
        if (bucket == null) {
            throw new IllegalStateException("The content of a map is in a bucket, and the API has none set up "
                    + "(app.storage.s3)");
        }
        return bucket;
    }

    @NotNull
    private ContentIntegrityException integrityFailure(@NotNull String mapHash, @NotNull String what) {
        integrityFailures.increment();
        final ContentIntegrityException result = new ContentIntegrityException("The content of map " + mapHash + " " + what);
        logger.error(result.getMessage());
        return result;
    }

    private void deleteOnRollback(@NotNull String key) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    try {
                        bucket().delete(List.of(key));
                        cache.remove(key);
                    } catch (RuntimeException e) {
                        // The reconcile finds it.
                        logger.warn("An object written by a transaction that rolled back could not be deleted", e);
                    }
                }
            }
        });
    }

    private void timed(@NotNull String operation, @NotNull Runnable call) {
        timer(operation).record(call);
    }

    private <T> T timed(@NotNull String operation, @NotNull Supplier<T> call) {
        return timer(operation).record(call);
    }

    @NotNull
    private Timer timer(@NotNull String operation) {
        return Timer.builder("map.content.store")
                .description("Calls to the bucket of the map contents")
                .tag("op", operation)
                .register(meters);
    }
}
