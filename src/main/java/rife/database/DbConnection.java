/*
 * Copyright 2001-2023 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.database;

import rife.database.exceptions.*;

import rife.database.queries.Query;
import rife.tools.ExceptionUtils;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.logging.Logger;

/**
 * Represents one connection to a database. A connection has to be obtained by
 * using the {@code getConnection} method on a {@code Datasource}
 * instance. The resulting {@code DbConnection} instance can be used to
 * obtain statement objects from and to manage transactions.
 * <p>Statements are used to execute SQL queries either in a static or in a
 * prepared fashion. This corresponds to the {@code DbStatement} and
 * {@code DbPreparedStatement} classes. Look there for details about how
 * to use them. A {@code DbConnection} keeps track of which statements
 * have been openened and will automatically close them when database access
 * errors occur or when the connection itself is closed.
 * <p>Several statements can be executed as a whole through the use of
 * transactions. Only if they all succeeded, the transaction should be
 * committed and all the modifications will be preserved. Otherwise, the
 * transaction should be rolled back, and the modifications will not be
 * integrated into the general data storage. When a transaction has been
 * started through the {@code beginTransaction()} method, it will be
 * bound to the currently executing thread. Other threads will not be able to
 * manipulate the transaction status and if they obtain and execute
 * statements, they will be put in a wait state and woken up again after the
 * transaction has finished.
 *
 * @author Geert Bevin (gbevin[remove] at uwyn dot com)
 * @see rife.database.Datasource#getConnection()
 * @see rife.database.DbStatement
 * @see rife.database.DbPreparedStatement
 * @since 1.0
 */
public class DbConnection implements AutoCloseable {
    private static final int TRANSACTIONS_SUPPORT_UNKNOWN = -1;
    private static final int TRANSACTIONS_UNSUPPORTED = 0;
    private static final int TRANSACTIONS_SUPPORTED = 1;

    private final Datasource datasource_;
    private volatile Connection connection_;
    private ArrayList<DbStatement> statements_;
    private int supportsTransactions_ = TRANSACTIONS_SUPPORT_UNKNOWN;
    private Thread transactionThread_ = null;
    private Thread reservedThread_ = null;
    private int isolationAfterTransaction_ = -1;

    /**
     * Creates a new {@code DbConnection} instance and binds it to a
     * {@code Datasource} and a regular JDBC {@code Connection}.
     *
     * @param connection the JDBC {@code Connection} that will be used
     * @param datasource the {@code Datasource} this connection been
     *                   obtained from
     * @since 1.0
     */
    DbConnection(Connection connection, Datasource datasource) {
        assert connection != null;
        assert datasource != null;

        datasource_ = datasource;
        connection_ = connection;
        statements_ = new ArrayList<>();
    }

    /**
     * Retrieves the datasource this connection has been obtained from.
     *
     * @return the {@code Datasource} instance this connection has been
     * obtained from
     * @since 1.0
     */
    public Datasource getDatasource() {
        return datasource_;
    }

    /**
     * Releases all the resources that are being used by this connection. If
     * the connection has been obtained from a pooled datasource, it will not
     * be closed, but reused later. If the datasource isn't pooled, the
     * connection itself will be closed as expected.
     * <p>Any ongoing transactions will be automatically rolled-back.
     * <p>All open statements will be closed and if a transaction is active,
     * it will be automatically rolled back and unregistered.
     *
     * @throws DatabaseException if a database access error occurs, or if
     *                           an error occurred during the closing of an ongoing transaction, or if
     *                           an error occurred during the closing of the opened statements, or if an
     *                           error occurred during the closing of the underlying JDBC connection.
     * @since 1.0
     */
    public void close()
    throws DatabaseException {
        if (isClosed()) {
            synchronized (this) {
                this.notifyAll();
            }
            return;
        }

        synchronized (this) {
            if (hasTransactionThread() &&
                !isTransactionValidForThread()) {
                return;
            }

            try {
                // only close the connection when no pool is active and not
                // inside a transaction
                if (!datasource_.isPooled() &&
                    !(hasTransactionThread() && isTransactionValidForThread()) &&
                    null == reservedThread_) {
                    try {
                        try {
                            while (!statements_.isEmpty()) {
                                statements_.get(0).close();
                            }
                            statements_ = new ArrayList<>();
                        } finally {
                            try {
                                connection_.close();
                            } catch (SQLException e) {
                                throw new ConnectionCloseErrorException(datasource_, e);
                            }
                        }
                    } finally {
                        connection_ = null;
                        supportsTransactions_ = TRANSACTIONS_SUPPORT_UNKNOWN;
                    }
                }
            } finally {
                this.notifyAll();
            }
        }
    }

    /**
     * Indicates whether this {@code DbConnection} instance has been
     * cleaned up or not.
     *
     * @return {@code true} if it has been cleaned up; or
     * <p>{@code false} otherwise.
     */
    boolean isCleanedUp() {
        return null == connection_;
    }

    /**
     * This method is used to check if this {@code DbConnection} instance
     * has been cleaned up before using the underlying JDBC connection.
     *
     * @throws SQLException when it has been cleaned up.
     */
    void detectCleanup()
    throws SQLException {
        if (isCleanedUp()) {
            throw new SQLException("The connection is closed.");
        }
    }

