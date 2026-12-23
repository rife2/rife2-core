/*
 * Copyright 2001-2026 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.json;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.Period;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

public class TestJson {
    @Test
    void testFluentConstruction() {
        var json = new JsonObject()
            .set("name", "my-app")
            .set("port", 8080)
            .set("active", true)
            .set("extra", null)
            .object("server", s -> s
                .set("host", "localhost")
                .array("protocols", p -> p
                    .append("http")
                    .append("https")))
            .array("tags", t -> t
                .append("java")
                .object(o -> o.set("nested", 1)));

        assertEquals("""
            {"name":"my-app","port":8080,"active":true,"extra":null,"server":{"host":"localhost","protocols":["http","https"]},"tags":["java",{"nested":1}]}""",
            json.toString());
    }

    @Test
    void testPrettyPrinting() {
        var json = new JsonObject()
            .set("name", "my-app")
            .object("server", s -> s.set("host", "localhost"))
            .array("tags", t -> t.append("java"))
            .object("empty", o -> {})
            .array("none", a -> {});

        assertEquals("""
            {
                "name": "my-app",
                "server": {
                    "host": "localhost"
                },
                "tags": [
                    "java"
                ],
                "empty": {},
                "none": []
            }""",
            json.toPrettyString());
    }

    @Test
    void testPrintToWriter()
    throws Exception {
        var json = new JsonObject()
            .set("name", "my-app")
            .array("tags", t -> t.append("java"));

        var compact = new java.io.StringWriter();
        json.print(compact);
        assertEquals(json.toString(), compact.toString());

        var pretty = new java.io.StringWriter();
        json.prettyPrint(pretty);
        assertEquals(json.toPrettyString(), pretty.toString());

        var array = new java.io.StringWriter();
        json.getArray("tags").print(array);
        assertEquals("[\"java\"]", array.toString());

        // an unbuffered writer goes through the streaming buffered path
        var streamed = new java.io.CharArrayWriter();
        json.print(streamed);
        assertEquals(json.toString(), streamed.toString());
    }

    @Test
    void testArrayTypedRetrieval() {
        var array = Json.parseArray("""
            [42, 9999999999, 0.5, true, "8080", null]""");
        assertEquals(42, array.getInt(0));
        assertEquals(42L, array.getLong(0));
        assertEquals(9999999999L, array.getLong(1));
        assertEquals(0.5, array.getDouble(2));
        assertTrue(array.getBoolean(3));
        assertEquals(8080, array.getInt(4));
        assertEquals(0, array.getInt(5));
        assertFalse(array.getBoolean(5));
    }

    @Test
    void testTypedRetrieval() {
        var json = Json.parseObject("""
            {"name": "my-app", "port": 8080, "ratio": 0.5, "active": true, "id": 9999999999}""");

        assertEquals("my-app", json.getString("name"));
        assertEquals("fallback", json.getString("missing", "fallback"));
        assertNull(json.getString("missing"));

        assertEquals(8080, json.getInt("port"));
        assertEquals(80, json.getInt("missing", 80));
        assertEquals(9999999999L, json.getLong("id"));
        assertEquals(0.5, json.getDouble("ratio"));
        assertEquals(8080.0, json.getDouble("port"));
        assertTrue(json.getBoolean("active"));
        assertFalse(json.getBoolean("missing"));
        assertTrue(json.getBoolean("missing", true));

        // string values coerce to numbers and booleans
        var strings = Json.parseObject("""
            {"port": "8080", "active": "true"}""");
        assertEquals(8080, strings.getInt("port"));
        assertTrue(strings.getBoolean("active"));
    }

    @Test
    void testSerializationEscaping() {
        var json = new JsonObject()
            .set("text", "line1\nline2\t\"quoted\" \\ €é");

        assertEquals("""
            {"text":"line1\\nline2\\t\\"quoted\\" \\\\ \\u20acé"}""", json.toString());

        // roundtrip preserves the original value
        assertEquals("line1\nline2\t\"quoted\" \\ €é",
            Json.parseObject(json.toString()).getString("text"));
    }

    @Test
    void testUnicodeRoundtrip() {
        // characters from various planes and scripts survive
        // serialization and parsing in both member names and values
        var text = "διακριτικός 中文 العربية 🚀🌍 𝔘𝔫𝔦𝔠𝔬𝔡𝔢 é";
        var json = new JsonObject().set("🔑 name", text);
        var roundtrip = Json.parseObject(json.toString());
        assertEquals(text, roundtrip.getString("🔑 name"));

        // supplementary characters serialize as literal surrogate pairs
        assertTrue(json.toString().contains("🚀"));
    }

    @Test
    void testUnpairedSurrogatesAreEscapedInOutput() {
        var json = new JsonObject()
            .set("lone-high", "a\uD800b")
            .set("lone-low", "a\uDC00b")
            .set("paired", "a😀b");

        var output = json.toString();
        assertTrue(output.contains("a\\ud800b"));
        assertTrue(output.contains("a\\udc00b"));
        assertTrue(output.contains("a😀b"));

        // the output is well-formed and preserves the original values
        var roundtrip = Json.parseObject(output);
        assertEquals("a\uD800b", roundtrip.getString("lone-high"));
        assertEquals("a\uDC00b", roundtrip.getString("lone-low"));
        assertEquals("a😀b", roundtrip.getString("paired"));
    }

    @Test
    void testSerializationRoundtrip() {
        var original = """
            {"name":"my-app","values":[1,-2.5,true,null,"text"],"nested":{"deep":[[1],[2]]}}""";
        assertEquals(original, Json.parseObject(original).toString());
    }

    @Test
    void testSerializationOfCommonTypes() {
        var json = new JsonObject()
            .set("integer", 42)
            .set("floats", 1.5f)
            .set("character", 'c')
            .set("map", new LinkedHashMap<>(java.util.Map.of("key", "value")))
            .set("list", List.of(1, 2));

        var parsed = Json.parseObject(json.toString());
        assertEquals(42, parsed.getInt("integer"));
        assertEquals(1.5, parsed.getDouble("floats"));
        assertEquals("c", parsed.getString("character"));
        assertEquals("value", parsed.getObject("map").getString("key"));
        assertEquals(2, parsed.getArray("list").size());
    }

    @Test
    void testSerializationOfArrays() {
        var json = new JsonObject()
            .set("strings", new String[]{"a", "b"})
            .set("ints", new int[]{1, 2, 3})
            .set("nested", new Object[]{new int[]{4}, List.of(5)});

        assertEquals("""
            {"strings":["a","b"],"ints":[1,2,3],"nested":[[4],[5]]}""", json.toString());
    }

    @Test
    void testFluentValuesAreNormalized() {
        var json = new JsonObject()
            .set("map", java.util.Map.of("a", 1))
            .set("list", List.of(java.util.Map.of("b", 2)))
            .set("array", new String[]{"c"});

        assertEquals(1, json.getObject("map").getInt("a"));
        assertEquals(2, json.getArray("list").getObject(0).getInt("b"));
        assertEquals("c", json.getArray("array").getString(0));

        var array = new JsonArray(List.of(java.util.Map.of("d", 3)))
            .append(java.util.Map.of("e", 4));
        assertEquals(3, array.getObject(0).getInt("d"));
        assertEquals(4, array.getObject(1).getInt("e"));

        var object = new JsonObject(java.util.Map.of("f", List.of(5)));
        assertEquals(5, object.getArray("f").getInt(0));
    }

    @Test
    void testRawMutatorsNormalize() {
        var json = new JsonObject();
        json.put("put", java.util.Map.of("a", 1));
        json.putAll(java.util.Map.of("putAll", List.of(2)));
        json.putIfAbsent("putIfAbsent", java.util.Map.of("b", 3));
        json.merge("merge", java.util.Map.of("c", 4), (existing, provided) -> provided);
        json.computeIfAbsent("compute", key -> List.of(5));
        json.replace("put", java.util.Map.of("a", 6));

        assertEquals(6, json.getObject("put").getInt("a"));
        assertEquals(2, json.getArray("putAll").getInt(0));
        assertEquals(3, json.getObject("putIfAbsent").getInt("b"));
        assertEquals(4, json.getObject("merge").getInt("c"));
        assertEquals(5, json.getArray("compute").getInt(0));

        var array = new JsonArray();
        array.add(java.util.Map.of("d", 7));
        array.add(0, List.of(8));
        array.addAll(List.of(java.util.Map.of("e", 9)));
        array.set(0, new int[]{10});

        assertEquals(10, array.getArray(0).getInt(0));
        assertEquals(7, array.getObject(1).getInt("d"));
        assertEquals(9, array.getObject(2).getInt("e"));
    }

    @Test
    void testConversionBridge()
    throws Exception {
        assertEquals(1, JsonObject.parse("{\"a\":1}").getInt("a"));
        assertEquals(2, JsonArray.parse("[2]").getInt(0));
        assertThrows(JsonParseException.class, () -> JsonObject.parse("[1]"));
        assertThrows(JsonParseException.class, () -> JsonArray.parse("{}"));

        // RIFE2's standard conversions pick up the static parse methods
        var object = (JsonObject) rife.tools.Convert.toType("{\"a\":1}", JsonObject.class);
        assertEquals(1, object.getInt("a"));
        var array = (JsonArray) rife.tools.Convert.toType("[1,2]", JsonArray.class);
        assertEquals(2, array.size());
    }

    @Test
    void testTemporalGetters() {
        var json = Json.parseObject("""
            {
                "created": "2026-07-15T10:15:30Z",
                "day": "2026-07-15",
                "timestamp": "2026-07-15T10:15:30",
                "time": "10:15:30",
                "epoch": 0,
                "invalid": "not a moment"
            }""");

        assertEquals(Instant.parse("2026-07-15T10:15:30Z"), json.getInstant("created"));
        assertEquals(Date.from(Instant.parse("2026-07-15T10:15:30Z")), json.getDate("created"));
        assertEquals(LocalDate.of(2026, 7, 15), json.getLocalDate("day"));
        assertEquals(LocalDateTime.of(2026, 7, 15, 10, 15, 30), json.getLocalDateTime("timestamp"));
        assertEquals(java.time.LocalTime.of(10, 15, 30), json.getLocalTime("time"));
        // epoch millisecond numbers convert too
        assertEquals(new Date(0), json.getDate("epoch"));
        // absent members are null
        assertNull(json.getInstant("missing"));
        // failed conversions point at the member
        var failure = assertThrows(IllegalArgumentException.class, () -> json.getInstant("invalid"));
        assertTrue(failure.getMessage().contains("'invalid'"));

        var array = Json.parseArray("[\"2026-07-15T10:15:30Z\", null]");
        assertEquals(Instant.parse("2026-07-15T10:15:30Z"), array.getInstant(0));
        assertNull(array.getInstant(1));
    }

    @Test
    void testCollectionConversion() {
        var address1 = new Address();
        address1.setStreet("Main 1");
        address1.setCity("Ghent");
        var address2 = new Address();
        address2.setStreet("Side 2");
        address2.setCity("Bruges");

        // a collection of beans converts to a JSON array
        var json = Json.from(List.of(address1, address2));
        assertEquals("""
            [{"city":"Ghent","street":"Main 1"},{"city":"Bruges","street":"Side 2"}]""", json.toString());

        // and converts back to a list of beans
        var restored = Json.parseArray(json.toString()).toBeanList(Address.class);
        assertEquals(2, restored.size());
        assertEquals("Main 1", restored.get(0).getStreet());
        assertEquals("Bruges", restored.get(1).getCity());

        // null elements stay null, non-objects fail with a clear message
        var with_null = new JsonArray().append(null);
        assertNull(with_null.toBeanList(Address.class).get(0));
        var not_object = new JsonArray().append("text");
        var failure = assertThrows(IllegalArgumentException.class, () -> not_object.toBeanList(Address.class));
        assertTrue(failure.getMessage().contains("element 0"));

        // records work through the same path
        var ranges = Json.from(List.of(new Range(1.0, 2.0), new Range(3.0, 4.0)));
        assertEquals(List.of(new Range(1.0, 2.0), new Range(3.0, 4.0)),
            Json.toBeanList(ranges, Range.class));
    }

    @Test
    void testRecordRoundtrip() {
        var report = new Report("uptime", 99, List.of("daily", "weekly"),
            new Range(new java.math.BigDecimal("1.5").doubleValue(), 10.0));

        var json = Json.from(report);
        assertEquals("""
            {"name":"uptime","score":99,"tags":["daily","weekly"],"range":{"min":1.5,"max":10.0}}""", json.toString());

        assertEquals(report, Json.toBean(Json.parseObject(json.toString()), Report.class));
    }

    @Test
    void testRecordExclusionsAndDefaults() {
        var report = new Report("uptime", 99, List.of("daily"), new Range(1.0, 2.0));
        var json = Json.fromExcluded(report, "tags", "range");
        assertEquals("""
            {"name":"uptime","score":99}""", json.toString());

        // absent members become null or primitive defaults
        var bean = Json.toBean(Json.parseObject("{\"name\":\"partial\"}"), Report.class);
        assertEquals("partial", bean.name());
        assertEquals(0, bean.score());
        assertNull(bean.tags());
        assertNull(bean.range());
    }

    public record Range(double min, double max) {}

    public record Report(String name, int score, List<String> tags, Range range) {}

    @Test
    void testTemporalBeanRoundtrip() {
        var event = new Event();
        event.setCreation(new Date(0));
        event.setInstant(Instant.parse("2026-07-15T10:15:30Z"));
        event.setDay(LocalDate.of(2026, 7, 15));
        event.setTimestamp(LocalDateTime.of(2026, 7, 15, 10, 15, 30));
        event.setMoment(OffsetDateTime.of(2026, 7, 15, 10, 15, 30, 0, ZoneOffset.ofHours(2)));
        event.setStatus(Event.Status.ACTIVE);

        var bean = Json.toBean(Json.parseObject(Json.from(event).toString()), Event.class);
        assertEquals(event.getCreation(), bean.getCreation());
        assertEquals(event.getInstant(), bean.getInstant());
        assertEquals(event.getDay(), bean.getDay());
        assertEquals(event.getTimestamp(), bean.getTimestamp());
        assertEquals(event.getMoment(), bean.getMoment());
        assertEquals(Event.Status.ACTIVE, bean.getStatus());
    }

    @Test
    void testConversionConstructors() {
        var object = new JsonObject(new LinkedHashMap<>(java.util.Map.of("key", "value")))
            .set("added", 1);
        assertEquals("value", object.getString("key"));
        assertEquals(1, object.getInt("added"));

        var array = new JsonArray(List.of(1, 2))
            .append(3);
        assertEquals("[1,2,3]", array.toString());
    }

    @Test
    void testFacadeSerialization() {
        assertEquals("\"line1\\nline2\"", Json.toString("line1\nline2"));
        assertEquals("42", Json.toString(42));
        assertEquals("true", Json.toString(true));
        assertEquals("null", Json.toString(null));
        assertEquals("[1,2,3]", Json.toString(new int[]{1, 2, 3}));
        assertEquals("""
            {"key":[1,2]}""", Json.toString(java.util.Map.of("key", List.of(1, 2))));
        assertEquals("""
            {
                "key": "value"
            }""", Json.toPrettyString(java.util.Map.of("key", "value")));
    }

    @Test
    void testBeanSerialization() {
        record Note(String level, String message) {}
        // a bean or record serializes directly
        assertEquals("{\"level\":\"info\",\"message\":\"hi\"}", Json.toString(new Note("info", "hi")));
        // and so do beans nested inside a collection, a map and an array
        assertEquals("[{\"level\":\"info\",\"message\":\"a\"}]",
            Json.toString(List.of(new Note("info", "a"))));
        assertEquals("{\"n\":{\"level\":\"info\",\"message\":\"a\"}}",
            Json.toString(java.util.Map.of("n", new Note("info", "a"))));
        assertEquals("[{\"level\":\"info\",\"message\":\"a\"}]",
            Json.toString(new Note[]{new Note("info", "a")}));
        // an object with no serializable properties yields an empty object,
        // the same as an empty record would
        assertEquals("{}", Json.toString(new Object()));
    }

    @Test
    void testNativeArraySerialization() {
        assertEquals("[1,2,3]", Json.toString(new int[]{1, 2, 3}));
        assertEquals("[9223372036854775807]", Json.toString(new long[]{Long.MAX_VALUE}));
        assertEquals("[1.5,-0.25]", Json.toString(new double[]{1.5, -0.25}));
        assertEquals("[\"a\",\"b\"]", Json.toString(new String[]{"a", "b"}));
        assertEquals("[]", Json.toString(new int[0]));
        assertEquals("""
            [
                1,
                2
            ]""", Json.toPrettyString(new int[]{1, 2}));
    }

    @Test
    void testSerializationRejectsInvalidValues() {
        assertThrows(IllegalArgumentException.class,
            () -> new JsonObject().set("bad", Double.NaN).toString());
        assertThrows(IllegalArgumentException.class,
            () -> Json.toString(new double[]{Double.NaN}));
        assertThrows(IllegalArgumentException.class,
            () -> Json.toString(new double[]{Double.NEGATIVE_INFINITY}));
        assertThrows(IllegalArgumentException.class,
            () -> new JsonObject().set("bad", Double.POSITIVE_INFINITY).toString());
    }

    @Test
    void testBeanToJson() {
        var customer = new Customer();
        customer.setName("John");
        customer.setCount(3);
        customer.setActive(true);
        customer.setTags(List.of("new", "verified"));
        var address = new Address();
        address.setStreet("Main Street 1");
        address.setCity("Springfield");
        customer.setAddress(address);

        var json = Json.from(customer);
        assertEquals("John", json.getString("name"));
        assertEquals(3, json.getInt("count"));
        assertTrue(json.getBoolean("active"));
        assertEquals(List.of("new", "verified"), json.getArray("tags"));
        assertEquals("Springfield", json.getObject("address").getString("city"));

        var excluded = Json.fromExcluded(customer, "tags", "address");
        assertEquals("John", excluded.getString("name"));
        assertFalse(excluded.containsKey("tags"));
        assertFalse(excluded.containsKey("address"));
    }

    @Test
    void testBeanDatesSerializeAsIso8601() {
        var customer = new Customer();
        customer.setCreation(new Date(0));

        var json = Json.from(customer);
        assertEquals("1970-01-01T00:00:00Z", json.getString("creation"));
    }

    @Test
    void testJsonToBean() {
        var customer = Json.parseObject("""
            {
                "name": "John",
                "count": 3,
                "active": true,
                "tags": ["new", "verified"],
                "address": {"street": "Main Street 1", "city": "Springfield"},
                "unknown": "is ignored"
            }""").toBean(Customer.class);

        assertEquals("John", customer.getName());
        assertEquals(3, customer.getCount());
        assertTrue(customer.isActive());
        assertEquals(List.of("new", "verified"), customer.getTags());
        assertEquals("Main Street 1", customer.getAddress().getStreet());
        assertEquals("Springfield", customer.getAddress().getCity());
    }

    @Test
    void testBeanRoundtrip() {
        var customer = new Customer();
        customer.setName("Jane");
        customer.setCount(7);
        var address = new Address();
        address.setCity("Shelbyville");
        customer.setAddress(address);

        var roundtrip = Json.from(customer).toBean(Customer.class);
        assertEquals("Jane", roundtrip.getName());
        assertEquals(7, roundtrip.getCount());
        assertEquals("Shelbyville", roundtrip.getAddress().getCity());
    }

    @Test
    void testSharedBeanReferencesAreAllowed() {
        var address = new Address();
        address.setCity("Springfield");
        var shipment = new Shipment();
        shipment.setOrigin(address);
        shipment.setDestination(address);

        var json = Json.from(shipment);
        assertEquals("Springfield", json.getObject("origin").getString("city"));
        assertEquals("Springfield", json.getObject("destination").getString("city"));
    }

    @Test
    void testCyclicalBeanReferencesAreDetected() {
        var node = new Node();
        node.setNext(node);

        var exception = assertThrows(IllegalArgumentException.class, () -> Json.from(node));
        assertTrue(exception.getMessage().contains("Cyclical"));
    }

    @Test
    void testTypedCollectionBinding() {
        var order = Json.parseObject("""
            {
                "addresses": [{"city": "Springfield"}, {"city": "Shelbyville"}],
                "byCity": {"home": {"city": "Springfield"}},
                "labels": ["a", "b", "a"],
                "quantities": [1, 2, 3],
                "history": [{"city": "Ogdenville"}],
                "counts": [4, 5]
            }""").toBean(Order.class);

        // list elements are converted to the generic element type
        assertEquals(2, order.getAddresses().size());
        assertEquals("Springfield", order.getAddresses().get(0).getCity());
        assertEquals("Shelbyville", order.getAddresses().get(1).getCity());
        // map values are converted to the generic value type
        assertEquals("Springfield", order.getByCity().get("home").getCity());
        // sets preserve iteration order and drop duplicates
        assertEquals(List.of("a", "b"), List.copyOf(order.getLabels()));
        // numeric elements are converted to the generic element type
        assertEquals(List.of(1, 2, 3), order.getQuantities());
        // arrays are converted to their component types
        assertEquals("Ogdenville", order.getHistory()[0].getCity());
        assertArrayEquals(new int[]{4, 5}, order.getCounts());
    }

    @Test
    void testTypedCollectionRoundtrip() {
        var address1 = new Address();
        address1.setCity("Springfield");
        var address2 = new Address();
        address2.setCity("Shelbyville");

        var order = new Order();
        order.setAddresses(List.of(address1, address2));
        order.setByCity(java.util.Map.of("home", address1));
        order.setLabels(new java.util.LinkedHashSet<>(List.of("a", "b")));
        order.setQuantities(List.of(1, 2));
        order.setHistory(new Address[]{address2});
        order.setCounts(new int[]{4, 5});

        var roundtrip = Json.from(order).toBean(Order.class);
        assertEquals("Springfield", roundtrip.getAddresses().get(0).getCity());
        assertEquals("Shelbyville", roundtrip.getAddresses().get(1).getCity());
        assertEquals("Springfield", roundtrip.getByCity().get("home").getCity());
        assertEquals(List.of("a", "b"), List.copyOf(roundtrip.getLabels()));
        assertEquals(List.of(1, 2), roundtrip.getQuantities());
        assertEquals("Shelbyville", roundtrip.getHistory()[0].getCity());
        assertArrayEquals(new int[]{4, 5}, roundtrip.getCounts());
    }

    @Test
    void testToBeanObjectForNonBeanProperty() {
        for (var property : List.of("addresses", "history", "counts", "labels")) {
            var json = new JsonObject().set(property, new JsonObject().set("city", "Springfield"));
            var failure = assertThrows(IllegalArgumentException.class, () -> Json.toBean(json, Order.class));
            assertEquals("Unable to set bean property '" + property + "' of " + Order.class.getName(), failure.getMessage());
        }

        var element = Json.parseObject("""
            {"quantities": [{"amount": 1}]}""");
        var failure = assertThrows(IllegalArgumentException.class, () -> Json.toBean(element, Order.class));
        assertEquals("Unable to set bean property 'quantities' of " + Order.class.getName(), failure.getMessage());

        var text = new JsonObject().set("name", new JsonObject().set("first", "Jane"));
        failure = assertThrows(IllegalArgumentException.class, () -> Json.toBean(text, Customer.class));
        assertEquals("Unable to set bean property 'name' of " + Customer.class.getName(), failure.getMessage());

        var concrete = new JsonObject().set("books", new JsonObject().set("title", "Dune"));
        failure = assertThrows(IllegalArgumentException.class, () -> Json.toBean(concrete, Shelf.class));
        assertEquals("Unable to set bean property 'books' of " + Shelf.class.getName(), failure.getMessage());
    }

    public static class Shelf {
        private java.util.ArrayList<String> books_;

        public java.util.ArrayList<String> getBooks() { return books_; }
        public void setBooks(java.util.ArrayList<String> books) { books_ = books; }
    }

    public static class Order {
        private List<Address> addresses_;
        private java.util.Map<String, Address> byCity_;
        private java.util.Set<String> labels_;
        private List<Integer> quantities_;
        private Address[] history_;
        private int[] counts_;

        public List<Address> getAddresses() { return addresses_; }
        public void setAddresses(List<Address> addresses) { addresses_ = addresses; }
        public java.util.Map<String, Address> getByCity() { return byCity_; }
        public void setByCity(java.util.Map<String, Address> byCity) { byCity_ = byCity; }
        public java.util.Set<String> getLabels() { return labels_; }
        public void setLabels(java.util.Set<String> labels) { labels_ = labels; }
        public List<Integer> getQuantities() { return quantities_; }
        public void setQuantities(List<Integer> quantities) { quantities_ = quantities; }
        public Address[] getHistory() { return history_; }
        public void setHistory(Address[] history) { history_ = history; }
        public int[] getCounts() { return counts_; }
        public void setCounts(int[] counts) { counts_ = counts; }
    }

    @Test
    void testSerializedConstraintExcludesInBothDirections() {
        var account = new Account();
        account.setUsername("john");
        account.setPasswordHash("hash-value");
        account.setId(7);

        // not serialized : excluded from generation,
        // not editable : still generated
        var json = Json.from(account);
        assertEquals("john", json.getString("username"));
        assertFalse(json.containsKey("passwordHash"));
        assertEquals(7, json.getInt("id"));
        // nothing else leaks into the JSON, metadata internals included
        assertEquals(2, json.size());

        // not serialized and not editable : both ignored when binding
        var bound = Json.parseObject("""
            {"username": "jane", "passwordHash": "injected", "id": 99}""").toBean(Account.class);
        assertEquals("jane", bound.getUsername());
        assertNull(bound.getPasswordHash());
        assertEquals(0, bound.getId());
    }

    public static class Account extends rife.validation.MetaData {
        private String username_;
        private String passwordHash_;
        private int id_;

        public void activateMetaData() {
            addConstraint(new rife.validation.ConstrainedProperty("passwordHash")
                .serialized(false));
            addConstraint(new rife.validation.ConstrainedProperty("id")
                .editable(false));
        }

        public String getUsername() { return username_; }
        public void setUsername(String username) { username_ = username; }
        public String getPasswordHash() { return passwordHash_; }
        public void setPasswordHash(String passwordHash) { passwordHash_ = passwordHash; }
        public int getId() { return id_; }
        public void setId(int id) { id_ = id; }
    }

    public static class Customer {
        private String name_;
        private int count_;
        private boolean active_;
        private List<String> tags_;
        private Address address_;
        private Date creation_;

        public String getName() { return name_; }
        public void setName(String name) { name_ = name; }
        public int getCount() { return count_; }
        public void setCount(int count) { count_ = count; }
        public boolean isActive() { return active_; }
        public void setActive(boolean active) { active_ = active; }
        public List<String> getTags() { return tags_; }
        public void setTags(List<String> tags) { tags_ = tags; }
        public Address getAddress() { return address_; }
        public void setAddress(Address address) { address_ = address; }
        public Date getCreation() { return creation_; }
        public void setCreation(Date creation) { creation_ = creation; }
    }

    public static class Event {
        public enum Status {ACTIVE, CLOSED}

        private Date creation_;
        private Instant instant_;
        private LocalDate day_;
        private LocalDateTime timestamp_;
        private OffsetDateTime moment_;
        private Status status_;

        public Date getCreation() { return creation_; }
        public void setCreation(Date creation) { creation_ = creation; }
        public Instant getInstant() { return instant_; }
        public void setInstant(Instant instant) { instant_ = instant; }
        public LocalDate getDay() { return day_; }
        public void setDay(LocalDate day) { day_ = day; }
        public LocalDateTime getTimestamp() { return timestamp_; }
        public void setTimestamp(LocalDateTime timestamp) { timestamp_ = timestamp; }
        public OffsetDateTime getMoment() { return moment_; }
        public void setMoment(OffsetDateTime moment) { moment_ = moment; }
        public Status getStatus() { return status_; }
        public void setStatus(Status status) { status_ = status; }
    }

    public static class Address {
        private String street_;
        private String city_;

        public String getStreet() { return street_; }
        public void setStreet(String street) { street_ = street; }
        public String getCity() { return city_; }
        public void setCity(String city) { city_ = city; }
    }

    public static class Shipment {
        private Address origin_;
        private Address destination_;

        public Address getOrigin() { return origin_; }
        public void setOrigin(Address origin) { origin_ = origin; }
        public Address getDestination() { return destination_; }
        public void setDestination(Address destination) { destination_ = destination; }
    }

    public static class Node {
        private Node next_;

        public Node getNext() { return next_; }
        public void setNext(Node next) { next_ = next; }
    }

    public static class OptionalBook {
        private String title_;
        private Integer year_;

        public Optional<String> getTitle() { return Optional.ofNullable(title_); }
        public void setTitle(String title) { title_ = title; }

        public Optional<Integer> getYear() { return Optional.ofNullable(year_); }
        public void setYear(Integer year) { year_ = year; }
    }

    public static class OptionalCatalog {
        private Optional<List<OptionalBook>> books_ = Optional.empty();

        public Optional<List<OptionalBook>> getBooks() { return books_; }
        public void setBooks(Optional<List<OptionalBook>> books) { books_ = books; }
    }

    public static class GenericCatalogBase<T> {
        private Optional<List<T>> items_ = Optional.empty();

        public Optional<List<T>> getItems() { return items_; }
        public void setItems(Optional<List<T>> items) { items_ = items; }
    }

    public static class BookCatalog extends GenericCatalogBase<OptionalBook> {}

    public static class PlainListBase<T> {
        private List<T> entries_;

        public List<T> getEntries() { return entries_; }
        public void setEntries(List<T> entries) { entries_ = entries; }
    }

    public static class BookList extends PlainListBase<OptionalBook> {}

    @Test
    void testInheritedNestedGenericsRoundTrip() {
        var book = new OptionalBook();
        book.setTitle("Refactoring");

        // the type variable of the inherited Optional<List<T>> resolves
        // against the concrete subclass, so elements convert to beans
        var catalog = new BookCatalog();
        catalog.setItems(Optional.of(List.of(book)));
        var restored_catalog = Json.toBean(Json.from(catalog), BookCatalog.class);
        var items = restored_catalog.getItems().orElseThrow();
        assertInstanceOf(OptionalBook.class, items.get(0));
        assertEquals(Optional.of("Refactoring"), items.get(0).getTitle());

        // the same resolution applies to plain inherited generics
        var book_list = new BookList();
        book_list.setEntries(List.of(book));
        var restored_list = Json.toBean(Json.from(book_list), BookList.class);
        assertInstanceOf(OptionalBook.class, restored_list.getEntries().get(0));
        assertEquals(Optional.of("Refactoring"), restored_list.getEntries().get(0).getTitle());
    }

    public static class IdiomaticCatalogBase<T> {
        private List<T> items_;

        public Optional<List<T>> getItems() { return Optional.ofNullable(items_); }
        public void setItems(List<T> items) { items_ = items; }
    }

    public static class IdiomaticBookCatalog extends IdiomaticCatalogBase<OptionalBook> {}

    public static class SetterOnlyTagsBase<T> {
        protected List<T> stored_;

        public void setTags(Optional<List<T>> tags) { stored_ = tags.orElse(null); }
        public List<T> tags() { return stored_; }
    }

    public static class BookTags extends SetterOnlyTagsBase<OptionalBook> {}

    public static class ContainerVariableBase<T> {
        private T value_;

        public Optional<T> getValue() { return Optional.ofNullable(value_); }
        public void setValue(T value) { value_ = value; }
    }

    public static class BookListCatalog extends ContainerVariableBase<List<OptionalBook>> {}

    public static class WildcardListBean {
        private List<? extends OptionalBook> books_;

        public List<? extends OptionalBook> getBooks() { return books_; }
        public void setBooks(List<? extends OptionalBook> books) { books_ = books; }
    }

    @Test
    void testWildcardElementTypeRoundTrip() {
        // a wildcard element type stands for its upper bound, so the
        // elements convert to beans instead of staying JSON objects
        var book = new OptionalBook();
        book.setTitle("Refactoring");
        var bean = new WildcardListBean();
        bean.setBooks(List.of(book));

        var restored = Json.toBean(Json.from(bean), WildcardListBean.class);
        assertInstanceOf(OptionalBook.class, restored.getBooks().get(0));
        assertEquals(Optional.of("Refactoring"), restored.getBooks().get(0).getTitle());
    }

    @Test
    void testTypeVariableResolvingToContainerRoundTrip() {
        // the type variable itself resolves to a parameterized container,
        // whose element type carries through to the restored beans
        var book = new OptionalBook();
        book.setTitle("Refactoring");
        var catalog = new BookListCatalog();
        catalog.setValue(List.of(book));

        var restored = Json.toBean(Json.from(catalog), BookListCatalog.class);
        var value = restored.getValue().orElseThrow();
        assertInstanceOf(OptionalBook.class, value.get(0));
        assertEquals(Optional.of("Refactoring"), value.get(0).getTitle());
    }

    @Test
    void testInheritedIdiomaticNestedGenericsRoundTrip() {
        // the recommended shape, an Optional getter with a plain setter, also
        // resolves inherited element types through the setter's generic
        var book = new OptionalBook();
        book.setTitle("Refactoring");
        var catalog = new IdiomaticBookCatalog();
        catalog.setItems(List.of(book));

        var restored = Json.toBean(Json.from(catalog), IdiomaticBookCatalog.class);
        var items = restored.getItems().orElseThrow();
        assertInstanceOf(OptionalBook.class, items.get(0));
        assertEquals(Optional.of("Refactoring"), items.get(0).getTitle());
    }

    @Test
    void testInheritedSetterOnlyNestedGenerics() {
        // without a getter to fall back to, the Optional-typed setter alone
        // carries the inherited element type
        var json = Json.parseObject("""
            {"tags":[{"title":"Refactoring","year":1999}]}""");
        var restored = Json.toBean(json, BookTags.class);
        assertInstanceOf(OptionalBook.class, restored.tags().get(0));
        assertEquals(Optional.of("Refactoring"), restored.tags().get(0).getTitle());
        assertEquals(Optional.of(1999), restored.tags().get(0).getYear());
    }

    @Test
    void testOptionalNestedGenericsRoundTrip() {
        var book = new OptionalBook();
        book.setTitle("Refactoring");
        book.setYear(1999);
        var catalog = new OptionalCatalog();
        catalog.setBooks(Optional.of(List.of(book)));

        var json = Json.from(catalog);
        var restored = Json.toBean(json, OptionalCatalog.class);

        // the element type survives through the Optional-typed accessors,
        // instead of leaving raw JsonObject instances in the list
        var books = restored.getBooks().orElseThrow();
        assertEquals(1, books.size());
        assertInstanceOf(OptionalBook.class, books.get(0));
        assertEquals(Optional.of("Refactoring"), books.get(0).getTitle());
        assertEquals(Optional.of(1999), books.get(0).getYear());
    }

    @Test
    void testOptionalBeanRoundTrip() {
        // the idiomatic Optional shape serializes with its values unwrapped
        var bean = new OptionalBook();
        bean.setTitle("Refactoring");

        var json = Json.from(bean);
        assertEquals("Refactoring", json.getString("title"));

        // and deserializes back through the recovered plain-typed setters
        var restored = Json.toBean(json, OptionalBook.class);
        assertEquals(Optional.of("Refactoring"), restored.getTitle());
        assertEquals(Optional.empty(), restored.getYear(), "an absent value restores as an empty Optional");
    }

    record Job(UUID id, Duration time, Period every, Optional<String> note, Optional<List<Integer>> steps, OptionalInt count, OptionalLong size, OptionalDouble share) {
    }

    public static class Timer {
        private Duration limit_;

        public Duration getLimit() { return limit_; }
        public void setLimit(Duration limit) { limit_ = limit; }
    }

    @Test
    void testDurationsIdsAndOptionals() {
        var id = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
        var full = new Job(id, Duration.ofMinutes(90), Period.ofMonths(2), Optional.of("a"), Optional.of(List.of(1, 2)), OptionalInt.of(3), OptionalLong.of(4), OptionalDouble.of(0.5));
        var json = "{\"id\":\"123e4567-e89b-12d3-a456-426614174000\",\"time\":\"PT1H30M\",\"every\":\"P2M\",\"note\":\"a\",\"steps\":[1,2],\"count\":3,\"size\":4,\"share\":0.5}";
        assertEquals(json, Json.from(full).toString());
        assertEquals(json, Json.toString(full));
        assertEquals(full, Json.toBean(Json.parseObject(json), Job.class));

        var empty = new Job(null, null, null, Optional.empty(), Optional.empty(), OptionalInt.empty(), OptionalLong.empty(), OptionalDouble.empty());
        assertEquals("{\"id\":null,\"time\":null,\"every\":null,\"note\":null,\"steps\":null,\"count\":null,\"size\":null,\"share\":null}", Json.from(empty).toString());
        assertEquals(empty, Json.toBean(Json.from(empty), Job.class));
        assertEquals(empty, Json.toBean(new JsonObject(), Job.class));

        assertEquals("[\"PT1S\",\"a\",null,7]", Json.toString(List.of(Duration.ofSeconds(1), Optional.of("a"), Optional.empty(), OptionalInt.of(7))));
        var set = new JsonObject().set("id", id).set("time", Duration.ofSeconds(1)).set("note", Optional.of("a")).set("none", Optional.empty());
        assertEquals("{\"id\":\"" + id + "\",\"time\":\"PT1S\",\"note\":\"a\",\"none\":null}", set.toString());
        assertEquals("a", set.getString("note"));
        assertNull(set.getString("none"));

        var timer = new Timer();
        timer.setLimit(Duration.ofDays(1));
        assertEquals("{\"limit\":\"PT24H\"}", Json.from(timer).toString());
        assertEquals(Duration.ofDays(1), Json.toBean(Json.from(timer), Timer.class).getLimit());
        assertThrows(IllegalArgumentException.class, () -> Json.toBean(Json.parseObject("{\"limit\": \"soon\"}"), Timer.class));
    }

    record Amounts(BigDecimal price, BigInteger count) {
    }

    @Test
    void testBigNumbersInBeans() {
        assertEquals(new Amounts(new BigDecimal("12.50"), new BigInteger("12345678901234567890")),
            Json.toBean(Json.parseObject("{\"price\": \"12.50\", \"count\": \"12345678901234567890\"}"), Amounts.class));
        assertEquals(new Amounts(new BigDecimal("12.5"), BigInteger.valueOf(5)), Json.toBean(Json.parseObject("{\"price\": 12.5, \"count\": 5}"), Amounts.class));
        assertEquals(new Amounts(BigDecimal.valueOf(7), null), Json.toBean(Json.parseObject("{\"price\": 7}"), Amounts.class));
        for (var wrong : List.of("{\"price\": \"a\"}", "{\"price\": true}", "{\"count\": 1.5}", "{\"count\": 12345678901234567890}", "{\"price\": 12345678901234567890}", "{\"count\": \"1e999999999\"}")) {
            assertThrows(IllegalArgumentException.class, () -> Json.toBean(Json.parseObject(wrong), Amounts.class), wrong);
        }
    }

    record Others(char c, float f, long l) {
    }

    @Test
    void testNumbersOfOtherTypesThatDontFitInBeans() {
        assertEquals(new Sizes((byte) 5, (short) 6, 7, 8L), Json.toBean(new JsonObject().set("b", 5).set("s", new BigDecimal("6")).set("i", (short) 7).set("l", 8), Sizes.class));
        assertEquals(new Others('a', 1.5f, Long.MAX_VALUE), Json.toBean(new JsonObject().set("c", 97).set("f", 1.5).set("l", BigInteger.valueOf(Long.MAX_VALUE)), Others.class));
        assertEquals(new Others('\uffff', Float.MAX_VALUE, Long.MIN_VALUE), Json.toBean(new JsonObject().set("c", 65535).set("f", (double) Float.MAX_VALUE).set("l", new BigDecimal(Long.MIN_VALUE)), Others.class));
        for (var wrong : List.of(new JsonObject().set("b", 300), new JsonObject().set("i", new BigDecimal("1e12")), new JsonObject().set("l", BigInteger.ONE.shiftLeft(63)))) {
            assertThrows(IllegalArgumentException.class, () -> Json.toBean(wrong, Sizes.class), wrong.toString());
        }
        for (var wrong : List.of("\"c\": 65536", "\"c\": -1", "\"f\": 1e300")) {
            assertThrows(IllegalArgumentException.class, () -> Json.toBean(Json.parseObject("{" + wrong + "}"), Others.class), wrong);
        }
    }

    record Sizes(byte b, Short s, int i, Long l) {
    }

    @Test
    void testNumbersThatDontFitInBeans() {
        assertEquals(new Sizes((byte) -128, (short) 32767, -2147483648, 9223372036854775807L),
            Json.toBean(Json.parseObject("{\"b\": -128, \"s\": 32767, \"i\": -2147483648, \"l\": 9223372036854775807}"), Sizes.class));
        assertEquals(1, Json.toBean(Json.parseObject("{\"i\": 1.9}"), Sizes.class).i());
        for (var wrong : List.of("\"b\": 128", "\"b\": -129", "\"s\": 32768", "\"s\": -32769", "\"i\": 2147483648", "\"i\": -2147483649", "\"i\": 1e300", "\"l\": 9223372036854775808")) {
            assertThrows(IllegalArgumentException.class, () -> Json.toBean(Json.parseObject("{" + wrong + "}"), Sizes.class), wrong);
        }
    }
}
