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

package com.wisemapping.validator;

import com.wisemapping.exceptions.ValidationException;
import com.wisemapping.model.Constants;
import com.wisemapping.model.Mindmap;
import com.wisemapping.model.Account;
import com.wisemapping.service.MindmapService;
import com.wisemapping.view.MindMapInfoBean;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.Errors;
import org.springframework.validation.ValidationUtils;
import org.springframework.validation.Validator;

public class MapInfoValidator implements Validator {


    private MindmapService mindmapService;

    public boolean supports(final Class clazz) {
        return clazz.equals(MindMapInfoBean.class);
    }

    public MapInfoValidator() {

    }

    public MapInfoValidator(@NotNull MindmapService service) {
        this.mindmapService = service;
    }

    public void validate(Object obj, @NotNull Errors errors) {
        final Mindmap map = (Mindmap) obj;


        if (map == null) {
            errors.rejectValue("map", "error.not-specified", null, "Value required.");
        } else {

            final String title = map.getTitle();
            final String desc = map.getDescription();
            validateMapInfo(errors, title, desc);
        }

    }

    protected void validateMapInfo(Errors errors, String title, String desc) {
        ValidationUtils.rejectIfEmptyOrWhitespace(errors, "title", Messages.FIELD_REQUIRED);


        if (title != null && title.length() > 0) {
            rejectLongTitle(errors, title);
            if (!errors.hasFieldErrors("title")) {
                // Map already exists ?
                final MindmapService service = this.getMindmapService();
                final Account user = com.wisemapping.security.Utils.getUser();
                final Mindmap mindMap = service.getMindmapByTitle(title, user);
                if (mindMap != null) {
                    errors.rejectValue("title", Messages.MAP_TITLE_ALREADY_EXISTS);
                }
            }
        }
        rejectLongDescription(errors, desc);
    }

    /** For the changes of the title alone, to call before the map is modified. */
    public static void checkTitle(@Nullable String title) throws ValidationException {
        final Errors errors = new BeanPropertyBindingResult(new Mindmap(), "");
        rejectLongTitle(errors, title);
        if (errors.hasErrors()) {
            throw new ValidationException(errors);
        }
    }

    /** For the changes of the description alone, to call before the map is modified. */
    public static void checkDescription(@Nullable String description) throws ValidationException {
        final Errors errors = new BeanPropertyBindingResult(new Mindmap(), "");
        rejectLongDescription(errors, description);
        if (errors.hasErrors()) {
            throw new ValidationException(errors);
        }
    }

    private static void rejectLongTitle(@NotNull Errors errors, @Nullable String title) {
        ValidatorUtils.rejectIfExceeded(errors,
                "title",
                "The title must have less than " + Constants.MAX_MAP_NAME_LENGTH + " characters.",
                title,
                Constants.MAX_MAP_NAME_LENGTH);
    }

    private static void rejectLongDescription(@NotNull Errors errors, @Nullable String desc) {
        ValidatorUtils.rejectIfExceeded(errors,
                "description",
                "The description must have less than " + Constants.MAX_MAP_DESCRIPTION_LENGTH + " characters.",
                desc,
                Constants.MAX_MAP_DESCRIPTION_LENGTH);
    }

    public MindmapService getMindmapService() {
        return mindmapService;
    }

    public void setMindmapService(MindmapService mindmapService) {
        this.mindmapService = mindmapService;
    }
}