    /**
     * Cleans up all the resources that are used by this
     * {@code DbConnection} instance. This is mainly used to correctly
     * clean up in case of errors during execution.
     *
     * @throws DatabaseException if an error occurred during the closing of
     *                           an ongoing transaction, or if an error occurred during the closing of
     *                           the opened statements,
     * @since 1.0
     */
    void cleanup()
    throws DatabaseException {
        Connection connection;
        ArrayList<DbStatement> statements;
        Thread transaction_thread;
        // lets go of the connection first, the JDBC calls below can block
        // and must not hold this connection, which the pool checks
        synchronized (this) {
            connection = connection_;
            statements = statements_;
            statements_ = new ArrayList<>();
            connection_ = null;
            supportsTransactions_ = TRANSACTIONS_SUPPORT_UNKNOWN;
            isolationAfterTransaction_ = -1;
            reservedThread_ = null;
            transaction_thread = transactionThread_;
            transactionThread_ = null;
            // a thread that waits for this connection learns that it's gone
            this.notifyAll();
        }
        // so do the threads that wait for the pool, which can open a new
        // connection in its place before the JDBC calls below return
        if (datasource_.isPooled()) {
            var pool = datasource_.getPool();
            synchronized (pool) {
                pool.notifyAll();
            }
        }

        try {
            DatabaseException close_error = null;

            // nothing else can close the JDBC connection once it's let go,
            // so it's closed whatever the driver throws before that
            try {
                // close all active statements
                for (var statement : statements) {
                    try {
                        statement.close();
                    } catch (DatabaseException e) {
                        if (null == close_error) {
                            close_error = e;
                        }
                    }
                    try {
                        statement.cancel();
                    } catch (DatabaseException e) {
                        // don't do anything since some DBs don't correct support statement cancelling
                    }
                }

                // rollback an ongoing transaction
                if (connection != null) {
                    try {
                        connection.rollback();
                        connection.setAutoCommit(true);
                    } catch (SQLException ignored) {
                    }
                }
            } finally {
                // close the JDBC connection
                if (connection != null) {
                    try {
                        connection.close();
                    } catch (SQLException ignored) {
                    }
                }
            }

            if (close_error != null) {
                throw close_error;
            }
        } finally {
            if (transaction_thread != null) {
                datasource_.getPool().unregisterThreadConnection(transaction_thread, this);
            }
        }
    }

    /**
     * Performs the cleanup logic in case an exception is thrown during
     * execution. The connection is cleaned up properly. If it's part of a
     * pooled datasource, its place in the pool gets a new connection when a
     * thread needs one, the other connections of the pool aren't affected.
     *
     * @throws DatabaseException when an error occurs during the cleanup of
     *                           the connection
     */
    void handleException()
    throws DatabaseException {
        if (!datasource_.isPooled()) {
            cleanup();
        } else {
            datasource_.getPool().recreateConnection(this);
        }
    }

    /**
     * Creates a new {@code DbStatement} instance for this connection. It
     * will be registered and automatically closed when this
     * {@code DbConnection} cleans up. It is recommended though to
     * manually close the statement when it's not needed anymore for sensible
     * resource preservation.
     * <p>If an exception is thrown and this {@code DbConnection} no longer
     * works, it's automatically closed and if it's part of a pool, a new connection
     * takes its place when a thread needs one. Also, any
     * ongoing transaction will be rolled-back automatically.
     *
     * @return a new {@code DbStatement} instance
     * @throws DatabaseException when an exception has occurred during the
     *                           creation of the {@code DbStatement} instance
     * @see rife.database.DbStatement
     * @see #getPreparedStatement(String)
     * @see #getPreparedStatement(Query)
     * @since 1.0
     */
    public DbStatement createStatement()
    throws DatabaseException {
        try {
            detectCleanup();

            var statement = connection_.createStatement();

            synchronized (this) {
                var db_statement = new DbStatement(this, statement);
                statements_.add(db_statement);

                return db_statement;
            }
        } catch (DatabaseException e) {
            throw e;
        } catch (Exception e) {
            handleCreationException();
            throw new StatementCreationErrorException(datasource_, e);
        }
    }

    /**
     * Creates a new {@code DbStatement} instance for this connection with
     * the given type and concurrency. It
     * will be registered and automatically closed when this
     * {@code DbConnection} cleans up. It is recommended though to
     * manually close the statement when it's not needed anymore for sensible
     * resource preservation.
     * <p>If an exception is thrown and this {@code DbConnection} no longer
     * works, it's automatically closed and if it's part of a pool, a new connection
     * takes its place when a thread needs one. Also, any
     * ongoing transaction will be rolled-back automatically.
     *
     * @param resultSetType        a result set type; one of ResultSet.TYPE_FORWARD_ONLY,
     *                             ResultSet.TYPE_SCROLL_INSENSITIVE, or ResultSet.TYPE_SCROLL_SENSITIVE
     * @param resultSetConcurrency a concurrency type; one of
     *                             ResultSet.CONCUR_READ_ONLY or ResultSet.CONCUR_UPDATABLE
     * @return a new {@code DbStatement} instance
     * @throws DatabaseException when an exception has occurred during the
     *                           creation of the {@code DbStatement} instance
     * @see rife.database.DbStatement
     * @see #getPreparedStatement(String)
     * @see #getPreparedStatement(Query)
     * @since 1.0
     */
    public DbStatement createStatement(int resultSetType, int resultSetConcurrency)
    throws DatabaseException {
        try {
            detectCleanup();

            var statement = connection_.createStatement(resultSetType, resultSetConcurrency);

            synchronized (this) {
                var db_statement = new DbStatement(this, statement);
                statements_.add(db_statement);

                return db_statement;
            }
        } catch (DatabaseException e) {
            throw e;
        } catch (Exception e) {
            handleCreationException();
            throw new StatementCreationErrorException(datasource_, e);
        }
    }

