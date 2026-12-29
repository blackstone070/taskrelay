package com.taskrelay.error;

public class JobNotFoundException extends NotFoundException {

    public JobNotFoundException(Long id) {
        super("Job " + id + " not found");
    }
}
