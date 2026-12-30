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

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * The S3 client, on an S3 server: Adobe S3Mock, in Docker. Skipped where there is no Docker. The same cases as the
 * bucket of the tests, which the tests of the repository use in its place.
 */
@Testcontainers(disabledWithoutDocker = true)
class S3MapBucketTest extends MapBucketContract {
    static final String BUCKET = "wisemapping-test";
    private static GenericContainer<?> server;
    private static S3MapBucket bucket;

    @BeforeAll
    static void start() {
        server = startServer();
        bucket = S3MapBucket.create(settings(server));
    }

    @AfterAll
    static void stop() {
        if (bucket != null) {
            bucket.close();
        }
        if (server != null) {
            server.stop();
        }
    }

    /** An S3 server with an empty bucket. */
    static GenericContainer<?> startServer() {
        final GenericContainer<?> result = new GenericContainer<>("adobe/s3mock:4.11.0")
                .withEnv("COM_ADOBE_TESTING_S3MOCK_STORE_INITIAL_BUCKETS", BUCKET)
                .withExposedPorts(9090)
                .waitingFor(Wait.forHttp("/").forPort(9090).forStatusCodeMatching(code -> code < 500));
        result.start();
        return result;
    }

    /** As application.yml has them for a local server. */
    static StorageProperties.S3 settings(GenericContainer<?> server) {
        final StorageProperties.S3 settings = new StorageProperties.S3();
        settings.setEndpoint("http://" + server.getHost() + ":" + server.getMappedPort(9090));
        settings.setAllowInsecureEndpoint(true);
        settings.setPathStyle(true);
        settings.setBucket(BUCKET);
        settings.setAccessKey("wm-test-access-key-9f3c71");
        settings.setSecretKey("wm-test-secret-key-4b8e02");
        return settings;
    }

    @Override
    protected MapBucket bucket() {
        return bucket;
    }
}
