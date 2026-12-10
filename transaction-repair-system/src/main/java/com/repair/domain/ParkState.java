package com.repair.domain;

/** State of a repair case in the parking lot. */
public enum ParkState {
    /** Waiting: either for an automatic retry or for a support-team release. */
    OPEN,
    /** Picked up by the automatic retry scheduler; re-processing in flight. */
    RETRYING,
    /** Released by an operator; re-processing in flight. */
    RELEASED,
    /** Transaction was eventually delivered downstream. Terminal. */
    RESOLVED
}