    /**
     * Creates a new {@code DbStatement} instance for this connection with
     * the given type, concurrency, and holdability. It
     * will be registered and automatically closed when this
     * {@code DbConnection} cleans up. It is recommended though to
     * manually close the statement when it's not needed anymore for sensible
     * resource preservation.
     * <p>If an exception is thrown and this {@code DbConnection} no longer
     * works, it's automatically closed and if it's part of a pool, a new connection
     * takes its place when a thread needs one. Also, any
     * ongoing transaction will be rolled-back automatically.
     *
     * @param resultSetType        a result set type; one of ResultSet.TYPE_FORWARD_ONLY,
     *                             ResultSet.TYPE_SCROLL_INSENSITIVE, or ResultSet.TYPE_SCROLL_SENSITIVE
     * @param resultSetConcurrency a concurrency type; one of
     *                             ResultSet.CONCUR_READ_ONLY or ResultSet.CONCUR_UPDATABLE
     * @param resultSetHoldability one of the following ResultSet constants:
     *                             ResultSet.HOLD_CURSORS_OVER_COMMIT or ResultSet.CLOSE_CURSORS_AT_COMMIT
     * @return a new {@code DbStatement} instance
     * @throws DatabaseException when an exception has occurred during the
     *                           creation of the {@code DbStatement} instance
     * @see rife.database.DbStatement
     * @see #getPreparedStatement(String)
     * @see #getPreparedStatement(Query)
     * @since 1.0
     */
    public DbStatement createStatement(int resultSetType, int resultSetConcurrency, int resultSetHoldability)
    throws DatabaseException {
        try {
            detectCleanup();

            var statement = connection_.createStatement(resultSetType, resultSetConcurrency, resultSetHoldability);

            synchronized (this) {
                var db_statement = new DbStatement(this, statement);
                statements_.add(db_statement);

                return db_statement;
            }
        } catch (DatabaseException e) {
            throw e;
        } catch (Exception e) {
            handleCreationException();
            throw new StatementCreationErrorException(datasource_, e);
        }
    }

    /**
     * Creates a new {@code DbPreparedStatement} instance for this
     * connection from a regular SQL query string. Since the statement is
     * created from a {@code String} and not a
     * {@code ParametrizedQuery} instance, information is lacking to be
     * able to fully use the features of the resulting
     * {@code DbPreparedStatement} instance. It's recommended to use the
     * {@link #getPreparedStatement(Query)} method instead if this is
     * possible.
     * <p>The new statement will be registered and automatically closed when
     * this {@code DbConnection} cleans up. It is recommended though to
     * manually close the statement when it's not needed anymore for sensible
     * resource preservation.
     * <p>If an exception is thrown and this {@code DbConnection} no longer
     * works, it's automatically closed and if it's part of a pool, a new connection
     * takes its place when a thread needs one. Also, any
     * ongoing transaction will be rolled-back automatically.
     *
     * @param sql a {@code String} instance with the SQL that is used to
     *            set up the prepared statement
     * @return a new {@code DbPreparedStatement} instance
     * @throws DatabaseException when an exception has occurred during the
     *                           creation of the {@code DbPreparedStatement} instance
     * @see rife.database.DbPreparedStatement
     * @see #createStatement()
     * @see #getPreparedStatement(Query)
     * @since 1.0
     */
    public DbPreparedStatement getPreparedStatement(String sql)
    throws DatabaseException {
        if (null == sql) throw new IllegalArgumentException("sql can't be null.");
        if (sql.isEmpty()) throw new IllegalArgumentException("sql can't be empty.");

        try {
            detectCleanup();

            var prepared_statement = connection_.prepareStatement(sql);

            synchronized (this) {
                var db_prepared_statement = new DbPreparedStatement(this, sql, prepared_statement);
                statements_.add(db_prepared_statement);

                return db_prepared_statement;
            }
        } catch (DatabaseException e) {
            throw e;
        } catch (Exception e) {
            handleCreationException();
            throw new PreparedStatementCreationErrorException(datasource_, e);
        }
    }

