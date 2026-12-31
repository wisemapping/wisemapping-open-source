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
package com.wisemapping.config;

import com.wisemapping.collaboration.WebSocketConfig;
import com.wisemapping.filter.JwtAuthenticationFilter;
import com.wisemapping.security.OAuth2AuthenticationSuccessHandler;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.jetbrains.annotations.NotNull;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpMethod;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.core.task.TaskExecutor;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import com.wisemapping.model.Account;
import com.wisemapping.security.Utils;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.i18n.AcceptHeaderLocaleResolver;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static org.springframework.security.config.Customizer.withDefaults;

@SpringBootApplication(scanBasePackages = "com.wisemapping")
@Import({
        com.wisemapping.config.common.JPAConfig.class,
        com.wisemapping.config.common.SecurityConfig.class,
        com.wisemapping.config.common.Resilience4jConfig.class
})
@EnableScheduling
@EnableAsync
@Configuration
// Deliberately NOT @EnableWebMvc. That annotation registers
// WebMvcConfigurationSupport, which makes Spring Boot's WebMvcAutoConfiguration
// back off entirely: no spring.mvc.* property can be bound and no static resource
// handling is registered. Implementing WebMvcConfigurer, as below for CORS, is the
// supported way to customise MVC while keeping the auto-configuration.
//
// @EnableWebSecurity is also absent on purpose: config.common.SecurityConfig,
// imported above, already declares it.
public class AppConfig implements WebMvcConfigurer {

    @Value("${app.api.http-basic-enabled:false}")
    private boolean enableHttpBasic;

    @Value("${app.security.corsAllowedOrigins:}")
    private String corsAllowedOrigins;

    @Value("${app.site.ui-base-url:}")
    private String uiBaseUrl;

    @Autowired
    private JwtAuthenticationFilter jwtAuthenticationFilter;

    @Autowired(required = false)
    private OAuth2AuthenticationSuccessHandler oauth2AuthenticationSuccessHandler;

    @Autowired
    private AuthenticationProvider dbAuthenticationProvider;

    @Autowired(required = false)
    private ClientRegistrationRepository clientRegistrationRepository;

    @Bean
    public com.wisemapping.security.ChatGptOAuth2AuthorizationRequestResolver chatGptOAuth2AuthorizationRequestResolver() {
        if (clientRegistrationRepository != null) {
            return new com.wisemapping.security.ChatGptOAuth2AuthorizationRequestResolver(clientRegistrationRepository);
        }
        return null;
    }

    @Bean
    @org.springframework.core.annotation.Order(1)
    SecurityFilterChain restApiSecurityFilterChain(@NotNull final HttpSecurity http) throws Exception {
        http
                .securityMatcher("/api/**")
                .cors(Customizer.withDefaults())
                .csrf(AbstractHttpConfigurer::disable)
                // API responses are data read by scripts, never pages. Map documents carry user
                // XML, and a browser opening one directly would run any XHTML <script> in it on
                // the app's origin (where the session cookie lives); a sandbox with no sources
                // keeps such a document inert. fetch()/XHR callers are unaffected.
                .headers(headers -> headers
                        .contentSecurityPolicy(csp -> csp
                                .policyDirectives("default-src 'none'; frame-ancestors 'none'; sandbox")))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authenticationProvider(dbAuthenticationProvider)
                .addFilterAfter(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .requestMatchers("/api/restful/authenticate").permitAll()
                        .requestMatchers("/api/restful/users", "/api/restful/users/").permitAll()
                        .requestMatchers("/api/restful/app/config").permitAll()
                        .requestMatchers("/api/restful/maps/legacy/*").permitAll()
                        .requestMatchers("/api/restful/maps/*/metadata").permitAll()
                        .requestMatchers("/api/restful/maps/*/document/xml").permitAll()
                        .requestMatchers("/api/restful/maps/*/document/xml-pub").permitAll()
                        .requestMatchers("/api/restful/maps/*/document/preview").permitAll()
                        .requestMatchers("/api/restful/users/resetPassword").permitAll()
                        .requestMatchers("/api/restful/users/resetPasswordToken").permitAll()
                        .requestMatchers("/api/restful/users/activation").permitAll()
                        .requestMatchers("/api/restful/logout").permitAll()
                        // Browsers can not send the token with a WebSocket handshake: it comes in the
                        // first STOMP frame, which StompSecurityInterceptor checks.
                        .requestMatchers(WebSocketConfig.ENDPOINT).permitAll()
                        .requestMatchers("/api/restful/admin/**").hasAnyRole("ADMIN")
                        .requestMatchers("/**").hasAnyRole("USER", "ADMIN")
                        .anyRequest().authenticated())
                .exceptionHandling(exception -> exception
                        .authenticationEntryPoint((request, response, authException) -> {
                            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                            response.setContentType("application/json");
                            response.getWriter().write("{\"msg\":\"Unauthorized\"}");
                        }));

        // Http basic is mainly used by automation tests.
        if (enableHttpBasic) {
            http.httpBasic(withDefaults());
        }

        return http.build();
    }

