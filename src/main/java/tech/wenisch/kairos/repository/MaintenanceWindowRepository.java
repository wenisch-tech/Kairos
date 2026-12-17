package tech.wenisch.kairos.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import tech.wenisch.kairos.entity.MaintenanceWindow;

@Repository
public interface MaintenanceWindowRepository extends JpaRepository<MaintenanceWindow, Long> {
    List<MaintenanceWindow> findByActiveTrue();

    List<MaintenanceWindow> findAllByOrderByStartAtDesc();
}
