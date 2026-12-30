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

import com.wisemapping.exceptions.UserRegistrationException;
import com.wisemapping.model.Account;
import com.wisemapping.model.Collaboration;
import com.wisemapping.model.Mindmap;
import org.slf4j.LoggerFactory;
import org.slf4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;
import org.springframework.web.util.HtmlUtils;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

@Service
public class NotificationService {
    final private static Logger logger = LoggerFactory.getLogger(NotificationService.class);
    @Autowired
    private MessageSource messageSource;

    @Autowired
    private MailerService mailerService;

    @Value("${app.site.ui-base-url:http://localhost:8080/}")
    private String baseUrl;

    public void newCollaboration(@NotNull Collaboration collaboration, @NotNull Mindmap mindmap, @NotNull Account user, @Nullable String message) {
        final Locale locale = LocaleContextHolder.getLocale();

        try {
            // Sent collaboration email ...
            final String formMail = mailerService.getServerSenderEmail();

            // Is the user already registered user ?.
            final String collabEmail = collaboration.getCollaborator().getEmail();

            // Build the URL with shared parameter to track shared link clicks
            final String mapEditUrl = getBaseUrl() + "/c/maps/" + mindmap.getHash() + "/edit?shared=true";

            // Build the subject ...
            final String subject = messageSource.getMessage("SHARE_MAP.EMAIL_SUBJECT", new Object[]{user.getFullName()}, locale);

            // Pre-render translated messages with parameters. The mail is HTML and the messages have tags: what the
            // user wrote (the title, the message) is escaped, or it would be markup sent from our address.
            final String title = htmlEscape(mindmap.getTitle());
            final String emailTitle = messageSource.getMessage("SHARE_MAP.EMAIL_TITLE", new Object[]{htmlEscape(mapEditUrl), title}, locale);
            final String emailClickToOpen = messageSource.getMessage("SHARE_MAP.EMAIL_CLICK_TO_OPEN", new Object[]{htmlEscape(mapEditUrl), title}, locale);
            final String emailMessageFrom = messageSource.getMessage("SHARE_MAP.EMAIL_MESSAGE_FROM", new Object[]{htmlEscape(user.getEmail())}, locale);
            final String emailAccountInfo = messageSource.getMessage("SHARE_MAP.EMAIL_ACCOUNT_INFO", null, locale);
            final String emailTeam = messageSource.getMessage("SHARE_MAP.EMAIL_TEAM", null, locale);

            // Fill template properties ...
            final Map<String, Object> model = new HashMap<>();
            model.put("mindmap", mindmap);
            model.put("ownerName", htmlEscape(user.getFirstname()));
            model.put("mapEditUrl", mapEditUrl);
            model.put("baseUrl", getBaseUrl());
            model.put("senderMail", htmlEscape(user.getEmail()));
            model.put("message", htmlEscape(message));
            model.put("doNotReplay", messageSource.getMessage("EMAIL.DO_NOT_REPLAY", new Object[]{mailerService.getSupportEmail()}, locale));
            
            // Add pre-rendered messages
            model.put("emailTitle", emailTitle);
            model.put("emailClickToOpen", emailClickToOpen);
            model.put("emailMessageFrom", emailMessageFrom);
            model.put("emailAccountInfo", emailAccountInfo);
            model.put("emailTeam", emailTeam);

            mailerService.sendEmail(formMail, collabEmail, subject, model, "newCollaboration.vm");
        } catch (Exception e) {
            logger.info(e.getMessage(), e);
        }

    }

    public void sendPasswordResetLink(@NotNull Account user, @NotNull String rawToken) {
        final Locale locale = LocaleContextHolder.getLocale();

        final String resetUrl = getBaseUrl() + "/c/reset-password?token=" + rawToken;
        final String mailSubject = messageSource.getMessage("RESET_PASSWORD.EMAIL_SUBJECT", null, locale);
        final String messageTitle = messageSource.getMessage("RESET_PASSWORD.EMAIL_TITLE", null, locale);
        final String messageBody = messageSource.getMessage("RESET_PASSWORD.EMAIL_BODY", new Object[]{resetUrl}, locale);

        sendTemplateMail(user, mailSubject, messageTitle, messageBody);
    }


    public void passwordChanged(@NotNull Account user) {
        final Locale locale = LocaleContextHolder.getLocale();

        final String mailSubject = messageSource.getMessage("PASSWORD_CHANGED.EMAIL_SUBJECT", null, locale);
        final String messageTitle = messageSource.getMessage("PASSWORD_CHANGED.EMAIL_TITLE", null, locale);
        final String messageBody = messageSource.getMessage("PASSWORD_CHANGED.EMAIL_BODY", null, locale);

        sendTemplateMail(user, mailSubject, messageTitle, messageBody);
    }