    @Bean
    @org.springframework.core.annotation.Order(2)
    SecurityFilterChain webSecurityFilterChain(@NotNull final HttpSecurity http) throws Exception {
        http
                .cors(Customizer.withDefaults())
                .securityMatcher("/**")
                .authenticationProvider(dbAuthenticationProvider)
                .addFilterAfter(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .requestMatchers("/error").permitAll()
                        .requestMatchers("/login/oauth2/**").permitAll()
                        .requestMatchers("/oauth2/**").permitAll()
                        .requestMatchers("/**").hasAnyRole("USER", "ADMIN")
                        .anyRequest().authenticated())
                .exceptionHandling(exception -> exception
                        .authenticationEntryPoint((request, response, authException) -> {
                            // For non-API endpoints, let OAuth2 handle it or default behavior
                            // We don't need the API specific 401 JSON response here usually,
                            // but we can keep the default which might redirect to login page if we had one,
                            // or 401 if not.
                            // Given the previous config had a custom entry point that handled "else",
                            // we can revert to default or simple error.
                            response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
                        }))
                .logout(logout -> logout.permitAll()
                        .logoutSuccessHandler((request, response, authentication) -> {
                            response.setStatus(HttpServletResponse.SC_OK);
                        }))
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED))
                .headers(headers -> headers
                        // Content Security Policy for HTML content
                        .contentSecurityPolicy(csp -> csp
                                .policyDirectives(
                                        "default-src 'self'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; img-src 'self' data: https:; font-src 'self'; connect-src 'self'; frame-ancestors 'none';"))
                        // Prevent MIME type sniffing
                        .contentTypeOptions(Customizer.withDefaults())
                        // Prevent clickjacking
                        .frameOptions(frameOptions -> frameOptions.deny())
                        // HSTS (HTTP Strict Transport Security)
                        .httpStrictTransportSecurity(hsts -> hsts
                                .maxAgeInSeconds(31536000))
                        // Referrer Policy
                        .referrerPolicy(referrerPolicy -> referrerPolicy
                                .policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN))
                        // Custom headers
                        .addHeaderWriter((request, response) -> response.setHeader("Server", "WiseMapping")));

        // Only configure OAuth2 login if at least one registration is defined
        boolean isOAuth2Enabled = (oauth2AuthenticationSuccessHandler != null) &&
                (clientRegistrationRepository != null);
        if (isOAuth2Enabled) {
            var chatGptResolver = chatGptOAuth2AuthorizationRequestResolver();
            http.oauth2Login(oauth2 -> oauth2
                    .authorizationEndpoint(authorization -> {
                        if (chatGptResolver != null) {
                            authorization.authorizationRequestResolver(chatGptResolver);
                        }
                    })
                    .successHandler(oauth2AuthenticationSuccessHandler)
                    .failureHandler((request, response, exception) -> {
                        // Redirect to frontend with error
                        response.sendRedirect(uiBaseUrl + "/c/login?error=oauth_failed");
                    }));
        }

        return http.build();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        if (!corsAllowedOrigins.isEmpty()) {
            CorsConfiguration config = new CorsConfiguration();
            config.setAllowedOrigins(Arrays.stream(corsAllowedOrigins.split(","))
                    .map(String::trim)
                    .toList());
            config.setAllowedHeaders(List.of("*"));
            config.setAllowedMethods(List.of("*"));
            config.setExposedHeaders(List.of("*"));
            config.setMaxAge(3600L);
            source.registerCorsConfiguration("/api/**", config);
        }
        return source;
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        if (!corsAllowedOrigins.isEmpty()) {
            // Split comma-separated origins and trim whitespace
            String[] origins = corsAllowedOrigins.split(",");
            for (int i = 0; i < origins.length; i++) {
                origins[i] = origins[i].trim();
            }

            registry.addMapping("/api/**")
                    .exposedHeaders("*")
                    .allowedHeaders("*")
                    .allowedMethods("*")
                    .allowedOrigins(origins)
                    .maxAge(3600);
        }
    }

    @Bean(name = "taskExecutor")
    @Primary
    public TaskExecutor taskExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        // Limit to single thread to prevent parallel execution and reduce memory
        // pressure
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(100);
        executor.setKeepAliveSeconds(10);
        executor.setThreadNamePrefix("AsyncTask-");
        executor.setAllowCoreThreadTimeOut(true);
        // Use CallerRunsPolicy to prevent task rejection and provide backpressure
        // This will cause the calling thread to execute the task if queue is full
        executor.setRejectedExecutionHandler(new java.util.concurrent.ThreadPoolExecutor.CallerRunsPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        executor.initialize();
        return executor;
    }

    /**
     * The sweep of the bucket, on a thread of its own: on that of the other jobs it waited for a move or a release of
     * the map contents, which last hours, and the objects discarded meanwhile piled up.
     */
    @Bean(name = com.wisemapping.scheduler.BatchJobRunner.SWEEP_EXECUTOR)
    public TaskExecutor mapContentSweepExecutor() {
        final ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(10);
        executor.setKeepAliveSeconds(10);
        executor.setThreadNamePrefix("MapContentSweep-");
        executor.setAllowCoreThreadTimeOut(true);
        executor.setRejectedExecutionHandler(new java.util.concurrent.ThreadPoolExecutor.CallerRunsPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        executor.initialize();
        return executor;
    }

    @Bean
    @Primary
    public LocaleResolver customLocaleResolver() {
        return new AcceptHeaderLocaleResolver() {
            @Override
            public @NotNull Locale resolveLocale(@NotNull HttpServletRequest request) {
                final Account user = Utils.getUser();
                Locale result;
                if (user != null && user.getLocale() != null) {
                    String locale = user.getLocale();
                    final String locales[] = locale.split("_");

                    Locale.Builder builder = new Locale.Builder().setLanguage(locales[0]);
                    if (locales.length > 1) {
                        builder.setRegion(locales[1]);
                    }
                    result = builder.build();
                } else {
                    result = super.resolveLocale(request);
                }
                return result;
            }
        };
    }
}
