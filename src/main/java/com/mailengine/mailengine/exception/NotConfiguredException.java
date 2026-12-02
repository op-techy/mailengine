package com.mailengine.mailengine.exception;

/** A feature was used whose settings were left unset (e.g. file uploads without AWS_S3_BUCKET). Mapped to 503. */
public class NotConfiguredException extends RuntimeException {
    public NotConfiguredException(String message) { super(message); }
}
