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

package com.wisemapping.collaboration;

import org.jetbrains.annotations.NotNull;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.task.ThreadPoolTaskSchedulerBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.StompWebSocketEndpointRegistration;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketTransportRegistration;

import java.util.Arrays;

/**
 * STOMP over WebSocket at {@code /api/ws}, with Spring's in-memory broker: the rooms, and who receives
 * their messages, live in this instance of the API.
 */
@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {
    public static final String ENDPOINT = "/api/ws";

    private static final long HEARTBEAT_MS = 10_000;
    /**
     * The largest message a browser sends is an action: many topics pasted at once. A larger one closes the
     * connection, so browsers do not send it.
     */
    private static final int MAX_MESSAGE_BYTES = 512 * 1024;
    /** What may wait for a slow browser, before its connection is closed: several of the largest ones. */
    private static final int MAX_WAITING_BYTES = 4 * MAX_MESSAGE_BYTES;

    @Value("${app.security.corsAllowedOrigins:}")
    private String corsAllowedOrigins;

    @Autowired
    private StompSecurityInterceptor securityInterceptor;

    @Autowired
    @Lazy
    private TaskScheduler messageBrokerTaskScheduler;

    @Override
    public void registerStompEndpoints(@NotNull StompEndpointRegistry registry) {
        final StompWebSocketEndpointRegistration endpoint = registry.addEndpoint(ENDPOINT);
        // Without origins configured, only pages of the API's own origin can connect.
        if (!corsAllowedOrigins.isBlank()) {
            endpoint.setAllowedOrigins(Arrays.stream(corsAllowedOrigins.split(","))
                    .map(String::trim)
                    .toArray(String[]::new));
        }
        // A browser subscribes to a room's topic and then joins it: in the other order it could miss a
        // change made in between.
        registry.setPreserveReceiveOrder(true);
    }

    @Override
    public void configureMessageBroker(@NotNull MessageBrokerRegistry registry) {
        registry.enableSimpleBroker("/topic")
                .setHeartbeatValue(new long[]{HEARTBEAT_MS, HEARTBEAT_MS})
                .setTaskScheduler(messageBrokerTaskScheduler);
        registry.setApplicationDestinationPrefixes("/app");
        // Cursor positions that arrive out of order make the cursor jump back.
        registry.setPreservePublishOrder(true);
    }

    @Override
    public void configureClientInboundChannel(@NotNull ChannelRegistration registration) {
        registration.interceptors(securityInterceptor);
    }

    @Override
    public void configureWebSocketTransport(@NotNull WebSocketTransportRegistration registry) {
        registry.setMessageSizeLimit(MAX_MESSAGE_BYTES);
        registry.setSendBufferSizeLimit(MAX_WAITING_BYTES);
    }

    /**
     * The scheduler of the {@code @Scheduled} jobs. Spring Boot does not create it once there is another
     * one, such as the broker's, and the jobs would run on that: a long one would stop the heartbeats.
     */
    @Bean
    public ThreadPoolTaskScheduler taskScheduler(@NotNull ThreadPoolTaskSchedulerBuilder builder) {
        return builder.build();
    }
}
