package tech.wenisch.kairos.service;

import java.time.LocalTime;

import tech.wenisch.kairos.entity.NotificationPolicy;

/** Whether a policy is muted at a given local time of day. */
final class QuietHours {

    private QuietHours() {
    }

    /**
     * True inside [start, end). A period such as 22:00 to 07:00 spans midnight. Equal start and
     * end, or a missing bound, means no quiet period.
     */
    static boolean isQuiet(NotificationPolicy policy, LocalTime localTime) {
        if (!policy.isQuietHoursEnabled() || policy.getQuietStart() == null || policy.getQuietEnd() == null) {
            return false;
        }
        LocalTime start = policy.getQuietStart();
        LocalTime end = policy.getQuietEnd();
        if (start.equals(end)) {
            return false;
        }
        return start.isBefore(end)
                ? !localTime.isBefore(start) && localTime.isBefore(end)
                : !localTime.isBefore(start) || localTime.isBefore(end);
    }
}
