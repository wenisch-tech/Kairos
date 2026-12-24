package tech.wenisch.kairos.ha;

import java.util.ArrayList;
import java.util.List;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;
import tech.wenisch.kairos.service.CheckAuditEntry;
import tools.jackson.databind.json.JsonMapper;

/** The "recent checks" list in Valkey, so every replica shows the checks of all replicas. */
@Slf4j
@Component
@ConditionalOnProperty(name = "kairos.ha.enabled", havingValue = "true")
public class ValkeyCheckAuditStore {

    private final StringRedisTemplate redis;
    private final String key;
    private final JsonMapper mapper = JsonMapper.builder().build();

    public ValkeyCheckAuditStore(StringRedisTemplate redis, KairosHaProperties properties) {
        this.redis = redis;
        this.key = properties.key("check-audit");
    }

    public void add(CheckAuditEntry entry, int maxEntries) {
        redis.opsForList().leftPush(key, mapper.writeValueAsString(entry));
        redis.opsForList().trim(key, 0, maxEntries - 1L);
    }

    public List<CheckAuditEntry> latest(int maxEntries) {
        List<String> raw = redis.opsForList().range(key, 0, maxEntries - 1L);
        List<CheckAuditEntry> entries = new ArrayList<>();
        if (raw == null) {
            return entries;
        }
        for (String json : raw) {
            try {
                entries.add(mapper.readValue(json, CheckAuditEntry.class));
            } catch (RuntimeException ex) {
                log.debug("Skipping unreadable check audit entry: {}", ex.getMessage());
            }
        }
        return entries;
    }
}
