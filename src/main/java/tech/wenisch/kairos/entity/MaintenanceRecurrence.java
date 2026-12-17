package tech.wenisch.kairos.entity;

public enum MaintenanceRecurrence {
    /** One-off window between start and end. */
    NONE,
    /** Repeats every day at the same local time. */
    DAILY,
    /** Repeats every week on the same weekday and local time. */
    WEEKLY
}