    /**
     * Creates a new {@code DbPreparedStatement} instance for this
     * connection from a {@code Query} instance that has the capability
     * to retrieve auto-generated keys. The given constant tells the driver
     * whether it should make auto-generated keys available for retrieval.
     * This parameter is ignored if the SQL statement is not an INSERT
     * statement.
     * <p>Since the statement is created from a {@code String} and not a
     * {@code ParametrizedQuery} instance, information is lacking to be
     * able to fully use the features of the resulting
     * {@code DbPreparedStatement} instance. It's recommended to use the
     * {@link #getPreparedStatement(Query)} method instead if this is
     * possible.
     * <p>The new statement will be registered and automatically closed when
     * this {@code DbConnection} cleans up. It is recommended though to
     * manually close the statement when it's not needed anymore for sensible
     * resource preservation.
     * <p>If an exception is thrown and this {@code DbConnection} no longer
     * works, it's automatically closed and if it's part of a pool, a new connection
     * takes its place when a thread needs one. Also, any
     * ongoing transaction will be rolled-back automatically.
     *
     * @param sql               a {@code String} instance with the SQL that is used to
     *                          set up the prepared statement
     * @param autoGeneratedKeys a flag indicating whether auto-generated keys
     *                          should be returned; one of {@code Statement.RETURN_GENERATED_KEYS}
     *                          or {@code Statement.NO_GENERATED_KEYS}
     * @return a new {@code DbPreparedStatement} instance
     * @throws DatabaseException when an exception has occurred during the
     *                           creation of the {@code DbPreparedStatement} instance
     * @see rife.database.DbPreparedStatement
     * @see #createStatement()
     * @see #getPreparedStatement(Query)
     * @since 1.0
     */
    public DbPreparedStatement getPreparedStatement(String sql, int autoGeneratedKeys)
    throws DatabaseException {
        if (null == sql) throw new IllegalArgumentException("sql can't be null.");
        if (sql.isEmpty()) throw new IllegalArgumentException("sql can't be empty.");

        try {
            detectCleanup();

            var prepared_statement = connection_.prepareStatement(sql, autoGeneratedKeys);

            synchronized (this) {
                var db_prepared_statement = new DbPreparedStatement(this, sql, prepared_statement);
                statements_.add(db_prepared_statement);

                return db_prepared_statement;
            }
        } catch (DatabaseException e) {
            throw e;
        } catch (Exception e) {
            handleCreationException();
            throw new PreparedStatementCreationErrorException(datasource_, e);
        }
    }

    /**
     * Creates a new {@code DbPreparedStatement} instance for this
     * connection from a {@code Query} instance. Thanks to the additional
     * meta-data that's stored in a {@code Query} object, it's possible
     * to use the additional features that the
     * {@code DbPreparedStatement} provides on top of regular JDBC
     * methods.
     * <p>The new statement will be registered and automatically closed when
     * this {@code DbConnection} cleans up. It is recommended though to
     * manually close the statement when it's not needed anymore for sensible
     * resource preservation.
     * <p>If an exception is thrown and this {@code DbConnection} no longer
     * works, it's automatically closed and if it's part of a pool, a new connection
     * takes its place when a thread needs one. Also, any
     * ongoing transaction will be rolled-back automatically.
     *
     * @param query a {@code Query} instance that is used to set up the
     *              prepared statement
     * @return a new {@code DbPreparedStatement} instance
     * @throws DatabaseException when an exception has occurred during the
     *                           creation of the {@code DbPreparedStatement} instance
     * @see rife.database.DbPreparedStatement
     * @see #createStatement()
     * @see #getPreparedStatement(String)
     * @since 1.0
     */
    public DbPreparedStatement getPreparedStatement(Query query)
    throws DatabaseException {
        if (null == query) throw new IllegalArgumentException("query can't be null.");
        if (null == query.getSql()) throw new IllegalArgumentException("query can't be empty.");

        try {
            detectCleanup();

            var sql = query.getSql();
            var prepared_statement = connection_.prepareStatement(sql);

            synchronized (this) {
                var db_prepared_statement = new DbPreparedStatement(this, query, prepared_statement);
                statements_.add(db_prepared_statement);

                return db_prepared_statement;
            }
        } catch (DatabaseException e) {
            throw e;
        } catch (Exception e) {
            handleCreationException();
            throw new PreparedStatementCreationErrorException(datasource_, e);
        }
    }

    /**
     * Creates a new {@code DbPreparedStatement} instance for this
     * connection from a {@code Query} instance that has the capability
     * to retrieve auto-generated keys. The given constant tells the driver
     * whether it should make auto-generated keys available for retrieval.
     * This parameter is ignored if the SQL statement is not an INSERT
     * statement.
     * <p>Thanks to the additional meta-data that's stored in a
     * {@code Query} object, it's possible to use the additional features
     * that the {@code DbPreparedStatement} provides on top of regular
     * JDBC methods.
     * <p>The new statement will be registered and automatically closed when
     * this {@code DbConnection} cleans up. It is recommended though to
     * manually close the statement when it's not needed anymore for sensible
     * resource preservation.
     * <p>If an exception is thrown and this {@code DbConnection} no longer
     * works, it's automatically closed and if it's part of a pool, a new connection
     * takes its place when a thread needs one. Also, any
     * ongoing transaction will be rolled-back automatically.
     *
     * @param query             a {@code Query} instance that is used to set up the
     *                          prepared statement
     * @param autoGeneratedKeys a flag indicating whether auto-generated keys
     *                          should be returned; one of {@code Statement.RETURN_GENERATED_KEYS}
     *                          or {@code Statement.NO_GENERATED_KEYS}
     * @return a new {@code DbPreparedStatement} instance
     * @throws DatabaseException when an exception has occurred during the
     *                           creation of the {@code DbPreparedStatement} instance
     * @see rife.database.DbPreparedStatement
     * @see #createStatement()
     * @see #getPreparedStatement(String)
     * @since 1.0
     */
    public DbPreparedStatement getPreparedStatement(Query query, int autoGeneratedKeys)
    throws DatabaseException {
        if (null == query) throw new IllegalArgumentException("query can't be null.");
        if (null == query.getSql()) throw new IllegalArgumentException("query can't be empty.");

        try {
            detectCleanup();

            var sql = query.getSql();
            var prepared_statement = connection_.prepareStatement(sql, autoGeneratedKeys);

            synchronized (this) {
                var db_prepared_statement = new DbPreparedStatement(this, query, prepared_statement);
                statements_.add(db_prepared_statement);

                return db_prepared_statement;
            }
        } catch (DatabaseException e) {
            throw e;
        } catch (Exception e) {
            handleCreationException();
            throw new PreparedStatementCreationErrorException(datasource_, e);
        }
    }