    public void newAccountCreated(@NotNull Account user) {
        final Locale locale = LocaleContextHolder.getLocale();

        final String mailSubject = messageSource.getMessage("REGISTRATION.EMAIL_SUBJECT", null, locale);
        final String messageTitle = messageSource.getMessage("REGISTRATION.EMAIL_TITLE", null, locale);
        final String messageBody = messageSource.getMessage("REGISTRATION.EMAIL_BODY", new Object[]{getBaseUrl()}, locale);
        sendTemplateMail(user, mailSubject, messageTitle, messageBody);
    }

    private void sendTemplateMail(@NotNull Account user, @NotNull String mailSubject, @NotNull String messageTitle, @NotNull String messageBody) {
        final Locale locale = LocaleContextHolder.getLocale();

        try {
            final Map<String, Object> model = new HashMap<>();
            model.put("firstName", htmlEscape(user.getFirstname()));
            model.put("messageTitle", messageTitle);
            model.put("messageBody", messageBody);
            model.put("baseUrl", getBaseUrl());
            model.put("support-email", mailerService.getSupportEmail());
            model.put("doNotReplay", messageSource.getMessage("EMAIL.DO_NOT_REPLAY", new Object[]{mailerService.getSupportEmail()}, locale));

            // To resolve resources on templates ...
            model.put("noArg", new Object[]{});
            model.put("messages", messageSource);
            model.put("locale", locale);

            logger.debug("Email properties->" + model);
            mailerService.sendEmail(mailerService.getServerSenderEmail(), user.getEmail(), mailSubject, model, "baseLayout.vm");
        } catch (Exception e) {
            logger.info(e.getMessage(), e);
        }
    }



    public void sendRegistrationEmail(@NotNull Account user) throws UserRegistrationException {
        final Locale locale = LocaleContextHolder.getLocale();
        
        try {
            final Map<String, Object> model = new HashMap<>();
            
            // Build the activation URL
            final String activationUrl = getBaseUrl() + "/c/activation?code=" + user.getActivationCode();
            model.put("emailcheck", activationUrl);
            model.put("email", user.getEmail());
            model.put("baseUrl", getBaseUrl());
            
            // Pre-render translated messages with parameters
            final String emailTitle = messageSource.getMessage("CONFIRMATION.EMAIL_TITLE", null, locale);
            final String emailIntro = messageSource.getMessage("CONFIRMATION.EMAIL_INTRO", null, locale);
            final String emailError = messageSource.getMessage("CONFIRMATION.EMAIL_ERROR", null, locale);
            final String emailLinkHelp = messageSource.getMessage("CONFIRMATION.EMAIL_LINK_HELP", null, locale);
            final String emailSupport = messageSource.getMessage("CONFIRMATION.EMAIL_SUPPORT", new Object[]{mailerService.getSupportEmail()}, locale);
            final String emailTeam = messageSource.getMessage("SHARE_MAP.EMAIL_TEAM", null, locale);
            
            model.put("emailTitle", emailTitle);
            model.put("emailIntro", emailIntro);
            model.put("emailError", emailError);
            model.put("emailLinkHelp", emailLinkHelp);
            model.put("emailSupport", emailSupport);
            model.put("emailTeam", emailTeam);
            
            // To resolve resources on templates (for any remaining dynamic content)
            model.put("noArg", new Object[]{});
            model.put("messages", messageSource);
            model.put("locale", locale);
            
            // Get the subject from messages
            final String subject = messageSource.getMessage("CONFIRMATION.EMAIL_SUBJECT", null, locale);
            
            logger.debug("Sending activation email (userId={}) with URL: {}", user.getId(), activationUrl);
            mailerService.sendEmail(mailerService.getServerSenderEmail(), user.getEmail(), subject, model, "confirmationMail.vm");
        } catch (Exception e) {
            logger.error("Error sending registration email (userId={})", user.getId(), e);
            throw new UserRegistrationException(
                "An unexpected error occurred during registration. Please try again. If the problem persists, contact support.",
                e
            );
        }
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public void setMessageSource(MessageSource messageSource) {
        this.messageSource = messageSource;
    }


    /** For what a user wrote, in an HTML mail. */
    @Nullable
    private static String htmlEscape(@Nullable String text) {
        return text != null ? HtmlUtils.htmlEscape(text) : null;
    }
}
