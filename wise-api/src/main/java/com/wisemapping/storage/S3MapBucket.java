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
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.core.retry.RetryMode;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.Delete;
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsResponse;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.MetadataDirective;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.ObjectIdentifier;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The bucket on any S3-compatible service, with the AWS SDK: DigitalOcean Spaces, AWS S3, Cloudflare R2, MinIO.
 * Which one is only a matter of {@code app.storage.s3}; see {@code doc/storage/README.md}.
 */
public class S3MapBucket implements MapBucket, AutoCloseable {
    private static final String CONTENT_TYPE = "application/zip";
    /** The most keys a DeleteObjects takes. */
    private static final int DELETE_BATCH = 1000;

    private final S3Client client;
    private final String bucket;

    S3MapBucket(@NotNull S3Client client, @NotNull String bucket) {
        this.client = client;
        this.bucket = bucket;
    }

    /** The client for the settings, checked: only over TLS, unless told otherwise for a local server. */
    @NotNull
    public static S3MapBucket create(@NotNull StorageProperties.S3 settings) {
        if (!settings.isConfigured()) {
            throw new IllegalStateException("No bucket is set up (app.storage.s3.bucket)");
        }
        final S3ClientBuilder builder = S3Client.builder()
                .region(Region.of(settings.getRegion()))
                .credentialsProvider(credentials(settings))
                .forcePathStyle(settings.isPathStyle())
                // The checksums the SDK adds by default since 2.30, which some S3-compatible services refuse.
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
                .overrideConfiguration(ClientOverrideConfiguration.builder()
                        .retryStrategy(RetryMode.STANDARD)
                        .apiCallAttemptTimeout(Duration.ofSeconds(5))
                        .apiCallTimeout(Duration.ofSeconds(10))
                        .build());
        if (!settings.getEndpoint().isBlank()) {
            builder.endpointOverride(endpoint(settings));
        }
        return new S3MapBucket(builder.build(), settings.getBucket());
    }

    @NotNull
    static URI endpoint(@NotNull StorageProperties.S3 settings) {
        final URI endpoint = URI.create(settings.getEndpoint());
        final boolean secure = "https".equalsIgnoreCase(endpoint.getScheme());
        if (!secure && !("http".equalsIgnoreCase(endpoint.getScheme()) && settings.isAllowInsecureEndpoint())) {
            throw new IllegalStateException("The endpoint of the bucket must be https:// (app.storage.s3.endpoint); "
                    + "http:// only with allow-insecure-endpoint, for a local server");
        }
        return endpoint;
    }

    @NotNull
    private static AwsCredentialsProvider credentials(@NotNull StorageProperties.S3 settings) {
        if (settings.getAccessKey().isBlank()) {
            // The role of the machine, on AWS.
            return DefaultCredentialsProvider.builder().build();
        }
        return StaticCredentialsProvider.create(AwsBasicCredentials.create(settings.getAccessKey(),
                settings.getSecretKey()));
    }

    @Override
    public void put(@NotNull String key, @NotNull byte[] content, @NotNull Map<String, String> metadata) {
        client.putObject(PutObjectRequest.builder()
                        .bucket(bucket)
                        .key(key)
                        .contentType(CONTENT_TYPE)
                        // The provider refuses what arrives damaged.
                        .contentMD5(md5(content))
                        .metadata(metadata)
                        .build(),
                RequestBody.fromBytes(content));
    }

    @NotNull
    @Override
    public Optional<StoredObject> get(@NotNull String key) {
        try (ResponseInputStream<GetObjectResponse> response = client.getObject(GetObjectRequest.builder()
                .bucket(bucket)
                .key(key)
                .build())) {
            return Optional.of(new StoredObject(response.readAllBytes(), response.response().metadata()));
        } catch (NoSuchKeyException e) {
            return Optional.empty();
        } catch (IOException e) {
            throw new UncheckedIOException("An object of the bucket could not be read", e);
        }
    }

    @Override
    public void copy(@NotNull String fromKey, @NotNull String toKey, @NotNull Map<String, String> metadata) {
        client.copyObject(CopyObjectRequest.builder()
                .sourceBucket(bucket)
                .sourceKey(fromKey)
                .destinationBucket(bucket)
                .destinationKey(toKey)
                .metadataDirective(MetadataDirective.REPLACE)
                .contentType(CONTENT_TYPE)
                .metadata(metadata)
                .build());
    }

    @Override
    public void delete(@NotNull Collection<String> keys) {
        final List<String> all = new ArrayList<>(keys);
        for (int from = 0; from < all.size(); from += DELETE_BATCH) {
            final List<ObjectIdentifier> batch = all.subList(from, Math.min(all.size(), from + DELETE_BATCH)).stream()
                    .map(key -> ObjectIdentifier.builder().key(key).build())
                    .toList();
            final DeleteObjectsResponse response = client.deleteObjects(DeleteObjectsRequest.builder()
                    .bucket(bucket)
                    .delete(Delete.builder().objects(batch).quiet(true).build())
                    .build());
            if (response.hasErrors() && !response.errors().isEmpty()) {
                throw new IllegalStateException(response.errors().size() + " objects of the bucket could not be "
                        + "deleted: " + response.errors().getFirst().code());
            }
        }
    }

    @NotNull
    @Override
    public Page list(@NotNull String prefix, @NotNull Optional<String> after, int limit) {
        final ListObjectsV2Request.Builder request = ListObjectsV2Request.builder()
                .bucket(bucket)
                .prefix(prefix)
                .maxKeys(limit);
        after.ifPresent(request::startAfter);
        final ListObjectsV2Response response = client.listObjectsV2(request.build());
        final List<Listed> keys = response.contents().stream()
                .map(object -> new Listed(object.key(), object.lastModified()))
                .toList();
        final boolean more = Boolean.TRUE.equals(response.isTruncated()) && !keys.isEmpty();
        return new Page(keys, more ? Optional.of(keys.getLast().key()) : Optional.empty());
    }

    @Override
    public void check() {
        client.headBucket(HeadBucketRequest.builder().bucket(bucket).build());
    }

    @Override
    public void close() {
        client.close();
    }

    @NotNull
    private static String md5(@NotNull byte[] content) {
        try {
            return Base64.getEncoder().encodeToString(MessageDigest.getInstance("MD5").digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Every Java platform has MD5", e);
        }
    }
}