    /**
     * Creates a new {@code DbPreparedStatement} instance for this
     * connection from a {@code Query} instance that will generate
     * {@code ResultSet} objects with the given type, concurrency,
     * and holdability.
     * <p>
     * This method is the same as the {@code getPreparedStatement} method
     * above, but it allows the default result set
     * type, concurrency, and holdability to be overridden.
     * <p>Thanks to the additional meta-data that's stored in a
     * {@code Query} object, it's possible to use the additional features
     * that the {@code DbPreparedStatement} provides on top of regular
     * JDBC methods.
     * <p>The new statement will be registered and automatically closed when
     * this {@code DbConnection} cleans up. It is recommended though to
     * manually close the statement when it's not needed anymore for sensible
     * resource preservation.
     * <p>If an exception is thrown and this {@code DbConnection} no longer
     * works, it's automatically closed and if it's part of a pool, a new connection
     * takes its place when a thread needs one. Also, any
     * ongoing transaction will be rolled-back automatically.
     *
     * @param query                a {@code Query} instance that is used to set up the
     *                             prepared statement
     * @param resultSetType        one of the following {@code ResultSet}
     *                             constants:
     *                             {@code ResultSet.TYPE_FORWARD_ONLY},
     *                             {@code ResultSet.TYPE_SCROLL_INSENSITIVE}, or
     *                             {@code ResultSet.TYPE_SCROLL_SENSITIVE}
     * @param resultSetConcurrency one of the following {@code ResultSet}
     *                             constants:
     *                             {@code ResultSet.CONCUR_READ_ONLY} or
     *                             {@code ResultSet.CONCUR_UPDATABLE}
     * @param resultSetHoldability one of the following {@code ResultSet}
     *                             constants:
     *                             {@code ResultSet.HOLD_CURSORS_OVER_COMMIT} or
     *                             {@code ResultSet.CLOSE_CURSORS_AT_COMMIT}
     * @return a new {@code DbPreparedStatement} instance, that will generate
     * {@code ResultSet} objects with the given type,
     * concurrency, and holdability
     * @throws DatabaseException when an exception has occurred during the
     *                           creation of the {@code DbPreparedStatement} instance
     * @see rife.database.DbPreparedStatement
     * @see #createStatement()
     * @see #getPreparedStatement(String)
     * @since 1.0
     */
    public DbPreparedStatement getPreparedStatement(Query query, int resultSetType, int resultSetConcurrency, int resultSetHoldability)
    throws DatabaseException {
        if (null == query) throw new IllegalArgumentException("query can't be null.");
        if (null == query.getSql()) throw new IllegalArgumentException("query can't be empty.");

        try {
            detectCleanup();

            var sql = query.getSql();
            var prepared_statement = connection_.prepareStatement(sql, resultSetType, resultSetConcurrency, resultSetHoldability);

            synchronized (this) {
                var db_prepared_statement = new DbPreparedStatement(this, query, prepared_statement);
                statements_.add(db_prepared_statement);

                return db_prepared_statement;
            }
        } catch (DatabaseException e) {
            throw e;
        } catch (Exception e) {
            handleCreationException();
            throw new PreparedStatementCreationErrorException(datasource_, e);
        }
    }

    /**
     * Removes a {@code DbStatement} instance from the collection of
     * managed statements. If the statement is not present, no error or
     * exception is thrown.
     *
     * @param statement the {@code DbStatement} that has to be removed.
     * @since 1.0
     */
    void releaseStatement(DbStatement statement) {
        synchronized (this) {
            statements_.remove(statement);
        }
    }

    /**
     * Indicates whether the {@code Datasource} of this
     * {@code DbConnection} supports transactions or not.
     * <p>This information is only retrieved once and cached for the rest of
     * the lifetime of this connection.
     * <p>If an exception is thrown, this {@code DbConnection} is
     * automatically closed and if it's part of a pool, a new connection
     * takes its place when a thread needs one. Also, any
     * ongoing transaction will be rolled-back automatically.
     *
     * @return {@code true} if the {@code Datasource} supports
     * transactions; or
     * <p>{@code false} if the {@code Datasource} doesn't support
     * transactions.
     * @throws DatabaseException when an error occurred during the
     *                           verification of the transaction support
     * @see #beginTransaction()
     * @see #commit()
     * @see #rollback()
     * @see #isFree()
     * @see #isTransactionValidForThread()
     * @since 1.0
     */
    public boolean supportsTransactions()
    throws DatabaseException {
        try {
            synchronized (this) {
                detectCleanup();

                if (TRANSACTIONS_SUPPORT_UNKNOWN == supportsTransactions_) {
                    if (connection_.getMetaData().supportsTransactions()) {
                        supportsTransactions_ = TRANSACTIONS_SUPPORTED;
                    } else {
                        supportsTransactions_ = TRANSACTIONS_UNSUPPORTED;
                    }
                }

                return TRANSACTIONS_SUPPORTED == supportsTransactions_;

            }
        } catch (DatabaseException e) {
            throw e;
        } catch (Exception e) {
            handleException();
            throw new TransactionSupportCheckErrorException(datasource_, e);
        }
    }

