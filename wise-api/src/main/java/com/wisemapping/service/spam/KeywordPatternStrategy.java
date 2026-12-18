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

package com.wisemapping.service.spam;

import com.wisemapping.mindmap.model.MapModel;
import com.wisemapping.model.SpamStrategyType;
import org.springframework.beans.factory.annotation.Value;
// import org.springframework.stereotype.Component; // Disabled - strategy not active

import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

// @Component // Disabled - KeywordPattern strategy is disabled
public class KeywordPatternStrategy implements SpamDetectionStrategy {
    
    private final SpamContentExtractor contentExtractor;
    
    @Value("${app.batch.spam-detection.min-nodes-exemption:15}")
    private int minNodesExemption;

    // ".*" is bounded: unbounded, two of them in one pattern made a crafted topic take minutes.
    private static final List<Pattern> SPAM_PATTERNS = Arrays.asList(
        // Money and financial patterns
        Pattern.compile("\\$\\d+", Pattern.CASE_INSENSITIVE),
        Pattern.compile("\\d+%.{0,100}profit", Pattern.CASE_INSENSITIVE),
        Pattern.compile("\\d+k.{0,100}month", Pattern.CASE_INSENSITIVE),
        Pattern.compile("€\\d+|£\\d+|¥\\d+", Pattern.CASE_INSENSITIVE),
        
        // URL patterns (common spam domains)
        Pattern.compile("https?://[a-zA-Z0-9.-]+\\.(com|net|org|biz|info)", Pattern.CASE_INSENSITIVE),
        Pattern.compile("www\\.[a-zA-Z0-9.-]+\\.(com|net|org|biz|info)", Pattern.CASE_INSENSITIVE),
        Pattern.compile("bit\\.ly/|tinyurl\\.com/|t\\.co/", Pattern.CASE_INSENSITIVE),
        
        // Contact patterns
        Pattern.compile("whatsapp.{0,100}\\+\\d+", Pattern.CASE_INSENSITIVE),
        Pattern.compile("telegram.{0,100}@\\w+", Pattern.CASE_INSENSITIVE),
        Pattern.compile("email.{0,100}@[a-zA-Z0-9.-]+\\.[a-z]{2,}", Pattern.CASE_INSENSITIVE),
        Pattern.compile("call.{0,100}\\+?\\d{10,}", Pattern.CASE_INSENSITIVE),
        
        // Crypto patterns
        Pattern.compile("bitcoin|btc|ethereum|eth|crypto", Pattern.CASE_INSENSITIVE),
        Pattern.compile("wallet.{0,100}address", Pattern.CASE_INSENSITIVE),
        Pattern.compile("mining.{0,100}pool", Pattern.CASE_INSENSITIVE),
        
        // MLM/Business patterns
        Pattern.compile("join.{0,100}team", Pattern.CASE_INSENSITIVE),
        Pattern.compile("\\d+.{0,100}spots.{0,100}left", Pattern.CASE_INSENSITIVE),
        Pattern.compile("level.{0,100}\\d+", Pattern.CASE_INSENSITIVE),
        Pattern.compile("downline|upline", Pattern.CASE_INSENSITIVE),
        
        // Urgency patterns
        Pattern.compile("(limited|only).{0,100}\\d+.{0,100}(days?|hours?|minutes?)", Pattern.CASE_INSENSITIVE),
        Pattern.compile("expires?.{0,100}\\d+", Pattern.CASE_INSENSITIVE),
        Pattern.compile("act.{0,100}now|hurry.{0,100}up", Pattern.CASE_INSENSITIVE),
        
        // Guarantee patterns
        Pattern.compile("\\d+%.{0,100}guaranteed", Pattern.CASE_INSENSITIVE),
        Pattern.compile("no.{0,100}risk", Pattern.CASE_INSENSITIVE),
        Pattern.compile("money.{0,100}back", Pattern.CASE_INSENSITIVE)
    );

    public KeywordPatternStrategy(SpamContentExtractor contentExtractor) {
        this.contentExtractor = contentExtractor;
    }

    @Override
    public SpamDetectionResult detectSpam(SpamDetectionContext context) {
        if (context == null || context.getMindmap() == null || context.getMapModel() == null) {
            return SpamDetectionResult.notSpam();
        }

        MapModel mapModel = context.getMapModel();
        
        // Extract content from the parsed model
        final String content = contentExtractor.extractTextContent(mapModel, 
                                                                     context.getTitle(), 
                                                                     context.getDescription());
        if (content.trim().isEmpty()) {
            return SpamDetectionResult.notSpam();
        }
        
        // Check node count first - any mindmap with more than the configured threshold is considered legitimate content (not spam)
        int topicCount = mapModel.getTotalTopicCount();
        if (topicCount > minNodesExemption) {
            return SpamDetectionResult.notSpam();
        }
        
        final String lowerContent = content.toLowerCase();
        
        // Check for spam keywords
        long uniqueKeywordTypes = contentExtractor.countUniqueKeywordTypes(lowerContent);

        // Check for spam patterns
        long patternMatches = SPAM_PATTERNS.stream()
            .mapToLong(pattern -> pattern.matcher(content).results().count())
            .sum();

        // Consider spam if indicators are present
        boolean isSpam = uniqueKeywordTypes >= 2 || patternMatches >= 2 || 
                        (uniqueKeywordTypes >= 1 && patternMatches >= 1);
        
        if (isSpam) {
            String reason = getSpamReason(uniqueKeywordTypes, patternMatches);
            String details = String.format("UniqueKeywords: %d, Patterns: %d", 
                                          uniqueKeywordTypes, patternMatches);
            return SpamDetectionResult.spam(reason, details, getType());
        }
        
        return SpamDetectionResult.notSpam();
    }
    
    private String getSpamReason(long uniqueKeywordTypes, long patternMatches) {
        if (uniqueKeywordTypes >= 2) {
            return "Multiple spam keywords detected";
        } else if (patternMatches >= 2) {
            return "Multiple spam patterns detected";
        } else if (uniqueKeywordTypes >= 1 && patternMatches >= 1) {
            return "Mixed spam indicators detected";
        }
        return "Spam indicators detected";
    }

    @Override
    public SpamStrategyType getType() {
        return SpamStrategyType.KEYWORD_PATTERN;
    }
}