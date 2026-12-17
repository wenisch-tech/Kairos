package tech.wenisch.kairos.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import tech.wenisch.kairos.entity.OutageNotificationLog;
import tech.wenisch.kairos.repository.OutageNotificationLogRepository;

/** Remembers which policies reported which outage, in its own transaction so the write survives the caller's. */
@Service
@RequiredArgsConstructor
public class OutageNotificationLogService {

    private final OutageNotificationLogRepository repository;
    private final ApplicationTimeService applicationTimeService;

    /**
     * Claims the right to report this outage for this policy. Returns false (or throws
     * {@link org.springframework.dao.DataIntegrityViolationException} in a race) when another
     * thread, the check worker or the sweeper, already did, so a start is never sent twice.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean claimStart(Long policyId, Long outageId) {
        if (repository.existsByPolicyIdAndOutageId(policyId, outageId)) {
            return false;
        }
        // A concurrent claim between the check and the insert hits the unique constraint and throws
        // DataIntegrityViolationException. It must leave this method so the transaction rolls back
        // cleanly; callers treat it as "someone else claimed it".
        repository.saveAndFlush(OutageNotificationLog.builder()
                .policyId(policyId).outageId(outageId).sentAt(applicationTimeService.now()).build());
        return true;
    }

    @Transactional(readOnly = true)
    public boolean wasStartReported(Long policyId, Long outageId) {
        return repository.existsByPolicyIdAndOutageId(policyId, outageId);
    }
}