    /**
     * <p><strong>Warning:</strong> only use the raw transaction methods if
     * you really know what you're doing. It's almost always better to use the
     * {@link DbQueryManager#inTransaction(TransactionUser) inTransaction}
     * method of the {@code DbQueryManager} class instead.
     * <p>Starts a new transaction if the {@code Datasource} supports it.
     * <p>If an exception is thrown, this {@code DbConnection} is
     * automatically closed and if it's part of a pool, a new connection
     * takes its place when a thread needs one. Also, any
     * ongoing transaction will be rolled-back automatically.
     * <p>While another thread holds the connection for a
     * {@code DbQueryManager}, this waits until that thread is done with it,
     * for as long as {@link Datasource#setPoolWaitTimeout(long)} allows.
     *
     * @return {@code true} if the transaction was successfully started;
     * or
     * <p>{@code false} if the {@code Datasource} doesn't support
     * transactions, or if a transaction is already active on this
     * {@code DbConnection}.
     * @throws DatabaseException when an error occurred during the creation
     *                           of the new transaction, when the active transaction has timed-out,
     *                           or when the connection didn't become free in time.
     * @see DbQueryManager#inTransaction(TransactionUser)
     * @see #supportsTransactions()
     * @see #commit()
     * @see #rollback()
     * @see #isFree()
     * @see #isTransactionValidForThread()
     * @since 1.0
     */
    public boolean beginTransaction()
    throws DatabaseException {
        // if the datasource doesn't support transactions,
        // don't start any
        if (!supportsTransactions()) {
            return false;
        }

        synchronized (this) {
            // a thread that's lent this connection only has it for a moment
            awaitFor(() -> null == reservedThread_ || reservedThread_ == Thread.currentThread());

            // check if a thread has already got a hold of this connection
            // through a transaction
            if (hasTransactionThread()) {
                // if it's still active, it's impossible to begin a new
                // transaction
                return false;
            }

            // setup the new transaction
            transactionThread_ = Thread.currentThread();
        }

        try {
            detectCleanup();

            connection_.setAutoCommit(false);
        } catch (DatabaseException e) {
            throw e;
        } catch (Exception e) {
            if (transactionThread_ != null) {
                transactionThread_ = null;
            }
            handleException();
            throw new TransactionBeginErrorException(datasource_, e);
        }

        datasource_.getPool().registerThreadConnection(Thread.currentThread(), this);

        return true;
    }

    /**
     * <p><strong>Warning:</strong> only use the raw transaction methods if
     * you really know what you're doing. It's almost always better to use the
     * {@link DbQueryManager#inTransaction(TransactionUser) inTransaction}
     * method of the {@code DbQueryManager} class instead.
     * <p>Commits an active transaction.
     * <p>All transaction-related resources are cleared and all the threads
     * that are waiting for the transaction to terminate are woken up.
     * <p>If an exception is thrown, this {@code DbConnection} is
     * automatically closed and if it's part of a pool, a new connection
     * takes its place when a thread needs one. Also, any
     * ongoing transaction will be rolled-back automatically.
     *
     * @return {@code true} if the transaction was successfully
     * committed; or
     * <p>{@code false} if the {@code Datasource} doesn't support
     * transactions, or when no transaction is active on this
     * {@code DbConnection}, or when the executing thread isn't the
     * thread that began the transaction.
     * @throws DatabaseException when an error occurred during the commit
     *                           of the active transaction, or when the active transaction has
     *                           timed-out.
     * @see DbQueryManager#inTransaction(TransactionUser)
     * @see #supportsTransactions()
     * @see #beginTransaction()
     * @see #rollback()
     * @see #isFree()
     * @see #isTransactionValidForThread()
     * @since 1.0
     */
    public boolean commit()
    throws DatabaseException {
        // if the datasource doesn't support transactions,
        // it's impossible to commit one
        if (!supportsTransactions()) {
            return false;
        }

        synchronized (this) {
            // if the transaction isn't valid for the current thread
            // refuse to commit it
            if (!isTransactionValidForThread()) {
                return false;
            }
        }

        try {
            detectCleanup();

            connection_.commit();
            connection_.setAutoCommit(true);
        } catch (DatabaseException e) {
            throw e;
        } catch (Exception e) {
            handleException();
            throw new TransactionCommitErrorException(datasource_, e);
        } finally {
            restoreIsolation();

            synchronized (this) {
                if (transactionThread_ != null) {
                    transactionThread_ = null;
                }

                this.notifyAll();
            }

            unregisterTransactionThread();
        }

        return true;
    }

