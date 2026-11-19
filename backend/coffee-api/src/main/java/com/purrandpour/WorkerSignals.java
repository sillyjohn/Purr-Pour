package com.purrandpour;

/** In-process hints only; PostgreSQL remains the durable source of pending work. */
final class WorkerSignals {
    private WorkerSignals() {}
    record OutboxReady() {}
    record DiagramReady() {}
}
