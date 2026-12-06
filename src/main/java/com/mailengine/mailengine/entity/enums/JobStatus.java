package com.mailengine.mailengine.entity.enums;

/** A campaign job's status. The database also allows queued, failed and cancelled, which are unused. */
public enum JobStatus {
    processing, paused, completed
}