    /**
     * <p><strong>Warning:</strong> only use the raw transaction methods if
     * you really know what you're doing. It's almost always better to use the
     * {@link DbQueryManager#inTransaction(TransactionUser) inTransaction}
     * method of the {@code DbQueryManager} class instead.
     * <p>Rolls-back an active transaction.
     * <p>All transaction-related resources are cleared and all the threads
     * that are waiting for the transaction to terminate are woken up.
     * <p>If an exception is thrown, this {@code DbConnection} is
     * automatically closed and if it's part of a pool, a new connection
     * takes its place when a thread needs one. Also, any
     * ongoing transaction will be rolled-back automatically.
     *
     * @return {@code true} if the transaction was successfully
     * rolled-back; or
     * <p>{@code false} if the {@code Datasource} doesn't support
     * transactions, or when no transaction is active on this
     * {@code DbConnection}, or when the executing thread isn't the
     * thread that began the transaction.
     * @throws DatabaseException when an error occurred during the rollback
     *                           of the active transaction, or when the active transaction has
     *                           timed-out.
     * @see DbQueryManager#inTransaction(TransactionUser)
     * @see #supportsTransactions()
     * @see #beginTransaction()
     * @see #commit()
     * @see #isFree()
     * @see #isTransactionValidForThread()
     * @since 1.0
     */
    public boolean rollback()
    throws DatabaseException {
        // if the datasource doesn't support transactions,
        // it's impossible to roll one back
        if (!supportsTransactions()) {
            return false;
        }

        synchronized (this) {
            // if the transaction isn't valid for the current thread
            // refuse to roll it back
            if (!isTransactionValidForThread()) {
                return false;
            }
        }

        try {
            detectCleanup();

            connection_.rollback();
            connection_.setAutoCommit(true);
        } catch (DatabaseException e) {
            throw e;
        } catch (Exception e) {
            handleException();
            throw new TransactionRollbackErrorException(datasource_, e);
        } finally {
            restoreIsolation();

            synchronized (this) {
                if (transactionThread_ != null) {
                    transactionThread_ = null;
                }

                this.notifyAll();
            }

            unregisterTransactionThread();
        }

        return true;
    }

    // the isolation is restored while the transaction still owns the
    // connection, since another thread can obtain it as soon as it's free
    void restoreIsolationAfterTransaction(int isolation) {
        isolationAfterTransaction_ = isolation;
    }

    private void restoreIsolation() {
        var isolation = isolationAfterTransaction_;
        isolationAfterTransaction_ = -1;
        var connection = connection_;
        if (isolation == -1 || null == connection) {
            return;
        }

        try {
            connection.setTransactionIsolation(isolation);
        } catch (SQLException e) {
            // a connection that kept the isolation of the transaction
            // can't return to the pool as-is
            try {
                handleException();
            } catch (DatabaseException ignored) {
                // the transaction has ended, so this can't affect the data
            }
        }
    }

    /**
     * Indicates whether this {@code DbConnection} is free to execute
     * statements for the current thread.
     *
     * @return {@code true} if a statement can be executed by the current
     * thread on this {@code DbConnection}; or
     * <p>{@code false} if the connection is closed, when a transaction
     * is already active on this {@code DbConnection} for another thread, or
     * when another thread holds it while a {@code DbQueryManager} uses it.
     * @see #supportsTransactions()
     * @see #beginTransaction()
     * @see #commit()
     * @see #rollback()
     * @see #isTransactionValidForThread()
     * @since 1.0
     */
    public boolean isFree() {
        synchronized (this) {
            if (isCleanedUp()) {
                return false;
            }

            if (reservedThread_ != null &&
                reservedThread_ != Thread.currentThread()) {
                return false;
            }

            if (!hasTransactionThread()) {
                return true;
            }

            return isTransactionValidForThread();
        }
    }

    // a reservation keeps the connection for its thread past the
    // transactions that run inside it
    private void unregisterTransactionThread() {
        if (reservedThread_ != Thread.currentThread()) {
            datasource_.getPool().unregisterThreadConnection(Thread.currentThread(), this);
        }
    }

    // a statement or setting that the database refuses, like one that names
    // a table that doesn't exist, leaves a connection that still works as it
    // is, since a thread can be reading other results through it
    private void handleCreationException()
    throws DatabaseException {
        try {
            var connection = connection_;
            if (connection != null && connection.isValid(VALIDITY_TIMEOUT)) {
                return;
            }
        } catch (SQLException e) {
            // it's handled as a connection that no longer works
        }
        handleException();
    }

    private static final int VALIDITY_TIMEOUT = 5;

    // a driver can close its connection after an error, like Derby when a
    // thread that waits for a lock is interrupted, the error that the caller
    // gets stays the one that the statement had
    void replaceWhenClosedByDriver() {
        try {
            if (!isCleanedUp() && isClosed()) {
                handleException();
            }
        } catch (DatabaseException ignored) {
            // a connection that can't tell whether it's closed, or whose
            // cleanup failed, is cleaned up all the same
        }
    }

