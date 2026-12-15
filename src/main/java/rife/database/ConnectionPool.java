/*
 * Copyright 2001-2023 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.database;

import rife.database.exceptions.DatabaseException;

import rife.database.exceptions.ConnectionWaitTimeoutException;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.concurrent.TimeUnit;

/**
 * This is a class designed for database connection pooling. By storing
 * connections, along with the thread that they are assigned to, thread-aware
 * operations can be performed safely, securely, and more efficiently.
 *
 * @author JR Boyens (jboyens[remove] at uwyn dot com)
 * @author Geert Bevin (gbevin[remove] at uwyn dot com)
 * @since 1.0
 */
public class ConnectionPool implements AutoCloseable {
    private volatile int poolSize_ = 0;
    private ArrayList<DbConnection> connectionPool_ = new ArrayList<>();
    private int opening_ = 0;
    private final HashMap<Thread, DbConnection> threadConnections_ = new HashMap<>();
    // a thread that waits after a refused connect tries again this often
    // while the pool has room, each waiting thread on its own
    private static final long CONNECT_RETRY_INTERVAL = TimeUnit.SECONDS.toNanos(1);

    private volatile long waitTimeout_ = Datasource.DEFAULT_POOL_WAIT_TIMEOUT;

    /**
     * Create a new ConnectionPool
     *
     * @since 1.0
     */
    ConnectionPool() {
    }

    /**
     * Set the size of the connection pool
     *
     * @param poolSize the new size of the pool
     * @since 1.0
     */
    void setPoolSize(int poolSize) {
        synchronized (this) {
            poolSize_ = poolSize;
            this.notifyAll();
        }
        cleanup();
    }

    /**
     * Get the size of the connection pool
     *
     * @return int the size of the connection pool
     * @since 1.0
     */
    int getPoolSize() {
        return poolSize_;
    }

    /**
     * Check if the connection pool is initialized
     *
     * @return boolean true if initialized; false if not
     * @since 1.0
     */
    boolean isInitialized() {
        synchronized (this) {
            return !connectionPool_.isEmpty();
        }
    }

    /**
     * Cleans up all the connections in this pool and forgets which
     * connection each thread had reserved.
     *
     * @throws DatabaseException when an error occurred during the
     *                           clearing of the pool
     * @since 1.0
     */
    public void cleanup()
    throws DatabaseException {
        ArrayList<DbConnection> previous_pool;
        synchronized (this) {
            if (connectionPool_.isEmpty()) {
                return;
            }

            previous_pool = connectionPool_;
            connectionPool_ = new ArrayList<>();
            threadConnections_.clear();
            this.notifyAll();
        }

        RuntimeException first_error = null;
        for (var connection : previous_pool) {
            try {
                connection.cleanup();
            } catch (RuntimeException e) {
                if (null == first_error) {
                    first_error = e;
                }
            }
        }
        if (first_error != null) {
            throw first_error;
        }
    }

    /**
     * Remembers which connection has been reserved for a particular
     * thread. This makes sequential operations within the same
     * transaction in the same thread be executed on the same connection.
     * Otherwise, transaction deadlocks might appear.
     *
     * @param thread     the {@link Thread} to which the connection should be
     *                   registered to
     * @param connection the {@link DbConnection} that should be
     *                   registered to the thread
     * @since 1.0
     */
    void registerThreadConnection(Thread thread, DbConnection connection) {
        synchronized (this) {
            // a connection that was cleaned up meanwhile can't hold the
            // thread's work anymore
            if (!connection.isCleanedUp()) {
                threadConnections_.put(thread, connection);
            }
        }
    }

    /**
     * Removes the dedication of a connection for a specific thread.
     *
     * @param thread     the {@link Thread} whose {@link DbConnection} should
     *                   be unregistered.
     * @param connection the {@link DbConnection} the thread should still
     *                   be registered to, since the thread can have another
     *                   one by now
     * @since 1.0
     */
    void unregisterThreadConnection(Thread thread, DbConnection connection) {
        synchronized (this) {
            threadConnections_.remove(thread, connection);
            this.notifyAll();
        }
    }

    /**
     * Check if a connection reserved for a specific thread.
     *
     * @param thread the {@link Thread} to check for a reserved connection
     * @return true if the passed-in thread has a connection; false if not
     * @since 1.0
     */
    boolean hasThreadConnection(Thread thread) {
        synchronized (this) {
            return threadConnections_.containsKey(thread);
        }
    }

    /**
     * Cleans up a broken connection. Its place in the pool gets a new
     * connection when a thread needs one, the other connections of the
     * pool aren't affected.
     *
     * @param connection the broken {@link DbConnection}
     * @throws DatabaseException when there is a problem cleaning up the
     *                           connection
     * @since 1.0
     */
    void recreateConnection(DbConnection connection)
    throws DatabaseException {
        connection.cleanup();
    }

