package com.example.project_management_app.security;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Bean;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

/**
 * Configures STOMP over SockJS with authenticated inbound messages, private
 * user destinations, ordered publication, and ten-second broker heartbeats.
 */
@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    /**
     * Authenticates STOMP connections and checks inbound destinations before handling messages.
     */
    @Autowired
    private WebSocketAuthInterceptor webSocketAuthInterceptor;

    /**
     * Enables topic and queue routing with ten-second heartbeats, application and
     * user destination prefixes, and preserved message publication order.
     *
     * @param config the STOMP message broker configuration
     */
    @Override
    public void configureMessageBroker(MessageBrokerRegistry config) {
        config.enableSimpleBroker("/topic", "/queue")
                .setTaskScheduler(stompHeartbeatScheduler())
                .setHeartbeatValue(new long[]{10000, 10000});
        config.setApplicationDestinationPrefixes("/app");
        config.setUserDestinationPrefix("/user");
        config.setPreservePublishOrder(true);
    }

    /**
     * Creates the single-thread scheduler used for broker heartbeat messages.
     *
     * @return the heartbeat scheduler with the STOMP thread-name prefix
     */
    @Bean
    public ThreadPoolTaskScheduler stompHeartbeatScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("stomp-heartbeat-");
        return scheduler;
    }

    /**
     * Registers the SockJS endpoint at {@code /ws} for the local frontend without
     * requiring a session cookie.
     *
     * @param registry the registry receiving the STOMP endpoint
     */
    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws")
                .setAllowedOriginPatterns("http://localhost:3000")
                .withSockJS()
                .setSessionCookieNeeded(false);
    }

    /**
     * Serializes inbound message handling through a single worker and installs
     * the authentication and destination-checking interceptor.
     *
     * @param registration the inbound client channel configuration
     */
    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.taskExecutor().corePoolSize(1).maxPoolSize(1);
        registration.interceptors(webSocketAuthInterceptor);
    }
}
