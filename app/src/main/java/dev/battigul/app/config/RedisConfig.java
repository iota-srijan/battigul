package dev.battigul.app.config;

import io.lettuce.core.ClientOptions;
import io.lettuce.core.SocketOptions;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;

import java.time.Duration;

@Configuration
class RedisConfig {

    /**
     * Redis is a helper, so a broken Redis must fail fast and never make callers wait. By default the client would
     * queue commands while disconnected, which turns a Redis crash into a slow app.
     */
    static ClientOptions failFast() {
        return ClientOptions.builder()
                .autoReconnect(true)
                .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
                .socketOptions(SocketOptions.builder().connectTimeout(Duration.ofMillis(500)).build())
                .build();
    }

    @Bean
    LettuceConnectionFactory redisConnectionFactory(BattiGulProperties props) {
        LettuceClientConfiguration client = LettuceClientConfiguration.builder()
                .commandTimeout(Duration.ofMillis(500))
                .shutdownTimeout(Duration.ZERO)
                .clientOptions(failFast())
                .build();
        return new LettuceConnectionFactory(
                new RedisStandaloneConfiguration(props.redis().host(), props.redis().port()), client);
    }
}