    /**
     * Retrieve this thread's connection.
     * <p>Connections are allocated from the pool and assigned to the
     * current calling thread. If the thread does not have a current
     * connection or the pool size is 0, then a new connection is created
     * and assigned to the calling thread.
     *
     * @param datasource the datasource to create the connection to
     * @return the created or retrieved DbConnection
     * @throws DatabaseException when an error occurred retrieving or
     *                           creating the connection
     * @since 1.0
     */
    DbConnection getConnection(Datasource datasource)
    throws DatabaseException {
        var deadline = deadline();
        synchronized (this) {
            // check if the connection threads contains an entry for the
            // current thread so that transactions are treated in a
            // continuous fashion
            var connection = threadConnections_.get(Thread.currentThread());
            if (connection != null) {
                return connection;
            }
        }

        var connection = obtainPooledConnection(datasource, deadline, false);
        if (connection != null) {
            return connection;
        }
        return datasource.createConnection();
    }

    // null when there's no pool; connections open without holding this
    // pool, since a connect can take as long as the database makes it, and
    // the other threads need the pool to release theirs
    private DbConnection obtainPooledConnection(Datasource datasource, Long deadline, boolean reserve)
    throws DatabaseException {
        DatabaseException connect_error = null;
        long retry_at = 0;
        while (true) {
            synchronized (this) {
                while (true) {
                    if (poolSize_ <= 0) {
                        return null;
                    }

                    var has_working = false;
                    for (int i = 0; i < connectionPool_.size(); ) {
                        var possible_connection = connectionPool_.get(i);
                        if (possible_connection.isCleanedUp()) {
                            connectionPool_.remove(i);
                            continue;
                        }
                        has_working = true;
                        if (possible_connection.isFree() &&
                            (!reserve || possible_connection.reserve())) {
                            // move the obtained connection to the end of the
                            // connection pool list
                            connectionPool_.remove(i);
                            connectionPool_.add(possible_connection);
                            return possible_connection;
                        }
                        i++;
                    }

                    var has_room = connectionPool_.size() + opening_ < poolSize_;
                    if (has_room &&
                        (null == connect_error || System.nanoTime() - retry_at >= 0)) {
                        opening_++;
                        break;
                    }

                    // a database that refuses new connections doesn't keep
                    // a thread from the connections that still work
                    if (connect_error != null && !has_working) {
                        throw connect_error;
                    }
                    try {
                        awaitFreed(deadline, has_room ? retry_at : null);
                    } catch (ConnectionWaitTimeoutException e) {
                        if (connect_error != null) {
                            throw connect_error;
                        }
                        throw e;
                    }
                }
            }

            DbConnection connection = null;
            try {
                connection = datasource.createConnection();
            } catch (DatabaseException e) {
                connect_error = e;
                retry_at = System.nanoTime() + CONNECT_RETRY_INTERVAL;
            } finally {
                synchronized (this) {
                    opening_--;
                    if (connection != null) {
                        if (reserve) {
                            connection.reserve();
                        }
                        connectionPool_.add(connection);
                    }
                    this.notifyAll();
                }
            }
            if (connection != null) {
                return connection;
            }
        }
    }

    // the connection stays this thread's until it's released, without
    // holding this pool, which the other threads need for their connections
    DbConnection reserveConnection(Datasource datasource)
    throws DatabaseException {
        var deadline = deadline();
        var thread = Thread.currentThread();
        synchronized (this) {
            while (true) {
                var connection = threadConnections_.get(thread);
                if (null == connection) {
                    break;
                }
                if (connection.reserve()) {
                    return connection;
                }

                awaitFreed(deadline);
            }
        }

        var connection = obtainPooledConnection(datasource, deadline, true);
        if (null == connection) {
            connection = datasource.createConnection();
            connection.reserve();
        }
        registerThreadConnection(thread, connection);
        return connection;
    }

    void setWaitTimeout(long timeout) {
        waitTimeout_ = timeout;
    }

    long getWaitTimeout() {
        return waitTimeout_;
    }

    // null when the threads wait for as long as it takes
    private Long deadline() {
        var timeout = waitTimeout_;
        if (timeout <= 0) {
            return null;
        }
        return System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout);
    }

    // waits on the monitor of this pool rather than on a lock, since a virtual
    // thread that calls from inside a synchronized block can't let go of its
    // carrier before JDK 24, and only a monitor gets a carrier added then
    private void awaitFreed(Long deadline)
    throws DatabaseException {
        awaitFreed(deadline, null);
    }

    private void awaitFreed(Long deadline, Long wakeAt)
    throws DatabaseException {
        try {
            var now = System.nanoTime();
            if (null == deadline && null == wakeAt) {
                this.wait();
                return;
            }
            var remaining = Long.MAX_VALUE;
            if (deadline != null) {
                remaining = deadline - now;
                if (remaining <= 0) {
                    throw new ConnectionWaitTimeoutException(poolSize_, waitTimeout_);
                }
            }
            if (wakeAt != null) {
                remaining = Math.min(remaining, Math.max(1, wakeAt - now));
            }
            TimeUnit.NANOSECONDS.timedWait(this, remaining);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DatabaseException("Interrupted while waiting for a free connection of the pool.", e);
        }
    }

    void releaseConnection(DbConnection connection)
    throws DatabaseException {
        try {
            connection.release();
        } finally {
            // a transaction that began on it while it was lent still belongs
            // to this thread, until it's committed or rolled back
            if (!connection.isTransactionValidForThread()) {
                // wakes the threads that wait for a free connection
                unregisterThreadConnection(Thread.currentThread(), connection);
            }
        }
    }

    @Override
    public void close()
    throws DatabaseException {
        cleanup();
    }
}
