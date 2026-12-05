package com.mailengine.mailengine.entity.enums;

/**
 * A campaign job's status. The code sets only processing, paused and completed. {@code queued}, {@code failed} and
 * {@code cancelled} stay because the database allows them and rows written by older versions may hold them.
 */
public enum JobStatus {
    queued, processing, paused, completed, failed, cancelled
}
