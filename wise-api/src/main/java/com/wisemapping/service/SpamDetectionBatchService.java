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

import com.wisemapping.dao.MindmapManager;
import com.wisemapping.model.Mindmap;
import com.wisemapping.model.MindmapSpamInfo;
import com.wisemapping.model.SpamStrategyType;
import com.wisemapping.scheduler.JobResult;
import com.wisemapping.service.spam.SpamDetectionResult;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

@Service
public class SpamDetectionBatchService {

    private static final Logger logger = LoggerFactory.getLogger(SpamDetectionBatchService.class);
    private static final String JOB_NAME = "spam_detection";
    private static final int MIN_BATCH_SIZE = 1;
    private static final int MAX_BATCH_SIZE = 500;

    @Autowired
    private MindmapManager mindmapManager;

    @Autowired
    private SpamDetectionService spamDetectionService;

    @Autowired
    private MetricsService metricsService;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Value("${app.batch.spam-detection.enabled:true}")
    private boolean enabled;

    @Value("${app.batch.spam-detection.batch-size:50}")
    private int batchSize;

    @Value("${app.batch.spam-detection.months-back:48}")
    private int monthsBack;

    @Value("${app.batch.spam-detection.version:5}")
    private int currentSpamDetectionVersion;

    /**
     * Scans every map that is public or was marked as spam by an automatic check, created in the last
     * months-back months and not yet scanned at the current version, and marks or clears it with the current
     * detection, the newest first. Raising app.batch.spam-detection.version makes the next run scan them all again.
     * Not transactional: a page of ids is read, then each map is loaded and classified in its own short
     * transaction, so at most one map's content is held in memory at a time.
     */
    public JobResult processPublicMapsSpamDetection() {
        if (!enabled) {
            logger.debug("Spam detection batch task is disabled");
            return new JobResult(0, 0);
        }

        final int safeBatchSize = resolveBatchSize();
        logger.info("Starting spam detection batch task for public maps created since {} months ago", monthsBack);

        // Calculate cutoff date (monthsBack months ago)
        java.util.Calendar cutoffDate = java.util.Calendar.getInstance();
        cutoffDate.add(java.util.Calendar.MONTH, -monthsBack);

        // Get total count for logging
        long totalMaps = getTotalMapsCount(cutoffDate);
        logger.info(
                "Starting spam detection for {} maps (public or automatically marked as spam) created since {} in batches of {} (current version: {})",
                totalMaps, cutoffDate.getTime(), safeBatchSize, currentSpamDetectionVersion);

        int processedCount = 0;
        int spamDetectedCount = 0;
        int lastId = Integer.MAX_VALUE;

        // The newest maps first, by descending id: the recent spam is marked even if the run is cut. Paging by id, not
        // by offset: a scanned map leaves the result set, so an offset would skip the maps that move up.
        while (true) {
            final BatchResult result;
            try {
                result = processBatch(cutoffDate, lastId, safeBatchSize);
            } catch (Exception e) {
                // The next run starts again from the newest map still needing a scan.
                throw new IllegalStateException("Spam detection stopped before map id " + lastId + ", with "
                        + processedCount + " maps processed and " + spamDetectedCount + " marked as spam", e);
            }
            if (result.processedCount == 0) {
                break; // No more maps to process
            }
            if (result.lastId >= lastId) {
                // Each page must move past the last id; stop rather than loop on the same maps.
                logger.warn("Spam detection batch made no progress below map id {}; stopping", lastId);
                break;
            }
            processedCount += result.processedCount;
            spamDetectedCount += result.spamDetectedCount;
            lastId = result.lastId;
            logger.debug("Processed batch down to map id {}, totalProcessed={}", lastId, processedCount);
        }

        logger.info("Spam detection batch task completed. Processed {} maps, marked {} as spam",
                processedCount, spamDetectedCount);
        return new JobResult(processedCount, spamDetectedCount);
    }

