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
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The bucket, whenever one is set up ({@code app.storage.s3.bucket}), whatever {@code app.storage.map-content.type}
 * says: when new contents go back to the database, the ones already in the bucket are still read from it.
 */
@Configuration
@ConditionalOnExpression("'${app.storage.s3.bucket:}' != ''")
public class S3StorageConfig {

    @Bean(destroyMethod = "close")
    public S3MapBucket s3MapBucket(@NotNull StorageProperties properties) {
        return S3MapBucket.create(properties.getS3());
    }
}
