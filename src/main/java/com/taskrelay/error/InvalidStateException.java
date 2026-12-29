package com.taskrelay.error;

/** 409: the request is valid, but not for the resource's current state (e.g. retrying a run that isn't DEAD). */
public class InvalidStateException extends RuntimeException {

    public InvalidStateException(String message) {
        super(message);
    }
}
