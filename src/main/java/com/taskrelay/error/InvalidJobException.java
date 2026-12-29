package com.taskrelay.error;

/** 400: the job passed field validation but its content is not acceptable (bad cron, forbidden host, ...). */
public class InvalidJobException extends RuntimeException {

    public InvalidJobException(String message) {
        super(message);
    }
}