    // waits under the lock that's notified when this connection is freed,
    // for as long as the datasource lets a thread wait for a connection
    void awaitFor(java.util.function.BooleanSupplier condition)
    throws DatabaseException {
        synchronized (this) {
            var timeout = datasource_.getPoolWaitTimeout();
            var deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(timeout);
            while (!condition.getAsBoolean()) {
                if (isCleanedUp()) {
                    throw new DatabaseException("The connection was closed while waiting for it.");
                }
                try {
                    if (timeout <= 0) {
                        this.wait();
                    } else {
                        var remaining = deadline - System.nanoTime();
                        if (remaining <= 0) {
                            throw new ConnectionWaitTimeoutException("The connection didn't become free within " + timeout + " ms.", datasource_.getPoolSize(), timeout);
                        }
                        java.util.concurrent.TimeUnit.NANOSECONDS.timedWait(this, remaining);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new DatabaseException("Interrupted while waiting for the connection to become available.", e);
                }
            }
        }
    }

    // keeps the other threads from using this connection, while
    // DbQueryManager lends it, sets a transaction up on it, or runs the user
    // of reserveConnection
    boolean reserve() {
        synchronized (this) {
            // a transaction of this thread that wasn't completed still
            // belongs to it
            if (reservedThread_ != null ||
                (hasTransactionThread() && transactionThread_ != Thread.currentThread())) {
                return false;
            }

            reservedThread_ = Thread.currentThread();
            return true;
        }
    }

    // the transaction that began on it keeps it from the other threads from
    // here on
    void unreserve() {
        synchronized (this) {
            reservedThread_ = null;
            this.notifyAll();
        }
    }

    void release()
    throws DatabaseException {
        synchronized (this) {
            reservedThread_ = null;
            this.notifyAll();
        }
        close();
    }

    /**
     * Indicates whether this connection has an active transaction thread.
     *
     * @return {@code true} is an active transaction thread is present;
     * or
     * <p>{@code false} otherwise.
     */
    private boolean hasTransactionThread() {
        return transactionThread_ != null;
    }

    /**
     * Indicates whether the current thread has a valid transaction going on
     * for the execution of statements.
     * <p>If an exception is thrown, this {@code DbConnection} is
     * automatically closed and if it's part of a pool, a new connection
     * takes its place when a thread needs one.
     *
     * @return {@code true} if a transaction is active that can be used
     * by the current thread; or
     * <p>{@code false} if the connection is closed, doesn't support
     * transactions, has no active transaction or has a transaction that was
     * started by another thread.
     * @throws DatabaseException when errors occurred during the
     *                           verification of the connection's open status and support for
     *                           transactions
     * @see #supportsTransactions()
     * @see #beginTransaction()
     * @see #commit()
     * @see #rollback()
     * @see #isFree()
     * @since 1.0
     */
    public boolean isTransactionValidForThread() {
        synchronized (this) {
            if (!hasTransactionThread()) {
                return false;
            }

            return transactionThread_ == Thread.currentThread();

        }
    }

    /**
     * Indicates whether this {@code DbConnection}'s connection to the
     * database is closed.
     * <p>If an exception is thrown, this {@code DbConnection} is
     * automatically cleaned up. Also, any ongoing transaction will be
     * rolled-back automatically.
     *
     * @return {@code true} when this {@code DbConnection} is
     * closed; or
     * <p>{@code false} if it's connected.
     * @throws DatabaseException when an error occurred during the
     *                           verification of the JDBC connection's closed status
     * @since 1.0
     */
    public boolean isClosed()
    throws DatabaseException {
        try {
            var connection = connection_;
            if (null == connection) {
                return true;
            }

            return connection.isClosed();
        } catch (SQLException e) {
            cleanup();
            throw new ConnectionStatusErrorException(datasource_, e);
        }
    }

    /**
     * Retrieves a {@code DatabaseMetaData} object that contains metadata
     * about the database to which this {@code DbConnection} object
     * represents a connection. The metadata includes information about the
     * database's tables, its supported SQL grammar, its stored procedures,
     * the capabilities of this connection, and so on.
     * <p>If an exception is thrown and this {@code DbConnection} no longer
     * works, it's automatically closed and if it's part of a pool, a new connection
     * takes its place when a thread needs one. Also, any
     * ongoing transaction will be rolled-back automatically.
     *
     * @return a {@code DatabaseMetaData} object for this
     * {@code DbConnection} instance; or
     * <p>{@code null} if the {@code DbConnection} instance is not
     * connected.
     * @throws DatabaseException if a database access error occurs
     */
    public DatabaseMetaData getMetaData()
    throws DatabaseException {
        try {
            detectCleanup();

            return connection_.getMetaData();
        } catch (DatabaseException e) {
            throw e;
        } catch (Exception e) {
            handleCreationException();
            throw new ConnectionMetaDataErrorException(datasource_, e);
        }
    }

    /**
     * Retrieves the current transaction isolation level of this
     * {@code DbConnection} object. The constants defined in the interface
     * {@code Connection} are the possible transaction isolation levels.
     *
     * @return the transaction isolation level constant defined in the {@code {@link
     * java.sql.Connection Connection}} interface
     * @throws DatabaseException if a database access error occurs
     * @see java.sql.Connection
     * @since 1.10
     */
    public int getTransactionIsolation()
    throws DatabaseException {
        try {
            detectCleanup();

            return connection_.getTransactionIsolation();
        } catch (DatabaseException e) {
            throw e;
        } catch (Exception e) {
            handleCreationException();
            throw new ConnectionMetaDataErrorException(datasource_, e);
        }
    }

    /**
     * Attempts to change the transaction isolation level for this
     * {@code DbConnection} object to the one given. The constants
     * defined in the interface {@code Connection} are the possible
     * transaction isolation levels.
     *
     * @param level transaction isolation level constant defined in the {@code {@link
     *              java.sql.Connection Connection}} interface
     * @throws DatabaseException if a database access error occurs
     * @see java.sql.Connection
     */
    public void setTransactionIsolation(int level)
    throws DatabaseException {
        try {
            detectCleanup();

            connection_.setTransactionIsolation(level);
        } catch (DatabaseException e) {
            throw e;
        } catch (Exception e) {
            handleCreationException();
            throw new ConnectionMetaDataErrorException(datasource_, e);
        }
    }

    /**
     * Simply clones the instance with the default clone method. This creates
     * a shallow copy of all fields and the clone will in fact just be another
     * reference to the same underlying data. The independence of each cloned
     * instance is consciously not respected since they rely on resources that
     * can't be cloned.
     *
     * @since 1.0
     */
    public Object clone() {
        try {
            return super.clone();
        } catch (CloneNotSupportedException e) {
            // this should never happen
            Logger.getLogger("rife.database").severe(ExceptionUtils.getExceptionStackTrace(e));
            return null;
        }
    }
}


