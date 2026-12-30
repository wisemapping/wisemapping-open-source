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

import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * A bucket in a folder, for the tests: each object is a file, and its metadata a {@code .meta} file beside it. It
 * behaves as {@link S3MapBucket} does ({@code MapBucketContractTest} runs the same cases on both), so every test
 * of the repository can also run with the contents in a bucket, without an S3 server.
 */
public class FileSystemMapBucket implements MapBucket {
    private static final String META = ".meta";
    private final Path root;

    public FileSystemMapBucket(@NotNull Path root) {
        this.root = root;
    }

    @Override
    public synchronized void put(@NotNull String key, @NotNull byte[] content, @NotNull Map<String, String> metadata) {
        final Path file = file(key);
        try {
            Files.createDirectories(file.getParent());
            Files.write(file, content);
            final Properties properties = new Properties();
            properties.putAll(metadata);
            try (OutputStream out = Files.newOutputStream(meta(file))) {
                properties.store(out, null);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @NotNull
    @Override
    public synchronized Optional<StoredObject> get(@NotNull String key) {
        final Path file = file(key);
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        try {
            final Properties properties = new Properties();
            try (InputStream in = Files.newInputStream(meta(file))) {
                properties.load(in);
            }
            final Map<String, String> metadata = new LinkedHashMap<>();
            properties.stringPropertyNames().forEach(name -> metadata.put(name, properties.getProperty(name)));
            return Optional.of(new StoredObject(Files.readAllBytes(file), metadata));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public synchronized void copy(@NotNull String fromKey, @NotNull String toKey, @NotNull Map<String, String> metadata) {
        final StoredObject source = get(fromKey)
                .orElseThrow(() -> new IllegalStateException("No object to copy"));
        put(toKey, source.content(), metadata);
    }

    @Override
    public synchronized void delete(@NotNull Collection<String> keys) {
        try {
            for (String key : keys) {
                final Path file = file(key);
                Files.deleteIfExists(file);
                Files.deleteIfExists(meta(file));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @NotNull
    @Override
    public synchronized Page list(@NotNull String prefix, @NotNull Optional<String> after, int limit) {
        final TreeMap<String, Instant> keys = new TreeMap<>();
        if (Files.exists(root)) {
            try (Stream<Path> files = Files.walk(root)) {
                files.filter(Files::isRegularFile)
                        .filter(path -> !path.getFileName().toString().endsWith(META))
                        .forEach(path -> keys.put(root.relativize(path).toString().replace('\\', '/'),
                                modified(path)));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        final List<Listed> page = keys.entrySet().stream()
                .filter(entry -> entry.getKey().startsWith(prefix))
                .filter(entry -> after.map(last -> entry.getKey().compareTo(last) > 0).orElse(true))
                .limit(limit + 1L)
                .map(entry -> new Listed(entry.getKey(), entry.getValue()))
                .toList();
        return page.size() > limit
                ? new Page(page.subList(0, limit), Optional.of(page.get(limit - 1).key()))
                : new Page(page, Optional.empty());
    }

    @Override
    public void check() {
        if (!Files.isDirectory(root) && !root.toFile().mkdirs()) {
            throw new IllegalStateException("The folder of the bucket can not be made");
        }
    }

    /** Sets when an object was written, as the provider would have it, to test what depends on its age. */
    public synchronized void setLastModified(@NotNull String key, @NotNull Instant when) {
        try {
            Files.setLastModifiedTime(file(key), java.nio.file.attribute.FileTime.from(when));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Replaces the bytes of an object behind the API's back, as somebody with the key of the bucket could. */
    public synchronized void tamper(@NotNull String key, @NotNull byte[] content) {
        try {
            Files.write(file(key), content);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @NotNull
    private Path file(@NotNull String key) {
        final Path file = root.resolve(key).normalize();
        if (!file.startsWith(root) || key.contains("..")) {
            throw new IllegalArgumentException("A key outside the bucket");
        }
        return file;
    }

    @NotNull
    private static Path meta(@NotNull Path file) {
        return file.resolveSibling(file.getFileName() + META);
    }

    @NotNull
    private static Instant modified(@NotNull Path path) {
        try {
            return Files.getLastModifiedTime(path).toInstant();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
