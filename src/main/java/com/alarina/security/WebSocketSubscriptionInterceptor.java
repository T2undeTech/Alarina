package com.alarina.security;

import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.stereotype.Component;

/**
 * Inbound STOMP guard for the receive-only foundation (stages 1-3, before chat).
 *
 * <ul>
 *   <li>SUBSCRIBE is permitted ONLY to destinations under /user/queue/ - a
 *       client's own resolved user destinations. Raw /queue/, any /topic/, and
 *       everything else are denied. Spring already appends an unguessable session
 *       id to resolved /user destinations, so cross-user subscription is
 *       impossible by construction; this allow-list is explicit belt-and-braces
 *       on top.</li>
 *   <li>Every SEND frame is denied - to /app/** and to anything else. The socket
 *       is strictly receive-only until the chat stage enables client -> server
 *       messages, at which point SEND-enablement and the socket-outlives-token
 *       re-decision land together.</li>
 * </ul>
 *
 * <p>CONNECT, DISCONNECT, and other frames are unaffected. This is Option B: no
 * Spring Security messaging integration (so no CSRF token is required in the
 * STOMP CONNECT frame), with this explicit inbound allow-list instead. A denied
 * frame throws, which Spring surfaces to the client as a STOMP ERROR frame.
 */
@Component
public class WebSocketSubscriptionInterceptor implements ChannelInterceptor {

    private static final String ALLOWED_SUBSCRIBE_PREFIX = "/user/queue/";

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor headerAccessor = MessageHeaderAccessor.getAccessor(
                message, StompHeaderAccessor.class);

        if (headerAccessor == null || headerAccessor.getCommand() == null) {
            return message;
        }

        StompCommand command = headerAccessor.getCommand();

        if (StompCommand.SUBSCRIBE.equals(command)) {
            String destination = headerAccessor.getDestination();
            if (destination == null
                    || !destination.startsWith(ALLOWED_SUBSCRIBE_PREFIX)) {
                throw new IllegalArgumentException(
                        "Subscription denied: only personal queues are permitted.");
            }
        }

        if (StompCommand.SEND.equals(command)) {
            // Receive-only foundation: no client -> server messages until chat.
            throw new IllegalArgumentException(
                    "Sending is not permitted on this connection.");
        }

        return message;
    }
}