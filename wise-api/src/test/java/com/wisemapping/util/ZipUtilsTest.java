/*
*    Copyright [2007-2026] [wisemapping]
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

package com.wisemapping.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ZipUtilsTest {

    private static final byte[] CONTENT = "<map version=\"tango\"><topic central=\"true\" text=\"ñ\"/></map>"
            .getBytes(StandardCharsets.UTF_8);

    @Test
    @DisplayName("What is zipped is read back the same")
    void roundTrip() throws IOException {
        assertArrayEquals(CONTENT, ZipUtils.zipToBytes(ZipUtils.bytesToZip(CONTENT)));
    }

    @Test
    @DisplayName("The zip does not depend on when it is made, so the same content gives the same bytes")
    void entryHasAFixedTime() throws IOException {
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(ZipUtils.bytesToZip(CONTENT)))) {
            assertEquals(LocalDateTime.of(2000, 1, 1, 0, 0), zip.getNextEntry().getTimeLocal());
        }
    }
}