    /**
     * Scans the maps with an id lower than beforeId, up to batchSize of them.
     */
    public BatchResult processBatch(java.util.Calendar cutoffDate, int beforeId, int batchSize) {
        final List<Integer> ids = mindmapManager.findMindmapIdsNeedingSpamDetection(cutoffDate,
                currentSpamDetectionVersion, beforeId, batchSize);

        if (ids.isEmpty()) {
            return new BatchResult(0, 0, beforeId);
        }

        int processedCount = 0;
        int spamDetectedCount = 0;
        int lastId = beforeId;

        for (Integer id : ids) {
            lastId = Math.min(lastId, id);
            try {
                // The map's XML is lazy: it can only load inside a transaction. Loading and classifying in one
                // short transaction per map keeps memory bounded; a map whose content fails to load throws here
                // and keeps its current mark, instead of being recorded as scanned.
                final ScannedMap scanned = transactionTemplate.execute(status -> {
                    final Mindmap map = mindmapManager.getMindmapById(id);
                    if (map == null) {
                        return null; // Deleted since the page was read
                    }
                    try {
                        map.getXmlStr();
                    } catch (java.io.UnsupportedEncodingException e) {
                        throw new IllegalStateException("Cannot read the content of mindmap " + id, e);
                    }
                    return new ScannedMap(map, spamDetectionService.detectSpam(map, "batch_scan"));
                });
                if (scanned == null) {
                    continue;
                }
                final Mindmap mindmap = scanned.mindmap;
                final SpamDetectionResult spamResult = scanned.result;
                SpamStrategyType spamTypeCode = null;
                if (spamResult.isSpam()) {
                    // Get strategy name as enum
                    spamTypeCode = spamResult.getStrategyType();
                    spamDetectedCount++;
                    logger.warn("Marked mindmap '{}' (ID: {}) as spam with type: {}",
                            mindmap.getTitle(), mindmap.getId(), spamTypeCode);

                    // Track spam detection (null-safe)
                    metricsService.trackSpamDetection(mindmap, spamResult, "batch_scan");
                } else {
                    // No spam detected: clears a mark left by an older detector. A map that was made private when
                    // marked stays private; only its owner decides whether to publish it again.
                    logger.debug("No spam detected in mindmap '{}' (ID: {}) - updating version only",
                            mindmap.getTitle(), mindmap.getId());
                }

                // Always update spam info to track processing version
                String spamDescription = spamResult.isSpam() ? spamResult.getDetails() : null;
                final boolean saved = updateSpamInfo(mindmap, spamTypeCode, spamDescription);
                processedCount++;
                final String result = spamResult.isSpam() ? "spam" : "clean";
                metricsService.trackJobMapProcessed(JOB_NAME, saved ? result : "failed");
            } catch (Exception e) {
                // The map keeps its current state and is scanned again by the next run.
                logger.warn("Error scanning mindmap {} for spam: {}", id, e.getMessage(), e);
                processedCount++;
                metricsService.trackJobMapProcessed(JOB_NAME, "failed");
            }
        }

        return new BatchResult(processedCount, spamDetectedCount, lastId);
    }

    /**
     * Helper method to update spam info for a mindmap
     * Handles both new and existing MindmapSpamInfo entities
     *
     * @return false if it could not be saved: the next run scans the map again
     */
    protected boolean updateSpamInfo(Mindmap mindmap, @Nullable SpamStrategyType spamTypeCode,
            @Nullable String description) {
        try {
            // Avoid touching the lazy spamInfo association on Mindmap; only pass the ID to
            // the upsert
            MindmapSpamInfo spamInfo = new MindmapSpamInfo();
            spamInfo.setMindmapId(mindmap.getId());

            // Set spam detection status and version
            boolean isSpamDetected = (spamTypeCode != null);
            spamInfo.setSpamDetected(isSpamDetected);
            spamInfo.setSpamDetectionVersion(currentSpamDetectionVersion);

            // Set spam type code if provided (only when spam is detected)
            if (isSpamDetected) {
                spamInfo.setSpamTypeCode(spamTypeCode);
                spamInfo.setSpamDescription(description);
            } else {
                spamInfo.setSpamTypeCode(null);
                spamInfo.setSpamDescription(null);
            }

            mindmapManager.updateMindmapSpamInfo(spamInfo);
            return true;
        } catch (Exception updateException) {
            logger.debug("Failed to update spam info for mindmap '{}' (ID: {}): {}",
                    mindmap.getTitle(), mindmap.getId(), updateException.getMessage(), updateException);
            return false;
        }
    }

    private record ScannedMap(Mindmap mindmap, SpamDetectionResult result) {
    }

    /**
     * Result class for batch processing
     */
    public static class BatchResult {
        public final int processedCount;
        public final int spamDetectedCount;
        /** Lowest map id of the batch: the next batch goes on below it. */
        public final int lastId;

        public BatchResult(int processedCount, int spamDetectedCount) {
            this(processedCount, spamDetectedCount, 0);
        }

        public BatchResult(int processedCount, int spamDetectedCount, int lastId) {
            this.processedCount = processedCount;
            this.spamDetectedCount = spamDetectedCount;
            this.lastId = lastId;
        }
    }

    /**
     * Count the maps created since the cutoff date that still need a scan at the current version
     */
    public long getTotalMapsCount(java.util.Calendar cutoffDate) {
        return mindmapManager.countMindmapsNeedingSpamDetection(cutoffDate, currentSpamDetectionVersion);
    }

    /**
     * Check if the service is enabled
     */
    public boolean isEnabled() {
        return enabled;
    }

    /**
     * Get the batch size configuration
     */
    public int getBatchSize() {
        return clampBatchSize(false);
    }

    /**
     * Get the current spam detection version
     */
    public int getCurrentSpamDetectionVersion() {
        return currentSpamDetectionVersion;
    }

    private int resolveBatchSize() {
        return clampBatchSize(true);
    }

    private int clampBatchSize(boolean logAdjustments) {
        int normalized = batchSize;
        if (normalized < MIN_BATCH_SIZE) {
            if (logAdjustments) {
                logger.warn("Spam detection batch size {} is too small. Using minimum {}.", normalized, MIN_BATCH_SIZE);
            }
            normalized = MIN_BATCH_SIZE;
        }
        if (normalized > MAX_BATCH_SIZE) {
            if (logAdjustments) {
                logger.warn("Spam detection batch size {} exceeds safe limit {}. Using cap.", normalized,
                        MAX_BATCH_SIZE);
            }
            normalized = MAX_BATCH_SIZE;
        }
        return normalized;
    }
}
