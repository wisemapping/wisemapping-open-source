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


package com.wisemapping.model;

import com.wisemapping.service.MapVersion;
import com.wisemapping.util.ZipUtils;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.io.UncheckedIOException;

/** The {@link MapVersion} of a content as the database keeps it, zipped. */
public final class ContentVersion {
    private ContentVersion() {
    }

    @NotNull
    public static String ofZipped(@NotNull byte[] zipped) {
        if (zipped.length == 0) {
            return MapVersion.of(zipped);
        }
        try {
            return MapVersion.of(ZipUtils.zipToBytes(zipped));
        } catch (IOException e) {
            throw new UncheckedIOException("The content of a map can not be unzipped", e);
        }
    }
}
