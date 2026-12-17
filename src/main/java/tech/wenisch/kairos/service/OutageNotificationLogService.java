package tech.wenisch.kairos.service;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import lombok.RequiredArgsConstructor;
import tech.wenisch.kairos.entity.OutageNotificationLog;
import tech.wenisch.kairos.repository.OutageNotificationLogRepository;

/**
 * Remembers which policies reported which outage.
 *
 * <p>Everything here joins the caller's transaction. A nested transaction would need a second
 * database connection while the caller still holds one, and a mass outage (every check worker
 * dispatching at once) could then use up the connection pool and deadlock.
 */
@Service
@RequiredArgsConstructor
public class OutageNotificationLogService {

    private final OutageNotificationLogRepository repository;
    private final ApplicationTimeService applicationTimeService;

    /**
     * Claims that are not committed yet. The check worker writes its row inside the outage
     * transaction, which the sweeper cannot see before it commits; this set closes that gap.
     */
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();

    /**
     * Claims the right to report this outage for this policy. Returns false when it was already
     * reported or another thread is reporting it right now, so a start is never sent twice.
     */
    @Transactional
    public boolean claimStart(Long policyId, Long outageId) {
        String key = policyId + ":" + outageId;
        if (!inFlight.add(key)) {
            return false;
        }
        releaseWhenDone(key);
        if (repository.existsByPolicyIdAndOutageId(policyId, outageId)) {
            return false;
        }
        repository.save(entry(policyId, outageId));
        return true;
    }

    /** Marks an outage as reported without sending anything, e.g. for outages that predate a policy's damping. */
    @Transactional
    public void markReported(Long policyId, Long outageId) {
        if (!repository.existsByPolicyIdAndOutageId(policyId, outageId)) {
            repository.save(entry(policyId, outageId));
        }
    }

    @Transactional(readOnly = true)
    public boolean wasStartReported(Long policyId, Long outageId) {
        return repository.existsByPolicyIdAndOutageId(policyId, outageId);
    }

    /** Removes entries of outages that no longer exist. Returns how many were removed. */
    @Transactional
    public int deleteOrphans() {
        return repository.deleteOrphans();
    }

    private OutageNotificationLog entry(Long policyId, Long outageId) {
        return OutageNotificationLog.builder()
                .policyId(policyId).outageId(outageId).sentAt(applicationTimeService.now()).build();
    }

    /**
     * Drops the in-flight marker once the outer transaction ended: after a commit the row itself
     * blocks others, after a rollback the claim is free again.
     */
    private void releaseWhenDone(String key) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    inFlight.remove(key);
                }
            });
        } else {
            inFlight.remove(key);
        }
    }
}
