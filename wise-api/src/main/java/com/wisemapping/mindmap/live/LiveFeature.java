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

package com.wisemapping.mindmap.live;

import com.wisemapping.model.MapHash;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * An icon, a link, a note or the task of a topic: FeatureModel.ts and the classes that extend it, with the
 * same checks. The attributes keep the order they are saved in.
 */
public record LiveFeature(@NotNull String type, @NotNull Map<String, String> attributes) {
    static final String ICON = "icon";
    static final String EMOJI = "eicon";
    static final String LINK = "link";
    static final String NOTE = "note";
    static final String TASK = "task";

    /** As the browser reads it: after any space or control character. */
    private static final Pattern ALLOWED_PROTOCOLS = Pattern.compile("^[\\u0000-\\u0020]*(https?|mailto):",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern NUMBER = Pattern.compile("[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?");
    private static final Pattern DAY = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final String MAP_LINK = "map";
    private static final Pattern MAP_ID = Pattern.compile(MapHash.REGEX + "|[0-9]{1,10}");

    static boolean isSupported(@NotNull String type) {
        return switch (type) {
            case ICON, EMOJI, LINK, NOTE, TASK -> true;
            default -> false;
        };
    }

    /** Features a topic has one of at most. */
    boolean isSingle() {
        return isSingle(type);
    }

    static boolean isSingle(@NotNull String type) {
        return NOTE.equals(type) || LINK.equals(type) || TASK.equals(type);
    }

    /**
     * FeatureModelFactory.createModel.
     *
     * @throws IllegalArgumentException when it lacks what makes it one, as the editor does
     */
    @NotNull
    static LiveFeature of(@NotNull String type, @NotNull Map<String, String> given) {
        final Map<String, String> result = new LinkedHashMap<>();
        switch (type) {
            case ICON, EMOJI -> result.put("id", required(given.get("id"), type));
            case LINK -> putLink(result, given);
            case NOTE -> putNote(result, given);
            case TASK -> putTask(result, given);
            default -> throw new IllegalArgumentException("Unsupported feature type: " + type);
        }
        return new LiveFeature(type, result);
    }

    /**
     * LinkModel.ts. The url of a map of this server is made the hash of the map by the editor, which knows the
     * address. Those made before maps had one have its id.
     */
    private static void putLink(@NotNull Map<String, String> result, @NotNull Map<String, String> given) {
        final String url = required(given.get("url"), LINK);
        if (MAP_LINK.equals(given.get("urlType")) && MAP_ID.matcher(url).matches()) {
            result.put("url", url);
            result.put("urlType", MAP_LINK);
            return;
        }
        final String fixed = ALLOWED_PROTOCOLS.matcher(url).find() ? url : "http://" + url;
        result.put("url", fixed);
        result.put("urlType", fixed.contains("mailto:") ? "mail" : "url");
    }

    /** NoteModel.ts. */
    private static void putNote(@NotNull Map<String, String> result, @NotNull Map<String, String> given) {
        final String text = given.get("text");
        result.put("text", text == null || text.isEmpty() ? " " : text);
        final String contentType = given.get("contentType");
        if ("plain".equals(contentType) || "html".equals(contentType)) {
            result.put("contentType", contentType);
        }
    }

    /** TaskModel.ts. */
    private static void putTask(@NotNull Map<String, String> result, @NotNull Map<String, String> given) {
        final double progress = toNumber(given.get("progress"));
        final long percentage = Double.isFinite(progress) ? Math.round(Math.clamp(progress, 0d, 100d)) : 0;
        result.put("progress", String.valueOf(percentage));
        final String priority = given.get("priority");
        final double level = toNumber(priority);
        if (level >= 1 && level <= 9 && level == Math.rint(level)) {
            result.put("priority", priority);
        }
        final String due = given.get("due");
        if (due != null && isDay(due)) {
            result.put("due", due);
        }
    }

    private static boolean isDay(@NotNull String value) {
        if (!DAY.matcher(value).matches()) {
            return false;
        }
        try {
            LocalDate.parse(value);
            return true;
        } catch (DateTimeParseException e) {
            return false;
        }
    }

    /** {@code Number(value)}, NaN when it is not one. */
    private static double toNumber(@Nullable String value) {
        final String trimmed = value == null ? "" : value.strip();
        return NUMBER.matcher(trimmed).matches() ? Double.parseDouble(trimmed) : Double.NaN;
    }

    @NotNull
    private static String required(@Nullable String value, @NotNull String type) {
        if (value == null || value.isEmpty()) {
            throw new IllegalArgumentException("A " + type + " lacks its value");
        }
        return value;
    }
}
