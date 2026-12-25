/*
 * Copyright 2026 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.database;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ArgumentsSource;
import rife.database.exceptions.DatabaseException;
import rife.database.exceptions.RollbackException;
import rife.database.queries.*;
import rife.tools.BeanUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

public class TestDbRecords {
    private record City(int id, String name, Double height, LocalDate founded, Optional<String> motto) {
        // a getter that isn't a component has no column
        public String getLabel() {
            return id + " " + name;
        }
    }

    private record Counted(int id, int visitors, boolean open, BigDecimal price, String unknown) {
    }

    private static final City GHENT = new City(1, "Ghent", 8.5, LocalDate.of(1100, 5, 1).plusYears(800), Optional.of("Always faithful"));
    private static final City BRUGES = new City(2, "Bruges", null, null, Optional.empty());

    private static void withCities(Datasource datasource, java.util.function.Consumer<DbQueryManager> user) {
        var manager = new DbQueryManager(datasource);
        manager.executeUpdate(new CreateTable(datasource).table("record_city")
            .column("id", int.class, CreateTable.NOTNULL).column("name", String.class, 50).column("height", Double.class)
            .column("founded", LocalDate.class).column("motto", String.class, 50).primaryKey("id"));
        try {
            user.accept(manager);
        } finally {
            manager.executeUpdate(new DropTable(datasource).table("record_city"));
        }
    }

    private static List<City> cities(DbQueryManager manager, Datasource datasource) {
        return manager.executeFetchAllBeans(new Select(datasource).from("record_city").orderBy("id"), City.class);
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testStoreAndFetch(Datasource datasource) {
        withCities(datasource, manager -> {
            manager.executeUpdate(new Insert(datasource).into("record_city").fields(GHENT));
            manager.executeUpdate(new Insert(datasource).into("record_city").fieldsParameters(City.class), new PreparedStatementHandler() {
                public void setParameters(DbPreparedStatement statement) {
                    statement.setBean(BRUGES);
                }
            });
            assertEquals(List.of(GHENT, BRUGES), cities(manager, datasource));
            assertEquals(BRUGES, manager.executeFetchFirstBean(new Select(datasource).from("record_city").where("id", "=", 2), City.class));

            manager.executeUpdate(new Update(datasource).table("record_city").fieldsExcluded(new City(2, "Brugge", 3.0, null, Optional.of("x")), new String[]{"id"}).where("id", "=", 2));
            assertEquals(new City(2, "Brugge", 3.0, null, Optional.of("x")), cities(manager, datasource).get(1));
        });
    }

    @Test
    void testColumnsThatDontMatch() {
        var datasource = TestDatasources.H2;
        withCities(datasource, manager -> {
            manager.executeUpdate(new Insert(datasource).into("record_city").fields(BRUGES));
            var fetched = manager.executeFetchFirstBean(new Select(datasource).from("record_city").field("ID").field("name").field("height AS visitors"), Counted.class);
            assertEquals(new Counted(2, 0, false, null, null), fetched);
        });
    }

    @Test
    void testFieldsOfRecord() {
        var datasource = TestDatasources.H2;
        assertEquals("INSERT INTO c (id, name) VALUES (2, 'Bruges')", new Insert(datasource).into("c").fields(BRUGES).getSql());
        assertEquals("INSERT INTO c (name) VALUES ('Bruges')", new Insert(datasource).into("c").fieldsIncluded(BRUGES, new String[]{"name"}).getSql());
        assertEquals("SELECT id, name, height, founded, motto FROM c", new Select(datasource).from("c").fields(City.class).getSql());
    }

    private record Price(int id, String name) {
        public String getName() {
            return "the " + name;
        }

        private Price {
            if (name != null && name.isEmpty()) throw new IllegalArgumentException("nameless");
        }
    }

    @Test
    void testGetterBesideComponent()
    throws Exception {
        var datasource = TestDatasources.H2;
        withCities(datasource, manager -> {
            assertEquals("INSERT INTO record_city (id, name) VALUES (1, 'x')", new Insert(datasource).into("record_city").fields(new Price(1, "x")).getSql());
            manager.executeBatch(new Insert(datasource).into("record_city").fieldsParameters(Price.class), List.of(new Price(1, "x")));
            var select = new Select(datasource).from("record_city");
            assertEquals(new Price(1, "x"), manager.executeFetchFirstBean(select, Price.class));

            manager.executeUpdate(new Update(datasource).table("record_city").field("name", ""));
            var refused = assertThrows(DatabaseException.class, () -> manager.executeFetchFirstBean(select, Price.class));
            assertTrue(refused.getCause().getMessage().contains("nameless"), refused.getCause().getMessage());
        });
        // what templates and others read of a record is what its getters say
        assertEquals("the x", BeanUtils.getPropertyValue(new Getters("x"), "name"));
    }

    public record Getters(String name) {
        public String getName() {
            return "the " + name;
        }
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testBatch(Datasource datasource) {
        withCities(datasource, manager -> {
            var insert = new Insert(datasource).into("record_city").fieldsParameters(City.class);
            assertEquals(0, manager.executeBatch(insert, List.of()).length);
            assertEquals(2, manager.executeBatch(insert, List.of(GHENT, BRUGES)).length);
            assertEquals(List.of(GHENT, BRUGES), cities(manager, datasource));

            var names = new Insert(datasource).into("record_city").fieldParameter("id").fieldParameter("name");
            var number = new int[]{2};
            manager.executeBatch(names, List.of("Leuven", "Aalst"), (statement, name) -> statement.setInt("id", ++number[0]).setString("name", name));
            assertEquals(List.of("Ghent", "Bruges", "Leuven", "Aalst"), cities(manager, datasource).stream().map(City::name).toList());
        });
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testLargeBatch(Datasource datasource) {
        withCities(datasource, manager -> {
            var insert = new Insert(datasource).into("record_city").fieldParameter("id").fieldParameter("name");
            BiConsumer<DbPreparedStatement, Integer> parameters = (statement, id) -> statement.setInt("id", id).setString("name", "city");
            var count = new Select(datasource).from("record_city").field("count(*)");

            for (var size : List.of(1000, 1001)) {
                assertEquals(size, manager.executeBatch(insert, IntStream.range(0, size).boxed().toList(), parameters).length);
                assertEquals(size, manager.executeGetFirstInt(count));
                manager.executeUpdate(new Delete(datasource).from("record_city"));
            }

            // the last one fails after the others were sent
            var twice = IntStream.rangeClosed(0, 1000).map(id -> id % 1000).boxed().toList();
            assertThrows(DatabaseException.class, () -> manager.executeBatch(insert, twice, parameters));
            assertEquals(0, manager.executeGetFirstInt(count));

            // the code around it can catch an error that isn't from the
            // database
            manager.inTransaction(() -> {
                assertThrows(IllegalStateException.class, () -> manager.executeBatch(insert, IntStream.rangeClosed(0, 1000).boxed().toList(), (statement, id) -> {
                    if (id == 1000) throw new IllegalStateException();
                    parameters.accept(statement, id);
                }));
            });
            assertEquals(0, manager.executeGetFirstInt(count));
        });
    }

    @Test
    void testLargeBatchIsSentInParts() {
        var datasource = TestDatasources.H2;
        withCities(datasource, manager -> {
            var insert = new Insert(datasource).into("record_city").fieldParameter("id").fieldParameter("name");
            var count = new Select(datasource).from("record_city").field("count(*)");
            var stored = new TreeSet<Integer>();
            manager.executeBatch(insert, IntStream.range(0, 2001).boxed().toList(), (statement, id) -> {
                if (id % 1000 == 999 || id % 1000 == 0) {
                    stored.add(manager.executeGetFirstInt(count));
                }
                statement.setInt("id", id).setString("name", "city");
            });
            assertEquals(Set.of(0, 1000, 2000), stored);
        });
    }

    @Test
    void testFailedBatchWithoutPool() {
        var pooled = TestDatasources.H2;
        var datasource = new Datasource(pooled.getDriver(), pooled.getUrl(), pooled.getUser(), pooled.getPassword(), 0);
        withCities(datasource, manager -> {
            var insert = new Insert(datasource).into("record_city").fieldParameter("id").fieldParameter("name");
            var ids = IntStream.rangeClosed(0, 1000).boxed().toList();
            for (var error : List.of(new IllegalStateException(), new RollbackException())) {
                BiConsumer<DbPreparedStatement, Integer> failing = (statement, id) -> {
                    if (id == 1000) throw error;
                    statement.setInt("id", id).setString("name", "city");
                };
                manager.inTransaction(() -> {
                    assertSame(error, assertThrows(RuntimeException.class, () -> manager.executeBatch(insert, ids, failing)));
                });
                assertEquals(0, error.getSuppressed().length);
                assertEquals(0, manager.executeGetFirstInt(new Select(datasource).from("record_city").field("count(*)")));
            }
        });
    }

    @ParameterizedTest
    @ArgumentsSource(TestDatasources.class)
    void testFailedBatchStoresNothing(Datasource datasource) {
        withCities(datasource, manager -> {
            var insert = new Insert(datasource).into("record_city").fieldsParameters(City.class);
            assertThrows(DatabaseException.class, () -> manager.executeBatch(insert, List.of(GHENT, BRUGES, GHENT)));
            assertEquals(List.of(), cities(manager, datasource));

            assertThrows(DatabaseException.class, () -> manager.inTransaction(() -> {
                manager.executeBatch(insert, List.of(GHENT));
                manager.executeBatch(insert, List.of(BRUGES, GHENT));
            }));
            assertEquals(List.of(), cities(manager, datasource));
        });
    }
}
