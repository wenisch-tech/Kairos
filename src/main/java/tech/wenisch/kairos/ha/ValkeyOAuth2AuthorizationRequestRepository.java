package tech.wenisch.kairos.ha;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.serializer.JdkSerializationRedisSerializer;
import org.springframework.security.oauth2.client.web.AuthorizationRequestRepository;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.stereotype.Component;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;

/**
 * Keeps the OIDC login state in Valkey so the callback can reach any replica, not only the one that started the
 * login. Entries expire after five minutes and are consumed on first use.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "kairos.ha.enabled", havingValue = "true")
public class ValkeyOAuth2AuthorizationRequestRepository implements AuthorizationRequestRepository<OAuth2AuthorizationRequest> {

    private static final Duration REQUEST_TTL = Duration.ofMinutes(5);

    private final StringRedisTemplate redis;
    private final KairosHaProperties properties;
    private final JdkSerializationRedisSerializer serializer = new JdkSerializationRedisSerializer();

    public ValkeyOAuth2AuthorizationRequestRepository(StringRedisTemplate redis, KairosHaProperties properties) {
        this.redis = redis;
        this.properties = properties;
    }

    @Override
    public OAuth2AuthorizationRequest loadAuthorizationRequest(HttpServletRequest request) {
        String state = state(request);
        return state == null ? null : decode(redis.opsForValue().get(key(state)));
    }

    @Override
    public void saveAuthorizationRequest(OAuth2AuthorizationRequest authorizationRequest,
                                         HttpServletRequest request, HttpServletResponse response) {
        if (authorizationRequest == null) {
            removeAuthorizationRequest(request, response);
            return;
        }
        byte[] bytes = serializer.serialize(authorizationRequest);
        redis.opsForValue().set(key(authorizationRequest.getState()),
                Base64.getEncoder().encodeToString(bytes), REQUEST_TTL);
    }

    @Override
    public OAuth2AuthorizationRequest removeAuthorizationRequest(HttpServletRequest request,
                                                                HttpServletResponse response) {
        String state = state(request);
        return state == null ? null : decode(redis.opsForValue().getAndDelete(key(state)));
    }

    private OAuth2AuthorizationRequest decode(String encoded) {
        if (encoded == null) {
            return null;
        }
        try {
            Object value = serializer.deserialize(Base64.getDecoder().decode(encoded.getBytes(StandardCharsets.US_ASCII)));
            return value instanceof OAuth2AuthorizationRequest authorizationRequest ? authorizationRequest : null;
        } catch (RuntimeException ex) {
            log.warn("Ignoring unreadable OIDC login state: {}", ex.getMessage());
            return null;
        }
    }

    private String key(String state) {
        return properties.key("oidc:" + state);
    }

    private static String state(HttpServletRequest request) {
        String state = request.getParameter("state");
        return state == null || state.isBlank() ? null : state;
    }
}
