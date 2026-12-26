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
import com.wisemapping.mindmap.model.Topic;
import com.wisemapping.mindmap.parser.MindmapParser;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns a map into the tokens the spam classifier reads. The same code runs when the model is trained
 * ({@link SpamModelTrainer}) and when a map is checked ({@link NlpSpamStrategy}), so the two always agree:
 * change it and the model must be trained again.
 * <p>
 * Tokens: lower-case words of the title, description, topic texts and notes; a {@code __host_<host>} token
 * for every link (topic links, links in notes and addresses written in the text); numbers reduced to their
 * shape ({@code __num__}, or {@code __num7__} for 7 digits or more, as in phone numbers); and a few counts
 * (links, distinct hosts, topics) put in buckets.
 */
public final class SpamTextFeatures {

    static final int MAX_TOKENS = 3000;

    private static final Pattern URL = Pattern.compile("(?i)\\b(?:https?://|www\\.)[^\\s<>\"'()\\[\\]]+");
    private static final Pattern HOST = Pattern.compile("(?i)^(?:[a-z][a-z0-9+.-]*://)?(?:[^@/]*@)?(?:www\\.)?([^/:?#\\s]+)");
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{M}\\p{N}]+");

    private SpamTextFeatures() {
    }

    @NotNull
    public static String[] tokens(@Nullable String title, @Nullable String description, @NotNull MapModel model) {
        final StringBuilder text = new StringBuilder();
        final List<String> hosts = new ArrayList<>();
        append(text, title);
        append(text, description);

        final List<Topic> topics = model.getAllTopics();
        for (Topic topic : topics) {
            append(text, plain(topic.getText()));
            final String note = topic.getNote();
            if (note != null && !note.isBlank()) {
                if (note.indexOf('<') >= 0) {
                    for (Element anchor : Jsoup.parse(note).select("a[href]")) {
                        addHost(hosts, anchor.attr("href"));
                    }
                }
                append(text, plain(note));
            }
            addHost(hosts, topic.getLinkUrl());
        }

        final Matcher urls = URL.matcher(text);
        final StringBuilder words = new StringBuilder(text.length());
        int last = 0;
        while (urls.find()) {
            addHost(hosts, urls.group());
            words.append(text, last, urls.start()).append(' ');
            last = urls.end();
        }
        words.append(text, last, text.length());

        final List<String> out = new ArrayList<>();
        final Matcher word = WORD.matcher(words.toString().toLowerCase(Locale.ROOT));
        while (word.find() && out.size() < MAX_TOKENS) {
            final String w = word.group();
            if (isDigits(w)) {
                out.add(w.length() >= 7 ? "__num7__" : "__num__");
            } else {
                out.add(w);
            }
        }
        for (String host : hosts) {
            out.add("__host_" + host);
        }
        out.add("__links_" + Math.min(hosts.size(), 5));
        out.add("__hosts_" + Math.min(new HashSet<>(hosts).size(), 5));
        final int count = topics.size();
        out.add("__topics_" + (count <= 1 ? "1" : count <= 5 ? "2-5" : count <= 20 ? "6-20" : "21+"));
        return out.size() > MAX_TOKENS ? out.subList(0, MAX_TOKENS).toArray(new String[0]) : out.toArray(new String[0]);
    }

    /**
     * The host of a link, lower case and without "www.", or null if the text has none.
     */
    @Nullable
    static String host(@Nullable String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        final Matcher m = HOST.matcher(url.trim());
        if (!m.find()) {
            return null;
        }
        String host = m.group(1).toLowerCase(Locale.ROOT);
        while (host.endsWith(".")) {
            host = host.substring(0, host.length() - 1);
        }
        return host.isEmpty() || host.indexOf('.') < 0 ? null : host;
    }

    private static void addHost(@NotNull List<String> hosts, @Nullable String url) {
        final String host = host(url);
        if (host != null) {
            hosts.add(host);
        }
    }

    @Nullable
    private static String plain(@Nullable String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.indexOf('<') >= 0 || value.indexOf('&') >= 0 ? MindmapParser.extractPlainTextContent(value) : value;
    }

    private static void append(@NotNull StringBuilder text, @Nullable String value) {
        if (value != null && !value.isBlank()) {
            text.append(value).append('\n');
        }
    }

    private static boolean isDigits(@NotNull String w) {
        for (int i = 0; i < w.length(); i++) {
            if (!Character.isDigit(w.charAt(i))) {
                return false;
            }
        }
        return true;
    }
}
