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

package com.wisemapping.rest;

import com.wisemapping.model.MapLayout;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.springframework.core.convert.converter.Converter;
import org.springframework.stereotype.Component;

/**
 * Reads a request parameter as a layout by its value in the map XML ("tree"), which is what clients
 * send, instead of by the name of the constant. An empty one is no layout; an unknown one is an
 * invalid parameter, answered with a 400 by GlobalExceptionHandler.
 */
@Component
public class MapLayoutConverter implements Converter<String, MapLayout> {

    @Override
    @Nullable
    public MapLayout convert(@NotNull String value) {
        return value.isEmpty() ? null : MapLayout.fromXmlValue(value);
    }
}
