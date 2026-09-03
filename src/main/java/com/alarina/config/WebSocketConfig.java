package com.alarina.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

import com.alarina.security.WebSocketSubscriptionInterceptor;

/**
 * WebSocket foundation. Registers a single STOMP endpoint at /ws, restricted to
 * the application's own origin, and a simple in-memory broker that delivers to
 * per-user queues.
 *
 * <p>Security model:
 * <ul>
 *   <li>The /ws handshake is an ordinary HTTP upgrade carrying the alarina_jwt
 *       cookie, so it lands in the {@code @Order(2)} WebSecurityConfig chain
 *       (chain 1 scopes itself to /api/** and /actuator/**) and is authenticated
 *       by JwtAuthenticationFilter - full validation, including the token-version
 *       revocation check - before this endpoint is reached. Spring's default
 *       handshake handler binds the authenticated Principal to the socket
 *       session, so convertAndSendToUser(email, ...) routes to the right user.</li>
 *   <li>setAllowedOrigins is restricted to the app's own origin (from
 *       alarina.public-base-url) as the defence against Cross-Site WebSocket
 *       Hijacking: a cookie-bearing socket attempt from any other site is
 *       rejected at the handshake.</li>
 *   <li>No SockJS: modern browsers speak WebSocket natively; the fallback
 *       transports would only widen the surface.</li>
 *   <li>Only /queue is registered as a broker destination. /topic is
 *       deliberately never registered, so broadcast/topic routing is impossible,
 *       not merely unused. Per-user delivery uses the /user prefix +
 *       convertAndSendToUser.</li>
 *   <li>An inbound interceptor restricts SUBSCRIBE to the caller's own
 *       /user/queue/ destinations and denies all SEND frames (receive-only until
 *       chat).</li>
 * </ul>
 */
@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private final String publicBaseUrl;
    private final WebSocketSubscriptionInterceptor subscriptionInterceptor;

    public WebSocketConfig(
            @Value("${alarina.public-base-url}") String publicBaseUrl,
            WebSocketSubscriptionInterceptor subscriptionInterceptor) {
        this.publicBaseUrl = publicBaseUrl;
        this.subscriptionInterceptor = subscriptionInterceptor;
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        // Single endpoint, locked to the app's own origin. No SockJS.
        registry.addEndpoint("/ws")
                .setAllowedOrigins(publicBaseUrl);
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        // In-memory simple broker (single-JAR / single-VPS: no external broker).
        // /queue ONLY - /topic is never registered, so topic routing cannot exist.
        registry.enableSimpleBroker("/queue");
        // Client -> server messages (used by chat later) are prefixed /app.
        registry.setApplicationDestinationPrefixes("/app");
        // convertAndSendToUser(email, "/queue/...") resolves under this prefix.
        registry.setUserDestinationPrefix("/user");
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        // Enforce the SUBSCRIBE allow-list and total SEND denial on every
        // inbound client frame.
        registration.interceptors(subscriptionInterceptor);
    }
}