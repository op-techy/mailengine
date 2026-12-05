package com.mailengine.mailengine.entity.enums;

/**
 * A campaign job's status. The database's CHECK constraint also allows queued, failed and cancelled, but no version
 * of the app has ever written them.
 */
public enum JobStatus {
    processing, paused, completed
}
