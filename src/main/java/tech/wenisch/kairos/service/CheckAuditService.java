package tech.wenisch.kairos.service;

import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import lombok.extern.slf4j.Slf4j;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.ha.ValkeyCheckAuditStore;

/**
 * The last checks, newest first. With high availability the list lives in Valkey so that every replica shows the
 * checks of all replicas; if Valkey cannot be reached the replica falls back to its own entries.
 */
@Service
@Slf4j
public class CheckAuditService {

    private static final int MAX_ENTRIES = 200;

    private final ApplicationTimeService applicationTimeService;
    private final Deque<CheckAuditEntry> entries = new ArrayDeque<>();

    private final ValkeyCheckAuditStore sharedStore;

    public CheckAuditService(ApplicationTimeService applicationTimeService) {
        this(applicationTimeService, (ValkeyCheckAuditStore) null);
    }

    @Autowired
    public CheckAuditService(ApplicationTimeService applicationTimeService,
                             ObjectProvider<ValkeyCheckAuditStore> sharedStore) {
        this(applicationTimeService, sharedStore.getIfAvailable());
    }

    CheckAuditService(ApplicationTimeService applicationTimeService, ValkeyCheckAuditStore sharedStore) {
        this.applicationTimeService = applicationTimeService;
        this.sharedStore = sharedStore;
    }

    /** Records the check of a monitored resource. */
    public void record(String kind, MonitoredResource resource, String triggeredBy, String result) {
        record(kind, resource.getId(), resource.getName(), resource.getTarget(), triggeredBy, result);
    }

    /** Records a check of an ad-hoc target that belongs to no resource. */
    public void recordInstantCheck(String target, String triggeredBy, String result) {
        record("Instant Check", null, null, target, triggeredBy, result);
    }

    private void record(String kind, Long resourceId, String resourceName, String target, String triggeredBy,
                        String result) {
        CheckAuditEntry entry = new CheckAuditEntry(
                applicationTimeService.now(),
                kind,
                resourceName,
                target,
                triggeredBy == null || triggeredBy.isBlank() ? "Anonymous" : triggeredBy,
                result != null ? result : "—",
                resourceId
        );
        recordLocally(entry);
        if (sharedStore != null) {
            try {
                sharedStore.add(entry, MAX_ENTRIES);
            } catch (RuntimeException ex) {
                log.debug("Could not store check audit entry in Valkey: {}", ex.getMessage());
            }
        }
    }

    public List<CheckAuditEntry> getEntries() {
        if (sharedStore != null) {
            try {
                return sharedStore.latest(MAX_ENTRIES);
            } catch (RuntimeException ex) {
                log.debug("Could not read check audit entries from Valkey, using local entries: {}", ex.getMessage());
            }
        }
        return localEntries();
    }

    private synchronized void recordLocally(CheckAuditEntry entry) {
        entries.addFirst(entry);
        while (entries.size() > MAX_ENTRIES) {
            entries.removeLast();
        }
    }

    private synchronized List<CheckAuditEntry> localEntries() {
        return List.copyOf(entries);
    }
}
