/*
 * Copyright 2001-2026 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.database.exceptions;

import java.io.Serial;

/**
 * Thrown when no connection became free within the time that a
 * {@code Datasource} allows a thread to wait for one.
 *
 * @author Geert Bevin (gbevin[remove] at uwyn dot com)
 * @see rife.database.Datasource#setPoolWaitTimeout(long)
 * @since 1.11.0
 */
public class ConnectionWaitTimeoutException extends DatabaseException {
    @Serial private static final long serialVersionUID = -2187344127610367465L;

    private final int poolSize_;
    private final long timeout_;

    public ConnectionWaitTimeoutException(int poolSize, long timeout) {
        this("No connection became free within " + timeout + " ms, with a pool of " + poolSize + ".", poolSize, timeout);
    }

    public ConnectionWaitTimeoutException(String message, int poolSize, long timeout) {
        super(message);
        poolSize_ = poolSize;
        timeout_ = timeout;
    }

    /**
     * Retrieves the size of the pool of the connection that wasn't free.
     *
     * @return the number of connections in the pool
     * @since 1.11.0
     */
    public int getPoolSize() {
        return poolSize_;
    }

    /**
     * Retrieves how long the thread waited for a connection.
     *
     * @return the time in milliseconds
     * @since 1.11.0
     */
    public long getTimeout() {
        return timeout_;
    }
}
