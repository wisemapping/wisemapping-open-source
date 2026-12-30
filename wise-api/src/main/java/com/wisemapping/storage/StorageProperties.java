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
import org.jetbrains.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Where the content of the maps is kept ({@code app.storage}): in the database, as always, or in an S3-compatible
 * bucket. See {@code doc/storage/README.md}.
 */
@Configuration
@ConfigurationProperties(prefix = "app.storage")
public class StorageProperties {

    /** Where new contents go. */
    public enum Type {
        DATABASE, S3
    }

    private final MapContent mapContent = new MapContent();
    private final S3 s3 = new S3();

    @NotNull
    public MapContent getMapContent() {
        return mapContent;
    }

    @NotNull
    public S3 getS3() {
        return s3;
    }

    public static class MapContent {
        private Type type = Type.DATABASE;
        private boolean moveOnAccess = true;
        private final Move move = new Move();
        /** The contents read from the bucket kept in memory, in bytes. */
        private long cacheSize = 50L * 1024 * 1024;

        @NotNull
        public Type getType() {
            return type;
        }

        public void setType(@NotNull Type type) {
            this.type = type;
        }

        public boolean isMoveOnAccess() {
            return moveOnAccess;
        }

        public void setMoveOnAccess(boolean moveOnAccess) {
            this.moveOnAccess = moveOnAccess;
        }

        @NotNull
        public Move getMove() {
            return move;
        }

        public long getCacheSize() {
            return cacheSize;
        }

        public void setCacheSize(long cacheSize) {
            this.cacheSize = cacheSize;
        }
    }

    /** The move of the contents still in the database to the bucket. */
    public static class Move {
        private int threads = 2;
        private int queueSize = 10_000;
        private double maxRequestsPerSecond = 100;

        public int getThreads() {
            return threads;
        }

        public void setThreads(int threads) {
            this.threads = threads;
        }

        public int getQueueSize() {
            return queueSize;
        }

        public void setQueueSize(int queueSize) {
            this.queueSize = queueSize;
        }

        public double getMaxRequestsPerSecond() {
            return maxRequestsPerSecond;
        }

        public void setMaxRequestsPerSecond(double maxRequestsPerSecond) {
            this.maxRequestsPerSecond = maxRequestsPerSecond;
        }
    }

    public static class S3 {
        private String endpoint = "";
        private String region = "us-east-1";
        private String bucket = "";
        private String prefix = "";
        private String accessKey = "";
        private String secretKey = "";
        private boolean pathStyle;
        private boolean allowInsecureEndpoint;

        /** Whether a bucket is set up: without one, no content can be in a bucket. */
        public boolean isConfigured() {
            return bucket != null && !bucket.isBlank();
        }

        @NotNull
        public String getEndpoint() {
            return endpoint == null ? "" : endpoint;
        }

        public void setEndpoint(@Nullable String endpoint) {
            this.endpoint = endpoint;
        }

        @NotNull
        public String getRegion() {
            return region;
        }

        public void setRegion(@NotNull String region) {
            this.region = region;
        }

        @NotNull
        public String getBucket() {
            return bucket == null ? "" : bucket;
        }

        public void setBucket(@Nullable String bucket) {
            this.bucket = bucket;
        }

        @NotNull
        public String getPrefix() {
            return prefix == null ? "" : prefix;
        }

        public void setPrefix(@Nullable String prefix) {
            this.prefix = prefix;
        }

        @NotNull
        public String getAccessKey() {
            return accessKey == null ? "" : accessKey;
        }

        public void setAccessKey(@Nullable String accessKey) {
            this.accessKey = accessKey;
        }

        @NotNull
        public String getSecretKey() {
            return secretKey == null ? "" : secretKey;
        }

        public void setSecretKey(@Nullable String secretKey) {
            this.secretKey = secretKey;
        }

        public boolean isPathStyle() {
            return pathStyle;
        }

        public void setPathStyle(boolean pathStyle) {
            this.pathStyle = pathStyle;
        }

        public boolean isAllowInsecureEndpoint() {
            return allowInsecureEndpoint;
        }

        public void setAllowInsecureEndpoint(boolean allowInsecureEndpoint) {
            this.allowInsecureEndpoint = allowInsecureEndpoint;
        }

        /** Never the keys. */
        @Override
        public String toString() {
            return "S3{endpoint=" + endpoint + ", region=" + region + ", bucket=" + bucket + ", prefix=" + prefix + "}";
        }
    }
}
