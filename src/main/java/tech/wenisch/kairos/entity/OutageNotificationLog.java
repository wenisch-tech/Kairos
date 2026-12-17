package tech.wenisch.kairos.entity;

import java.time.LocalDateTime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Records that a policy reported the start of an outage. Its presence allows the recovery to be reported. */
@Entity
@Table(uniqueConstraints = @UniqueConstraint(columnNames = {"policy_id", "outage_id"}))
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OutageNotificationLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "policy_id", nullable = false)
    private Long policyId;

    @Column(name = "outage_id", nullable = false)
    private Long outageId;

    @Column(nullable = false)
    private LocalDateTime sentAt;
}
