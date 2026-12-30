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

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;
import java.nio.file.Files;

/**
 * The bucket of the tests in a temporary folder, with {@code test.storage.bucket=filesystem}: the second run of the
 * tests ({@code bucket-tests} in pom.xml) sets it, with {@code app.storage.map-content.type=s3}, so that the same
 * tests of the repository, the services and the API run with the contents in a bucket.
 */
@Configuration
@ConditionalOnProperty(name = "test.storage.bucket", havingValue = "filesystem")
public class TestBucketConfig {

    @Bean
    public FileSystemMapBucket fileSystemMapBucket() throws IOException {
        return new FileSystemMapBucket(Files.createTempDirectory("wisemapping-bucket"));
    }
}
