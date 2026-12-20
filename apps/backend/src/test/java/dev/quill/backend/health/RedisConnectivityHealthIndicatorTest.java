package dev.quill.backend.health;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Status;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;

class RedisConnectivityHealthIndicatorTest {

    @Test
    void shouldReturnUpWhenRedisRespondsPong() {
        RedisConnectionFactory factory = mock(RedisConnectionFactory.class);
        RedisConnection connection = mock(RedisConnection.class);
        when(factory.getConnection()).thenReturn(connection);
        when(connection.ping()).thenReturn("PONG");

        var indicator = new RedisConnectivityHealthIndicator(factory);
        var health = indicator.health();

        assertEquals(Status.UP, health.getStatus());
        assertEquals("PONG", health.getDetails().get("ping"));
    }

    @Test
    void shouldReturnDownWhenRedisThrows() {
        RedisConnectionFactory factory = mock(RedisConnectionFactory.class);
        when(factory.getConnection()).thenThrow(new IllegalStateException("Connection refused"));

        var indicator = new RedisConnectivityHealthIndicator(factory);
        var health = indicator.health();

        assertEquals(Status.DOWN, health.getStatus());
    }
}
