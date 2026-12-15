/*
 * Copyright 2001-2023 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.database;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ArgumentsSource;
import rife.database.exceptions.DatabaseException;
import rife.database.exceptions.RollbackException;
import rife.database.queries.*;
import rife.template.TemplateFactory;
import rife.tools.*;
import rife.tools.exceptions.ControlFlowRuntimeException;
import rife.tools.exceptions.LightweightError;
import rife.tools.exceptions.FileUtilsErrorException;

import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.util.Calendar;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static rife.database.TestDatasources.PGSQL;

public class TestDbQueryManager {
    public void tearDown(Datasource datasource) {
        try {
            var connection = datasource.getConnection();

            // drop the test table
            var statement = connection.createStatement();
            try {
                try {
                    statement.executeUpdate(new DropTable(datasource).table("tbltest"));
                } catch (DatabaseException e) { /* don't do anything */ }
            } finally {
                try {
                    statement.close();
                } catch (DatabaseException e) { /* don't do anything */ }
            }

            connection.close();
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testIllegalInstantiation(Datasource datasource) {
        try {
            new DbQueryManager(null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testInstantiation(Datasource datasource) {
        try {
            var manager = new DbQueryManager(datasource);
            assertNotNull(manager);
            assertSame(manager.getDatasource(), datasource);
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testIllegalExecuteUpdateSql(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            manager.executeUpdate((String) null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        } finally {
            tearDown(datasource);
        }
    }

    @DatasourceEnabledIf(TestDatasourceIdentifier.PGSQL)
    void testTransactionUserCommit() {
        final var datasource = PGSQL;
        final var manager = new DbQueryManager(datasource);
        var create = "CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))";
        manager.executeUpdate(create);
        try {
            final var insert = "INSERT INTO tbltest VALUES (232, 'somestring')";
            final var select = new Select(datasource).from("tbltest").field("count(*)");

            final int[] other_first_int = {-1};
            if (manager.getConnection().supportsTransactions()) {
                // ensure that the transaction isn't committed yet
                // since this should only happen after the last transaction user
                final var isolation_monitor = new Object();
                var other_thread = new Thread(() -> {
                    other_first_int[0] = manager.executeGetFirstInt(select);

                    synchronized (isolation_monitor) {
                        isolation_monitor.notifyAll();
                    }
                });

                other_thread.start();

                manager.inTransaction(new DbTransactionUserWithoutResult<>() {
                    public void useTransactionWithoutResult()
                    throws InnerClassException {
                        manager.executeUpdate(insert);
                        assertEquals(1, manager.executeGetFirstInt(select));

                        manager.inTransaction(() -> {
                            manager.inTransaction(() -> {
                                manager.executeUpdate(insert);
                                assertEquals(2, manager.executeGetFirstInt(select));
                            });

                            manager.executeUpdate(insert);
                            assertEquals(3, manager.executeGetFirstInt(select));
                        });

                        assertEquals(3, manager.executeGetFirstInt(select));

                        synchronized (isolation_monitor) {
                            if (other_thread.isAlive()) {
                                try {
                                    isolation_monitor.wait(5000);
                                } catch (InterruptedException ignored) {
                                }
                            }
                        }
                    }

                    public int getTransactionIsolation() {
                        return Connection.TRANSACTION_REPEATABLE_READ;
                    }
                });

                try {
                    other_thread.join(5000);
                } catch (InterruptedException e) {
                    throw new RuntimeException(e);
                }

                assertEquals(0, other_first_int[0]);

                assertEquals(3, manager.executeGetFirstInt(select));
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testNestedTransactionUserInheritsIsolation(Datasource datasource) {
        final var manager = new DbQueryManager(datasource);
        var create = "CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))";
        manager.executeUpdate(create);
        try {
            final var insert = "INSERT INTO tbltest VALUES (232, 'somestring')";

            if (manager.getConnection().supportsTransactions()) {
                var original_isolation = manager.getConnection().getTransactionIsolation();
                assertNotEquals(Connection.TRANSACTION_SERIALIZABLE, original_isolation);

                final var transaction_connection = new DbConnection[1];
                manager.inTransaction(() -> {
                    transaction_connection[0] = manager.getConnection();
                    manager.inTransaction(new DbTransactionUserWithoutResult<>() {
                        public void useTransactionWithoutResult()
                        throws InnerClassException {
                            assertEquals(original_isolation, transaction_connection[0].getTransactionIsolation());
                            manager.executeUpdate(insert);
                        }

                        public int getTransactionIsolation() {
                            return Connection.TRANSACTION_SERIALIZABLE;
                        }
                    });
                    assertEquals(original_isolation, transaction_connection[0].getTransactionIsolation());
                });

                assertEquals(original_isolation, transaction_connection[0].getTransactionIsolation());
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @org.junit.jupiter.api.Test
    void testTransactionWithoutSupportStillHandsTheConnectionBack() {
        // a datasource whose driver has no transactions never starts one, so
        // an unpooled connection is only ever released by the level that took
        // it out
        var closed = new int[]{0};
        var datasource = transactionless(closed);

        var probe = datasource.getConnection();
        assertFalse(probe.supportsTransactions(), "the proxy has to say it has no transactions");
        assertEquals(0, closed[0], "asking a connection about transactions closed it");

        var ran = new boolean[]{false};
        new DbQueryManager(datasource).inTransaction(() -> ran[0] = true);
        assertTrue(ran[0]);
        assertEquals(1, closed[0], "the connection wasn't released by the level that took it out");

        // and an exception releases the connection too
        assertThrows(IllegalStateException.class, () ->
            new DbQueryManager(datasource).inTransaction(() -> {
                throw new IllegalStateException("no");
            }));
        assertEquals(2, closed[0]);

        // as does a rollback with nothing to roll back
        assertThrows(RollbackException.class, () ->
            new DbQueryManager(datasource).inTransaction(() -> {
                throw new RollbackException();
            }));
        assertEquals(3, closed[0]);
    }

    /**
     * A datasource of connections that say they have no transactions, which
     * none of the databases that these tests run against do, and that count
     * how often one of them was released.
     */
    private Datasource transactionless(int[] closed) {
        var real = TestDatasources.H2;
        var source = new javax.sql.DataSource() {
            public Connection getConnection()
            throws SQLException {
                var connection = DriverManager.getConnection(real.getUrl(), real.getUser(), real.getPassword());
                return (Connection) java.lang.reflect.Proxy.newProxyInstance(
                    getClass().getClassLoader(), new Class<?>[]{Connection.class},
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "getMetaData" -> {
                                var data = connection.getMetaData();
                                return java.lang.reflect.Proxy.newProxyInstance(
                                    getClass().getClassLoader(), new Class<?>[]{DatabaseMetaData.class},
                                    (p, m, a) -> "supportsTransactions".equals(m.getName()) ? Boolean.FALSE : m.invoke(data, a));
                            }
                            case "close" -> {
                                closed[0]++;
                                connection.close();
                                return null;
                            }
                            default -> {
                                return method.invoke(connection, args);
                            }
                        }
                    });
            }

            public Connection getConnection(String user, String password)
            throws SQLException {
                return getConnection();
            }

            public java.util.logging.Logger getParentLogger() { return null; }
            public java.io.PrintWriter getLogWriter() { return null; }
            public void setLogWriter(java.io.PrintWriter out) { }
            public void setLoginTimeout(int seconds) { }
            public int getLoginTimeout() { return 0; }
            public <T> T unwrap(Class<T> iface) { return null; }
            public boolean isWrapperFor(Class<?> iface) { return false; }
        };

        return new Datasource(source, 0);
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testATransactionNeverBeginsOnAConnectionThatIsBeingRead(Datasource datasource)
    throws Exception {
        // a single connection is the one that both of them would be given
        var single = new Datasource(datasource.getDriver(), datasource.getUrl(), datasource.getUser(), datasource.getPassword(), 1);
        var manager = new DbQueryManager(single);
        manager.executeUpdate("CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))");
        try {
            manager.executeUpdate("INSERT INTO tbltest VALUES (1, 'read')");
            var reading = new java.util.concurrent.CountDownLatch(1);
            var began = new java.util.concurrent.CountDownLatch(1);
            var beganWhileReading = new boolean[1];
            var errors = java.util.Collections.synchronizedList(new java.util.ArrayList<Throwable>());
            var reader = new Thread(() -> {
                try {
                    manager.executeFetchFirst(new Select(single).from("tbltest"), new DbRowProcessor() {
                        public boolean processRow(ResultSet resultSet)
                        throws SQLException {
                            reading.countDown();
                            try {
                                beganWhileReading[0] = began.await(300, java.util.concurrent.TimeUnit.MILLISECONDS);
                            } catch (InterruptedException e) {
                                throw new RuntimeException(e);
                            }
                            return true;
                        }
                    });
                } catch (Throwable e) {
                    errors.add(e);
                }
            });
            var transaction = new Thread(() -> {
                try {
                    assertTrue(reading.await(10, java.util.concurrent.TimeUnit.SECONDS));
                    manager.inTransaction(() -> {
                        began.countDown();
                        manager.executeUpdate("INSERT INTO tbltest VALUES (2, 'written')");
                    });
                } catch (Throwable e) {
                    errors.add(e);
                }
            });
            reader.start();
            transaction.start();
            reader.join(10_000);
            transaction.join(10_000);
            assertFalse(reader.isAlive());
            assertFalse(transaction.isAlive());

            assertTrue(errors.isEmpty(), errors.toString());
            assertFalse(beganWhileReading[0], "the transaction began on the connection that was being read");
            assertEquals(2, manager.executeGetFirstInt(new Select(single).field("count(*)").from("tbltest")));
        } finally {
            tearDown(single);
            single.getPool().cleanup();
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testAConnectionIsNeverLentWhileATransactionIsSetUpOnIt(Datasource datasource)
    throws Exception {
        var single = new Datasource(datasource.getDriver(), datasource.getUrl(), datasource.getUser(), datasource.getPassword(), 1);
        var manager = new DbQueryManager(single);
        manager.executeUpdate("CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))");
        try {
            manager.executeUpdate("INSERT INTO tbltest VALUES (1, 'read')");
            var picked = new java.util.concurrent.CountDownLatch(1);
            var reading = new java.util.concurrent.CountDownLatch(1);
            var checked = new java.util.concurrent.CountDownLatch(1);
            var readerInside = new java.util.concurrent.atomic.AtomicBoolean();
            var overlapped = new boolean[1];
            var errors = java.util.Collections.synchronizedList(new java.util.ArrayList<Throwable>());
            // the transaction has its connection and is asked for its
            // isolation when the read starts
            var transaction = new Thread(() -> {
                try {
                    manager.inTransaction(new DbTransactionUserWithoutResult<>() {
                        public int getTransactionIsolation() {
                            picked.countDown();
                            try {
                                reading.await(200, java.util.concurrent.TimeUnit.MILLISECONDS);
                            } catch (InterruptedException e) {
                                throw new RuntimeException(e);
                            }
                            return -1;
                        }

                        public void useTransactionWithoutResult() {
                            overlapped[0] = readerInside.get();
                            checked.countDown();
                            manager.executeUpdate("INSERT INTO tbltest VALUES (2, 'written')");
                        }
                    });
                } catch (Throwable e) {
                    errors.add(e);
                }
            });
            var reader = new Thread(() -> {
                try {
                    assertTrue(picked.await(10, java.util.concurrent.TimeUnit.SECONDS));
                    manager.executeFetchFirst(new Select(single).from("tbltest"), new DbRowProcessor() {
                        public boolean processRow(ResultSet resultSet)
                        throws SQLException {
                            readerInside.set(true);
                            reading.countDown();
                            try {
                                checked.await(200, java.util.concurrent.TimeUnit.MILLISECONDS);
                            } catch (InterruptedException e) {
                                throw new RuntimeException(e);
                            }
                            readerInside.set(false);
                            return true;
                        }
                    });
                } catch (Throwable e) {
                    errors.add(e);
                }
            });
            transaction.start();
            reader.start();
            transaction.join(10_000);
            reader.join(10_000);
            assertFalse(transaction.isAlive());
            assertFalse(reader.isAlive());

            assertTrue(errors.isEmpty(), errors.toString());
            assertFalse(overlapped[0], "the connection was lent while the transaction was set up on it");
            assertEquals(2, manager.executeGetFirstInt(new Select(single).field("count(*)").from("tbltest")));
        } finally {
            tearDown(single);
            single.getPool().cleanup();
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testARawTransactionWaitsForALentConnection(Datasource datasource)
    throws Exception {
        var single = new Datasource(datasource.getDriver(), datasource.getUrl(), datasource.getUser(), datasource.getPassword(), 1);
        var manager = new DbQueryManager(single);
        manager.executeUpdate("CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))");
        try {
            manager.executeUpdate("INSERT INTO tbltest VALUES (1, 'read')");
            if (!manager.getConnection().supportsTransactions()) {
                return;
            }
            // obtained while it was free, and lent before the transaction
            // is asked for
            var raw = single.getConnection();
            var reading = new java.util.concurrent.CountDownLatch(1);
            var asked = new java.util.concurrent.CountDownLatch(1);
            var errors = java.util.Collections.synchronizedList(new java.util.ArrayList<Throwable>());
            var reader = new Thread(() -> {
                try {
                    manager.executeFetchFirst(new Select(single).from("tbltest"), new DbRowProcessor() {
                        public boolean processRow(ResultSet resultSet) {
                            reading.countDown();
                            try {
                                asked.await(10, java.util.concurrent.TimeUnit.SECONDS);
                            } catch (InterruptedException e) {
                                throw new RuntimeException(e);
                            }
                            return true;
                        }
                    });
                } catch (Throwable e) {
                    errors.add(e);
                }
            });
            var began = new java.util.concurrent.atomic.AtomicBoolean();
            var beginner = new Thread(() -> {
                try {
                    began.set(raw.beginTransaction());
                    raw.rollback();
                } catch (Throwable e) {
                    errors.add(e);
                }
            });
            reader.start();
            assertTrue(reading.await(10, java.util.concurrent.TimeUnit.SECONDS));
            try {
                beginner.start();
                for (var i = 0; i < 500 && !isWaiting(beginner); i++) {
                    Thread.sleep(2);
                }
                assertTrue(beginner.isAlive(), "a transaction began on the connection that another thread was reading through");
                assertFalse(began.get());
            } finally {
                asked.countDown();
                reader.join(10_000);
                beginner.join(10_000);
            }
            assertFalse(reader.isAlive());
            assertFalse(beginner.isAlive());
            assertTrue(errors.isEmpty(), errors.toString());
            assertTrue(began.get(), "the transaction didn't begin once the connection was free");
        } finally {
            tearDown(single);
            single.getPool().cleanup();
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testAStatementStopsWaitingForAConnectionThatIsClosedMeanwhile(Datasource datasource)
    throws Exception {
        var single = new Datasource(datasource.getDriver(), datasource.getUrl(), datasource.getUser(), datasource.getPassword(), 1);
        var manager = new DbQueryManager(single);
        manager.executeUpdate("CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))");
        try {
            manager.executeUpdate("INSERT INTO tbltest VALUES (1, 'read')");
            // the connection is closed while the statement waits, which only
            // goes wrong when the closing ends before the statement looks again
            for (var attempt = 0; attempt < 30; attempt++) {
                var raw = single.getConnection();
                var statement = raw.createStatement();
                var reading = new java.util.concurrent.CountDownLatch(1);
                var waiting = new java.util.concurrent.CountDownLatch(1);
                var reader = new Thread(() -> {
                    try {
                        manager.executeFetchFirst(new Select(single).from("tbltest"), new DbRowProcessor() {
                            public boolean processRow(ResultSet resultSet) {
                                reading.countDown();
                                try {
                                    waiting.await(10, java.util.concurrent.TimeUnit.SECONDS);
                                    raw.handleException();
                                } catch (Exception e) {
                                    // the connection is gone either way
                                }
                                return true;
                            }
                        });
                    } catch (Throwable e) {
                        // it read from the connection that was closed
                    }
                });
                var waiter = new Thread(() -> {
                    try {
                        statement.executeQuery(new Select(single).from("tbltest"));
                    } catch (Throwable e) {
                        // the connection was closed
                    }
                });
                reader.setDaemon(true);
                waiter.setDaemon(true);
                reader.start();
                assertTrue(reading.await(10, java.util.concurrent.TimeUnit.SECONDS));
                waiter.start();
                for (var i = 0; i < 500 && !isWaiting(waiter); i++) {
                    Thread.sleep(2);
                }
                assertTrue(isWaiting(waiter), waiter.getState().toString());
                waiting.countDown();
                reader.join(10_000);
                waiter.join(2_000);

                assertFalse(reader.isAlive());
                assertFalse(waiter.isAlive(), "the statement kept waiting for a connection that was closed, attempt " + attempt);
            }
        } finally {
            tearDown(single);
            single.getPool().cleanup();
        }
    }

    // an H2 data source whose statements return from cancel() without
    // throwing once they're closed, like the PostgreSQL and MySQL drivers do
    private static class QuietCancel implements javax.sql.DataSource {
        private final String url_;

        QuietCancel(String url) {
            url_ = url;
        }

        private static Object wrap(Object target, Class<?> type) {
            return java.lang.reflect.Proxy.newProxyInstance(QuietCancel.class.getClassLoader(), new Class<?>[]{type}, (proxy, method, arguments) -> {
                if (method.getName().equals("cancel") && target instanceof java.sql.Statement) {
                    return null;
                }
                try {
                    var result = method.invoke(target, arguments);
                    if (result instanceof java.sql.PreparedStatement statement) return wrap(statement, java.sql.PreparedStatement.class);
                    if (result instanceof java.sql.Statement statement) return wrap(statement, java.sql.Statement.class);
                    return result;
                } catch (java.lang.reflect.InvocationTargetException e) {
                    throw e.getCause();
                }
            });
        }

        public java.sql.Connection getConnection() throws java.sql.SQLException {
            return (java.sql.Connection) wrap(new org.h2.Driver().connect(url_, new java.util.Properties()), java.sql.Connection.class);
        }

        public java.sql.Connection getConnection(String user, String password) throws java.sql.SQLException {
            return getConnection();
        }

        public java.io.PrintWriter getLogWriter() {
            return null;
        }

        public void setLogWriter(java.io.PrintWriter out) {
        }

        public void setLoginTimeout(int seconds) {
        }

        public int getLoginTimeout() {
            return 0;
        }

        public java.util.logging.Logger getParentLogger() {
            return java.util.logging.Logger.getGlobal();
        }

        public <T> T unwrap(Class<T> type) {
            return null;
        }

        public boolean isWrapperFor(Class<?> type) {
            return false;
        }
    }

    @Test
    void testAStatementStopsWaitingWhenTheConnectionIsClosedWithoutAnError()
    throws Exception {
        var single = new Datasource(new QuietCancel("jdbc:h2:mem:quietcancel;DB_CLOSE_DELAY=-1"), "org.h2.Driver", "sa", "", 1);
        // the wait would otherwise only end when its time is up
        single.setPoolWaitTimeout(0);
        var manager = new DbQueryManager(single);
        try {
            var statement = single.getConnection().createStatement();
            var inside = new java.util.concurrent.CountDownLatch(1);
            var close = new java.util.concurrent.CountDownLatch(1);
            var holder = new Thread(() -> {
                try {
                    manager.inTransaction(() -> {
                        inside.countDown();
                        try {
                            close.await(10, java.util.concurrent.TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            throw new RuntimeException(e);
                        }
                        single.getPool().cleanup();
                    });
                } catch (Throwable e) {
                    // the transaction's connection is gone
                }
            });
            var waiter = new Thread(() -> {
                try {
                    statement.executeQuery("SELECT 1");
                } catch (Throwable e) {
                    // the connection was closed
                }
            });
            holder.setDaemon(true);
            waiter.setDaemon(true);
            holder.start();
            assertTrue(inside.await(10, java.util.concurrent.TimeUnit.SECONDS));
            waiter.start();
            for (var i = 0; i < 500 && !isWaiting(waiter); i++) {
                Thread.sleep(2);
            }
            assertTrue(isWaiting(waiter), waiter.getState().toString());
            close.countDown();
            holder.join(10_000);
            waiter.join(2_000);

            assertFalse(holder.isAlive());
            assertFalse(waiter.isAlive(), "the statement kept waiting for a connection that was closed");
        } finally {
            single.getPool().cleanup();
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testAThreadGetsTheConnectionOfItsOwnOpenTransaction(Datasource datasource) {
        var single = new Datasource(datasource.getDriver(), datasource.getUrl(), datasource.getUser(), datasource.getPassword(), 1);
        // a thread that waited for itself would only stop when its time is up
        single.setPoolWaitTimeout(2_000);
        var manager = new DbQueryManager(single);
        manager.executeUpdate("CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))");
        DbConnection open = null;
        try {
            manager.executeUpdate("INSERT INTO tbltest VALUES (1, 'read')");
            var opened = new DbConnection[1];
            // a transaction that its code began and didn't complete
            manager.executeFetchFirst(new Select(single).from("tbltest"), new DbRowProcessor() {
                public boolean processRow(ResultSet resultSet) {
                    opened[0] = single.getConnection();
                    assertTrue(opened[0].beginTransaction());
                    return false;
                }
            });
            open = opened[0];

            assertEquals(1, manager.executeGetFirstInt(new Select(single).field("id").from("tbltest")));
        } finally {
            if (open != null) {
                open.rollback();
            }
            tearDown(single);
            single.getPool().cleanup();
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testAQueryThatCantBePreparedLeavesItsConnectionWorking(Datasource datasource) {
        var single = new Datasource(datasource.getDriver(), datasource.getUrl(), datasource.getUser(), datasource.getPassword(), 1);
        var manager = new DbQueryManager(single);
        manager.executeUpdate("CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))");
        try {
            for (var id = 1; id <= 3; id++) {
                manager.executeUpdate("INSERT INTO tbltest VALUES (" + id + ", 'read')");
            }
            var read = new java.util.ArrayList<Integer>();
            var after = new java.util.ArrayList<Integer>();
            Runnable fetch = () -> manager.executeFetchAll(new Select(single).from("tbltest").orderBy("id"), new DbRowProcessor() {
                public boolean processRow(ResultSet resultSet)
                throws SQLException {
                    read.add(resultSet.getInt("id"));
                    if (1 == read.size()) {
                        assertThrows(DatabaseException.class, () -> manager.executeGetFirstInt(new Select(single).field("id").from("tblmissing")));
                        after.add(manager.executeGetFirstInt(new Select(single).field("id").from("tbltest").orderBy("id")));
                    }
                    return true;
                }
            });

            if (single.getAliasedDriver().equals(Datasource.DRIVER_NAME_DERBY)) {
                // Derby closes the results that are being read when a
                // statement fails
                assertThrows(DatabaseException.class, fetch::run);
                assertEquals(List.of(1), read);
            } else {
                fetch.run();
                assertEquals(List.of(1, 2, 3), read);
            }
            assertEquals(List.of(1), after);
        } finally {
            tearDown(single);
            single.getPool().cleanup();
        }
    }

    // a wait that has a time limit is a timed one
    private static boolean isWaiting(Thread thread) {
        var state = thread.getState();
        return Thread.State.WAITING == state || Thread.State.TIMED_WAITING == state;
    }

    // runs the waiter while another thread reads through the only connection
    // and gives it the connection that's being read through
    private static void whileTheOnlyConnectionIsRead(Datasource single, DbQueryManager manager, java.util.function.Consumer<DbConnection> waiter)
    throws Exception {
        var reading = new java.util.concurrent.CountDownLatch(1);
        var done = new java.util.concurrent.CountDownLatch(1);
        var read = new DbConnection[1];
        var reader = new Thread(() -> manager.executeFetchFirst(new Select(single).from("tbltest"), new DbRowProcessor() {
            public boolean processRow(ResultSet resultSet) {
                read[0] = single.getConnection();
                reading.countDown();
                try {
                    done.await(10, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    throw new RuntimeException(e);
                }
                return false;
            }
        }));
        reader.setDaemon(true);
        reader.start();
        try {
            assertTrue(reading.await(10, java.util.concurrent.TimeUnit.SECONDS));
            waiter.accept(read[0]);
        } finally {
            done.countDown();
            reader.join(10_000);
        }
        assertFalse(reader.isAlive());
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testAThreadStopsWaitingForThePoolWhenItsTimeIsUp(Datasource datasource)
    throws Exception {
        var single = new Datasource(datasource.getDriver(), datasource.getUrl(), datasource.getUser(), datasource.getPassword(), 1);
        assertEquals(Datasource.DEFAULT_POOL_WAIT_TIMEOUT, single.getPoolWaitTimeout());
        single.setPoolWaitTimeout(300);
        var manager = new DbQueryManager(single);
        manager.executeUpdate("CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))");
        try {
            manager.executeUpdate("INSERT INTO tbltest VALUES (1, 'read')");
            whileTheOnlyConnectionIsRead(single, manager, read -> {
                var start = System.nanoTime();
                var e = assertThrows(rife.database.exceptions.ConnectionWaitTimeoutException.class,
                    () -> manager.executeGetFirstInt(new Select(single).field("id").from("tbltest")));
                var waited = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
                assertTrue(waited >= 300 && waited < 5_000, "waited " + waited + " ms");
                assertEquals(1, e.getPoolSize());
                assertEquals(300, e.getTimeout());
            });
        } finally {
            tearDown(single);
            single.getPool().cleanup();
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testAThreadThatWaitsForThePoolCanBeInterrupted(Datasource datasource)
    throws Exception {
        var single = new Datasource(datasource.getDriver(), datasource.getUrl(), datasource.getUser(), datasource.getPassword(), 1);
        single.setPoolWaitTimeout(0);
        var manager = new DbQueryManager(single);
        manager.executeUpdate("CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))");
        try {
            manager.executeUpdate("INSERT INTO tbltest VALUES (1, 'read')");
            whileTheOnlyConnectionIsRead(single, manager, read -> {
                var failed = new Throwable[1];
                var interrupted = new boolean[1];
                var waiter = new Thread(() -> {
                    try {
                        manager.executeGetFirstInt(new Select(single).field("id").from("tbltest"));
                    } catch (Throwable e) {
                        failed[0] = e;
                    }
                    interrupted[0] = Thread.currentThread().isInterrupted();
                });
                waiter.setDaemon(true);
                waiter.start();
                try {
                    for (var i = 0; i < 500 && !isWaiting(waiter); i++) {
                        Thread.sleep(2);
                    }
                    assertTrue(isWaiting(waiter), waiter.getState().toString());
                    waiter.interrupt();
                    waiter.join(2_000);
                } catch (InterruptedException e) {
                    throw new RuntimeException(e);
                }
                assertFalse(waiter.isAlive(), "the interrupted thread kept waiting for the pool");
                assertInstanceOf(DatabaseException.class, failed[0]);
                assertTrue(interrupted[0]);
            });
        } finally {
            tearDown(single);
            single.getPool().cleanup();
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testEveryThreadThatWaitsToStartATransactionCanBeInterrupted(Datasource datasource)
    throws Exception {
        var single = new Datasource(datasource.getDriver(), datasource.getUrl(), datasource.getUser(), datasource.getPassword(), 1);
        single.setPoolWaitTimeout(0);
        var manager = new DbQueryManager(single);
        manager.executeUpdate("CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))");
        try {
            manager.executeUpdate("INSERT INTO tbltest VALUES (1, 'read')");
            whileTheOnlyConnectionIsRead(single, manager, read -> {
                var waiters = new Thread[2];
                var failed = new Throwable[2];
                try {
                    for (var i = 0; i < waiters.length; i++) {
                        var index = i;
                        waiters[i] = new Thread(() -> {
                            try {
                                manager.inTransaction(() -> manager.executeGetFirstInt(new Select(single).field("id").from("tbltest")));
                            } catch (Throwable e) {
                                failed[index] = e;
                            }
                        });
                        waiters[i].setDaemon(true);
                        waiters[i].start();
                        for (var j = 0; j < 500 && !isWaiting(waiters[i]); j++) {
                            Thread.sleep(2);
                        }
                    }
                    // the thread that started waiting last
                    waiters[1].interrupt();
                    waiters[1].join(2_000);
                    assertFalse(waiters[1].isAlive(), "the interrupted thread kept waiting to start its transaction");
                    assertInstanceOf(DatabaseException.class, failed[1]);
                    waiters[0].interrupt();
                    waiters[0].join(2_000);
                    assertFalse(waiters[0].isAlive());
                } catch (InterruptedException e) {
                    throw new RuntimeException(e);
                }
            });
        } finally {
            tearDown(single);
            single.getPool().cleanup();
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testAConnectionThatReplacesABrokenOneGoesToAWaitingThread(Datasource datasource)
    throws Exception {
        var single = new Datasource(datasource.getDriver(), datasource.getUrl(), datasource.getUser(), datasource.getPassword(), 1);
        single.setPoolWaitTimeout(0);
        var manager = new DbQueryManager(single);
        manager.executeUpdate("CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))");
        try {
            manager.executeUpdate("INSERT INTO tbltest VALUES (1, 'read')");
            whileTheOnlyConnectionIsRead(single, manager, read -> {
                var result = new Integer[1];
                var waiter = new Thread(() -> result[0] = manager.executeGetFirstInt(new Select(single).field("id").from("tbltest")));
                waiter.setDaemon(true);
                waiter.start();
                try {
                    for (var i = 0; i < 500 && !isWaiting(waiter); i++) {
                        Thread.sleep(2);
                    }
                    assertTrue(isWaiting(waiter), waiter.getState().toString());
                    // the reader's connection breaks and is replaced, while
                    // the reader is still in its row processor
                    single.getPool().recreateConnection(read);
                    waiter.join(2_000);
                } catch (InterruptedException e) {
                    throw new RuntimeException(e);
                }
                assertFalse(waiter.isAlive(), "the waiting thread didn't get the connection that replaced the broken one");
                assertEquals(1, result[0]);
            });
        } finally {
            tearDown(single);
            single.getPool().cleanup();
        }
    }

    // an H2 data source that can refuse new connections, make a connect wait,
    // or make one thread's statement close wait, like a database that fails
    private static class Faulty implements javax.sql.DataSource {
        private final String url_;
        volatile boolean refuse_ = false;
        volatile int limit_ = Integer.MAX_VALUE;
        final java.util.concurrent.atomic.AtomicInteger opened_ = new java.util.concurrent.atomic.AtomicInteger();
        volatile java.util.concurrent.CountDownLatch connectGate_ = null;
        volatile long connectDelay_ = 0;
        volatile Thread slowCloser_ = null;
        final java.util.concurrent.CountDownLatch closeGate_ = new java.util.concurrent.CountDownLatch(1);
        volatile Thread slowRollbacker_ = null;
        final java.util.concurrent.CountDownLatch rollbackGate_ = new java.util.concurrent.CountDownLatch(1);
        volatile boolean uncheckedStatementClose_ = false;
        final java.util.List<java.sql.Connection> jdbc_ = new java.util.concurrent.CopyOnWriteArrayList<>();

        Faulty(String name) {
            url_ = "jdbc:h2:mem:" + name + ";DB_CLOSE_DELAY=-1";
        }

        Datasource datasource(int poolSize) {
            var datasource = new Datasource(this, "org.h2.Driver", "sa", "", poolSize);
            datasource.setPoolWaitTimeout(2_000);
            return datasource;
        }

        private static void await(java.util.concurrent.CountDownLatch gate) {
            try {
                gate.await(10, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        private Object wrap(Object target, Class<?> type) {
            return java.lang.reflect.Proxy.newProxyInstance(Faulty.class.getClassLoader(), new Class<?>[]{type}, (proxy, method, arguments) -> {
                if (method.getName().equals("close") && target instanceof java.sql.Statement &&
                    Thread.currentThread() == slowCloser_) {
                    await(closeGate_);
                }
                if (method.getName().equals("close") && target instanceof java.sql.Statement &&
                    uncheckedStatementClose_) {
                    throw new IllegalStateException("The driver failed to close a statement.");
                }
                if (method.getName().equals("rollback") && target instanceof java.sql.Connection &&
                    Thread.currentThread() == slowRollbacker_) {
                    await(rollbackGate_);
                }
                try {
                    var result = method.invoke(target, arguments);
                    if (result instanceof java.sql.PreparedStatement statement) return wrap(statement, java.sql.PreparedStatement.class);
                    if (result instanceof java.sql.Statement statement) return wrap(statement, java.sql.Statement.class);
                    return result;
                } catch (java.lang.reflect.InvocationTargetException e) {
                    throw e.getCause();
                }
            });
        }

        public java.sql.Connection getConnection() throws java.sql.SQLException {
            if (refuse_ || opened_.get() >= limit_) {
                throw new java.sql.SQLException("The database refuses new connections.", "08004");
            }
            opened_.incrementAndGet();
            var gate = connectGate_;
            if (gate != null) {
                await(gate);
            }
            if (connectDelay_ > 0) {
                try {
                    Thread.sleep(connectDelay_);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            var connection = new org.h2.Driver().connect(url_, new java.util.Properties());
            jdbc_.add(connection);
            return (java.sql.Connection) wrap(connection, java.sql.Connection.class);
        }

        public java.sql.Connection getConnection(String user, String password) throws java.sql.SQLException {
            return getConnection();
        }

        public java.io.PrintWriter getLogWriter() {
            return null;
        }

        public void setLogWriter(java.io.PrintWriter out) {
        }

        public void setLoginTimeout(int seconds) {
        }

        public int getLoginTimeout() {
            return 0;
        }

        public java.util.logging.Logger getParentLogger() {
            return java.util.logging.Logger.getGlobal();
        }

        public <T> T unwrap(Class<T> type) {
            return null;
        }

        public boolean isWrapperFor(Class<?> type) {
            return false;
        }
    }

    // runs the holder in a thread that keeps the connection it was lent
    // until the returned latch is counted down
    private static Thread holdALentConnection(DbQueryManager manager, DbConnection[] held, java.util.concurrent.CountDownLatch release, Runnable afterwards)
    throws InterruptedException {
        var holding = new java.util.concurrent.CountDownLatch(1);
        var datasource = manager.getDatasource();
        var holder = new Thread(() -> {
            try {
                manager.executeFetchFirst(new Select(datasource).from("tbltest"), new DbRowProcessor() {
                    public boolean processRow(ResultSet resultSet) {
                        held[0] = datasource.getConnection();
                        holding.countDown();
                        try {
                            release.await(10, java.util.concurrent.TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            throw new RuntimeException(e);
                        }
                        return false;
                    }
                });
            } catch (DatabaseException ignored) {
                // the connection it holds can be broken by the test
            }
            if (afterwards != null) {
                afterwards.run();
            }
        });
        holder.setDaemon(true);
        holder.start();
        assertTrue(holding.await(10, java.util.concurrent.TimeUnit.SECONDS));
        return holder;
    }

    @Test
    void testAFailedReplacementLeavesTheOtherConnectionsWorking()
    throws Exception {
        var faulty = new Faulty("failedreplacement");
        var setup = new DbQueryManager(faulty.datasource(0));
        setup.executeUpdate("CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))");
        setup.executeUpdate("INSERT INTO tbltest VALUES (0, 'zero')");
        var pooled = faulty.datasource(2);
        pooled.setPoolWaitTimeout(300);
        var manager = new DbQueryManager(pooled);
        try {
            var in_transaction = new java.util.concurrent.CountDownLatch(1);
            var go_on = new java.util.concurrent.CountDownLatch(1);
            var error = new Throwable[1];
            var transaction = new Thread(() -> {
                try {
                    manager.inTransaction(() -> {
                        manager.executeUpdate("INSERT INTO tbltest VALUES (1, 'first')");
                        in_transaction.countDown();
                        try {
                            go_on.await(10, java.util.concurrent.TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            throw new RuntimeException(e);
                        }
                        manager.executeUpdate("INSERT INTO tbltest VALUES (2, 'second')");
                    });
                } catch (Throwable e) {
                    error[0] = e;
                }
            });
            transaction.setDaemon(true);
            transaction.start();
            assertTrue(in_transaction.await(10, java.util.concurrent.TimeUnit.SECONDS));

            // the other connection breaks while the database refuses new ones
            var broken = new DbConnection[1];
            manager.executeFetchFirst(new Select(pooled).from("tbltest"), new DbRowProcessor() {
                public boolean processRow(ResultSet resultSet) {
                    broken[0] = pooled.getConnection();
                    return false;
                }
            });
            faulty.refuse_ = true;
            try {
                pooled.getPool().recreateConnection(broken[0]);
            } catch (DatabaseException ignored) {
            }
            assertThrows(DatabaseException.class, () -> manager.executeGetFirstInt(new Select(pooled).field("id").from("tbltest")));

            go_on.countDown();
            transaction.join(5_000);
            assertFalse(transaction.isAlive());
            assertNull(error[0]);

            faulty.refuse_ = false;
            assertEquals(3, manager.executeGetFirstInt(new Select(pooled).field("count(*)").from("tbltest")));
        } finally {
            faulty.refuse_ = false;
            pooled.getPool().cleanup();
            setup.executeUpdate("DROP TABLE tbltest");
        }
    }

    @Test
    void testAPoolLargerThanTheDatabaseAllowsOpensWhatItNeeds()
    throws Exception {
        var faulty = new Faulty("poollargerthanallowed");
        var pooled = faulty.datasource(3);
        var manager = new DbQueryManager(pooled);
        faulty.limit_ = 1;
        try {
            manager.executeUpdate("CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))");
            manager.executeUpdate("INSERT INTO tbltest VALUES (1, 'one')");
            assertEquals(1, manager.executeGetFirstInt(new Select(pooled).field("id").from("tbltest")));
            assertEquals(1, faulty.opened_.get());
            manager.executeUpdate("DROP TABLE tbltest");
        } finally {
            pooled.getPool().cleanup();
        }
    }

    @Test
    void testAFreeConnectionIsLentBeforeABrokenOneIsReplaced()
    throws Exception {
        var faulty = new Faulty("freebeforereplaced");
        var setup = new DbQueryManager(faulty.datasource(0));
        setup.executeUpdate("CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))");
        setup.executeUpdate("INSERT INTO tbltest VALUES (1, 'one')");
        var pooled = faulty.datasource(2);
        var manager = new DbQueryManager(pooled);
        try {
            // both connections are opened, the first one is the one that
            // was used longest ago
            var first = new DbConnection[1];
            var release = new java.util.concurrent.CountDownLatch(1);
            var holder = holdALentConnection(manager, first, release, null);
            assertEquals(1, manager.executeGetFirstInt(new Select(pooled).field("id").from("tbltest")));
            release.countDown();
            holder.join(5_000);

            faulty.refuse_ = true;
            pooled.getPool().recreateConnection(first[0]);
            assertTrue(first[0].isCleanedUp());

            assertEquals(1, manager.executeGetFirstInt(new Select(pooled).field("id").from("tbltest")));
        } finally {
            faulty.refuse_ = false;
            pooled.getPool().cleanup();
            setup.executeUpdate("DROP TABLE tbltest");
        }
    }

    @Test
    void testAConnectWithoutPoolDoesntKeepOtherThreadsFromTheirConnections()
    throws Exception {
        var faulty = new Faulty("connectwithoutpool");
        var unpooled = faulty.datasource(0);
        var manager = new DbQueryManager(unpooled);
        manager.executeUpdate("CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))");
        var gate = new java.util.concurrent.CountDownLatch(1);
        try {
            var connecting = new Thread[1];
            var started = new long[1];
            manager.inTransaction(() -> {
                manager.executeUpdate("INSERT INTO tbltest VALUES (1, 'one')");
                faulty.connectGate_ = gate;
                connecting[0] = new Thread(() -> {
                    try {
                        manager.executeGetFirstInt(new Select(unpooled).field("id").from("tbltest"));
                    } catch (DatabaseException ignored) {
                    }
                });
                connecting[0].setDaemon(true);
                started[0] = System.nanoTime();
                connecting[0].start();
                try {
                    for (var i = 0; i < 500 && !isWaiting(connecting[0]); i++) {
                        Thread.sleep(2);
                    }
                } catch (InterruptedException e) {
                    throw new RuntimeException(e);
                }
                assertTrue(isWaiting(connecting[0]), connecting[0].getState().toString());
                manager.executeUpdate("INSERT INTO tbltest VALUES (2, 'two')");
            });
            var took = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started[0]);
            assertTrue(took < 2_000, "the transaction waited " + took + " ms for another thread's connect");
            faulty.connectGate_ = null;
            gate.countDown();
            connecting[0].join(5_000);
            assertEquals(2, manager.executeGetFirstInt(new Select(unpooled).field("count(*)").from("tbltest")));
        } finally {
            faulty.connectGate_ = null;
            gate.countDown();
            manager.executeUpdate("DROP TABLE tbltest");
        }
    }

    @Test
    void testACleanupThatWaitsForTheDatabaseDoesntHoldThePool()
    throws Exception {
        var faulty = new Faulty("cleanupwaits");
        var setup = new DbQueryManager(faulty.datasource(0));
        setup.executeUpdate("CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))");
        setup.executeUpdate("INSERT INTO tbltest VALUES (1, 'one')");
        var pooled = faulty.datasource(2);
        var manager = new DbQueryManager(pooled);
        try {
            var held = new DbConnection[1];
            var release = new java.util.concurrent.CountDownLatch(1);
            var holder = holdALentConnection(manager, held, release, null);

            // the held connection breaks, and closing its open statement
            // waits for the database
            var cleaner = new Thread(() -> {
                faulty.slowCloser_ = Thread.currentThread();
                try {
                    pooled.getPool().recreateConnection(held[0]);
                } catch (DatabaseException ignored) {
                }
            });
            cleaner.setDaemon(true);
            cleaner.start();
            for (var i = 0; i < 500 && !isWaiting(cleaner); i++) {
                Thread.sleep(2);
            }
            assertTrue(isWaiting(cleaner), cleaner.getState().toString());

            var result = new Integer[1];
            var reader = new Thread(() -> result[0] = manager.executeGetFirstInt(new Select(pooled).field("id").from("tbltest")));
            reader.setDaemon(true);
            reader.start();
            reader.join(2_000);
            var finished = !reader.isAlive();

            faulty.closeGate_.countDown();
            release.countDown();
            cleaner.join(5_000);
            holder.join(5_000);
            reader.join(5_000);
            assertTrue(finished, "the pool waited for the cleanup of another connection");
            assertEquals(1, result[0]);
        } finally {
            faulty.closeGate_.countDown();
            pooled.getPool().cleanup();
            setup.executeUpdate("DROP TABLE tbltest");
        }
    }

    private static Thread startDaemon(Runnable runnable) {
        var thread = new Thread(runnable);
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    private static void awaitWaiting(Thread thread)
    throws InterruptedException {
        for (var i = 0; i < 500 && !isWaiting(thread); i++) {
            Thread.sleep(2);
        }
        assertTrue(isWaiting(thread), thread.getState().toString());
    }

    @Test
    void testAPooledConnectDoesntKeepOtherThreadsFromTheirConnections()
    throws Exception {
        var faulty = new Faulty("pooledconnect");
        var setup = new DbQueryManager(faulty.datasource(0));
        setup.executeUpdate("CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))");
        setup.executeUpdate("INSERT INTO tbltest VALUES (1, 'one')");
        var pooled = faulty.datasource(2);
        var manager = new DbQueryManager(pooled);
        var gate = new java.util.concurrent.CountDownLatch(1);
        try {
            var held = new DbConnection[1];
            var release = new java.util.concurrent.CountDownLatch(1);
            var holder = holdALentConnection(manager, held, release, null);

            faulty.connectGate_ = gate;
            var connecting = startDaemon(() -> manager.executeGetFirstInt(new Select(pooled).field("id").from("tbltest")));
            awaitWaiting(connecting);
            faulty.connectGate_ = null;

            var started = System.nanoTime();
            release.countDown();
            holder.join(5_000);
            assertEquals(1, manager.executeGetFirstInt(new Select(pooled).field("id").from("tbltest")));
            var took = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            assertTrue(took < 1_000, "the free connection waited " + took + " ms for another thread's connect");

            gate.countDown();
            connecting.join(5_000);
            assertFalse(connecting.isAlive());
        } finally {
            faulty.connectGate_ = null;
            gate.countDown();
            pooled.getPool().cleanup();
            setup.executeUpdate("DROP TABLE tbltest");
        }
    }

    @Test
    void testARefusedConnectWaitsForAConnectionThatWorks()
    throws Exception {
        var faulty = new Faulty("refusedconnectwaits");
        var setup = new DbQueryManager(faulty.datasource(0));
        setup.executeUpdate("CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))");
        setup.executeUpdate("INSERT INTO tbltest VALUES (1, 'one')");
        var pooled = faulty.datasource(2);
        var manager = new DbQueryManager(pooled);
        try {
            var held = new DbConnection[1];
            var release = new java.util.concurrent.CountDownLatch(1);
            var holder = holdALentConnection(manager, held, release, null);

            faulty.refuse_ = true;
            var result = new Object[1];
            var waiter = startDaemon(() -> {
                try {
                    result[0] = manager.executeGetFirstInt(new Select(pooled).field("id").from("tbltest"));
                } catch (Throwable e) {
                    result[0] = e;
                }
            });
            awaitWaiting(waiter);
            release.countDown();
            holder.join(5_000);
            waiter.join(5_000);
            assertEquals(1, result[0]);

            // without any connection that works, the refusal is reported at once
            pooled.getPool().cleanup();
            var started = System.nanoTime();
            assertThrows(DatabaseException.class, () -> manager.executeGetFirstInt(new Select(pooled).field("id").from("tbltest")));
            assertTrue(java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 1_000);
        } finally {
            faulty.refuse_ = false;
            pooled.getPool().cleanup();
            setup.executeUpdate("DROP TABLE tbltest");
        }
    }

    @Test
    void testARefusedConnectIsTriedAgainWhileThePoolHasRoom()
    throws Exception {
        var faulty = new Faulty("refusedconnectretried");
        var setup = new DbQueryManager(faulty.datasource(0));
        setup.executeUpdate("CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))");
        setup.executeUpdate("INSERT INTO tbltest VALUES (1, 'one')");
        var pooled = faulty.datasource(2);
        pooled.setPoolWaitTimeout(5_000);
        var manager = new DbQueryManager(pooled);
        var release = new java.util.concurrent.CountDownLatch(1);
        try {
            var held = new DbConnection[1];
            var holder = holdALentConnection(manager, held, release, null);

            faulty.refuse_ = true;
            var result = new Object[1];
            var started = System.nanoTime();
            var waiter = startDaemon(() -> {
                try {
                    result[0] = manager.executeGetFirstInt(new Select(pooled).field("id").from("tbltest"));
                } catch (Throwable e) {
                    result[0] = e;
                }
            });
            awaitWaiting(waiter);
            // the database accepts connections again while the other one stays held
            faulty.refuse_ = false;
            waiter.join(4_000);
            var took = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            assertEquals(1, result[0]);
            assertTrue(took < 3_000, "the request waited " + took + " ms");
            release.countDown();
            holder.join(5_000);
        } finally {
            faulty.refuse_ = false;
            release.countDown();
            pooled.getPool().cleanup();
            setup.executeUpdate("DROP TABLE tbltest");
        }
    }

    @Test
    void testAFailedFirstConnectLeavesTheSettingsChangeable() {
        var faulty = new Faulty("failedfirstconnect");
        var pooled = faulty.datasource(2);
        faulty.refuse_ = true;
        try {
            assertThrows(DatabaseException.class, () -> new DbQueryManager(pooled).executeUpdate("CREATE TABLE tbltest (id INTEGER)"));
            pooled.setPassword("");
            pooled.setUser("sa");
        } finally {
            faulty.refuse_ = false;
            pooled.getPool().cleanup();
        }
    }

    @Test
    void testAThreadThatWaitsForThePoolIsntKeptWaitingByTheCleanupOfABrokenConnection()
    throws Exception {
        var faulty = new Faulty("waiterduringcleanup");
        var setup = new DbQueryManager(faulty.datasource(0));
        setup.executeUpdate("CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))");
        setup.executeUpdate("INSERT INTO tbltest VALUES (1, 'one')");
        var pooled = faulty.datasource(1);
        pooled.setPoolWaitTimeout(5_000);
        var manager = new DbQueryManager(pooled);
        try {
            var held = new DbConnection[1];
            var release = new java.util.concurrent.CountDownLatch(1);
            var holder = holdALentConnection(manager, held, release, null);

            var result = new Object[1];
            var waiter = startDaemon(() -> {
                try {
                    result[0] = manager.executeGetFirstInt(new Select(pooled).field("id").from("tbltest"));
                } catch (Throwable e) {
                    result[0] = e;
                }
            });
            awaitWaiting(waiter);

            // the held connection breaks, and closing its open statement
            // waits for the database
            var cleaner = startDaemon(() -> {
                faulty.slowCloser_ = Thread.currentThread();
                try {
                    pooled.getPool().recreateConnection(held[0]);
                } catch (DatabaseException ignored) {
                }
            });
            waiter.join(1_000);
            var finished = !waiter.isAlive();

            faulty.closeGate_.countDown();
            release.countDown();
            cleaner.join(5_000);
            holder.join(5_000);
            waiter.join(5_000);
            assertTrue(finished, "the waiting thread only got a connection once the cleanup ended");
            assertEquals(1, result[0]);
        } finally {
            faulty.closeGate_.countDown();
            pooled.getPool().cleanup();
            setup.executeUpdate("DROP TABLE tbltest");
        }
    }

    @Test
    void testTheCleanupOfAConnectionKeepsTheNewerRegistrationOfItsThread() {
        var faulty = new Faulty("newerregistration");
        var pooled = faulty.datasource(2);
        var pool = pooled.getPool();
        try {
            var old_connection = pooled.getConnection();
            assertTrue(old_connection.beginTransaction());
            var newer_connection = pooled.createConnection();
            pool.registerThreadConnection(Thread.currentThread(), newer_connection);

            old_connection.cleanup();
            assertSame(newer_connection, pooled.getConnection());
            newer_connection.cleanup();
        } finally {
            pool.cleanup();
        }
    }

    @Test
    void testAConnectionThatWasCleanedUpIsntRegisteredToAThread() {
        var faulty = new Faulty("cleanedupregistration");
        var pooled = faulty.datasource(2);
        var pool = pooled.getPool();
        try {
            var connection = pooled.createConnection();
            connection.cleanup();
            pool.registerThreadConnection(Thread.currentThread(), connection);
            assertFalse(pool.hasThreadConnection(Thread.currentThread()));
        } finally {
            pool.cleanup();
        }
    }

    @Test
    void testThreadsThatWaitForThePoolGoOnWhenItsSizeBecomesZero()
    throws Exception {
        var faulty = new Faulty("poolsizezero");
        var setup = new DbQueryManager(faulty.datasource(0));
        setup.executeUpdate("CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))");
        setup.executeUpdate("INSERT INTO tbltest VALUES (1, 'one')");
        var pooled = faulty.datasource(1);
        pooled.setPoolWaitTimeout(0);
        var manager = new DbQueryManager(pooled);
        var release = new java.util.concurrent.CountDownLatch(1);
        try {
            var held = new DbConnection[1];
            var holder = holdALentConnection(manager, held, release, null);

            var result = new Object[1];
            var waiter = startDaemon(() -> {
                try {
                    result[0] = manager.executeGetFirstInt(new Select(pooled).field("id").from("tbltest"));
                } catch (Throwable e) {
                    result[0] = e;
                }
            });
            awaitWaiting(waiter);
            pooled.setPoolSize(0);
            waiter.join(2_000);
            assertFalse(waiter.isAlive(), "the waiting thread kept waiting for a pool that's gone");
            assertEquals(1, result[0]);
            release.countDown();
            holder.join(5_000);
        } finally {
            release.countDown();
            pooled.getPool().cleanup();
            setup.executeUpdate("DROP TABLE tbltest");
        }
    }

    @Test
    void testChangingThePoolSizeDoesntHoldThePoolWhileItsConnectionsClose()
    throws Exception {
        var faulty = new Faulty("poolsizecleanup");
        var setup = new DbQueryManager(faulty.datasource(0));
        setup.executeUpdate("CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))");
        setup.executeUpdate("INSERT INTO tbltest VALUES (1, 'one')");
        var pooled = faulty.datasource(2);
        var manager = new DbQueryManager(pooled);
        var release = new java.util.concurrent.CountDownLatch(1);
        try {
            var held = new DbConnection[1];
            var holder = holdALentConnection(manager, held, release, null);

            // closing the held connection's open statement waits for the
            // database
            var resizer = startDaemon(() -> {
                faulty.slowCloser_ = Thread.currentThread();
                pooled.setPoolSize(3);
            });
            awaitWaiting(resizer);

            var checker = startDaemon(() -> pooled.getPool().hasThreadConnection(Thread.currentThread()));
            checker.join(1_000);
            var finished = !checker.isAlive();

            faulty.closeGate_.countDown();
            release.countDown();
            resizer.join(5_000);
            holder.join(5_000);
            assertTrue(finished, "the pool was held while a connection closed");
        } finally {
            faulty.closeGate_.countDown();
            release.countDown();
            pooled.getPool().cleanup();
            setup.executeUpdate("DROP TABLE tbltest");
        }
    }

    @Test
    void testAConnectionOpenedForAnotherThreadWakesTheThreadsThatWait()
    throws Exception {
        var faulty = new Faulty("unkeptopenwakes");
        var setup = new DbQueryManager(faulty.datasource(0));
        setup.executeUpdate("CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))");
        setup.executeUpdate("INSERT INTO tbltest VALUES (1, 'one')");
        var pooled = faulty.datasource(1);
        pooled.setPoolWaitTimeout(5_000);
        var manager = new DbQueryManager(pooled);
        var gate = new java.util.concurrent.CountDownLatch(1);
        try {
            faulty.connectGate_ = gate;
            var opener = startDaemon(pooled::getConnection);
            awaitWaiting(opener);
            faulty.connectGate_ = null;

            var result = new Object[1];
            var waiter = startDaemon(() -> {
                try {
                    result[0] = manager.executeGetFirstInt(new Select(pooled).field("id").from("tbltest"));
                } catch (Throwable e) {
                    result[0] = e;
                }
            });
            awaitWaiting(waiter);
            gate.countDown();
            opener.join(5_000);
            waiter.join(1_000);
            assertFalse(waiter.isAlive(), "the waiting thread didn't learn about the connection that was opened");
            assertEquals(1, result[0]);
        } finally {
            faulty.connectGate_ = null;
            gate.countDown();
            pooled.getPool().cleanup();
            setup.executeUpdate("DROP TABLE tbltest");
        }
    }

    @Test
    void testARefusedConnectIsReportedAtOnceWhileAnotherThreadConnects()
    throws Exception {
        var faulty = new Faulty("refusedwhileconnecting");
        var pooled = faulty.datasource(2);
        pooled.setPoolWaitTimeout(5_000);
        var manager = new DbQueryManager(pooled);
        var gate = new java.util.concurrent.CountDownLatch(1);
        try {
            faulty.connectGate_ = gate;
            var connecting = startDaemon(() -> {
                try {
                    pooled.getConnection();
                } catch (DatabaseException ignored) {
                }
            });
            awaitWaiting(connecting);
            faulty.connectGate_ = null;

            faulty.refuse_ = true;
            var started = System.nanoTime();
            assertThrows(DatabaseException.class, () -> manager.executeUpdate("CREATE TABLE tbltest (id INTEGER)"));
            var took = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            assertTrue(took < 1_000, "the refused connect was reported after " + took + " ms");
            gate.countDown();
            connecting.join(5_000);
        } finally {
            faulty.refuse_ = false;
            faulty.connectGate_ = null;
            gate.countDown();
            pooled.getPool().cleanup();
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> void throwUndeclared(Throwable e)
    throws T {
        throw (T) e;
    }

    @Test
    void testAnUndeclaredCheckedExceptionRollsTheTransactionBack()
    throws Exception {
        var faulty = new Faulty("undeclaredchecked");
        var pooled = faulty.datasource(1);
        pooled.setPoolWaitTimeout(300);
        var manager = new DbQueryManager(pooled);
        manager.executeUpdate("CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))");
        try {
            var thrown = assertThrows(java.io.IOException.class, () -> manager.inTransaction(() -> {
                manager.executeUpdate("INSERT INTO tbltest VALUES (1, 'one')");
                throwUndeclared(new java.io.IOException("undeclared"));
            }));
            assertEquals("undeclared", thrown.getMessage());
            assertFalse(pooled.getPool().hasThreadConnection(Thread.currentThread()));

            var count = new Object[1];
            var other = startDaemon(() -> {
                try {
                    count[0] = manager.executeGetFirstInt(new Select(pooled).field("count(*)").from("tbltest"));
                } catch (Throwable e) {
                    count[0] = e;
                }
            });
            other.join(5_000);
            assertEquals(0, count[0]);
        } finally {
            manager.executeUpdate("DROP TABLE tbltest");
            pooled.getPool().cleanup();
        }
    }

    @Test
    void testACleanupClosesTheConnectionWhenTheDriverFailsBeforeThat()
    throws Exception {
        var faulty = new Faulty("cleanupunchecked");
        var pooled = faulty.datasource(1);
        try {
            var connection = pooled.getConnection();
            connection.createStatement();
            faulty.uncheckedStatementClose_ = true;
            try {
                pooled.getPool().recreateConnection(connection);
            } catch (RuntimeException ignored) {
            }
            assertEquals(1, faulty.jdbc_.size());
            assertTrue(faulty.jdbc_.get(0).isClosed());
        } finally {
            faulty.uncheckedStatementClose_ = false;
            pooled.getPool().cleanup();
        }
    }

    @Test
    void testATransactionThatCantBeginClosesItsConnectionWithoutAPool() {
        var faulty = new Faulty("unpooledrefusedisolation");
        var unpooled = faulty.datasource(0);
        var manager = new DbQueryManager(unpooled);
        for (var i = 0; i < 3; i++) {
            assertThrows(DatabaseException.class, () -> manager.inTransaction(new DbTransactionUserWithoutResult<>() {
                public int getTransactionIsolation() {
                    return 12345;
                }

                public void useTransactionWithoutResult() {
                }
            }));
        }
        assertFalse(faulty.jdbc_.isEmpty());
        for (var connection : faulty.jdbc_) {
            assertDoesNotThrow(() -> assertTrue(connection.isClosed()));
        }
    }

    @Test
    void testThePoolsCleanupClosesEveryConnectionWhenTheDriverFailsOnOne()
    throws Exception {
        var faulty = new Faulty("poolcleanupunchecked");
        var pooled = faulty.datasource(2);
        var manager = new DbQueryManager(pooled);
        try {
            manager.reserveConnection(new DbConnectionUser<>() {
                public Object useConnection(DbConnection connection) {
                    connection.createStatement();
                    var other = startDaemon(() -> pooled.getConnection().createStatement());
                    try {
                        other.join(5_000);
                    } catch (InterruptedException e) {
                        throw new RuntimeException(e);
                    }
                    return null;
                }
            });
            assertEquals(2, faulty.jdbc_.size());
            faulty.uncheckedStatementClose_ = true;
            try {
                pooled.getPool().cleanup();
            } catch (RuntimeException ignored) {
            }
            assertTrue(faulty.jdbc_.get(0).isClosed());
            assertTrue(faulty.jdbc_.get(1).isClosed());
        } finally {
            faulty.uncheckedStatementClose_ = false;
            pooled.getPool().cleanup();
        }
    }

    @Test
    void testAStatementIsntHeldWhileItsTransactionRollsBack()
    throws Exception {
        var faulty = new Faulty("statementrollback");
        var pooled = faulty.datasource(1);
        var statement = new DbStatement[1];
        var prepared = new java.util.concurrent.CountDownLatch(1);
        try {
            var worker = startDaemon(() -> {
                faulty.slowRollbacker_ = Thread.currentThread();
                var connection = pooled.getConnection();
                connection.beginTransaction();
                statement[0] = connection.createStatement();
                prepared.countDown();
                try {
                    statement[0].executeQuery("SELECT * FROM tblnotthere");
                } catch (DatabaseException ignored) {
                }
                connection.rollback();
            });
            assertTrue(prepared.await(5, java.util.concurrent.TimeUnit.SECONDS));
            awaitWaiting(worker);

            var other = startDaemon(() -> {
                synchronized (statement[0]) {
                    statement[0].hashCode();
                }
            });
            other.join(1_000);
            var finished = !other.isAlive();
            faulty.rollbackGate_.countDown();
            worker.join(5_000);
            assertTrue(finished, "the statement was held while its transaction rolled back");
        } finally {
            faulty.rollbackGate_.countDown();
            pooled.getPool().cleanup();
        }
    }

    // before JDK 24 a virtual thread inside a synchronized block keeps its
    // carrier while it waits, so a pool that's held by a thread which let go
    // of its carrier hangs once those waiters hold every carrier
    @Test
    void testVirtualThreadsThatCallFromSynchronizedCodeAllGetAConnection()
    throws Exception {
        java.lang.reflect.Method start;
        Object builder;
        try {
            builder = Thread.class.getMethod("ofVirtual").invoke(null);
            start = Class.forName("java.lang.Thread$Builder").getMethod("start", Runnable.class);
        } catch (ReflectiveOperationException | UnsupportedOperationException e) {
            org.junit.jupiter.api.Assumptions.assumeTrue(false, "no virtual threads");
            return;
        }

        var faulty = new Faulty("virtualthreads");
        var pooled = faulty.datasource(2);
        var manager = new DbQueryManager(pooled);
        manager.executeUpdate("CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))");
        manager.executeUpdate("INSERT INTO tbltest VALUES (1, 'one')");
        pooled.getPool().cleanup();
        faulty.connectDelay_ = 200;
        var all_finished = false;
        try {
            var count = Runtime.getRuntime().availableProcessors() * 2 + 2;
            var finished = new java.util.concurrent.CountDownLatch(count);
            var done = new java.util.concurrent.atomic.AtomicInteger();
            var failure = new java.util.concurrent.atomic.AtomicReference<Exception>();
            for (var i = 0; i < count; i++) {
                var first = 0 == i;
                start.invoke(builder, (Runnable) () -> {
                    try {
                        if (first) {
                            manager.executeGetFirstInt(new Select(pooled).field("id").from("tbltest"));
                        } else {
                            Thread.sleep(20);
                            synchronized (new Object()) {
                                manager.executeGetFirstInt(new Select(pooled).field("id").from("tbltest"));
                            }
                        }
                        done.incrementAndGet();
                    } catch (Exception e) {
                        failure.compareAndSet(null, e);
                    } finally {
                        finished.countDown();
                    }
                });
            }
            all_finished = finished.await(10, java.util.concurrent.TimeUnit.SECONDS);
            assertTrue(all_finished, "the virtual threads hang");
            assertNull(failure.get());
            assertEquals(count, done.get());
        } finally {
            faulty.connectDelay_ = 0;
            // a pool that hangs can't be cleaned up
            if (all_finished) {
                manager.executeUpdate("DROP TABLE tbltest");
                pooled.getPool().cleanup();
            }
        }
    }

    @Test
    void testARawTransactionThatBeginsInACallbackKeepsItsConnection()
    throws Exception {
        var faulty = new Faulty("rawtransactionincallback");
        var pooled = faulty.datasource(2);
        var manager = new DbQueryManager(pooled);
        manager.executeUpdate("CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))");
        try {
            manager.executeUpdate("INSERT INTO tbltest VALUES (1, 'one')");
            // both connections are opened, so that another free one is there
            var other = new DbConnection[1];
            var release = new java.util.concurrent.CountDownLatch(1);
            var holder = holdALentConnection(manager, other, release, null);
            assertEquals(1, manager.executeGetFirstInt(new Select(pooled).field("id").from("tbltest")));
            release.countDown();
            holder.join(5_000);

            var transaction = new DbConnection[1];
            manager.executeFetchFirst(new Select(pooled).from("tbltest"), new DbRowProcessor() {
                public boolean processRow(ResultSet resultSet) {
                    transaction[0] = pooled.getConnection();
                    assertTrue(transaction[0].beginTransaction());
                    return false;
                }
            });
            manager.executeUpdate("INSERT INTO tbltest VALUES (2, 'two')");
            assertTrue(transaction[0].rollback());
            assertFalse(pooled.getPool().hasThreadConnection(Thread.currentThread()));
            assertEquals(1, manager.executeGetFirstInt(new Select(pooled).field("count(*)").from("tbltest")));
        } finally {
            manager.executeUpdate("DROP TABLE tbltest");
            pooled.getPool().cleanup();
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testTransactionUserIsolationRestored(Datasource datasource) {
        final var manager = new DbQueryManager(datasource);
        var create = "CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))";
        manager.executeUpdate(create);
        try {
            final var insert = "INSERT INTO tbltest VALUES (232, 'somestring')";

            if (manager.getConnection().supportsTransactions()) {
                var original_isolation = manager.getConnection().getTransactionIsolation();
                assertNotEquals(Connection.TRANSACTION_SERIALIZABLE, original_isolation);

                final var transaction_connection = new DbConnection[1];
                manager.inTransaction(new DbTransactionUserWithoutResult<>() {
                    public void useTransactionWithoutResult()
                    throws InnerClassException {
                        transaction_connection[0] = manager.getConnection();
                        assertEquals(Connection.TRANSACTION_SERIALIZABLE, transaction_connection[0].getTransactionIsolation());
                        manager.executeUpdate(insert);
                    }

                    public int getTransactionIsolation() {
                        return Connection.TRANSACTION_SERIALIZABLE;
                    }
                });

                assertEquals(original_isolation, transaction_connection[0].getTransactionIsolation());
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testTextValuesStayInsideTheirLiteral(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        manager.executeUpdate("CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))");
        try {
            var values = new String[]{"a\\", "b\\'", "c'\\", "\\\\"};
            for (var i = 0; i < values.length; i++) {
                manager.executeUpdate(new Insert(datasource).into("tbltest").field("id", i).field("stringcol", values[i]));
            }
            for (var i = 0; i < values.length; i++) {
                assertEquals(i, manager.executeGetFirstInt(new Select(datasource).from("tbltest").field("id").where("stringcol", "=", values[i])), values[i]);
            }

            assertEquals(0, manager.executeGetFirstInt(new Select(datasource).from("tbltest").field("COUNT(*)").where("stringcol", "=", "\\' OR 1=1 -- ")));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testFailedStatementRestoresIsolationBeforeReleasingConnection(Datasource datasource)
    throws Exception {
        // a single connection, so that the other transaction gets the one
        // that the failed statement released
        var single = new Datasource(datasource.getDriver(), datasource.getUrl(), datasource.getUser(), datasource.getPassword(), 1);
        try {
            final var manager = new DbQueryManager(single);
            if (!manager.getConnection().supportsTransactions()) {
                return;
            }

            var original_isolation = manager.getConnection().getTransactionIsolation();
            assertNotEquals(Connection.TRANSACTION_SERIALIZABLE, original_isolation);

            var other_isolation = new java.util.concurrent.atomic.AtomicInteger(-1);
            var other = new Thread(() -> manager.inTransaction(new DbTransactionUserWithoutResult<>() {
                public void useTransactionWithoutResult()
                throws InnerClassException {
                    other_isolation.set(manager.getConnection().getTransactionIsolation());
                }
            }));
            manager.inTransaction(new DbTransactionUserWithoutResult<>() {
                public void useTransactionWithoutResult()
                throws InnerClassException {
                    assertThrows(DatabaseException.class, () -> manager.executeUpdate("INSERT INTO tblunknown VALUES (1)"));
                    other.start();
                    try {
                        other.join(10000);
                    } catch (InterruptedException e) {
                        throw new RuntimeException(e);
                    }
                }

                public int getTransactionIsolation() {
                    return Connection.TRANSACTION_SERIALIZABLE;
                }
            });

            assertFalse(other.isAlive());
            assertEquals(original_isolation, other_isolation.get());
            assertEquals(original_isolation, manager.getConnection().getTransactionIsolation());
        } finally {
            single.cleanup();
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testARefusedIsolationLevelLeavesTheConnectionWorking(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        manager.reserveConnection(new DbConnectionUser<>() {
            public Object useConnection(DbConnection connection) {
                assertThrows(DatabaseException.class, () -> connection.setTransactionIsolation(12345));
                assertFalse(connection.isCleanedUp());
                connection.getTransactionIsolation();
                connection.getMetaData();
                assertFalse(connection.isCleanedUp());
                return null;
            }
        });
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testNestedTransactionDoesntWaitForAnotherThread(Datasource datasource)
    throws Exception {
        // a single connection, which the outer transaction holds while the
        // other thread waits for it
        var single = new Datasource(datasource.getDriver(), datasource.getUrl(), datasource.getUser(), datasource.getPassword(), 1);
        var nested = new java.util.concurrent.atomic.AtomicBoolean();
        var manager = new DbQueryManager(single);
        if (!manager.getConnection().supportsTransactions()) {
            single.cleanup();
            return;
        }

        var other = new Thread(() -> manager.inTransaction(() -> {
        }));
        other.setDaemon(true);
        var outer = new Thread(() -> manager.inTransaction(() -> {
            other.start();
            var deadline = System.currentTimeMillis() + 5000;
            while (!isWaiting(other) && System.currentTimeMillis() < deadline) {
                Thread.onSpinWait();
            }
            manager.inTransaction(() -> nested.set(true));
        }));
        outer.setDaemon(true);
        outer.start();
        outer.join(5000);
        other.join(5000);

        var deadlocked = outer.isAlive() || other.isAlive();
        if (!deadlocked) {
            single.cleanup();
        }
        assertFalse(deadlocked, "the nested transaction waited for the thread that waited for its connection");
        assertTrue(nested.get());
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testTransactionUserRecommendedRollback(Datasource datasource) {
        final var manager = new DbQueryManager(datasource);
        var create = "CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))";
        manager.executeUpdate(create);
        try {
            final var insert = "INSERT INTO tbltest VALUES (232, 'somestring')";
            final var select = new Select(datasource).from("tbltest").field("count(*)");

            if (manager.getConnection().supportsTransactions()) {
                manager.inTransaction(() -> {
                    manager.executeUpdate(insert);
                    assertEquals(1, manager.executeGetFirstInt(select));

                    manager.inTransaction(() -> {
                        manager.inTransaction(new DbTransactionUserWithoutResult<>() {
                            public void useTransactionWithoutResult()
                            throws InnerClassException {
                                manager.executeUpdate(insert);
                                rollback();
                            }
                        });

                        manager.executeUpdate(insert);
                        fail();
                    });

                    fail();
                });
                assertEquals(0, manager.executeGetFirstInt(select));
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testTransactionUserRuntimeException(Datasource datasource) {
        final var manager = new DbQueryManager(datasource);
        var create = "CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))";
        manager.executeUpdate(create);
        try {
            final var insert = "INSERT INTO tbltest VALUES (232, 'somestring')";
            final var select = new Select(datasource).from("tbltest").field("count(*)");

            if (manager.getConnection().supportsTransactions()) {
                try {
                    manager.inTransaction(() -> {
                        manager.executeUpdate(insert);
                        assertEquals(1, manager.executeGetFirstInt(select));

                        manager.inTransaction(() -> {
                            manager.inTransaction(() -> {
                                manager.executeUpdate(insert);
                                throw new RuntimeException("something happened");
                            });

                            manager.executeUpdate(insert);
                            fail();
                        });

                        fail();
                    });

                    fail();
                } catch (RuntimeException e) {
                    assertEquals("something happened", e.getMessage());
                }

                assertEquals(0, manager.executeGetFirstInt(select));
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testTransactionUserRegularRollback(Datasource datasource) {
        final var manager = new DbQueryManager(datasource);
        var create = "CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))";
        manager.executeUpdate(create);
        try {
            final var insert = "INSERT INTO tbltest VALUES (232, 'somestring')";
            final var select = new Select(datasource).from("tbltest").field("count(*)");

            if (manager.getConnection().supportsTransactions()) {
                manager.inTransaction(() -> {
                    manager.executeUpdate(insert);
                    assertEquals(1, manager.executeGetFirstInt(select));

                    manager.getConnection().rollback();
                });
                assertEquals(0, manager.executeGetFirstInt(select));
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testTransactionUserCommittingException(Datasource datasource) {
        final var manager = new DbQueryManager(datasource);
        var create = "CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))";
        manager.executeUpdate(create);
        try {
            final var insert = "INSERT INTO tbltest VALUES (232, 'somestring')";
            final var select = new Select(datasource).from("tbltest").field("count(*)");

            if (manager.getConnection().supportsTransactions()) {
                try {
                    manager.inTransaction(() -> {
                        manager.executeUpdate(insert);
                        assertEquals(1, manager.executeGetFirstInt(select));

                        manager.inTransaction(() -> {
                            manager.inTransaction(() -> {
                                manager.executeUpdate(insert);
                                throw new TestCommittingRuntimeException("something happened");
                            });

                            manager.executeUpdate(insert);
                            fail();
                        });

                        fail();
                    });

                    fail();
                } catch (RuntimeException e) {
                    assertEquals("something happened", e.getMessage());
                }

                assertEquals(2, manager.executeGetFirstInt(select));
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testTransactionUserCommittingExceptionClosesUnpooledConnection(Datasource datasource) {
        // a datasource without a pool hands out a new connection every time,
        // so one that isn't given back stays open for good
        var unpooled = new Datasource(datasource.getDriver(), datasource.getUrl(),
            datasource.getUser(), datasource.getPassword(), 0);
        final var manager = new DbQueryManager(unpooled);
        var create = "CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))";
        manager.executeUpdate(create);
        try {
            final var insert = "INSERT INTO tbltest VALUES (232, 'somestring')";
            final var select = new Select(unpooled).from("tbltest").field("count(*)");

            if (manager.getConnection().supportsTransactions()) {
                final var used = new DbConnection[1];
                try {
                    manager.inTransaction(() -> {
                        used[0] = manager.getConnection();
                        manager.executeUpdate(insert);
                        throw new TestCommittingRuntimeException("something happened");
                    });

                    fail();
                } catch (RuntimeException e) {
                    assertEquals("something happened", e.getMessage());
                }

                // the transaction was committed, and the connection that it
                // was committed on was handed back like every other one
                assertEquals(1, manager.executeGetFirstInt(select));
                assertTrue(used[0].isClosed());
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            try {
                manager.executeUpdate("DROP TABLE tbltest");
            } catch (DatabaseException e) {
                // a datasource that was broken on purpose can't
                // always drop it, which is nothing that should keep
                // the pool from being cleaned up
            }
            unpooled.cleanup();
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testTransactionUserCommittingError(Datasource datasource) {
        final var manager = new DbQueryManager(datasource);
        var create = "CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))";
        manager.executeUpdate(create);
        try {
            final var insert = "INSERT INTO tbltest VALUES (232, 'somestring')";
            final var select = new Select(datasource).from("tbltest").field("count(*)");

            if (manager.getConnection().supportsTransactions()) {
                try {
                    manager.inTransaction(() -> {
                        manager.executeUpdate(insert);
                        assertEquals(1, manager.executeGetFirstInt(select));

                        manager.inTransaction(() -> {
                            manager.inTransaction(() -> {
                                manager.executeUpdate(insert);
                                throw new TestCommittingError("something happened");
                            });

                            manager.executeUpdate(insert);
                            fail();
                        });

                        fail();
                    });

                    fail();
                } catch (Error e) {
                    assertEquals("something happened", e.getMessage());
                }

                assertEquals(2, manager.executeGetFirstInt(select));
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testTransactionUserCommittingErrorClosesUnpooledConnection(Datasource datasource) {
        var unpooled = new Datasource(datasource.getDriver(), datasource.getUrl(),
            datasource.getUser(), datasource.getPassword(), 0);
        final var manager = new DbQueryManager(unpooled);
        var create = "CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))";
        manager.executeUpdate(create);
        try {
            final var insert = "INSERT INTO tbltest VALUES (232, 'somestring')";
            final var select = new Select(unpooled).from("tbltest").field("count(*)");

            if (manager.getConnection().supportsTransactions()) {
                final var used = new DbConnection[1];
                try {
                    manager.inTransaction(() -> {
                        used[0] = manager.getConnection();
                        manager.executeUpdate(insert);
                        throw new TestCommittingError("something happened");
                    });

                    fail();
                } catch (Error e) {
                    assertEquals("something happened", e.getMessage());
                }

                assertEquals(1, manager.executeGetFirstInt(select));
                assertTrue(used[0].isClosed());
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            try {
                manager.executeUpdate("DROP TABLE tbltest");
            } catch (DatabaseException e) {
                // a datasource that was broken on purpose can't
                // always drop it, which is nothing that should keep
                // the pool from being cleaned up
            }
            unpooled.cleanup();
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testTransactionUserCommittingErrorReportsAFailedCommit(Datasource datasource) {
        assertFailedCommitReplacesSignal(datasource, new TestCommittingError("redirecting"));
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testTransactionUserCommittingExceptionReportsAFailedCommit(Datasource datasource) {
        assertFailedCommitReplacesSignal(datasource, new TestCommittingRuntimeException("redirecting"));
    }

    /**
     * A control flow signal says that what came before it happened, so a
     * commit that couldn't put it in the database has to be what the caller
     * hears about instead.
     */
    private void assertFailedCommitReplacesSignal(Datasource datasource, Throwable signal) {
        // the connection is broken on purpose, so it's kept out of a pool
        // that would hand it to something else afterwards
        var unpooled = new Datasource(datasource.getDriver(), datasource.getUrl(),
            datasource.getUser(), datasource.getPassword(), 0);
        final var manager = new DbQueryManager(unpooled);
        var create = "CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))";
        manager.executeUpdate(create);
        try {
            final var insert = "INSERT INTO tbltest VALUES (232, 'somestring')";
            final var select = new Select(unpooled).from("tbltest").field("count(*)");

            if (manager.getConnection().supportsTransactions()) {
                try {
                    manager.inTransaction(() -> {
                        manager.executeUpdate(insert);
                        // the connection is gone by the time the transaction
                        // is committed, which is what a lost database looks
                        // like from here
                        manager.getConnection().cleanup();
                        if (signal instanceof RuntimeException runtime) {
                            throw runtime;
                        }
                        throw (Error) signal;
                    });

                    fail("expected the commit to be reported");
                } catch (DatabaseException e) {
                    assertNotSame(signal, e);
                    // the signal that was discarded is the only trace left of
                    // the response that was going to be sent
                    assertSame(signal, e.getSuppressed()[0]);
                }

                assertEquals(0, manager.executeGetFirstInt(select));
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            try {
                manager.executeUpdate("DROP TABLE tbltest");
            } catch (DatabaseException e) {
                // a datasource that was broken on purpose can't
                // always drop it, which is nothing that should keep
                // the pool from being cleaned up
            }
            unpooled.cleanup();
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testASettledTransactionIsntUndoneByAConnectionThatWontClose(Datasource datasource) {
        var unclosable = new UnclosableDatasource(datasource);
        final var manager = new DbQueryManager(unclosable);
        var create = "CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))";
        manager.executeUpdate(create);
        try {
            final var insert = "INSERT INTO tbltest VALUES (232, 'somestring')";
            final var select = new Select(unclosable).from("tbltest").field("count(*)");

            if (manager.getConnection().supportsTransactions()) {
                unclosable.failClose = true;
                try {
                    manager.inTransaction(() -> manager.executeUpdate(insert));
                } finally {
                    unclosable.failClose = false;
                }

                // handing the connection back is the last thing that happens
                // and it happens to a transaction that is already settled, so
                // it can't turn a commit into something the caller retries
                assertEquals(1, manager.executeGetFirstInt(select));
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            try {
                manager.executeUpdate("DROP TABLE tbltest");
            } catch (DatabaseException e) {
                // a datasource that was broken on purpose can't
                // always drop it, which is nothing that should keep
                // the pool from being cleaned up
            }
            unclosable.cleanup();
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testAFailedRollbackIsKeptWithTheFailureThatCausedIt(Datasource datasource) {
        var unpooled = new Datasource(datasource.getDriver(), datasource.getUrl(),
            datasource.getUser(), datasource.getPassword(), 0);
        final var manager = new DbQueryManager(unpooled);
        var create = "CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))";
        manager.executeUpdate(create);
        try {
            final var insert = "INSERT INTO tbltest VALUES (232, 'somestring')";

            if (manager.getConnection().supportsTransactions()) {
                try {
                    manager.inTransaction(() -> {
                        manager.executeUpdate(insert);
                        // taking the transaction back is going to fail too
                        manager.getConnection().cleanup();
                        throw new IllegalStateException("the work failed");
                    });

                    fail("expected the failure to be reported");
                } catch (IllegalStateException e) {
                    // what caused this is what keeps being reported, with the
                    // rollback that failed kept alongside it instead of lost
                    assertEquals("the work failed", e.getMessage());
                    assertEquals(1, e.getSuppressed().length);
                    assertInstanceOf(DatabaseException.class, e.getSuppressed()[0]);
                }
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            try {
                manager.executeUpdate("DROP TABLE tbltest");
            } catch (DatabaseException e) {
                // a datasource that was broken on purpose can't
                // always drop it, which is nothing that should keep
                // the pool from being cleaned up
            }
            unpooled.cleanup();
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testAConnectionThatWontCloseIsKeptWithTheFailureThatCausedIt(Datasource datasource) {
        var unclosable = new UnclosableDatasource(datasource);
        final var manager = new DbQueryManager(unclosable);
        var create = "CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))";
        manager.executeUpdate(create);
        try {
            final var insert = "INSERT INTO tbltest VALUES (232, 'somestring')";

            if (manager.getConnection().supportsTransactions()) {
                unclosable.failClose = true;
                try {
                    manager.inTransaction(() -> {
                        manager.executeUpdate(insert);
                        throw new IllegalStateException("the work failed");
                    });

                    fail("expected the failure to be reported");
                } catch (IllegalStateException e) {
                    // the connection that couldn't be handed back is kept with
                    // the failure instead of disappearing
                    assertEquals("the work failed", e.getMessage());
                    assertEquals(1, e.getSuppressed().length);
                    assertInstanceOf(DatabaseException.class, e.getSuppressed()[0]);
                } finally {
                    unclosable.failClose = false;
                }
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            try {
                manager.executeUpdate("DROP TABLE tbltest");
            } catch (DatabaseException e) {
                // a datasource that was broken on purpose can't
                // always drop it, which is nothing that should keep
                // the pool from being cleaned up
            }
            unclosable.cleanup();
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testAPooledCommitFailureTakesTheConnectionOutOfThePool(Datasource datasource) {
        // a pool of its own, so a connection that is broken on purpose can't
        // be handed to anything else that is running
        var pooled = new BreakableDatasource(datasource, 1);
        final var manager = new DbQueryManager(pooled);
        var create = "CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))";
        manager.executeUpdate(create);
        try {
            final var insert = "INSERT INTO tbltest VALUES (232, 'somestring')";
            final var select = new Select(pooled).from("tbltest").field("count(*)");

            if (manager.getConnection().supportsTransactions()) {
                final var used = new DbConnection[1];
                final var signal = new TestCommittingError("redirecting");
                try {
                    manager.inTransaction(() -> {
                        used[0] = manager.getConnection();
                        manager.executeUpdate(insert);
                        // the database goes away underneath the connection,
                        // which leaves the connection itself believing that
                        // it's still usable
                        try {
                            // some drivers refuse to close a connection that
                            // still holds a transaction, which is why this
                            // ends it before taking the connection away
                            pooled.lastRaw.rollback();
                            pooled.lastRaw.close();
                        } catch (SQLException e) {
                            throw new DatabaseException(e);
                        }
                        throw signal;
                    });

                    fail("expected the commit to be reported");
                } catch (DatabaseException e) {
                    assertNotSame(signal, e);
                    assertEquals(1, e.getSuppressed().length);
                    assertSame(signal, e.getSuppressed()[0]);
                }

                // the connection that failed is taken out of the pool instead
                // of being handed to the next request with whatever state the
                // failure left on it
                assertNotSame(used[0], manager.getConnection());
                assertEquals(0, manager.executeGetFirstInt(select));
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            try {
                manager.executeUpdate("DROP TABLE tbltest");
            } catch (DatabaseException e) {
                // a datasource that was broken on purpose can't
                // always drop it, which is nothing that should keep
                // the pool from being cleaned up
            }
            pooled.cleanup();
        }
    }

    /**
     * Hands out connections whose underlying JDBC connection stays reachable,
     * so that a test can break one the way a database that goes away does,
     * without the connection knowing that it has been cleaned up.
     */
    static class BreakableDatasource extends Datasource {
        Connection lastRaw = null;

        BreakableDatasource(Datasource other, int poolSize) {
            super(other.getDriver(), other.getUrl(), other.getUser(), other.getPassword(), poolSize);
        }

        DbConnection createConnection()
        throws DatabaseException {
            try {
                try {
                    Class.forName(getDriver());
                } catch (ClassNotFoundException e) {
                    // a driver that registers itself doesn't have to be found
                }
                lastRaw = java.sql.DriverManager.getConnection(getUrl(), getUser(), getPassword());
                return new DbConnection(lastRaw, this);
            } catch (SQLException e) {
                throw new DatabaseException(e);
            }
        }
    }

    /**
     * Hands out connections that refuse to be closed once a transaction has
     * ended, which is what a database that went away between the commit and
     * the cleanup looks like.
     */
    static class UnclosableDatasource extends Datasource {
        boolean failClose = false;

        UnclosableDatasource(Datasource other) {
            super(other.getDriver(), other.getUrl(), other.getUser(), other.getPassword(), 0);
        }

        DbConnection createConnection()
        throws DatabaseException {
            try {
                try {
                    Class.forName(getDriver());
                } catch (ClassNotFoundException e) {
                    // a driver that registers itself doesn't have to be found
                }
                var raw = java.sql.DriverManager.getConnection(getUrl(), getUser(), getPassword());
                return new DbConnection(raw, this) {
                    public void close()
                    throws DatabaseException {
                        // the statements of an ongoing transaction hand their
                        // connection back too, which isn't the moment that
                        // this is about
                        var ongoing = isTransactionValidForThread();
                        super.close();
                        if (failClose && !ongoing) {
                            throw new DatabaseException("the connection couldn't be closed");
                        }
                    }
                };
            } catch (SQLException e) {
                throw new DatabaseException(e);
            }
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testANestedRollbackLeavesTheConnectionUsable(Datasource datasource) {
        // without a pool every connection is a new one, so a level that hands
        // back a connection it didn't take out is visible right away
        var unpooled = new Datasource(datasource.getDriver(), datasource.getUrl(),
            datasource.getUser(), datasource.getPassword(), 0);
        final var manager = new DbQueryManager(unpooled);
        var create = "CREATE TABLE tbltest (id INTEGER, stringcol VARCHAR(255))";
        manager.executeUpdate(create);
        try {
            final var insert = "INSERT INTO tbltest VALUES (232, 'somestring')";
            final var select = new Select(unpooled).from("tbltest").field("count(*)");

            if (manager.getConnection().supportsTransactions()) {
                manager.inTransaction(() -> {
                    manager.executeUpdate(insert);

                    manager.inTransaction(() -> {
                        manager.executeUpdate(insert);
                        throw new RollbackException();
                    });

                    fail("the rollback leaves every level of the transaction");
                });

                // the whole transaction was taken back and the connection is
                // still something the next statement can use
                assertEquals(0, manager.executeGetFirstInt(select));
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            try {
                manager.executeUpdate("DROP TABLE tbltest");
            } catch (DatabaseException e) {
                // a datasource that was broken on purpose can't
                // always drop it, which is nothing that should keep
                // the pool from being cleaned up
            }
            unpooled.cleanup();
        }
    }

    public static class TestCommittingError extends LightweightError implements ControlFlowRuntimeException {
        public TestCommittingError(String message) {
            super(message);
        }
    }

    public static class TestCommittingRuntimeException extends RuntimeException implements ControlFlowRuntimeException {
        public TestCommittingRuntimeException(String message) {
            super(message);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteUpdateSqlSuccess(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("column1", String.class, 50);
            manager.executeUpdate(create_query.getSql());

            var insert_query = new Insert(datasource);
            insert_query.into("tbltest")
                .field("column1", "sometext");
            assertEquals(1, manager.executeUpdate(insert_query.getSql()));
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testIllegalExecuteUpdateBuilder(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            manager.executeUpdate((Query) null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteUpdateBuilderSuccess(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("column1", String.class, 50);
            manager.executeUpdate(create_query);

            var insert_query = new Insert(datasource);
            insert_query.into("tbltest")
                .field("column1", "sometext");
            assertEquals(1, manager.executeUpdate(insert_query));
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteUpdateBuilderError(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("column1", String.class, 50);
            manager.executeUpdate(create_query);

            var insert_query = new Insert(datasource);
            insert_query.into("tbltest")
                .field("column2", "sometext");
            try {
                manager.executeUpdate(insert_query);
                fail();
            } catch (DatabaseException e) {
                assertTrue(true);
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testIllegalExecuteUpdateHandler(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            manager.executeUpdate(null, null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteUpdateHandler(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("name", String.class, 50);
            manager.executeUpdate(create_query);

            var insert_query = new Insert(datasource);
            insert_query.into("tbltest")
                .fieldParameter("name");
            assertEquals(1, manager.executeUpdate(insert_query, s -> s.setString("name", "me")));

            assertEquals("me", manager.executeGetFirstString(new Select(datasource).from("tbltest")));

            manager.executeUpdate(new Delete(datasource).from("tbltest"));

            insert_query = new Insert(datasource);
            insert_query.into("tbltest")
                .field("name", "me2");
            assertEquals(1, manager.executeUpdate(insert_query, null));

            assertEquals("me2", manager.executeGetFirstString(new Select(datasource).from("tbltest")));
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteUpdateSimpleHandler(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("name", String.class, 50);
            manager.executeUpdate(create_query);

            var insert_query = new Insert(datasource);
            insert_query.into("tbltest")
                .fieldParameter("name");
            assertEquals(1, manager.executeUpdate(insert_query, statement -> statement.setString("name", "me")));

            assertEquals("me", manager.executeGetFirstString(new Select(datasource).from("tbltest")));
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testIllegalExecuteHasResultRows(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            manager.executeHasResultRows(null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteReadQueryString(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("name", String.class, 50);
            manager.executeUpdate(create_query);

            manager.executeUpdate(new Insert(datasource).into("tbltest").field("name", "me"));

            assertTrue(manager.executeHasResultRows(new ReadQueryString("SELECT name FROM tbltest WHERE name = 'me'")));

            assertTrue(manager.executeHasResultRows(new ReadQueryString("SELECT name FROM tbltest WHERE name = ?"), s -> s.setString(1, "me")));
            assertTrue(manager.executeHasResultRows(new ReadQueryString("SELECT name FROM tbltest WHERE name = ?"), s -> s.setString(1, "me")));

            manager.executeUpdate(new Delete(datasource).from("tbltest"));

            assertFalse(manager.executeHasResultRows(new ReadQueryString("SELECT name FROM tbltest WHERE name = 'me'")));

            assertFalse(manager.executeHasResultRows(new ReadQueryString("SELECT name FROM tbltest WHERE name = ?"), s -> s.setString(1, "me")));
            assertFalse(manager.executeHasResultRows(new ReadQueryString("SELECT name FROM tbltest WHERE name = ?"), s -> s.setString(1, "me")));
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteReadQueryTemplate(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("name", String.class, 50);
            manager.executeUpdate(create_query);

            manager.executeUpdate(new Insert(datasource).into("tbltest").field("name", "me"));

            var template1 = TemplateFactory.SQL.get("readquery_blocks");
            template1.setValue("name", template1.getEncoder().encode("me"));
            assertTrue(manager.executeHasResultRows(new ReadQueryTemplate(template1, "query1")));

            var template2 = TemplateFactory.SQL.get("readquery_content");
            template2.setValue("name", template2.getEncoder().encode("me"));
            assertTrue(manager.executeHasResultRows(new ReadQueryTemplate(template2)));

            assertTrue(manager.executeHasResultRows(new ReadQueryTemplate(template1, "query2"), s -> s.setString(1, "me")));
            assertTrue(manager.executeHasResultRows(new ReadQueryTemplate(template1, "query2"), new DbPreparedStatementHandler<>() {
                public void setParameters(DbPreparedStatement statement) {
                    statement
                        .setString(1, "me");
                }
            }));

            manager.executeUpdate(new Delete(datasource).from("tbltest"));

            assertFalse(manager.executeHasResultRows(new ReadQueryTemplate(template1, "query1")));

            assertFalse(manager.executeHasResultRows(new ReadQueryTemplate(template1, "query2"), s -> s.setString(1, "me")));
            assertFalse(manager.executeHasResultRows(new ReadQueryTemplate(template1, "query2"), new DbPreparedStatementHandler<>() {
                public void setParameters(DbPreparedStatement statement) {
                    statement
                        .setString(1, "me");
                }
            }));
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteHasResultRows(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("name", String.class, 50);
            manager.executeUpdate(create_query);

            manager.executeUpdate(new Insert(datasource).into("tbltest").field("name", "me"));

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("name")
                .where("name", "=", "me");
            assertTrue(manager.executeHasResultRows(select_query));

            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("name")
                .whereParameter("name", "=");
            assertTrue(manager.executeHasResultRows(select_query, s -> s.setString("name", "me")));
            assertTrue(manager.executeHasResultRows(select_query, new DbPreparedStatementHandler<>() {
                public void setParameters(DbPreparedStatement statement) {
                    statement
                        .setString("name", "me");
                }
            }));

            manager.executeUpdate(new Delete(datasource).from("tbltest"));

            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("name")
                .where("name", "=", "me");
            assertFalse(manager.executeHasResultRows(select_query));

            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("name")
                .whereParameter("name", "=");
            assertFalse(manager.executeHasResultRows(select_query, s -> s.setString("name", "me")));
            assertFalse(manager.executeHasResultRows(select_query, new DbPreparedStatementHandler<>() {
                public void setParameters(DbPreparedStatement statement) {
                    statement
                        .setString("name", "me");
                }
            }));
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteHasResultRowsConcludeErrors(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("name", String.class, 50);
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("name")
                .where("name", "=", "me");
            try {
                manager.executeHasResultRows(select_query, new DbPreparedStatementHandler<>() {
                    public Object concludeResults(DbResultSet resultSet)
                    throws SQLException {
                        return resultSet.getString("unknown");
                    }
                });
                fail();
            } catch (DatabaseException e) {
                assertTrue(true);
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testIllegalExecuteGetFirstString(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            manager.executeGetFirstString(null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteGetFirstString(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("firstcol", String.class, 50).column("lastcol", String.class, 50);
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("firstcol")
                .where("lastcol", "=", "Doe");

            assertNull(manager.executeGetFirstString(select_query));

            manager.executeUpdate(new Insert(datasource).into("tbltest").fields(new String[]{"firstcol", "John", "lastcol", "Doe"}));
            manager.executeUpdate(new Insert(datasource).into("tbltest").fields(new String[]{"firstcol", "Piet", "lastcol", "Smith"}));

            assertEquals("John", manager.executeGetFirstString(select_query));

            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("firstcol")
                .whereParameter("lastcol", "=");
            assertEquals("Piet", manager.executeGetFirstString(select_query, s -> s.setString("lastcol", "Smith")));
            assertEquals("Piet", manager.executeGetFirstString(select_query, new DbPreparedStatementHandler<>() {
                public void setParameters(DbPreparedStatement statement) {
                    statement
                        .setString("lastcol", "Smith");
                }
            }));
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteGetFirstStringConcludeErrors(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("name", String.class, 50);
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("name")
                .where("name", "=", "me");
            try {
                manager.executeGetFirstString(select_query, new DbPreparedStatementHandler<>() {
                    public Object concludeResults(DbResultSet resultSet)
                    throws SQLException {
                        return resultSet.getString("unknown");
                    }
                });
                fail();
            } catch (DatabaseException e) {
                assertTrue(true);
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testIllegalExecuteGetFirstBoolean(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            manager.executeGetFirstBoolean(null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteGetFirstBoolean(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("datacol", boolean.class).column("lastcol", String.class, 50);
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("datacol")
                .where("lastcol", "=", "Doe");

            assertFalse(manager.executeGetFirstBoolean(select_query));

            manager.executeUpdate(new Insert(datasource).into("tbltest").fields(new Object[]{"datacol", true, "lastcol", "Doe"}));
            manager.executeUpdate(new Insert(datasource).into("tbltest").fields(new Object[]{"datacol", false, "lastcol", "Smith"}));

            assertTrue(manager.executeGetFirstBoolean(select_query));

            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("datacol")
                .whereParameter("lastcol", "=");
            assertFalse(manager.executeGetFirstBoolean(select_query, s -> s.setString("lastcol", "Smith")));
            assertFalse(manager.executeGetFirstBoolean(select_query, new DbPreparedStatementHandler<>() {
                public void setParameters(DbPreparedStatement statement) {
                    statement
                        .setString("lastcol", "Smith");
                }
            }));
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteGetFirstBooleanConcludeErrors(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("name", String.class, 50);
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("name")
                .where("name", "=", "me");
            try {
                manager.executeGetFirstBoolean(select_query, new DbPreparedStatementHandler<>() {
                    public Object concludeResults(DbResultSet resultSet)
                    throws SQLException {
                        resultSet.getBoolean("unknown");
                        return null;
                    }
                });
                fail();
            } catch (DatabaseException e) {
                assertTrue(true);
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testIllegalExecuteGetFirstByte(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            manager.executeGetFirstByte(null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteGetFirstByte(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("datacol", byte.class).column("lastcol", String.class, 50);
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("datacol")
                .where("lastcol", "=", "Doe");

            assertEquals(-1, manager.executeGetFirstByte(select_query));

            manager.executeUpdate(new Insert(datasource).into("tbltest").fields(new Object[]{"datacol", (byte) 12, "lastcol", "Doe"}));
            manager.executeUpdate(new Insert(datasource).into("tbltest").fields(new Object[]{"datacol", (byte) 23, "lastcol", "Smith"}));

            assertEquals(12, manager.executeGetFirstByte(select_query));

            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("datacol")
                .whereParameter("lastcol", "=");
            assertEquals(23, manager.executeGetFirstByte(select_query, s -> s.setString("lastcol", "Smith")));
            assertEquals(23, manager.executeGetFirstByte(select_query, new DbPreparedStatementHandler<>() {
                public void setParameters(DbPreparedStatement statement) {
                    statement
                        .setString("lastcol", "Smith");
                }
            }));
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteGetFirstByteConcludeErrors(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("name", String.class, 50);
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("name")
                .where("name", "=", "me");
            try {
                manager.executeGetFirstByte(select_query, new DbPreparedStatementHandler<>() {
                    public Object concludeResults(DbResultSet resultSet)
                    throws SQLException {
                        resultSet.getByte("unknown");
                        return null;
                    }
                });
                fail();
            } catch (DatabaseException e) {
                assertTrue(true);
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testIllegalExecuteGetFirstShort(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            manager.executeGetFirstShort(null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteGetFirstShort(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("datacol", short.class).column("lastcol", String.class, 50);
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("datacol")
                .where("lastcol", "=", "Doe");

            assertEquals(-1, manager.executeGetFirstShort(select_query));

            manager.executeUpdate(new Insert(datasource).into("tbltest").fields(new Object[]{"datacol", (short) 98, "lastcol", "Doe"}));
            manager.executeUpdate(new Insert(datasource).into("tbltest").fields(new Object[]{"datacol", (short) 243, "lastcol", "Smith"}));

            assertEquals(98, manager.executeGetFirstShort(select_query));

            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("datacol")
                .whereParameter("lastcol", "=");
            assertEquals(243, manager.executeGetFirstShort(select_query, s -> s.setString("lastcol", "Smith")));
            assertEquals(243, manager.executeGetFirstShort(select_query, new DbPreparedStatementHandler<>() {
                public void setParameters(DbPreparedStatement statement) {
                    statement
                        .setString("lastcol", "Smith");
                }
            }));
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteGetFirstShortConcludeErrors(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("name", String.class, 50);
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("name")
                .where("name", "=", "me");
            try {
                manager.executeGetFirstShort(select_query, new DbPreparedStatementHandler<>() {
                    public Object concludeResults(DbResultSet resultSet)
                    throws SQLException {
                        resultSet.getShort("unknown");
                        return null;
                    }
                });
                fail();
            } catch (DatabaseException e) {
                assertTrue(true);
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testIllegalExecuteGetFirstInt(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            manager.executeGetFirstInt(null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteGetFirstInt(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("datacol", int.class).column("lastcol", String.class, 50);
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("datacol")
                .where("lastcol", "=", "Doe");

            assertEquals(-1, manager.executeGetFirstInt(select_query));

            manager.executeUpdate(new Insert(datasource).into("tbltest").fields(new Object[]{"datacol", 827, "lastcol", "Doe"}));
            manager.executeUpdate(new Insert(datasource).into("tbltest").fields(new Object[]{"datacol", 154, "lastcol", "Smith"}));

            assertEquals(827, manager.executeGetFirstInt(select_query));

            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("datacol")
                .whereParameter("lastcol", "=");
            assertEquals(154, manager.executeGetFirstInt(select_query, s -> s.setString("lastcol", "Smith")));
            assertEquals(154, manager.executeGetFirstInt(select_query, new DbPreparedStatementHandler<>() {
                public void setParameters(DbPreparedStatement statement) {
                    statement
                        .setString("lastcol", "Smith");
                }
            }));
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteGetFirstIntConcludeErrors(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("name", String.class, 50);
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("name")
                .where("name", "=", "me");
            try {
                manager.executeGetFirstInt(select_query, new DbPreparedStatementHandler<>() {
                    public Object concludeResults(DbResultSet resultSet)
                    throws SQLException {
                        resultSet.getInt("unknown");
                        return null;
                    }
                });
                fail();
            } catch (DatabaseException e) {
                assertTrue(true);
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testIllegalExecuteGetFirstLong(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            manager.executeGetFirstLong(null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteGetFirstLong(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("datacol", long.class).column("lastcol", String.class, 50);
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("datacol")
                .where("lastcol", "=", "Doe");

            assertEquals(-1, manager.executeGetFirstLong(select_query));

            manager.executeUpdate(new Insert(datasource).into("tbltest").fields(new Object[]{"datacol", 92873, "lastcol", "Doe"}));
            manager.executeUpdate(new Insert(datasource).into("tbltest").fields(new Object[]{"datacol", 14873, "lastcol", "Smith"}));

            assertEquals(92873, manager.executeGetFirstLong(select_query));

            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("datacol")
                .whereParameter("lastcol", "=");
            assertEquals(14873, manager.executeGetFirstLong(select_query, s -> s.setString("lastcol", "Smith")));
            assertEquals(14873, manager.executeGetFirstLong(select_query, new DbPreparedStatementHandler<>() {
                public void setParameters(DbPreparedStatement statement) {
                    statement
                        .setString("lastcol", "Smith");
                }
            }));
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteGetFirstLongConcludeErrors(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("name", String.class, 50);
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("name")
                .where("name", "=", "me");
            try {
                manager.executeGetFirstLong(select_query, new DbPreparedStatementHandler<>() {
                    public Object concludeResults(DbResultSet resultSet)
                    throws SQLException {
                        resultSet.getLong("unknown");
                        return null;
                    }
                });
                fail();
            } catch (DatabaseException e) {
                assertTrue(true);
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testIllegalExecuteGetFirstFloat(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            manager.executeGetFirstFloat(null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteGetFirstFloat(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("datacol", float.class).column("lastcol", String.class, 50);
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("datacol")
                .where("lastcol", "=", "Doe");

            assertEquals(-1.0f, manager.executeGetFirstFloat(select_query));

            manager.executeUpdate(new Insert(datasource).into("tbltest").fields(new Object[]{"datacol", 12.4, "lastcol", "Doe"}));
            manager.executeUpdate(new Insert(datasource).into("tbltest").fields(new Object[]{"datacol", 23.5, "lastcol", "Smith"}));

            assertEquals(12.4f, manager.executeGetFirstFloat(select_query));

            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("datacol")
                .whereParameter("lastcol", "=");
            assertEquals(23.5f, manager.executeGetFirstFloat(select_query, s -> s.setString("lastcol", "Smith")));
            assertEquals(23.5f, manager.executeGetFirstFloat(select_query, new DbPreparedStatementHandler<>() {
                public void setParameters(DbPreparedStatement statement) {
                    statement
                        .setString("lastcol", "Smith");
                }
            }));
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteGetFirstFloatConcludeErrors(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("name", String.class, 50);
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("name")
                .where("name", "=", "me");
            try {
                manager.executeGetFirstFloat(select_query, new DbPreparedStatementHandler<>() {
                    public Object concludeResults(DbResultSet resultSet)
                    throws SQLException {
                        resultSet.getFloat("unknown");
                        return null;
                    }
                });
                fail();
            } catch (DatabaseException e) {
                assertTrue(true);
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testIllegalExecuteGetFirstDouble(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            manager.executeGetFirstDouble(null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteGetFirstDouble(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("datacol", double.class).column("lastcol", String.class, 50);
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("datacol")
                .where("lastcol", "=", "Doe");

            assertEquals(-1.0d, manager.executeGetFirstDouble(select_query));

            manager.executeUpdate(new Insert(datasource).into("tbltest").fields(new Object[]{"datacol", 287.52, "lastcol", "Doe"}));
            manager.executeUpdate(new Insert(datasource).into("tbltest").fields(new Object[]{"datacol", 1984.328, "lastcol", "Smith"}));

            assertEquals(287.52d, manager.executeGetFirstDouble(select_query), 0.001);

            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("datacol")
                .whereParameter("lastcol", "=");
            assertEquals(1984.328d, manager.executeGetFirstDouble(select_query, s -> s.setString("lastcol", "Smith")), 0.001);
            assertEquals(1984.328d, manager.executeGetFirstDouble(select_query, new DbPreparedStatementHandler<>() {
                public void setParameters(DbPreparedStatement statement) {
                    statement
                        .setString("lastcol", "Smith");
                }
            }), 0.001);
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteGetFirstDoubleConcludeErrors(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("name", String.class, 50);
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("name")
                .where("name", "=", "me");
            try {
                manager.executeGetFirstDouble(select_query, new DbPreparedStatementHandler<>() {
                    public Object concludeResults(DbResultSet resultSet)
                    throws SQLException {
                        resultSet.getDouble("unknown");
                        return null;
                    }
                });
                fail();
            } catch (DatabaseException e) {
                assertTrue(true);
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testIllegalExecuteGetFirstBytes(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            manager.executeGetFirstBytes(null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteGetFirstBytes(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            if (datasource.getAliasedDriver().equals("oracle.jdbc.driver.OracleDriver")) {
                create_query.table("tbltest").column("datacol", String.class).column("lastcol", String.class, 50);
            } else {
                create_query.table("tbltest").column("datacol", Blob.class).column("lastcol", String.class, 50);
            }
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("datacol")
                .where("lastcol", "=", "Doe");

            assertNull(manager.executeGetFirstBytes(select_query));

            var insert = new Insert(datasource).into("tbltest").fieldParameter("datacol").fieldParameter("lastcol");
            manager.executeUpdate(insert, new DbPreparedStatementHandler<>() {
                public void setParameters(DbPreparedStatement statement) {
                    if (datasource.getAliasedDriver().equals("oracle.jdbc.driver.OracleDriver")) {
                        statement.setString("datacol", "abc");
                    } else {
                        statement.setBytes("datacol", "abc".getBytes());
                    }
                    statement.setString("lastcol", "Doe");
                }
            });
            manager.executeUpdate(insert, new DbPreparedStatementHandler<>() {
                public void setParameters(DbPreparedStatement statement) {
                    if (datasource.getAliasedDriver().equals("oracle.jdbc.driver.OracleDriver")) {
                        statement.setString("datacol", "def");
                    } else {
                        statement.setBytes("datacol", "def".getBytes());
                    }
                    statement.setString("lastcol", "Smith");
                }
            });

            byte[] result = null;
            result = manager.executeGetFirstBytes(select_query);
            assertArrayEquals(new byte[]{97, 98, 99}, result);

            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("datacol")
                .whereParameter("lastcol", "=");
            result = manager.executeGetFirstBytes(select_query, s -> s.setString("lastcol", "Smith"));
            assertArrayEquals(new byte[]{100, 101, 102}, result);
            result = manager.executeGetFirstBytes(select_query, new DbPreparedStatementHandler<>() {
                public void setParameters(DbPreparedStatement statement) {
                    statement
                        .setString("lastcol", "Smith");
                }
            });
            assertArrayEquals(new byte[]{100, 101, 102}, result);
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteGetFirstBytesConcludeErrors(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("name", String.class, 50);
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("name")
                .where("name", "=", "me");
            try {
                manager.executeGetFirstBytes(select_query, new DbPreparedStatementHandler<>() {
                    public Object concludeResults(DbResultSet resultSet)
                    throws SQLException {
                        resultSet.getBytes("unknown");
                        return null;
                    }
                });
                fail();
            } catch (DatabaseException e) {
                assertTrue(true);
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testIllegalExecuteGetFirstDate(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            manager.executeGetFirstDate(null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        }
        try {
            manager.executeGetFirstDate(null, (Calendar) null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteGetFirstDate(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("datacol", java.sql.Date.class).column("lastcol", String.class, 50);
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("datacol")
                .where("lastcol", "=", "Doe");

            assertNull(manager.executeGetFirstDate(select_query));
            assertNull(manager.executeGetFirstDate(select_query, Calendar.getInstance()));

            var cal1 = Calendar.getInstance();
            cal1.set(2003, Calendar.DECEMBER, 12, 0, 0, 0);
            cal1.set(Calendar.MILLISECOND, 0);
            var cal2 = Calendar.getInstance();
            cal2.set(2004, Calendar.MARCH, 7, 0, 0, 0);
            cal2.set(Calendar.MILLISECOND, 0);
            manager.executeUpdate(new Insert(datasource).into("tbltest").fields(new Object[]{"datacol", new java.sql.Date(cal1.getTimeInMillis()), "lastcol", "Doe"}));
            manager.executeUpdate(new Insert(datasource).into("tbltest").fields(new Object[]{"datacol", new java.sql.Date(cal2.getTimeInMillis()), "lastcol", "Smith"}));

            assertEquals(cal1.getTimeInMillis(), manager.executeGetFirstDate(select_query).getTime());
            assertEquals(cal1.getTimeInMillis(), manager.executeGetFirstDate(select_query, Calendar.getInstance()).getTime());

            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("datacol")
                .whereParameter("lastcol", "=");
            assertEquals(cal2.getTimeInMillis(), manager.executeGetFirstDate(select_query, s -> s.setString("lastcol", "Smith")).getTime());
            assertEquals(cal2.getTimeInMillis(), manager.executeGetFirstDate(select_query, new DbPreparedStatementHandler<>() {
                public void setParameters(DbPreparedStatement statement) {
                    statement
                        .setString("lastcol", "Smith");
                }
            }).getTime());
            assertEquals(cal2.getTimeInMillis(), manager.executeGetFirstDate(select_query, Calendar.getInstance(), s -> s.setString("lastcol", "Smith")).getTime());
            assertEquals(cal2.getTimeInMillis(), manager.executeGetFirstDate(select_query, Calendar.getInstance(), new DbPreparedStatementHandler<>() {
                public void setParameters(DbPreparedStatement statement) {
                    statement
                        .setString("lastcol", "Smith");
                }
            }).getTime());
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteGetFirstDateConcludeErrors(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("name", String.class, 50);
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("name")
                .where("name", "=", "me");
            try {
                manager.executeGetFirstDate(select_query, new DbPreparedStatementHandler<>() {
                    public Object concludeResults(DbResultSet resultSet)
                    throws SQLException {
                        return resultSet.getDate("unknown");
                    }
                });
                fail();
            } catch (DatabaseException e) {
                assertTrue(true);
            }
            try {
                manager.executeGetFirstDate(select_query, Calendar.getInstance(), new DbPreparedStatementHandler<>() {
                    public Object concludeResults(DbResultSet resultSet)
                    throws SQLException {
                        return resultSet.getDate("unknown");
                    }
                });
                fail();
            } catch (DatabaseException e) {
                assertTrue(true);
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testIllegalExecuteGetFirstTime(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            manager.executeGetFirstTime(null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        }
        try {
            manager.executeGetFirstTime(null, (Calendar) null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteGetFirstTime(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("datacol", java.sql.Time.class).column("lastcol", String.class, 50);
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("datacol")
                .where("lastcol", "=", "Doe");

            assertNull(manager.executeGetFirstTime(select_query));
            assertNull(manager.executeGetFirstTime(select_query, Calendar.getInstance()));

            var cal1 = Calendar.getInstance();
            cal1.set(1970, Calendar.JANUARY, 1, 12, 5, 12);
            cal1.set(Calendar.MILLISECOND, 0);
            var cal2 = Calendar.getInstance();
            cal2.set(1970, Calendar.JANUARY, 1, 23, 34, 27);
            cal2.set(Calendar.MILLISECOND, 0);
            manager.executeUpdate(new Insert(datasource).into("tbltest").fields(new Object[]{"datacol", new java.sql.Time(cal1.getTimeInMillis()), "lastcol", "Doe"}));
            manager.executeUpdate(new Insert(datasource).into("tbltest").fields(new Object[]{"datacol", new java.sql.Time(cal2.getTimeInMillis()), "lastcol", "Smith"}));

            assertEquals(cal1.getTimeInMillis(), manager.executeGetFirstTime(select_query).getTime());
            assertEquals(cal1.getTimeInMillis(), manager.executeGetFirstTime(select_query, Calendar.getInstance()).getTime());

            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("datacol")
                .whereParameter("lastcol", "=");
            assertEquals(cal2.getTimeInMillis(), manager.executeGetFirstTime(select_query, s -> s.setString("lastcol", "Smith")).getTime());
            assertEquals(cal2.getTimeInMillis(), manager.executeGetFirstTime(select_query, new DbPreparedStatementHandler<>() {
                public void setParameters(DbPreparedStatement statement) {
                    statement
                        .setString("lastcol", "Smith");
                }
            }).getTime());
            assertEquals(cal2.getTimeInMillis(), manager.executeGetFirstTime(select_query, Calendar.getInstance(), s -> s.setString("lastcol", "Smith")).getTime());
            assertEquals(cal2.getTimeInMillis(), manager.executeGetFirstTime(select_query, Calendar.getInstance(), new DbPreparedStatementHandler<>() {
                public void setParameters(DbPreparedStatement statement) {
                    statement
                        .setString("lastcol", "Smith");
                }
            }).getTime());
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteGetFirstTimeConcludeErrors(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("name", String.class, 50);
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("name")
                .where("name", "=", "me");
            try {
                manager.executeGetFirstTime(select_query, new DbPreparedStatementHandler<>() {
                    public Object concludeResults(DbResultSet resultSet)
                    throws SQLException {
                        return resultSet.getTime("unknown");
                    }
                });
                fail();
            } catch (DatabaseException e) {
                assertTrue(true);
            }
            try {
                manager.executeGetFirstTime(select_query, Calendar.getInstance(), new DbPreparedStatementHandler<>() {
                    public Object concludeResults(DbResultSet resultSet)
                    throws SQLException {
                        return resultSet.getTime("unknown");
                    }
                });
                fail();
            } catch (DatabaseException e) {
                assertTrue(true);
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testIllegalExecuteGetFirstTimestamp(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            manager.executeGetFirstTimestamp(null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        }
        try {
            manager.executeGetFirstTimestamp(null, (Calendar) null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteGetFirstTimestamp(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("datacol", java.sql.Timestamp.class).column("lastcol", String.class, 50);
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("datacol")
                .where("lastcol", "=", "Doe");

            assertNull(manager.executeGetFirstTimestamp(select_query));
            assertNull(manager.executeGetFirstTimestamp(select_query, Calendar.getInstance()));

            var cal1 = Calendar.getInstance();
            cal1.set(2003, Calendar.DECEMBER, 12, 8, 10, 8);
            cal1.set(Calendar.MILLISECOND, 0);
            var cal2 = Calendar.getInstance();
            cal2.set(2004, Calendar.MARCH, 7, 21, 34, 12);
            cal2.set(Calendar.MILLISECOND, 0);
            manager.executeUpdate(new Insert(datasource).into("tbltest").fields(new Object[]{"datacol", new java.sql.Timestamp(cal1.getTimeInMillis()), "lastcol", "Doe"}));
            manager.executeUpdate(new Insert(datasource).into("tbltest").fields(new Object[]{"datacol", new java.sql.Timestamp(cal2.getTimeInMillis()), "lastcol", "Smith"}));

            assertEquals(cal1.getTimeInMillis(), manager.executeGetFirstTimestamp(select_query).getTime());
            assertEquals(cal1.getTimeInMillis(), manager.executeGetFirstTimestamp(select_query, Calendar.getInstance()).getTime());

            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("datacol")
                .whereParameter("lastcol", "=");
            assertEquals(cal2.getTimeInMillis(), manager.executeGetFirstTimestamp(select_query, s -> s.setString("lastcol", "Smith")).getTime());
            assertEquals(cal2.getTimeInMillis(), manager.executeGetFirstTimestamp(select_query, new DbPreparedStatementHandler<>() {
                public void setParameters(DbPreparedStatement statement) {
                    statement
                        .setString("lastcol", "Smith");
                }
            }).getTime());
            assertEquals(cal2.getTimeInMillis(), manager.executeGetFirstTimestamp(select_query, Calendar.getInstance(), s -> s.setString("lastcol", "Smith")).getTime());
            assertEquals(cal2.getTimeInMillis(), manager.executeGetFirstTimestamp(select_query, Calendar.getInstance(), new DbPreparedStatementHandler<>() {
                public void setParameters(DbPreparedStatement statement) {
                    statement
                        .setString("lastcol", "Smith");
                }
            }).getTime());
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteGetFirstTimestampConcludeErrors(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("name", String.class, 50);
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("name")
                .where("name", "=", "me");
            try {
                manager.executeGetFirstTimestamp(select_query, new DbPreparedStatementHandler<>() {
                    public Object concludeResults(DbResultSet resultSet)
                    throws SQLException {
                        return resultSet.getTimestamp("unknown");
                    }
                });
                fail();
            } catch (DatabaseException e) {
                assertTrue(true);
            }
            try {
                manager.executeGetFirstTimestamp(select_query, Calendar.getInstance(), new DbPreparedStatementHandler<>() {
                    public Object concludeResults(DbResultSet resultSet)
                    throws SQLException {
                        return resultSet.getTimestamp("unknown");
                    }
                });
                fail();
            } catch (DatabaseException e) {
                assertTrue(true);
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testIllegalExecuteGetFirstAsciiStream(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            manager.executeUseFirstAsciiStream(null, null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        }
        try {
            manager.executeUseFirstAsciiStream(new Select(datasource).from("tbltest"), null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteGetFirstAsciiStream(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("firstcol", String.class, 50).column("lastcol", String.class, 50);
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("firstcol")
                .where("lastcol", "=", "Doe");

            manager.executeUseFirstAsciiStream(select_query, new InputStreamUser<>() {
                public Object useInputStream(InputStream stream)
                throws InnerClassException {
                    assertNull(stream);

                    return null;
                }
            });

            manager.executeUpdate(new Insert(datasource).into("tbltest").fields(new String[]{"firstcol", "John", "lastcol", "Doe"}));
            manager.executeUpdate(new Insert(datasource).into("tbltest").fields(new String[]{"firstcol", "Piet", "lastcol", "Smith"}));

            manager.executeUseFirstAsciiStream(select_query, new InputStreamUser<>() {
                public Object useInputStream(InputStream stream)
                throws InnerClassException {
                    assertNotNull(stream);
                    try {
                        assertEquals("John", FileUtils.readString(stream));
                    } catch (FileUtilsErrorException e) {
                        fail(ExceptionUtils.getExceptionStackTrace(e));
                    }

                    return null;
                }
            });

            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("firstcol")
                .whereParameter("lastcol", "=");
            manager.executeUseFirstAsciiStream(select_query, new InputStreamUser<>() {
                public Object useInputStream(InputStream stream)
                throws InnerClassException {
                    assertNotNull(stream);
                    try {
                        assertEquals("Piet", FileUtils.readString(stream));
                    } catch (FileUtilsErrorException e) {
                        fail(ExceptionUtils.getExceptionStackTrace(e));
                    }

                    return null;
                }
            }, s -> s.setString("lastcol", "Smith"));
            manager.executeUseFirstAsciiStream(select_query, new InputStreamUser<>() {
                public Object useInputStream(InputStream stream)
                throws InnerClassException {
                    assertNotNull(stream);
                    try {
                        assertEquals("Piet", FileUtils.readString(stream));
                    } catch (FileUtilsErrorException e) {
                        fail(ExceptionUtils.getExceptionStackTrace(e));
                    }

                    return null;
                }
            }, new DbPreparedStatementHandler<>() {
                public void setParameters(DbPreparedStatement statement) {
                    statement
                        .setString("lastcol", "Smith");
                }
            });
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteGetFirstAsciiStreamConcludeErrors(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("name", String.class, 50);
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("name")
                .where("name", "=", "me");
            try {
                manager.executeUseFirstAsciiStream(select_query, new InputStreamUser<>() {
                    public Object useInputStream(InputStream stream)
                    throws InnerClassException {
                        assertNotNull(stream);

                        return null;
                    }
                }, new DbPreparedStatementHandler<>() {
                    public Object concludeResults(DbResultSet resultSet)
                    throws SQLException {
                        return resultSet.getString("unknown");
                    }
                });
                fail();
            } catch (DatabaseException e) {
                assertTrue(true);
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testIllegalExecuteGetFirstCharacterStream(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            manager.executeUseFirstCharacterStream(null, null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        }
        try {
            manager.executeUseFirstCharacterStream(new Select(datasource).from("tbltest"), null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteGetFirstCharacterStream(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("firstcol", String.class, 50).column("lastcol", String.class, 50);
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("firstcol")
                .where("lastcol", "=", "Doe");

            manager.executeUseFirstCharacterStream(select_query, new ReaderUser<>() {
                public Object useReader(Reader reader)
                throws InnerClassException {
                    assertNull(reader);

                    return null;
                }
            });

            manager.executeUpdate(new Insert(datasource).into("tbltest").fields(new String[]{"firstcol", "John", "lastcol", "Doe"}));
            manager.executeUpdate(new Insert(datasource).into("tbltest").fields(new String[]{"firstcol", "Piet", "lastcol", "Smith"}));

            manager.executeUseFirstCharacterStream(select_query, new ReaderUser<>() {
                public Object useReader(Reader reader)
                throws InnerClassException {
                    assertNotNull(reader);

                    try {
                        assertEquals("John", FileUtils.readString(reader));
                    } catch (FileUtilsErrorException e) {
                        fail(ExceptionUtils.getExceptionStackTrace(e));
                    }

                    return null;
                }
            });

            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("firstcol")
                .whereParameter("lastcol", "=");
            manager.executeUseFirstCharacterStream(select_query, new ReaderUser<>() {
                public Object useReader(Reader reader)
                throws InnerClassException {
                    assertNotNull(reader);

                    try {
                        assertEquals("Piet", FileUtils.readString(reader));
                    } catch (FileUtilsErrorException e) {
                        fail(ExceptionUtils.getExceptionStackTrace(e));
                    }

                    return null;
                }
            }, s -> s.setString("lastcol", "Smith"));
            manager.executeUseFirstCharacterStream(select_query, new ReaderUser<>() {
                public Object useReader(Reader reader)
                throws InnerClassException {
                    assertNotNull(reader);

                    try {
                        assertEquals("Piet", FileUtils.readString(reader));
                    } catch (FileUtilsErrorException e) {
                        fail(ExceptionUtils.getExceptionStackTrace(e));
                    }

                    return null;
                }
            }, new DbPreparedStatementHandler<>() {
                public void setParameters(DbPreparedStatement statement) {
                    statement
                        .setString("lastcol", "Smith");
                }
            });
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteGetFirstCharacterStreamConcludeErrors(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("name", String.class, 50);
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("name")
                .where("name", "=", "me");
            try {
                manager.executeUseFirstCharacterStream(select_query, new ReaderUser<>() {
                    public Object useReader(Reader reader)
                    throws InnerClassException {
                        assertNotNull(reader);

                        return null;
                    }
                }, new DbPreparedStatementHandler<>() {
                    public Object concludeResults(DbResultSet resultSet)
                    throws SQLException {
                        return resultSet.getString("unknown");
                    }
                });
                fail();
            } catch (DatabaseException e) {
                assertTrue(true);
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testIllegalExecuteGetFirstBinaryStream(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            manager.executeUseFirstBinaryStream(null, null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        }
        try {
            manager.executeUseFirstBinaryStream(new Select(datasource).from("tbltest"), null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteGetFirstBinaryStream(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            if (datasource.getAliasedDriver().equals("org.apache.derby.jdbc.EmbeddedDriver") ||
                datasource.getAliasedDriver().equals("org.hsqldb.jdbcDriver")) {
                create_query.table("tbltest").column("firstcol", Blob.class).column("lastcol", String.class, 50);
            } else {
                create_query.table("tbltest").column("firstcol", String.class).column("lastcol", String.class, 50);
            }
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("firstcol")
                .where("lastcol", "=", "Doe");

            manager.executeUseFirstBinaryStream(select_query, new InputStreamUser<>() {
                public Object useInputStream(InputStream stream)
                throws InnerClassException {
                    assertNull(stream);

                    return null;
                }
            });

            manager.executeUpdate(new Insert(datasource)
                .into("tbltest")
                .fieldParameter("firstcol")
                .field("lastcol", "Doe"), new DbPreparedStatementHandler<>() {
                public void setParameters(DbPreparedStatement statement) {
                    if (datasource.getAliasedDriver().equals("org.apache.derby.jdbc.EmbeddedDriver") ||
                        datasource.getAliasedDriver().equals("org.h2.Driver") ||
                        datasource.getAliasedDriver().equals("org.hsqldb.jdbcDriver")) {
                        statement.setBytes("firstcol", "John".getBytes(StandardCharsets.UTF_8));
                    } else {
                        statement.setString("firstcol", "John");
                    }
                }
            });
            manager.executeUpdate(new Insert(datasource)
                .into("tbltest")
                .fieldParameter("firstcol")
                .field("lastcol", "Smith"), statement -> {
                if (datasource.getAliasedDriver().equals("org.apache.derby.jdbc.EmbeddedDriver") ||
                    datasource.getAliasedDriver().equals("org.h2.Driver") ||
                    datasource.getAliasedDriver().equals("org.hsqldb.jdbcDriver")) {
                    statement.setBytes("firstcol", "Piet".getBytes(StandardCharsets.UTF_8));
                } else {
                    statement.setString("firstcol", "Piet");
                }
            });

            manager.executeUseFirstBinaryStream(select_query, new InputStreamUser<>() {
                public Object useInputStream(InputStream stream)
                throws InnerClassException {
                    assertNotNull(stream);
                    try {
                        assertEquals("John", FileUtils.readString(stream, "UTF-8"));
                    } catch (FileUtilsErrorException e) {
                        fail(ExceptionUtils.getExceptionStackTrace(e));
                    }

                    return null;
                }
            });

            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("firstcol")
                .whereParameter("lastcol", "=");
            manager.executeUseFirstBinaryStream(select_query, new InputStreamUser<>() {
                public Object useInputStream(InputStream stream)
                throws InnerClassException {
                    assertNotNull(stream);
                    try {
                        assertEquals("Piet", FileUtils.readString(stream));
                    } catch (FileUtilsErrorException e) {
                        fail(ExceptionUtils.getExceptionStackTrace(e));
                    }

                    return null;
                }
            }, s -> s.setString("lastcol", "Smith"));
            manager.executeUseFirstBinaryStream(select_query, new InputStreamUser<>() {
                public Object useInputStream(InputStream stream)
                throws InnerClassException {
                    assertNotNull(stream);
                    try {
                        assertEquals("Piet", FileUtils.readString(stream));
                    } catch (FileUtilsErrorException e) {
                        fail(ExceptionUtils.getExceptionStackTrace(e));
                    }

                    return null;
                }
            }, new DbPreparedStatementHandler<>() {
                public void setParameters(DbPreparedStatement statement) {
                    statement
                        .setString("lastcol", "Smith");
                }
            });
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteGetFirstBinaryStreamConcludeErrors(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("name", String.class, 50);
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("name")
                .where("name", "=", "me");
            try {
                manager.executeUseFirstBinaryStream(select_query, new InputStreamUser<>() {
                    public Object useInputStream(InputStream stream)
                    throws InnerClassException {
                        assertNotNull(stream);

                        return null;
                    }
                }, new DbPreparedStatementHandler<>() {
                    public Object concludeResults(DbResultSet resultSet)
                    throws SQLException {
                        return resultSet.getString("unknown");
                    }
                });
                fail();
            } catch (DatabaseException e) {
                assertTrue(true);
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testIllegalExecuteFetchFirst(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            manager.executeFetchFirst(null, (DbRowProcessor) null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteFetchFirst(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest")
                .column("datacol", String.class, 50)
                .column("valuecol", String.class, 50);
            manager.executeUpdate(create_query);

            var insert_query = new Insert(datasource);
            insert_query.into("tbltest")
                .field("datacol", "sometext")
                .field("valuecol", "thevalue");
            assertEquals(1, manager.executeUpdate(insert_query));

            var select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("datacol");

            DbRowProcessorSuccess processor = null;

            int[] count1 = {0};
            assertTrue(manager.executeFetchFirst(select_query, p -> count1[0]++));
            assertEquals(count1[0], 1);

            processor = new DbRowProcessorSuccess();
            assertTrue(manager.executeFetchFirst(select_query, processor));
            assertEquals(processor.getCounter(), 1);
            assertTrue(manager.executeFetchFirst(select_query, processor));
            assertEquals(processor.getCounter(), 2);

            select_query
                .whereParameter("valuecol", "=");

            int[] count2 = {0};
            assertTrue(manager.executeFetchFirst(select_query,
                p -> count2[0]++,
                s -> s.setString("valuecol", "thevalue")));
            assertEquals(count2[0], 1);

            processor = new DbRowProcessorSuccess();
            assertTrue(manager.executeFetchFirst(select_query, processor, new DbPreparedStatementHandler<>() {
                public void setParameters(DbPreparedStatement statement) {
                    statement
                        .setString("valuecol", "thevalue");
                }
            }));
            assertEquals(processor.getCounter(), 1);

            processor = new DbRowProcessorSuccess();
            assertFalse(manager.executeFetchFirst(select_query, processor, s -> s.setString("valuecol", "not present")));
            assertEquals(processor.getCounter(), 0);

            processor = new DbRowProcessorSuccess();
            assertFalse(manager.executeFetchFirst(select_query, processor, new DbPreparedStatementHandler<>() {
                public void setParameters(DbPreparedStatement statement) {
                    statement
                        .setString("valuecol", "not present");
                }
            }));
            assertEquals(processor.getCounter(), 0);
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteFetchFirstConcludeError(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest")
                .column("datacol", String.class, 50)
                .column("valuecol", String.class, 50);
            manager.executeUpdate(create_query);

            var select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("datacol");

            try {
                manager.executeFetchFirst(select_query, (DbRowProcessor) null, new DbPreparedStatementHandler<>() {
                    public Object concludeResults(DbResultSet resultSet)
                    throws SQLException {
                        return resultSet.getString("unknown");
                    }
                });
                fail();
            } catch (DatabaseException e) {
                assertTrue(true);
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testIllegalExecuteFetchFirstBean(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            manager.executeFetchFirstBean(null, null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteFetchFirstBean(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").columns(BeanImplConstrained.class);
            manager.executeUpdate(create_query);

            var insert_query = new Insert(datasource);
            insert_query.into("tbltest").fields(BeanImplConstrained.getPopulatedBean());
            assertEquals(1, manager.executeUpdate(insert_query));

            var select_query = new Select(datasource);
            select_query.from("tbltest");

            BeanImplConstrained bean = null;

            bean = manager.executeFetchFirstBean(select_query, BeanImplConstrained.class);
            assertNotNull(bean);

            var bean_populated = BeanImplConstrained.getPopulatedBean();
            assertEquals(bean.getPropertyString(), bean_populated.getPropertyString());
            assertEquals(bean.getPropertyStringBuffer().toString(), bean_populated.getPropertyStringBuffer().toString());
            // don't compare milliseconds since each db stores it differently
            assertEquals((bean.getPropertyDate().getTime() / 1000) * 1000, (bean_populated.getPropertyDate().getTime() / 1000) * 1000);
            assertEquals((bean.getPropertyCalendar().getTime().getTime() / 1000) * 1000, (bean_populated.getPropertyCalendar().getTime().getTime() / 1000) * 1000);
            assertEquals((bean.getPropertyTimestamp().getTime() / 1000) * 1000, (bean_populated.getPropertyTimestamp().getTime() / 1000) * 1000);
            assertEquals(bean.getPropertySqlDate().toString(), bean_populated.getPropertySqlDate().toString());
            assertEquals(bean.getPropertyTime().toString(), bean_populated.getPropertyTime().toString());
            assertEquals(bean.isPropertyBoolean(), bean_populated.isPropertyBoolean());
            assertEquals(bean.getPropertyChar(), bean_populated.getPropertyChar());
            assertNotEquals(bean.getPropertyByte(), bean_populated.getPropertyByte()); // byte is not saved
            assertEquals(bean.getPropertyDouble(), bean_populated.getPropertyDouble(), 0.001);
            assertEquals(bean.getPropertyFloat(), bean_populated.getPropertyFloat(), 0.001);
            assertEquals(bean.getPropertyDoubleObject(), bean_populated.getPropertyDoubleObject(), 0.01);
            assertEquals(bean.getPropertyFloatObject(), bean_populated.getPropertyFloatObject(), 0.01);
            assertEquals(bean.getPropertyInt(), bean_populated.getPropertyInt());
            assertNotEquals(bean.getPropertyLong(), bean_populated.getPropertyLong()); // long is not persistent
            assertEquals(bean.getPropertyShort(), bean_populated.getPropertyShort());
            assertEquals(bean.getPropertyBigDecimal(), bean_populated.getPropertyBigDecimal());

            select_query
                .whereParameter("propertyString", "=");

            bean = manager.executeFetchFirstBean(select_query, BeanImplConstrained.class, s -> s.setString("propertyString", "someotherstring"));
            assertNotNull(bean);
            assertEquals(bean.getPropertyString(), bean_populated.getPropertyString());
            assertEquals(bean.getPropertyStringBuffer().toString(), bean_populated.getPropertyStringBuffer().toString());
            assertEquals((bean.getPropertyDate().getTime() / 1000) * 1000, (bean_populated.getPropertyDate().getTime() / 1000) * 1000);
            assertEquals((bean.getPropertyCalendar().getTime().getTime() / 1000) * 1000, (bean_populated.getPropertyCalendar().getTime().getTime() / 1000) * 1000);
            assertEquals((bean.getPropertyTimestamp().getTime() / 1000) * 1000, (bean_populated.getPropertyTimestamp().getTime() / 1000) * 1000);
            assertEquals(bean.getPropertySqlDate().toString(), bean_populated.getPropertySqlDate().toString());
            assertEquals(bean.getPropertyTime().toString(), bean_populated.getPropertyTime().toString());
            assertEquals(bean.isPropertyBoolean(), bean_populated.isPropertyBoolean());
            assertEquals(bean.getPropertyChar(), bean_populated.getPropertyChar());
            assertNotEquals(bean.getPropertyByte(), bean_populated.getPropertyByte()); // byte is not saved
            assertEquals(bean.getPropertyDouble(), bean_populated.getPropertyDouble(), 0.001);
            assertEquals(bean.getPropertyFloat(), bean_populated.getPropertyFloat(), 0.001);
            assertEquals(bean.getPropertyDoubleObject(), bean_populated.getPropertyDoubleObject(), 0.01);
            assertEquals(bean.getPropertyFloatObject(), bean_populated.getPropertyFloatObject(), 0.01);
            assertEquals(bean.getPropertyInt(), bean_populated.getPropertyInt());
            assertNotEquals(bean.getPropertyLong(), bean_populated.getPropertyLong()); // long is not persistent
            assertEquals(bean.getPropertyShort(), bean_populated.getPropertyShort());
            assertEquals(bean.getPropertyBigDecimal(), bean_populated.getPropertyBigDecimal());

            bean = manager.executeFetchFirstBean(select_query, BeanImplConstrained.class, new DbPreparedStatementHandler<>() {
                public void setParameters(DbPreparedStatement statement) {
                    statement
                        .setString("propertyString", "someotherstring");
                }
            });
            assertNotNull(bean);
            assertEquals(bean.getPropertyString(), bean_populated.getPropertyString());
            assertEquals(bean.getPropertyStringBuffer().toString(), bean_populated.getPropertyStringBuffer().toString());
            assertEquals((bean.getPropertyDate().getTime() / 1000) * 1000, (bean_populated.getPropertyDate().getTime() / 1000) * 1000);
            assertEquals((bean.getPropertyCalendar().getTime().getTime() / 1000) * 1000, (bean_populated.getPropertyCalendar().getTime().getTime() / 1000) * 1000);
            assertEquals((bean.getPropertyTimestamp().getTime() / 1000) * 1000, (bean_populated.getPropertyTimestamp().getTime() / 1000) * 1000);
            assertEquals(bean.getPropertySqlDate().toString(), bean_populated.getPropertySqlDate().toString());
            assertEquals(bean.getPropertyTime().toString(), bean_populated.getPropertyTime().toString());
            assertEquals(bean.isPropertyBoolean(), bean_populated.isPropertyBoolean());
            assertEquals(bean.getPropertyChar(), bean_populated.getPropertyChar());
            assertNotEquals(bean.getPropertyByte(), bean_populated.getPropertyByte()); // byte is not saved
            assertEquals(bean.getPropertyDouble(), bean_populated.getPropertyDouble(), 0.001);
            assertEquals(bean.getPropertyFloat(), bean_populated.getPropertyFloat(), 0.001);
            assertEquals(bean.getPropertyDoubleObject(), bean_populated.getPropertyDoubleObject(), 0.01);
            assertEquals(bean.getPropertyFloatObject(), bean_populated.getPropertyFloatObject(), 0.01);
            assertEquals(bean.getPropertyInt(), bean_populated.getPropertyInt());
            assertNotEquals(bean.getPropertyLong(), bean_populated.getPropertyLong()); // long is not persistent
            assertEquals(bean.getPropertyShort(), bean_populated.getPropertyShort());
            assertEquals(bean.getPropertyBigDecimal(), bean_populated.getPropertyBigDecimal());

            bean = manager.executeFetchFirstBean(select_query, BeanImplConstrained.class, s -> s.setString("propertyString", "not present"));
            assertNull(bean);

            bean = manager.executeFetchFirstBean(select_query, BeanImplConstrained.class, new DbPreparedStatementHandler<>() {
                public void setParameters(DbPreparedStatement statement) {
                    statement
                        .setString("propertyString", "not present");
                }
            });
            assertNull(bean);
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteFetchFirstBeanConcludeError(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").columns(BeanImplConstrained.class);
            manager.executeUpdate(create_query);

            var select_query = new Select(datasource);
            select_query.from("tbltest");

            try {
                manager.executeFetchFirstBean(select_query, BeanImplConstrained.class, new DbPreparedStatementHandler<>() {
                    public Object concludeResults(DbResultSet resultSet)
                    throws SQLException {
                        return resultSet.getString("unknown");
                    }
                });
                fail();
            } catch (DatabaseException e) {
                assertTrue(true);
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testIllegalExecuteFetchAll(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            manager.executeFetchAll(null, (DbRowProcessor) null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteFetchAll(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest")
                .column("datacol", String.class, 50)
                .column("valuecol", String.class, 50);
            manager.executeUpdate(create_query);

            var insert_query = new Insert(datasource);
            insert_query.into("tbltest")
                .field("datacol", "sometext1")
                .field("valuecol", "thevalue1");
            assertEquals(1, manager.executeUpdate(insert_query));
            insert_query.clear();
            insert_query.into("tbltest")
                .field("datacol", "sometext2")
                .field("valuecol", "thevalue2");
            assertEquals(1, manager.executeUpdate(insert_query));
            insert_query.clear();
            insert_query.into("tbltest")
                .field("datacol", "sometext2b")
                .field("valuecol", "thevalue2");
            assertEquals(1, manager.executeUpdate(insert_query));

            var select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("datacol");

            DbRowProcessorSuccess processor = null;

            processor = new DbRowProcessorSuccess();
            assertTrue(manager.executeFetchAll(select_query, processor));
            assertEquals(processor.getCounter(), 2); // limited to maximum 2 by the rowprocessor

            select_query
                .whereParameter("valuecol", "=");

            processor = new DbRowProcessorSuccess();
            assertTrue(manager.executeFetchAll(select_query, processor, s -> s.setString("valuecol", "thevalue2")));
            assertEquals(processor.getCounter(), 2);

            processor = new DbRowProcessorSuccess();
            assertTrue(manager.executeFetchAll(select_query, processor, new DbPreparedStatementHandler<>() {
                public void setParameters(DbPreparedStatement statement) {
                    statement
                        .setString("valuecol", "thevalue2");
                }
            }));
            assertEquals(processor.getCounter(), 2);

            processor = new DbRowProcessorSuccess();
            assertFalse(manager.executeFetchAll(select_query, processor, s -> s.setString("valuecol", "not present")));
            assertEquals(processor.getCounter(), 0);

            processor = new DbRowProcessorSuccess();
            assertFalse(manager.executeFetchAll(select_query, processor, new DbPreparedStatementHandler<>() {
                public void setParameters(DbPreparedStatement statement) {
                    statement
                        .setString("valuecol", "not present");
                }
            }));
            assertEquals(processor.getCounter(), 0);
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteFetchAllConcludeError(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest")
                .column("datacol", String.class, 50)
                .column("valuecol", String.class, 50);
            manager.executeUpdate(create_query);

            var select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("datacol");

            try {
                var processor = new DbRowProcessorSuccess();
                manager.executeFetchAll(select_query, processor, new DbPreparedStatementHandler<>() {
                    public Object concludeResults(DbResultSet resultSet)
                    throws SQLException {
                        return resultSet.getString("unknown");
                    }
                });
                fail();
            } catch (DatabaseException e) {
                assertTrue(true);
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testIllegalExecuteFetchAllBeans(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            manager.executeFetchAllBeans(null, null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteFetchAllBeans(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").columns(BeanImplConstrained.class);
            manager.executeUpdate(create_query);

            BeanImplConstrained bean = null;
            var insert_query = new Insert(datasource);
            bean = BeanImplConstrained.getPopulatedBean();
            bean.setPropertyString("someotherstring");
            bean.setPropertyStringBuffer(new StringBuffer("someotherstringbuf1"));
            insert_query.into("tbltest").fields(bean);
            assertEquals(1, manager.executeUpdate(insert_query));
            insert_query.clear();
            bean = BeanImplConstrained.getPopulatedBean();
            bean.setPropertyString("one");
            bean.setPropertyStringBuffer(new StringBuffer("someotherstringbuf2"));
            insert_query.into("tbltest").fields(bean);
            assertEquals(1, manager.executeUpdate(insert_query));
            insert_query.clear();
            bean = BeanImplConstrained.getPopulatedBean();
            bean.setPropertyString("tw''o");
            bean.setPropertyStringBuffer(new StringBuffer("someotherstringbuf3"));
            insert_query.into("tbltest").fields(bean);
            assertEquals(1, manager.executeUpdate(insert_query));

            var select_query = new Select(datasource);
            select_query.from("tbltest");

            var bean_populated = BeanImplConstrained.getPopulatedBean();
            List<BeanImplConstrained> beans = null;

            beans = manager.executeFetchAllBeans(select_query, BeanImplConstrained.class);
            assertNotNull(beans);
            assertEquals(beans.size(), 3);
            for (var bean2 : beans) {
                assertTrue(bean2.getPropertyString().equals("someotherstring") || bean2.getPropertyString().equals("one") || bean2.getPropertyString().equals("tw''o"));
                assertTrue(bean2.getPropertyStringBuffer().toString().equals("someotherstringbuf1") || bean2.getPropertyStringBuffer().toString().equals("someotherstringbuf2") || bean2.getPropertyStringBuffer().toString().equals("someotherstringbuf3"));
                // don't compare milliseconds since each db stores it differently
                assertEquals((bean2.getPropertyDate().getTime() / 1000) * 1000, (bean_populated.getPropertyDate().getTime() / 1000) * 1000);
                assertEquals((bean2.getPropertyCalendar().getTime().getTime() / 1000) * 1000, (bean_populated.getPropertyCalendar().getTime().getTime() / 1000) * 1000);
                assertEquals((bean2.getPropertyTimestamp().getTime() / 1000) * 1000, (bean_populated.getPropertyTimestamp().getTime() / 1000) * 1000);
                assertEquals(bean2.getPropertySqlDate().toString(), bean_populated.getPropertySqlDate().toString());
                assertEquals(bean2.getPropertyTime().toString(), bean_populated.getPropertyTime().toString());
                assertEquals(bean2.isPropertyBoolean(), bean_populated.isPropertyBoolean());
                assertEquals(bean2.getPropertyChar(), bean_populated.getPropertyChar());
                assertNotEquals(bean2.getPropertyByte(), bean_populated.getPropertyByte()); // byte is not saved
                assertEquals(bean2.getPropertyDouble(), bean_populated.getPropertyDouble(), 0.001);
                assertEquals(bean2.getPropertyFloat(), bean_populated.getPropertyFloat(), 0.001);
                assertEquals(bean2.getPropertyDoubleObject(), bean_populated.getPropertyDoubleObject(), 0.01);
                assertEquals(bean2.getPropertyFloatObject(), bean_populated.getPropertyFloatObject(), 0.01);
                assertEquals(bean2.getPropertyInt(), bean_populated.getPropertyInt());
                assertNotEquals(bean2.getPropertyLong(), bean_populated.getPropertyLong()); // long is not persistent
                assertEquals(bean2.getPropertyShort(), bean_populated.getPropertyShort());
                assertEquals(bean2.getPropertyBigDecimal(), bean_populated.getPropertyBigDecimal());
            }

            select_query
                .whereParameter("propertyString", "=");

            beans = manager.executeFetchAllBeans(select_query, BeanImplConstrained.class, s -> s.setString("propertyString", "one"));
            assertNotNull(beans);
            assertEquals(beans.size(), 1);
            var bean2 = beans.get(0);
            assertEquals(bean2.getPropertyString(), "one");
            assertEquals(bean2.getPropertyStringBuffer().toString(), "someotherstringbuf2");
            // don't compare milliseconds since each db stores it differently
            assertEquals((bean2.getPropertyDate().getTime() / 1000) * 1000, (bean_populated.getPropertyDate().getTime() / 1000) * 1000);
            assertEquals((bean2.getPropertyCalendar().getTime().getTime() / 1000) * 1000, (bean_populated.getPropertyCalendar().getTime().getTime() / 1000) * 1000);
            assertEquals((bean2.getPropertyTimestamp().getTime() / 1000) * 1000, (bean_populated.getPropertyTimestamp().getTime() / 1000) * 1000);
            assertEquals(bean2.getPropertySqlDate().toString(), bean_populated.getPropertySqlDate().toString());
            assertEquals(bean2.getPropertyTime().toString(), bean_populated.getPropertyTime().toString());
            assertEquals(bean2.isPropertyBoolean(), bean_populated.isPropertyBoolean());
            assertEquals(bean2.getPropertyChar(), bean_populated.getPropertyChar());
            assertNotEquals(bean2.getPropertyByte(), bean_populated.getPropertyByte()); // byte is not saved
            assertEquals(bean2.getPropertyDouble(), bean_populated.getPropertyDouble(), 0.001);
            assertEquals(bean2.getPropertyFloat(), bean_populated.getPropertyFloat(), 0.001);
            assertEquals(bean2.getPropertyDoubleObject(), bean_populated.getPropertyDoubleObject(), 0.01);
            assertEquals(bean2.getPropertyFloatObject(), bean_populated.getPropertyFloatObject(), 0.01);
            assertEquals(bean2.getPropertyInt(), bean_populated.getPropertyInt());
            assertNotEquals(bean2.getPropertyLong(), bean_populated.getPropertyLong()); // long is not persistent
            assertEquals(bean2.getPropertyShort(), bean_populated.getPropertyShort());
            assertEquals(bean2.getPropertyBigDecimal(), bean_populated.getPropertyBigDecimal());

            beans = manager.executeFetchAllBeans(select_query, BeanImplConstrained.class, new DbPreparedStatementHandler<>() {
                public void setParameters(DbPreparedStatement statement) {
                    statement
                        .setString("propertyString", "one");
                }
            });
            assertNotNull(beans);
            assertEquals(beans.size(), 1);
            bean2 = beans.get(0);
            assertEquals(bean2.getPropertyString(), "one");
            assertEquals(bean2.getPropertyStringBuffer().toString(), "someotherstringbuf2");
            // don't compare milliseconds since each db stores it differently
            assertEquals((bean2.getPropertyDate().getTime() / 1000) * 1000, (bean_populated.getPropertyDate().getTime() / 1000) * 1000);
            assertEquals((bean2.getPropertyCalendar().getTime().getTime() / 1000) * 1000, (bean_populated.getPropertyCalendar().getTime().getTime() / 1000) * 1000);
            assertEquals((bean2.getPropertyTimestamp().getTime() / 1000) * 1000, (bean_populated.getPropertyTimestamp().getTime() / 1000) * 1000);
            assertEquals(bean2.getPropertySqlDate().toString(), bean_populated.getPropertySqlDate().toString());
            assertEquals(bean2.getPropertyTime().toString(), bean_populated.getPropertyTime().toString());
            assertEquals(bean2.isPropertyBoolean(), bean_populated.isPropertyBoolean());
            assertEquals(bean2.getPropertyChar(), bean_populated.getPropertyChar());
            assertNotEquals(bean2.getPropertyByte(), bean_populated.getPropertyByte()); // byte is not saved
            assertEquals(bean2.getPropertyDouble(), bean_populated.getPropertyDouble(), 0.001);
            assertEquals(bean2.getPropertyFloat(), bean_populated.getPropertyFloat(), 0.001);
            assertEquals(bean2.getPropertyDoubleObject(), bean_populated.getPropertyDoubleObject(), 0.01);
            assertEquals(bean2.getPropertyFloatObject(), bean_populated.getPropertyFloatObject(), 0.01);
            assertEquals(bean2.getPropertyInt(), bean_populated.getPropertyInt());
            assertNotEquals(bean2.getPropertyLong(), bean_populated.getPropertyLong()); // long is not persistent
            assertEquals(bean2.getPropertyShort(), bean_populated.getPropertyShort());
            assertEquals(bean2.getPropertyBigDecimal(), bean_populated.getPropertyBigDecimal());

            beans = manager.executeFetchAllBeans(select_query, BeanImplConstrained.class, s -> s.setString("propertyString", "not present"));
            assertNotNull(beans);
            assertEquals(beans.size(), 0);

            beans = manager.executeFetchAllBeans(select_query, BeanImplConstrained.class, new DbPreparedStatementHandler<>() {
                public void setParameters(DbPreparedStatement statement) {
                    statement
                        .setString("propertyString", "not present");
                }
            });
            assertNotNull(beans);
            assertEquals(beans.size(), 0);
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteFetchAllBeansConcludeError(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").columns(BeanImplConstrained.class);
            manager.executeUpdate(create_query);

            var select_query = new Select(datasource);
            select_query.from("tbltest");

            try {
                manager.executeFetchAllBeans(select_query, BeanImplConstrained.class, new DbPreparedStatementHandler<>() {
                    public Object concludeResults(DbResultSet resultSet)
                    throws SQLException {
                        return resultSet.getString("unknown");
                    }
                });
                fail();
            } catch (DatabaseException e) {
                assertTrue(true);
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testIllegalExecuteQueryDbPreparedStatementHandler(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            manager.executeQuery(null, null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteQueryDbPreparedStatementHandler(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("firstcol", String.class, 50).column("lastcol", String.class, 50);
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest")
                .where("lastcol", "=", "Doe");

            assertNull(manager.executeQuery(select_query, null));

            manager.executeUpdate(new Insert(datasource).into("tbltest").fields(new String[]{"firstcol", "John", "lastcol", "Doe"}));
            manager.executeUpdate(new Insert(datasource).into("tbltest").fields(new String[]{"firstcol", "Piet", "lastcol", "Smith"}));

            select_query = new Select(datasource);
            select_query.from("tbltest")
                .whereParameter("lastcol", "=");
            assertEquals("Piet Smith", manager.executeQuery(select_query, new DbPreparedStatementHandler<>() {
                public void setParameters(DbPreparedStatement statement) {
                    statement
                        .setString("lastcol", "Smith");
                }

                public Object concludeResults(DbResultSet resultSet)
                throws SQLException {
                    if (resultSet.next()) {
                        return resultSet.getString("firstcol") + " " + resultSet.getString("lastcol");
                    }

                    return null;
                }
            }));
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteQueryDbPreparedStatementHandlerConcludeErrors(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("name", String.class, 50);
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest");
            try {
                manager.executeQuery(select_query, new DbPreparedStatementHandler<>() {
                    public Object concludeResults(DbResultSet resultSet)
                    throws SQLException {
                        return resultSet.getString("unknown");
                    }
                });
                fail();
            } catch (DatabaseException e) {
                assertTrue(true);
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testIllegalExecuteQueryDbResultSetHandler(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            manager.executeResultQuery(null, null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteQueryDbResultSetHandler(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("firstcol", String.class, 50).column("lastcol", String.class, 50);
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest")
                .where("lastcol", "=", "Doe");

            assertNull(manager.executeResultQuery(select_query, null));

            manager.executeUpdate(new Insert(datasource).into("tbltest").fields(new String[]{"firstcol", "John", "lastcol", "Doe"}));
            manager.executeUpdate(new Insert(datasource).into("tbltest").fields(new String[]{"firstcol", "Piet", "lastcol", "Smith"}));

            select_query = new Select(datasource);
            select_query.from("tbltest")
                .where("lastcol", "=", "Doe");
            assertEquals("John Doe", manager.executeResultQuery(select_query, new DbResultSetHandler() {
                public Object concludeResults(DbResultSet resultSet)
                throws SQLException {
                    if (resultSet.next()) {
                        return resultSet.getString("firstcol") + " " + resultSet.getString("lastcol");
                    }

                    return null;
                }
            }));
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteQueryDbResultSetHandlerConcludeErrors(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest").column("name", String.class, 50);
            manager.executeUpdate(create_query);

            Select select_query = null;
            select_query = new Select(datasource);
            select_query.from("tbltest");
            try {
                manager.executeResultQuery(select_query, new DbResultSetHandler() {
                    public Object concludeResults(DbResultSet resultSet)
                    throws SQLException {
                        return resultSet.getString("unknown");
                    }
                });
                fail();
            } catch (DatabaseException e) {
                assertTrue(true);
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testReserveConnection(Datasource datasource) {
        final var manager = new DbQueryManager(datasource);
        try {
            assertEquals("test", manager.reserveConnection(new DbConnectionUser<>() {
                public Object useConnection(final DbConnection connection) {
                    assertSame(manager.getConnection(), connection);
                    new Thread(() -> assertNotSame(manager.getConnection(), connection)).start();
                    return "test";
                }
            }));
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testReservedConnectionDoesntBlockOtherThreads(Datasource datasource)
    throws Exception {
        var pooled = new Datasource(datasource.getDriver(), datasource.getUrl(), datasource.getUser(), datasource.getPassword(), 2);
        var manager = new DbQueryManager(pooled);
        if (!manager.getConnection().supportsTransactions()) {
            pooled.cleanup();
            return;
        }

        var reserved = new java.util.concurrent.CountDownLatch(1);
        var finished = new java.util.concurrent.CountDownLatch(1);
        var waited_for = new java.util.concurrent.atomic.AtomicBoolean();
        // like an insert that waits for a row that the transaction locked
        var reserving = new Thread(() -> manager.reserveConnection(new DbConnectionUser<>() {
            public Object useConnection(DbConnection connection) {
                reserved.countDown();
                try {
                    waited_for.set(finished.await(5, java.util.concurrent.TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return null;
            }
        }));
        reserving.setDaemon(true);
        try {
            manager.inTransaction(() -> {
                reserving.start();
                try {
                    assertTrue(reserved.await(5, java.util.concurrent.TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    throw new RuntimeException(e);
                }
                manager.getConnection();
                finished.countDown();
            });
            reserving.join(10000);
            assertTrue(waited_for.get(), "the transaction couldn't go on while another thread reserved a connection");
        } finally {
            pooled.cleanup();
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testReservedConnectionIsntGivenToAnotherThread(Datasource datasource)
    throws Exception {
        var single = new Datasource(datasource.getDriver(), datasource.getUrl(), datasource.getUser(), datasource.getPassword(), 1);
        var manager = new DbQueryManager(single);
        var other = new java.util.concurrent.atomic.AtomicReference<DbConnection>();
        var thread = new Thread(() -> other.set(manager.getConnection()));
        thread.setDaemon(true);
        try {
            var reserved = manager.reserveConnection(new DbConnectionUser<DbConnection, Object>() {
                public DbConnection useConnection(DbConnection connection) {
                    thread.start();
                    var deadline = System.currentTimeMillis() + 5000;
                    while (!isWaiting(thread) && System.currentTimeMillis() < deadline) {
                        Thread.onSpinWait();
                    }
                    assertNull(other.get(), "another thread got the reserved connection");
                    return connection;
                }
            });
            thread.join(5000);
            assertSame(reserved, other.get());
        } finally {
            single.cleanup();
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testReservedConnectionOutlivesNestedTransaction(Datasource datasource) {
        var pooled = new Datasource(datasource.getDriver(), datasource.getUrl(), datasource.getUser(), datasource.getPassword(), 2);
        var manager = new DbQueryManager(pooled);
        try {
            manager.reserveConnection(new DbConnectionUser<>() {
                public Object useConnection(DbConnection connection) {
                    manager.inTransaction(() -> assertSame(connection, manager.getConnection()));
                    assertSame(connection, manager.getConnection());
                    return null;
                }
            });
        } finally {
            pooled.cleanup();
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testReservedConnectionWithoutPool(Datasource datasource) {
        var unpooled = new Datasource(datasource.getDriver(), datasource.getUrl(), datasource.getUser(), datasource.getPassword(), 0);
        var manager = new DbQueryManager(unpooled);
        manager.executeUpdate("CREATE TABLE tblreserve (id INTEGER)");
        try {
            int count = manager.reserveConnection(new DbConnectionUser<Integer, Object>() {
                public Integer useConnection(DbConnection connection) {
                    manager.executeUpdate("INSERT INTO tblreserve VALUES (1)");
                    assertSame(connection, manager.getConnection());
                    return manager.executeGetFirstInt(new Select(unpooled).from("tblreserve").field("count(*)"));
                }
            });
            assertEquals(1, count);
        } finally {
            manager.executeUpdate("DROP TABLE tblreserve");
            unpooled.cleanup();
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testIllegalExecuteQuerySql(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            manager.executeQuery(null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteQueryBuilderSuccess(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest")
                .column("column1", String.class, 50);
            manager.executeUpdate(create_query);

            var insert_query = new Insert(datasource);
            insert_query.into("tbltest")
                .field("column1", "sometext");
            assertEquals(1, manager.executeUpdate(insert_query));

            var select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("column1");
            try (var statement = manager.executeQuery(select_query)) {
                assertNotNull(statement);
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testExecuteQueryBuilderError(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest")
                .column("column1", String.class, 50);
            manager.executeUpdate(create_query);

            var insert_query = new Insert(datasource);
            insert_query.into("tbltest")
                .field("column1", "sometext");
            assertEquals(1, manager.executeUpdate(insert_query));

            var select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("column2");
            try {
                manager.executeQuery(select_query);
                fail();
            } catch (DatabaseException e) {
                assertTrue(true);
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testIllegalFetch(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            manager.fetch(null, (DbRowProcessor) null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testFetchSuccess(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest")
                .column("column1", String.class, 50);
            manager.executeUpdate(create_query);

            var insert_query = new Insert(datasource);
            insert_query.into("tbltest")
                .field("column1", "sometext");
            assertEquals(1, manager.executeUpdate(insert_query));

            var select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("column1");

            var processor = new DbRowProcessorSuccess();
            DbResultSet resultset;
            try (var statement = manager.executeQuery(select_query)) {
                resultset = statement.getResultSet();
                assertTrue(manager.fetch(resultset, processor));
                assertEquals(processor.getCounter(), 1);
                assertFalse(manager.fetch(resultset, processor));
                assertEquals(processor.getCounter(), 1);
            }

            try (var statement = manager.executeQuery(select_query)) {
                resultset = statement.getResultSet();
                assertTrue(manager.fetch(resultset));
                assertFalse(manager.fetch(resultset));
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testFetchError(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest")
                .column("column1", String.class, 50);
            manager.executeUpdate(create_query);

            var insert_query = new Insert(datasource);
            insert_query.into("tbltest")
                .field("column1", "sometext");
            assertEquals(1, manager.executeUpdate(insert_query));

            var select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("column1");

            try (var statement1 = manager.executeQuery(select_query)) {
                manager.fetch(statement1.getResultSet(), new DbRowProcessorError());
                fail();
            } catch (DatabaseException e) {
                assertTrue(true);
            }

            try (var statement1 = manager.executeQuery(select_query)) {
                manager.fetch(statement1.getResultSet(), resultSet -> resultSet.getString("inexistant_column"));
                fail();
            } catch (DatabaseException e) {
                assertTrue(true);
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testIllegalFetchAll(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            manager.fetchAll(null, (DbRowProcessor) null);
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(true);
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testFetchAllSuccess(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest")
                .column("column1", String.class, 50);
            manager.executeUpdate(create_query);

            var insert_query = new Insert(datasource);
            insert_query.into("tbltest")
                .field("column1", "sometext");
            assertEquals(1, manager.executeUpdate(insert_query));

            insert_query = new Insert(datasource);
            insert_query.into("tbltest")
                .field("column1", "sometext2");
            assertEquals(1, manager.executeUpdate(insert_query));

            insert_query = new Insert(datasource);
            insert_query.into("tbltest")
                .field("column1", "sometext2");
            assertEquals(1, manager.executeUpdate(insert_query));

            var select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("column1");

            var processor = new DbRowProcessorSuccess();
            try (var statement = manager.executeQuery(select_query)) {
                assertTrue(manager.fetchAll(statement.getResultSet(), processor));
            }
            assertEquals(processor.getCounter(), 2);
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testFetchAllError(Datasource datasource) {
        var manager = new DbQueryManager(datasource);
        try {
            var create_query = new CreateTable(datasource);
            create_query.table("tbltest")
                .column("column1", String.class, 50);
            manager.executeUpdate(create_query);

            var insert_query = new Insert(datasource);
            insert_query.into("tbltest")
                .field("column1", "sometext");
            assertEquals(1, manager.executeUpdate(insert_query));

            insert_query = new Insert(datasource);
            insert_query.into("tbltest")
                .field("column1", "sometext2");
            assertEquals(1, manager.executeUpdate(insert_query));

            insert_query = new Insert(datasource);
            insert_query.into("tbltest")
                .field("column1", "sometext2");
            assertEquals(1, manager.executeUpdate(insert_query));

            var select_query = new Select(datasource);
            select_query.from("tbltest")
                .field("column1");

            try {
                try (var statement = manager.executeQuery(select_query)) {
                    manager.fetchAll(statement.getResultSet(), resultSet -> resultSet.getString("inexistant_column"));
                }
                fail();
            } catch (DatabaseException e) {
                assertTrue(true);
            }

            try {
                try (var statement = manager.executeQuery(select_query)) {
                    manager.fetchAll(statement.getResultSet(), new DbRowProcessorError());
                }
                fail();
            } catch (DatabaseException e) {
                assertTrue(true);
            }
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testClone(Datasource datasource) {
        var manager = new DbQueryManager(datasource);

        var create_query = new CreateTable(datasource);
        create_query.table("tbltest").column("column1", String.class, 50);
        manager.executeUpdate(create_query);

        var manager2 = (DbQueryManager) manager.clone();
        try (DbPreparedStatement statement = manager2.getConnection().getPreparedStatement(new Insert(datasource).into("tbltest").fieldParameter("column1"))) {
            assertNotNull(statement);
        } catch (DatabaseException e) {
            fail(ExceptionUtils.getExceptionStackTrace(e));
        } finally {
            tearDown(datasource);
        }
    }

    static class DbRowProcessorSuccess extends DbRowProcessor {
        private int mCounter = 0;

        public DbRowProcessorSuccess() {
        }

        public boolean processRow(ResultSet resultSet)
        throws SQLException {
            if (2 == mCounter) {
                return false;
            }

            mCounter++;
            return true;
        }

        public int getCounter() {
            return mCounter;
        }
    }

    static class DbRowProcessorError extends DbRowProcessor {
        public DbRowProcessorError() {
        }

        public boolean processRow(ResultSet resultSet)
        throws SQLException {
            resultSet.getString("inexistant_column");
            return false;
        }
    }

    @Test
    void testAConnectionThatTheDriverClosedAfterAnErrorIsReplaced()
    throws Exception {
        assertAConnectionClosedByTheDriverIsReplaced("closedupdate", rife.database.exceptions.ExecutionErrorException.class, (manager, table) ->
            manager.executeUpdate("UPDATE " + table + " SET v = 2 WHERE id = 1"));
    }

    // the scheduler's thread polls this way, and Derby waits for the lock
    // of a row while the results are read
    @Test
    void testAConnectionThatTheDriverClosedWhileRowsWereFetchedIsReplaced()
    throws Exception {
        assertAConnectionClosedByTheDriverIsReplaced("closedfetchall", rife.database.exceptions.RowProcessorErrorException.class, (manager, table) ->
            manager.executeFetchAll(new Select(manager.getDatasource()).from(table).where("id", "=", 1), resultSet -> {
            }));
        assertAConnectionClosedByTheDriverIsReplaced("closedfetchfirst", rife.database.exceptions.RowProcessorErrorException.class, (manager, table) ->
            manager.executeFetchFirst(new Select(manager.getDatasource()).from(table).where("id", "=", 1), resultSet -> {
            }));
    }

    // the type of the failure shows where Derby waited, while executing or while reading rows
    private static void assertAConnectionClosedByTheDriverIsReplaced(String table, Class<? extends DatabaseException> failure, java.util.function.BiConsumer<DbQueryManager, String> waiting)
    throws Exception {
        var url = "jdbc:derby:memory:" + table + ";create=true";
        var datasource = new Datasource("org.apache.derby.jdbc.EmbeddedDriver", url, "", "", 1);
        try {
            var manager = new DbQueryManager(datasource);
            manager.executeUpdate("CREATE TABLE " + table + " (id INT PRIMARY KEY, v INT)");
            manager.executeUpdate("INSERT INTO " + table + " VALUES (1, 0)");
            // the lock is held outside the pool, so its only connection is the one that waits
            try (var holder = java.sql.DriverManager.getConnection(url)) {
                holder.setAutoCommit(false);
                try (var statement = holder.createStatement()) {
                    statement.executeUpdate("UPDATE " + table + " SET v = 1 WHERE id = 1");
                }
                var error = new Throwable[1];
                var waiter = new Thread(() -> {
                    try {
                        waiting.accept(manager, table);
                    } catch (Throwable e) {
                        error[0] = e;
                    }
                });
                waiter.start();
                for (var i = 0; i < 500 && waiter.getState() != Thread.State.TIMED_WAITING && waiter.getState() != Thread.State.WAITING; i++) {
                    Thread.sleep(10);
                }
                // Derby closes the connection of a thread that's interrupted while it waits for a lock
                waiter.interrupt();
                waiter.join(10_000);
                assertInstanceOf(failure, error[0]);
                holder.rollback();
            }
            assertEquals(0, manager.executeGetFirstInt(new Select(datasource).from(table).field("v").where("id", "=", 1)));
        } finally {
            datasource.cleanup();
            try {
                java.sql.DriverManager.getConnection("jdbc:derby:memory:" + table + ";drop=true");
            } catch (java.sql.SQLException ignored) {
                // Derby reports a dropped database with an exception
            }
        }
    }
}
