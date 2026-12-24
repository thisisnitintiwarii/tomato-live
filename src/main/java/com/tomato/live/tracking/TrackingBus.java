package com.tomato.live.tracking;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.transaction.event.TransactionalEventListener;

import java.nio.charset.StandardCharsets;

@Configuration
@Slf4j
public class TrackingBus {
    private static final String CHANNEL = "tomato:tracking";
    private final StringRedisTemplate redis;

    public TrackingBus(StringRedisTemplate redis) {
        this.redis = redis;
    }

    // Database events fire after commit. A Redis-only location ping has no SQL transaction.
    @TransactionalEventListener(fallbackExecution = true)
    public void publish(TrackingSignal signal) {
        try {
            redis.convertAndSend(CHANNEL,signal.key());
        } catch (DataAccessException ex) {
            log.warn("Tracking notification unavailable. Subscribers will refresh periodically.");
        }
    }

    @Bean
    RedisMessageListenerContainer trackingListener(RedisConnectionFactory factory, TrackingController tracking) {
        var listener = new RedisMessageListenerContainer();
        listener.setConnectionFactory(factory);
        listener.addMessageListener((message, pattern) ->
                tracking.changed(new String(message.getBody(), StandardCharsets.UTF_8)), new ChannelTopic(CHANNEL));
        return listener;
    }
}
