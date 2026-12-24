package tech.wenisch.kairos.ha;

/** Published when this replica gains or loses the leader role. */
public record LeaderChangedEvent(boolean leader) {
}
