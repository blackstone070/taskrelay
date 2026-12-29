package com.taskrelay.worker;

import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.util.UUID;

/**
 * This process's worker id. If not configured: hostname (the container name in Docker) plus a random
 * suffix, so a restarted container never reuses the id of its previous life.
 */
@Component
public class WorkerIdentity {

    private final String id;

    public WorkerIdentity(WorkerProperties props) {
        this.id = props.id() != null && !props.id().isBlank() ? props.id() : hostname() + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    public String id() {
        return id;
    }

    private static String hostname() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "worker";
        }
    }
}
