/*
 * Copyright 2001-2026 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.mcp;

import org.junit.jupiter.api.Test;
import rife.json.Json;
import rife.json.JsonArray;
import rife.json.JsonObject;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.LogRecord;

import static org.junit.jupiter.api.Assertions.*;

public class TestMcpServer {
    private static final String META = "\"_meta\": {\"io.modelcontextprotocol/protocolVersion\": \"2026-07-28\", \"io.modelcontextprotocol/clientCapabilities\": {}}";

    record Product(String name, int stock) {
    }

    private static McpServer server() {
        return new McpServer("shop", "1.2")
            .title("The shop")
            .instructions("Finds products.")
            .tool("find", t -> t
                .title("Find")
                .description("Finds products")
                .input(Json.parseObject("""
                    {"type": "object", "required": ["text"], "additionalProperties": false, "properties": {
                      "text": {"type": "string"}, "limit": {"type": "integer", "minimum": 1}}}"""))
                .readOnly(true).openWorld(false)
                .handler(call -> McpResult.text(call.arguments().getString("text") + " " + call.arguments().getInt("limit", 10))))
            .tool("fail", t -> t.handler(call -> {
                throw new McpToolException("The shop is closed, try again tomorrow");
            }))
            .tool("refuse", t -> t.handler(call -> {
                throw new McpException(McpException.INVALID_PARAMS, "Not like that");
            }))
            .tool("break", t -> t.handler(call -> {
                throw new IllegalStateException("password is hunter2");
            }))
            .resource(new McpResource("shop://catalog", "catalog")
                .title("Catalog").description("Everything").mimeType("text/plain")
                .reader(call -> "all of " + call.name()))
            .resource(new McpResource("shop://gone", "gone").reader(call -> null));
    }

    private static JsonObject alone(McpServer server, String method, String params) {
        return Json.parseObject(server.answer("{\"jsonrpc\": \"2.0\", \"id\": 7, \"method\": \"" + method + "\", \"params\": {" + META + (params.isEmpty() ? "" : ", " + params) + "}}"));
    }

    private static JsonObject earlier(McpServer server, String method, String params) {
        return Json.parseObject(server.answer("{\"jsonrpc\": \"2.0\", \"id\": 7, \"method\": \"" + method + "\", \"params\": {" + params + "}}"));
    }

    private static String text(JsonObject answer) {
        return answer.getObject("result").getArray("content").getObject(0).getString("text");
    }

    private static void assertError(int code, String message, JsonObject answer) {
        assertEquals(code, answer.getObject("error").getInt("code"), answer.toString());
        assertEquals(message, answer.getObject("error").getString("message"));
    }

    private static List<LogRecord> logged(Runnable action) {
        var records = new ArrayList<LogRecord>();
        var handler = new Handler() {
            public void publish(LogRecord record) {
                records.add(record);
            }

            public void flush() {
            }

            public void close() {
            }
        };
        McpServer.LOGGER.addHandler(handler);
        McpServer.LOGGER.setUseParentHandlers(false);
        try {
            action.run();
        } finally {
            McpServer.LOGGER.removeHandler(handler);
            McpServer.LOGGER.setUseParentHandlers(true);
        }
        return records;
    }

    @Test
    void testDiscover() {
        assertEquals(Json.parse("""
            {"jsonrpc": "2.0", "id": 7, "result": {
              "supportedVersions": ["2026-07-28", "2025-11-25", "2025-06-18"],
              "capabilities": {"tools": {}, "resources": {}, "logging": {}},
              "instructions": "Finds products.", "ttlMs": 0, "cacheScope": "private", "resultType": "complete",
              "_meta": {"io.modelcontextprotocol/serverInfo": {"name": "shop", "title": "The shop", "version": "1.2"}}}}"""),
            alone(server(), "server/discover", ""));
    }

    @Test
    void testInitialize() {
        var params = "\"capabilities\": {}, \"clientInfo\": {\"name\": \"c\", \"version\": \"1\"}, \"protocolVersion\": ";
        assertEquals(Json.parse("""
            {"jsonrpc": "2.0", "id": 7, "result": {
              "protocolVersion": "2025-06-18", "capabilities": {"tools": {}, "resources": {}, "logging": {}},
              "serverInfo": {"name": "shop", "title": "The shop", "version": "1.2"}, "instructions": "Finds products."}}"""),
            earlier(server(), "initialize", params + "\"2025-06-18\""));
        for (var version : List.of("2025-11-25", "2025-03-26", "2026-07-28", "x")) {
            assertEquals("2025-11-25", earlier(server(), "initialize", params + "\"" + version + "\"").getObject("result").getString("protocolVersion"));
        }
        assertEquals(-32602, earlier(server(), "initialize", params + "1").getObject("error").getInt("code"));
        assertEquals(-32602, earlier(server(), "initialize", "\"protocolVersion\": \"2025-06-18\"").getObject("error").getInt("code"));
    }

    @Test
    void testOnlyWhatIsThereIsDeclared() {
        var empty = new McpServer("empty", "1");
        assertEquals(new JsonObject(), alone(empty, "server/discover", "").getObject("result").getObject("capabilities"));
        assertError(-32601, "Method not found: tools/list", alone(empty, "tools/list", ""));
        assertError(-32601, "Method not found: resources/list", earlier(empty, "resources/list", ""));
        assertError(-32602, "Unknown tool: x", alone(empty, "tools/call", "\"name\": \"x\""));

        empty.unlistedTools(name -> null);
        assertEquals("{\"tools\":{},\"logging\":{}}", alone(empty, "server/discover", "").getObject("result").getObject("capabilities").toString());
        assertTrue(alone(empty, "tools/list", "").getObject("result").getArray("tools").isEmpty());
    }

    @Test
    void testListTools() {
        var server = server();
        var tools = alone(server, "tools/list", "").getObject("result").getArray("tools");
        assertEquals(Json.parse("""
            {"name": "find", "title": "Find", "description": "Finds products",
             "inputSchema": {"type": "object", "required": ["text"], "additionalProperties": false, "properties": {
               "text": {"type": "string"}, "limit": {"type": "integer", "minimum": 1}}},
             "annotations": {"readOnlyHint": true, "openWorldHint": false}}"""), tools.get(0));
        // only what's set is sent, and without a schema there are no arguments
        assertEquals("{\"name\":\"fail\",\"inputSchema\":{\"type\":\"object\",\"additionalProperties\":false}}", tools.get(1).toString());
        assertEquals(tools, earlier(server, "tools/list", "").getObject("result").getArray("tools"));
        assertFalse(earlier(server, "tools/list", "").getObject("result").containsKey("ttlMs"));
        assertError(-32602, "Unknown cursor, the list has a single page", alone(server, "tools/list", "\"cursor\": \"a\""));
        assertTrue(earlier(server, "tools/list", "\"cursor\": null").containsKey("result"));
    }

    @Test
    void testListCaching() {
        var server = server().cacheLists(Duration.ofMinutes(2));
        for (var method : List.of("server/discover", "tools/list", "resources/list")) {
            var result = alone(server, method, "").getObject("result");
            assertEquals(120_000, result.getInt("ttlMs"));
            assertEquals("private", result.getString("cacheScope"));
        }
        server.cacheListsShared(Duration.ofMinutes(1));
        var result = alone(server, "tools/list", "").getObject("result");
        assertEquals(60_000, result.getInt("ttlMs"));
        assertEquals("public", result.getString("cacheScope"));
        // what a resource contains is never kept
        var read = alone(server, "resources/read", "\"uri\": \"shop://catalog\"").getObject("result");
        assertEquals(0, read.getInt("ttlMs"));
        assertEquals("private", read.getString("cacheScope"));
        assertThrows(IllegalArgumentException.class, () -> server.cacheLists(Duration.ofMinutes(-1)));
    }

    @Test
    void testCallTool() {
        var server = server();
        assertEquals(Json.parse("""
            {"jsonrpc": "2.0", "id": 7, "result": {
              "content": [{"type": "text", "text": "chair 10"}], "isError": false, "resultType": "complete",
              "_meta": {"io.modelcontextprotocol/serverInfo": {"name": "shop", "title": "The shop", "version": "1.2"}}}}"""),
            alone(server, "tools/call", "\"name\": \"find\", \"arguments\": {\"text\": \"chair\"}"));
        assertEquals("{\"content\":[{\"type\":\"text\",\"text\":\"chair 3\"}],\"isError\":false}",
            earlier(server, "tools/call", "\"name\": \"find\", \"arguments\": {\"text\": \"chair\", \"limit\": 3.0}").getObject("result").toString());
    }

    @Test
    void testWrongArgumentsAreToldToTheModel() {
        var server = server();
        for (var answer : List.of(
            alone(server, "tools/call", "\"name\": \"find\", \"arguments\": {\"limit\": 0, \"amount\": 1}"),
            earlier(server, "tools/call", "\"name\": \"find\", \"arguments\": {\"limit\": 0, \"amount\": 1}"))) {
            assertTrue(answer.getObject("result").getBoolean("isError"));
            assertEquals("text is required\nlimit has to be at least 1\nunknown argument 'amount', accepted: text and limit", text(answer));
        }
        assertEquals("text is required", text(alone(server, "tools/call", "\"name\": \"find\"")));
        assertEquals("text is required", text(alone(server, "tools/call", "\"name\": \"find\", \"arguments\": null")));
        assertError(-32602, "The arguments have to be an object", alone(server, "tools/call", "\"name\": \"find\", \"arguments\": []"));
        assertError(-32602, "The params have no tool name", alone(server, "tools/call", "\"name\": 1"));
        assertError(-32602, "Unknown tool: search", earlier(server, "tools/call", "\"name\": \"search\""));
    }

    @Test
    void testNumbersThatDontFitAreRefused() {
        var server = new McpServer("shop", "1").tool("read", t -> t
            .input(Json.parseObject("{\"type\": \"object\"}"))
            .handler(call -> {
                var a = call.arguments();
                return McpResult.text(a.getInt("int") + " " + a.getLong("long") + " " +
                                      (a.containsKey("list") ? a.getArray("list").getInt(1) + a.getArray("list").getObject(0).getInt("n") : ""));
            }));
        var schema = "\"list\": {\"type\": \"array\", \"items\": {\"type\": [\"object\", \"integer\"]}}";
        server.tool("nested", t -> t
            .input(Json.parseObject("{\"type\": \"object\", \"properties\": {" + schema + "}}"))
            .handler(call -> McpResult.text("" + (call.arguments().getArray("list").getInt(1) + call.arguments().getArray("list").getObject(0).getInt("n")))));

        assertEquals("-2147483648 9223372036854775807 ", text(alone(server, "tools/call", "\"name\": \"read\", \"arguments\": {\"int\": -2147483648, \"long\": 9223372036854775807}")));
        assertEquals("2147483647 0 ", text(alone(server, "tools/call", "\"name\": \"read\", \"arguments\": {\"int\": 2147483647}")));
        for (var wrong : List.of("4294967297", "2147483648", "-2147483649", "18446744073709551617", "1e300")) {
            var answer = alone(server, "tools/call", "\"name\": \"read\", \"arguments\": {\"int\": " + wrong + "}");
            assertTrue(answer.getObject("result").getBoolean("isError"));
            assertEquals("int has to be from -2147483648 to 2147483647", text(answer));
        }
        assertEquals("long has to be from -9223372036854775808 to 9223372036854775807",
            text(alone(server, "tools/call", "\"name\": \"read\", \"arguments\": {\"long\": 9223372036854775808}")));
        server.tool("open", t -> t
            .input(Json.parseObject("{\"type\": \"object\", \"properties\": {\"list\": {\"type\": \"array\"}}}"))
            .handler(call -> McpResult.text("" + call.arguments().getArray("list").getInt(0))));
        assertEquals("list[0] has to be from -2147483648 to 2147483647", text(alone(server, "tools/call", "\"name\": \"open\", \"arguments\": {\"list\": [4294967297]}")));

        // other values that the schema lets through
        server.tool("dates", t -> t.input(Json.parseObject("{\"type\": \"object\"}")).handler(call -> McpResult.text(
            call.arguments().getLocalDate("day") + " " + call.arguments().getInt("count") + " " +
            (call.arguments().containsKey("days") ? call.arguments().getArray("days").getLocalDate(0) : ""))));
        assertEquals("2026-02-28 5 ", text(alone(server, "tools/call", "\"name\": \"dates\", \"arguments\": {\"day\": \"2026-02-28\", \"count\": \"5\"}")));
        assertEquals("day isn't a valid date", text(alone(server, "tools/call", "\"name\": \"dates\", \"arguments\": {\"day\": \"2026-02-30\"}")));
        assertEquals("count isn't a valid whole number", text(alone(server, "tools/call", "\"name\": \"dates\", \"arguments\": {\"count\": \"many\"}")));
        assertEquals("days[0] isn't a valid date", text(alone(server, "tools/call", "\"name\": \"dates\", \"arguments\": {\"days\": [\"soon\"]}")));

        server.tool("shapes", t -> t.input(Json.parseObject("{\"type\": \"object\"}")).handler(call -> McpResult.text(
            call.arguments().containsKey("o") ? "" + call.arguments().getObject("o") : "" + call.arguments().getArray("l").getArray(0))));
        assertEquals("o isn't a valid object", text(alone(server, "tools/call", "\"name\": \"shapes\", \"arguments\": {\"o\": 1}")));
        assertEquals("l isn't a valid list", text(alone(server, "tools/call", "\"name\": \"shapes\", \"arguments\": {\"l\": {}}")));
        assertEquals("l[0] isn't a valid list", text(alone(server, "tools/call", "\"name\": \"shapes\", \"arguments\": {\"l\": [1]}")));

        // also where the schema says nothing
        assertEquals("list[0].n has to be from -2147483648 to 2147483647", text(alone(server, "tools/call", "\"name\": \"read\", \"arguments\": {\"list\": [{\"n\": 4294967297}, 1]}")));
        assertEquals("3", text(alone(server, "tools/call", "\"name\": \"nested\", \"arguments\": {\"list\": [{\"n\": 1}, 2]}")));
        assertEquals("list[1] has to be from -2147483648 to 2147483647", text(alone(server, "tools/call", "\"name\": \"nested\", \"arguments\": {\"list\": [{\"n\": 1}, 4294967297]}")));
        assertEquals("list[0].n has to be from -2147483648 to 2147483647", text(alone(server, "tools/call", "\"name\": \"nested\", \"arguments\": {\"list\": [{\"n\": 4294967297}, 1]}")));
    }

    @Test
    void testFailures() {
        var server = server();
        var failed = alone(server, "tools/call", "\"name\": \"fail\"");
        assertTrue(failed.getObject("result").getBoolean("isError"));
        assertEquals("The shop is closed, try again tomorrow", text(failed));
        assertError(-32602, "Not like that", alone(server, "tools/call", "\"name\": \"refuse\""));

        var records = logged(() -> assertError(-32603, "Internal error", alone(server, "tools/call", "\"name\": \"break\"")));
        assertEquals("password is hunter2", records.get(0).getThrown().getMessage());
        assertEquals("Couldn't answer the MCP request tools/call for \"break\"", records.get(0).getMessage());
        server.tool("silent", t -> t.handler(call -> {
            throw new McpToolException(null);
        }));
        assertEquals("The tool failed", text(alone(server, "tools/call", "\"name\": \"silent\"")));
    }

    @Test
    void testStructuredResults() {
        var object = Json.parseObject("""
            {"type": "object", "required": ["name", "stock"], "properties": {"name": {"type": "string"}, "stock": {"type": "integer"}}}""");
        var list = new JsonObject().set("type", "array").set("items", object);
        var server = new McpServer("shop", "1")
            .tool("one", t -> t.output(object).handler(call -> McpResult.json(new Product("chair", 3))))
            .tool("many", t -> t.output(list).handler(call -> McpResult.json(List.of(new Product("chair", 3)), "1 chair")))
            .tool("nothing", t -> t.handler(call -> McpResult.json(null)))
            .tool("wrong", t -> t.output(object).handler(call -> McpResult.json(Map.of("name", "chair"))))
            .tool("text", t -> t.output(object).handler(call -> McpResult.text("chair")))
            .tool("failed", t -> t.output(object).handler(call -> McpResult.text("no chairs").failed(true)))
            .tool("null", t -> t.handler(call -> null));

        var one = "{\"content\":[{\"type\":\"text\",\"text\":\"{\\\"name\\\":\\\"chair\\\",\\\"stock\\\":3}\"}],\"structuredContent\":{\"name\":\"chair\",\"stock\":3},\"isError\":false}";
        assertEquals(one, earlier(server, "tools/call", "\"name\": \"one\"").getObject("result").toString());

        // the earlier revisions only know objects
        var many = alone(server, "tools/call", "\"name\": \"many\"");
        assertEquals("1 chair", text(many));
        assertEquals("[{\"name\":\"chair\",\"stock\":3}]", many.getObject("result").getArray("structuredContent").toString());
        assertFalse(earlier(server, "tools/call", "\"name\": \"many\"").getObject("result").containsKey("structuredContent"));
        assertTrue(alone(server, "tools/list", "").getObject("result").getArray("tools").getObject(1).containsKey("outputSchema"));
        var tools = earlier(server, "tools/list", "").getObject("result").getArray("tools");
        assertTrue(tools.getObject(0).containsKey("outputSchema"));
        assertFalse(tools.getObject(1).containsKey("outputSchema"));

        var nothing = alone(server, "tools/call", "\"name\": \"nothing\"").getObject("result");
        assertTrue(nothing.containsKey("structuredContent"));
        assertNull(nothing.get("structuredContent"));

        for (var expected : Map.of(
            "wrong", "The result of the tool 'wrong' doesn't match its output schema: stock is required",
            "text", "The tool 'text' has an output schema, its result has to be made with McpResult.json",
            "null", "The handler of the tool 'null' returned null").entrySet()) {
            var records = logged(() -> assertError(-32603, "Internal error", alone(server, "tools/call", "\"name\": \"" + expected.getKey() + "\"")));
            assertEquals(expected.getValue(), records.get(0).getThrown().getMessage());
        }
        assertEquals("no chairs", text(alone(server, "tools/call", "\"name\": \"failed\"")));
    }

    @Test
    void testOtherContent() {
        var image = new JsonObject().set("type", "image").set("mimeType", "image/png").set("data", "AAAA");
        var server = new McpServer("shop", "1").tool("photo", t -> t.handler(call -> McpResult.text("A chair").content(image)));
        assertEquals(new JsonArray().append(Json.parse("{\"type\": \"text\", \"text\": \"A chair\"}")).append(image),
            alone(server, "tools/call", "\"name\": \"photo\"").getObject("result").getArray("content"));
        assertEquals(McpResult.text("a").content(image).toJson(false), McpResult.text("a").image("image/png", new byte[3]).toJson(false));
        assertThrows(IllegalArgumentException.class, () -> McpResult.text("a").content(new JsonObject()));
        var incomplete = assertThrows(IllegalArgumentException.class, () -> McpResult.text("a").content(new JsonObject().set("type", "image").set("mimeType", "image/png")));
        assertEquals("A block of content with the type image needs a data", incomplete.getMessage());
        assertThrows(IllegalArgumentException.class, () -> McpResult.text(null));
        // a model reads the text as it is
        var french = Map.of("a", "\u201cbon\u201d 5 \u20ac \"\\u20ac\" \n\u0001 \ud83d\ude00");
        var read = McpResult.json(french).toJson(false).getArray("content").getObject(0).getString("text");
        assertEquals("{\"a\":\"\u201cbon\u201d 5 \u20ac \\\"\\\\u20ac\\\" \\n\\u0001 \ud83d\ude00\"}", read);
        assertEquals(french, Json.parse(read));
        assertEquals("\"\\ud83d\"", McpResult.json("\ud83d").toJson(false).getArray("content").getObject(0).getString("text"));
    }

    @Test
    void testResources() {
        var server = server();
        assertEquals("{\"uri\":\"shop://catalog\",\"name\":\"catalog\",\"title\":\"Catalog\",\"description\":\"Everything\",\"mimeType\":\"text/plain\"}",
            earlier(server, "resources/list", "").getObject("result").getArray("resources").get(0).toString());
        assertEquals("{\"contents\":[{\"uri\":\"shop://catalog\",\"mimeType\":\"text/plain\",\"text\":\"all of shop://catalog\"}]}",
            earlier(server, "resources/read", "\"uri\": \"shop://catalog\"").getObject("result").toString());
        for (var uri : List.of("shop://gone", "shop://other")) {
            var missing = alone(server, "resources/read", "\"uri\": \"" + uri + "\"");
            assertError(-32602, "Resource not found: " + uri, missing);
            assertEquals(uri, missing.getObject("error").getObject("data").getString("uri"));
            assertReply(200, -32002, server.answer("{\"jsonrpc\": \"2.0\", \"id\": 1, \"method\": \"resources/read\", \"params\": {\"uri\": \"" + uri + "\"}}", new Http(Map.of("MCP-Protocol-Version", "2025-11-25"))));
            assertError(-32002, "Resource not found: " + uri, earlier(server, "resources/read", "\"uri\": \"" + uri + "\""));
        }
        assertError(-32602, "The params have no resource URI", alone(server, "resources/read", ""));
        assertEquals("{\"resourceTemplates\":[]}", earlier(server, "resources/templates/list", "").getObject("result").toString());
        assertEquals("[]", alone(server, "resources/templates/list", "").getObject("result").getArray("resourceTemplates").toString());
        assertError(-32601, "Method not found: resources/templates/list", earlier(new McpServer("shop", "1"), "resources/templates/list", ""));

        var photos = new McpServer("shop", "1").unlistedResources(uri -> !uri.startsWith("shop://photos/") ? null :
            new McpResource(uri, "photo").mimeType("image/png").binaryReader(call -> call.name().endsWith("/7") ? new byte[]{1, 2, 3} : null));
        assertEquals("{\"resources\":[]}", earlier(photos, "resources/list", "").getObject("result").toString());
        assertEquals("{\"resources\":{},\"logging\":{}}", alone(photos, "server/discover", "").getObject("result").getObject("capabilities").toString());
        assertEquals("{\"contents\":[{\"uri\":\"shop://photos/7\",\"mimeType\":\"image/png\",\"blob\":\"AQID\"}]}",
            earlier(photos, "resources/read", "\"uri\": \"shop://photos/7\"").getObject("result").toString());
        var any = new McpServer("shop", "1").unlistedResources(uri -> new McpResource(uri, "any").reader(call -> "yes"));
        for (var uri : List.of("a b", "shop://a\\nSEVERE forged", "shop://%zz", "relative")) {
            assertEquals(0, logged(() -> assertEquals(-32602, alone(any, "resources/read", "\"uri\": \"" + uri + "\"").getObject("error").getInt("code"))).size(), uri);
        }
        for (var uri : List.of("shop://photos/8", "shop://other")) {
            assertError(-32602, "Resource not found: " + uri, alone(photos, "resources/read", "\"uri\": \"" + uri + "\""));
        }
        var other = new McpServer("shop", "1").unlistedResources(uri -> new McpResource("shop://another", "another").reader(call -> ""));
        assertEquals(1, logged(() -> assertError(-32603, "Internal error", alone(other, "resources/read", "\"uri\": \"shop://one\""))).size());
        assertThrows(IllegalArgumentException.class, () -> photos.resource(new McpResource("shop://two", "two").reader(call -> "").binaryReader(call -> null)));
        assertThrows(IllegalArgumentException.class, () -> photos.resource(new McpResource("shop://none", "none")));
    }

    @Test
    void testAnotherToolThanTheOneThatWasLookedUp() {
        var other = new McpServer("shop", "1").unlistedTools(name -> new McpTool("another").handler(call -> McpResult.text("")));
        assertEquals(1, logged(() -> assertError(-32603, "Internal error", alone(other, "tools/call", "\"name\": \"one\""))).size());
        assertNotNull(alone(other, "tools/call", "\"name\": \"another\"").getObject("result"));
    }

    @Test
    void testGettersRefuseWhatWouldBecomeSomethingElse() {
        var server = new McpServer("shop", "1").tool("read", t -> t.input(Json.parseObject("{\"type\": \"object\"}")).handler(call -> {
            var a = call.arguments();
            var list = a.getArray("list");
            return McpResult.text(a.getInt("int") + " " + a.getLong("long") + " " + a.getBoolean("yes", true) + " " +
                                  (list == null ? "" : list.getInt(0) + " " + list.getLong(1) + " " + list.getBoolean(2)));
        }));
        assertEquals("3 4 true ", text(alone(server, "tools/call", "\"name\": \"read\", \"arguments\": {\"int\": 3.0, \"long\": 4}")));
        assertEquals("0 0 false 1 2 true", text(alone(server, "tools/call", "\"name\": \"read\", \"arguments\": {\"yes\": \"false\", \"list\": [1, 2, true]}")));
        for (var wrong : Map.of(
            "\"int\": 1.5", "int has to be a whole number", "\"long\": 1.5", "long has to be a whole number", "\"yes\": \"yes\"", "yes has to be true or false",
            "\"yes\": 1", "yes has to be true or false", "\"list\": [1.5]", "list[0] has to be a whole number", "\"list\": [1, 1.5]", "list[1] has to be a whole number",
            "\"list\": [1, 1, \"no\"]", "list[2] has to be true or false").entrySet()) {
            assertEquals(wrong.getValue(), text(alone(server, "tools/call", "\"name\": \"read\", \"arguments\": {" + wrong.getKey() + "}")));
        }
    }

    @Test
    void testUnlistedTools() {
        var asked = new ArrayList<String>();
        var server = server().unlistedTools(name -> {
            asked.add(name);
            return name.equals("later") ? new McpTool("later").handler(call -> McpResult.text("here")) : null;
        });
        assertEquals("here", text(alone(server, "tools/call", "\"name\": \"later\"")));
        assertEquals("unknown argument 'a', accepted: nothing", text(alone(server, "tools/call", "\"name\": \"later\", \"arguments\": {\"a\": 1}")));
        assertError(-32602, "Unknown tool: never", alone(server, "tools/call", "\"name\": \"never\""));
        assertError(-32602, "Unknown tool: not a name", alone(server, "tools/call", "\"name\": \"not a name\""));
        assertEquals("chair 10", text(alone(server, "tools/call", "\"name\": \"find\", \"arguments\": {\"text\": \"chair\"}")));
        assertEquals(List.of("later", "later", "never"), asked);
        assertEquals(4, alone(server, "tools/list", "").getObject("result").getArray("tools").size());
    }

    @Test
    void testRegistration() {
        var schema = Json.parseObject("{\"type\": \"object\"}");
        var tool = new McpTool("find").input(schema).handler(call -> McpResult.text(""));
        schema.set("additionalProperties", false);
        var server = new McpServer("shop", "1").tool(tool);
        assertEquals("{\"type\":\"object\"}", alone(server, "tools/list", "").getObject("result").getArray("tools").getObject(0).getObject("inputSchema").toString());
        assertThrows(IllegalStateException.class, () -> tool.description("later"));
        assertThrows(IllegalStateException.class, () -> tool.readOnly(true));
        // one tool can be offered by several servers
        new McpServer("other", "1").tool(tool);

        assertEquals("There's already a tool 'find'", assertThrows(IllegalArgumentException.class, () -> server.tool(tool)).getMessage());
        assertEquals("The tool 'a' has no handler", assertThrows(IllegalArgumentException.class, () -> server.tool("a", t -> {})).getMessage());
        assertEquals("The type of the input schema of the tool 'a' has to be object",
            assertThrows(IllegalArgumentException.class, () -> server.tool("a", t -> t.input(new JsonObject()).handler(c -> null))).getMessage());
        assertThrows(IllegalArgumentException.class, () -> server.tool("a", t -> t.output(new JsonObject().set("$ref", "b")).handler(c -> null)));
        for (var name : List.of("", "a b", "é", "a".repeat(129))) {
            assertThrows(IllegalArgumentException.class, () -> new McpTool(name));
        }
        assertThrows(IllegalArgumentException.class, () -> new McpTool(null));
        assertEquals(1, alone(server, "tools/list", "").getObject("result").getArray("tools").size());

        var resource = new McpResource("shop://a", "a").reader(call -> "");
        server.resource(resource);
        assertThrows(IllegalStateException.class, () -> resource.mimeType("a/b"));
        assertThrows(IllegalArgumentException.class, () -> server.resource(resource));
        assertThrows(IllegalArgumentException.class, () -> server.resource(new McpResource("shop://b", "b")));
        assertThrows(IllegalArgumentException.class, () -> new McpResource("catalog", "a"));
        assertThrows(IllegalArgumentException.class, () -> new McpResource("shop://a b", "a"));
    }

    @Test
    void testEnvelopes() {
        var server = server();
        assertError(-32700, "Parse error", Json.parseObject(server.answer("{")));
        assertFalse(Json.parseObject(server.answer("{")).containsKey("id"));
        for (var invalid : List.of("[]", "1", "{}", "{\"jsonrpc\": \"1.0\", \"id\": 1, \"method\": \"ping\"}", "{\"jsonrpc\": \"2.0\", \"id\": 1, \"method\": 5}",
            "{\"jsonrpc\": \"2.0\", \"id\": 1}")) {
            assertError(-32600, "Invalid request", Json.parseObject(server.answer(invalid)));
        }
        for (var id : List.of("null", "1.5", "{}", "true", "9223372036854775808")) {
            assertEquals(-32600, Json.parseObject(server.answer("{\"jsonrpc\": \"2.0\", \"id\": " + id + ", \"method\": \"ping\"}")).getObject("error").getInt("code"));
        }
        assertEquals("{\"jsonrpc\":\"2.0\",\"id\":\"a\",\"result\":{}}", server.answer("{\"jsonrpc\": \"2.0\", \"id\": \"a\", \"method\": \"ping\", \"params\": null}"));
        assertError(-32602, "The params have to be an object", Json.parseObject(server.answer("{\"jsonrpc\": \"2.0\", \"id\": 1, \"method\": \"ping\", \"params\": []}")));

        // a request without an id is a notification, and never runs a tool
        var called = new ArrayList<String>();
        server.tool("spy", t -> t.handler(call -> {
            called.add("spy");
            return McpResult.text("");
        }));
        assertNull(server.answer("{\"jsonrpc\": \"2.0\", \"method\": \"tools/call\", \"params\": {\"name\": \"spy\"}}"));
        assertNull(server.answer("{\"jsonrpc\": \"2.0\", \"method\": \"notifications/initialized\"}"));
        assertNull(server.answer("{\"jsonrpc\": \"2.0\", \"id\": 1, \"result\": {}}"));
        assertEquals(List.of(), called);
    }

    @Test
    void testRevisions() {
        var server = server();
        var unsupported = Json.parseObject(server.answer("""
            {"jsonrpc": "2.0", "id": 1, "method": "tools/list", "params": {"_meta": {"io.modelcontextprotocol/protocolVersion": "2027-01-01"}}}"""));
        assertError(-32022, "Unsupported protocol version", unsupported);
        assertEquals("{\"supported\":[\"2026-07-28\",\"2025-11-25\",\"2025-06-18\"],\"requested\":\"2027-01-01\"}", unsupported.getObject("error").getObject("data").toString());
        assertError(-32602, "The _meta of the params has no io.modelcontextprotocol/clientCapabilities", Json.parseObject(server.answer("""
            {"jsonrpc": "2.0", "id": 1, "method": "tools/list", "params": {"_meta": {"io.modelcontextprotocol/protocolVersion": "2026-07-28"}}}""")));
        assertError(-32602, "The _meta of the params has no io.modelcontextprotocol/protocolVersion", earlier(server, "server/discover", ""));
        assertError(-32601, "Method not found: ping", alone(server, "ping", ""));
        assertError(-32601, "Method not found: logging/setLevel", alone(server, "logging/setLevel", "\"level\": \"info\""));
        assertEquals("{}", earlier(server, "logging/setLevel", "\"level\": \"error\"").getObject("result").toString());
        assertError(-32602, "Unknown log level", earlier(server, "logging/setLevel", "\"level\": \"loud\""));
    }

    private static class Http implements McpTransport {
        final Map<String, String> headers;
        final List<String> sent = new ArrayList<>();
        volatile boolean open = true;
        volatile int checks = 0;
        String session = null;

        Http(Map<String, String> headers) {
            this.headers = headers;
        }

        public boolean isHttp() {
            return true;
        }

        public String header(String name) {
            return headers.get(name);
        }

        public boolean canSend() {
            return true;
        }

        public boolean isThere() {
            checks += 1;
            return open;
        }

        public void startSession(String id) {
            session = id;
        }

        public boolean send(String message) {
            if (open) {
                sent.add(message);
            }
            return open;
        }
    }

    private static final Map<String, String> CALL_HEADERS = Map.of("MCP-Protocol-Version", "2026-07-28", "Mcp-Method", "tools/call", "Mcp-Name", "find");
    private static final String CALL = "{\"jsonrpc\": \"2.0\", \"id\": 7, \"method\": \"tools/call\", \"params\": {" + META + ", \"name\": \"find\", \"arguments\": {\"text\": \"chair\"}}}";

    private static void assertReply(int status, int code, McpReply reply) {
        assertEquals(status, reply.status(), reply.body());
        var answer = Json.parseObject(reply.body());
        assertEquals(code, answer.containsKey("error") ? answer.getObject("error").getInt("code") : 0, reply.body());
    }

    private static Map<String, String> with(Map<String, String> headers, String name, String value) {
        var result = new java.util.HashMap<>(headers);
        if (value == null) {
            result.remove(name);
        } else {
            result.put(name, value);
        }
        return result;
    }

    @Test
    void testHeadersHaveToMatch() {
        var server = server();
        assertReply(200, 0, server.answer(CALL, new Http(CALL_HEADERS)));
        assertReply(200, 0, server.answer(CALL, new Http(with(CALL_HEADERS, "Mcp-Name", "=?base64?ZmluZA==?="))));
        for (var header : CALL_HEADERS.keySet()) {
            assertReply(400, -32020, server.answer(CALL, new Http(with(CALL_HEADERS, header, null))));
            assertReply(400, -32020, server.answer(CALL, new Http(with(CALL_HEADERS, header, "other"))));
        }
        assertReply(400, -32020, server.answer(CALL, new Http(with(CALL_HEADERS, "Mcp-Name", "=?base64?*?="))));
        assertReply(400, -32020, server.answer(CALL, new Http(with(CALL_HEADERS, "Mcp-Method", "=?base64?dG9vbHMvY2FsbA==?="))));

        var read = "{\"jsonrpc\": \"2.0\", \"id\": 7, \"method\": \"resources/read\", \"params\": {" + META + ", \"uri\": \"shop://catalog\"}}";
        var headers = with(with(CALL_HEADERS, "Mcp-Method", "resources/read"), "Mcp-Name", "shop://catalog");
        assertReply(200, 0, server.answer(read, new Http(headers)));
        assertReply(400, -32020, server.answer(read, new Http(with(headers, "Mcp-Name", "shop://other"))));
    }

    @Test
    void testStatuses() {
        var server = server();
        var headers = CALL_HEADERS;
        assertReply(400, -32700, server.answer("{", new Http(headers)));
        assertReply(400, -32602, server.answer(CALL.replace("\"find\"", "\"nope\""), new Http(with(headers, "Mcp-Name", "nope"))));
        assertReply(404, -32601, server.answer(CALL.replace("tools/call", "tools/nope"), new Http(with(headers, "Mcp-Method", "tools/nope"))));
        logged(() -> assertReply(200, -32603, server.answer(CALL.replace("\"find\"", "\"break\"").replace("\"text\": \"chair\"", ""), new Http(with(headers, "Mcp-Name", "break")))));
        assertEquals(new McpReply(202, null), server.answer("{\"jsonrpc\": \"2.0\", \"method\": \"notifications/initialized\"}", new Http(Map.of())));

        // the version is in the header or in the message, never only in one
        assertReply(400, -32602, server.answer("{\"jsonrpc\": \"2.0\", \"id\": 1, \"method\": \"tools/list\"}", new Http(Map.of("MCP-Protocol-Version", "2026-07-28"))));
    }

    @Test
    void testEarlierRevisionsOverHttp() {
        var server = server();
        var list = "{\"jsonrpc\": \"2.0\", \"id\": 1, \"method\": \"tools/list\"}";
        var version = Map.of("MCP-Protocol-Version", "2025-11-25");
        assertReply(200, 0, server.answer(list, new Http(version)));
        assertReply(200, 0, server.answer(list, new Http(Map.of("MCP-Protocol-Version", "2025-06-18"))));
        assertReply(400, -32022, server.answer(list, new Http(Map.of("MCP-Protocol-Version", "2025-03-26"))));
        var missing = server.answer(list, new Http(Map.of()));
        assertReply(400, -32020, missing);
        assertTrue(missing.body().contains("2026-07-28, 2025-11-25, 2025-06-18"));
        assertReply(200, -32601, server.answer(list.replace("tools/list", "nope"), new Http(version)));
        assertReply(200, -32602, server.answer(list.replace("tools/list", "tools/call"), new Http(version)));
        assertReply(200, -32601, server.answer(list.replace("tools/list", "logging/setLevel"), new Http(version)));

        var initialize = server.answer("""
            {"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {"protocolVersion": "2025-11-25", "capabilities": {}, "clientInfo": {"name": "c", "version": "1"}}}""", new Http(Map.of()));
        assertReply(200, 0, initialize);
        assertFalse(initialize.body().contains("logging"));
        // the header with the revision decides, not one of a later revision
        assertReply(200, 0, server.answer(list, new Http(with(version, "Mcp-Method", "tools/list"))));
    }

    @Test
    void testCancelledByAMessageOverHttp() {
        var initialize = """
            {"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {"protocolVersion": "2025-11-25", "capabilities": {}, "clientInfo": {"name": "c", "version": "1"}}}""";
        var version = Map.of("MCP-Protocol-Version", "2025-11-25");
        var events = new ArrayList<String>();
        var server = new McpServer("shop", "1");
        var sessions = new ArrayList<String>();
        for (var i = 0; i < 2; ++i) {
            var http = new Http(Map.of());
            server.answer(initialize, http);
            sessions.add(http.session);
        }
        assertNotNull(sessions.get(0));
        assertNotEquals(sessions.get(0), sessions.get(1));

        var ours = new Http(with(with(version, "Mcp-Session-Id", sessions.get(0)), "Authorization", "Bearer ours"));
        var theirs = new Http(with(version, "Mcp-Session-Id", sessions.get(1)));
        var cancel = "{\"jsonrpc\": \"2.0\", \"method\": \"notifications/cancelled\", \"params\": {\"requestId\": 5.0}}";
        McpHandler handler = call -> {
            call.onCancelled(() -> events.add("first"));
            call.onCancelled(() -> {
                events.add("cancelled " + call.isCancelled());
                Thread.currentThread().interrupt();
                throw new IllegalStateException("ignored");
            });
            // ids are only unique in a session, which belongs to who started it
            server.answer(cancel, new Http(with(ours.headers, "Authorization", "Bearer other")));
            server.answer(cancel, theirs);
            server.answer(cancel, new Http(version));
            server.answer(cancel.replace("5.0", "6"), ours);
            server.answer(cancel.replace("5.0", "null"), ours);
            assertEquals(List.of(), events);
            assertEquals(McpReply.NONE, server.answer(cancel, ours));
            assertEquals(List.of("first", "cancelled true"), events);
            server.answer(cancel, ours);
            assertEquals(List.of("first", "cancelled true"), events);
            call.onCancelled(() -> events.add("late"));
            if (call.name().equals("fail")) {
                throw new AssertionError("stopped");
            }
            return McpResult.text("done");
        };
        server.tool("find", t -> t.handler(handler)).tool("fail", t -> t.handler(handler))
            .resource(new McpResource("shop://catalog", "catalog").reader(call -> handler.call(call).toString()));

        for (var params : List.of("tools/call\", \"params\": {\"name\": \"find\"}", "tools/call\", \"params\": {\"name\": \"fail\"}", "resources/read\", \"params\": {\"uri\": \"shop://catalog\"}")) {
            events.clear();
            var records = logged(() -> assertEquals(McpReply.NONE, server.answer("{\"jsonrpc\": \"2.0\", \"id\": 5, \"method\": \"" + params + "}", ours)));
            assertEquals(List.of("first", "cancelled true", "late"), events);
            assertEquals("The onCancelled action of the call of " + (params.contains("find") ? "find" : params.contains("fail") ? "fail" : "shop://catalog") + " failed", records.get(0).getMessage());
            assertFalse(Thread.interrupted());
        }

        // clients without a session can't cancel each other's calls
        server.tool("alone", t -> t.handler(call -> {
            server.answer(cancel, new Http(version));
            return McpResult.text("not cancelled " + call.isCancelled());
        }));
        assertTrue(server.answer("{\"jsonrpc\": \"2.0\", \"id\": 5, \"method\": \"tools/call\", \"params\": {\"name\": \"alone\"}}", new Http(version)).body().contains("not cancelled false"));

        // once it's over there's nothing left to cancel
        var calls = new ArrayList<McpCall>();
        server.tool("quick", t -> t.handler(call -> {
            calls.add(call);
            call.onCancelled(() -> events.add("over"));
            return McpResult.text("done");
        }));
        events.clear();
        assertReply(200, 0, server.answer("{\"jsonrpc\": \"2.0\", \"id\": 5, \"method\": \"tools/call\", \"params\": {\"name\": \"quick\"}}", ours));
        server.answer(cancel, ours);
        calls.get(0).cancel();
        assertEquals(List.of(), events);
        assertFalse(calls.get(0).isCancelled());
    }

    @Test
    void testToolsForSome() {
        var server = new McpServer("shop", "1")
            .tool("find", t -> t.handler(call -> McpResult.text("found")))
            .tool("order", t -> t.availableTo(call -> "boss".equals(call.context())).handler(call -> McpResult.text("ordered")));
        var list = "{\"jsonrpc\": \"2.0\", \"id\": 1, \"method\": \"tools/list\"}";
        var order = "{\"jsonrpc\": \"2.0\", \"id\": 1, \"method\": \"tools/call\", \"params\": {\"name\": \"order\"}}";
        for (var boss : List.of(true, false)) {
            var http = new Http(Map.of("MCP-Protocol-Version", "2025-11-25")) {
                public Object context() {
                    return boss ? "boss" : "guest";
                }
            };
            assertEquals(boss, server.answer(list, http).body().contains("order"));
            assertTrue(server.answer(list, http).body().contains("find"));
            var answer = server.answer(order, http).body();
            assertTrue(answer.contains(boss ? "ordered" : "Unknown tool: order"), answer);
        }

        // a condition that fails only hides its own tool
        server.tool("broken", t -> t.availableTo(call -> call.context().hashCode() == 1).handler(call -> McpResult.text("")));
        var records = logged(() -> {
            assertEquals(1, earlier(server, "tools/list", "").getObject("result").getArray("tools").size());
            assertError(-32602, "Unknown tool: broken", earlier(server, "tools/call", "\"name\": \"broken\""));
        });
        assertEquals(2, records.size());
        assertTrue(records.get(0).getMessage().contains("'broken'"));
    }

    @Test
    void testAnswersForSomebodyAreNeverShared() {
        var server = server().cacheListsShared(Duration.ofMinutes(1));
        var list = "{\"jsonrpc\": \"2.0\", \"id\": 7, \"method\": \"tools/list\", \"params\": {" + META + "}}";
        var headers = with(with(CALL_HEADERS, "Mcp-Method", "tools/list"), "Mcp-Name", null);
        assertTrue(server.answer(list, new Http(headers)).body().contains("\"cacheScope\":\"public\""));
        assertTrue(server.answer(list, new Http(with(headers, "Authorization", "Bearer a"))).body().contains("\"cacheScope\":\"private\""));
    }

    @Test
    void testProgressAndLogMessages() {
        var calls = new ArrayList<McpCall>();
        var sent = new ArrayList<Boolean>();
        var server = new McpServer("shop", "1").tool("find", t -> t.input(Json.parseObject("{\"type\": \"object\"}")).handler(call -> {
            calls.add(call);
            sent.add(call.progress(1, 4, "started"));
            sent.add(call.progress(1, 4, "again"));
            sent.add(call.progress(0.5, null));
            sent.add(call.progress(2.5, null));
            sent.add(call.log(McpLogLevel.DEBUG, "l", "detail"));
            sent.add(call.log(McpLogLevel.WARNING, null, Map.of("a", 1)));
            return McpResult.text("");
        }));
        var http = new Http(CALL_HEADERS);
        server.answer(CALL.replace("Capabilities\": {}", "Capabilities\": {}, \"progressToken\": \"t\", \"io.modelcontextprotocol/logLevel\": \"info\""), http);
        assertEquals(List.of(true, false, false, true, false, true), sent);
        assertEquals(List.of(
            "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\",\"params\":{\"progressToken\":\"t\",\"progress\":1,\"total\":4,\"message\":\"started\"}}",
            "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\",\"params\":{\"progressToken\":\"t\",\"progress\":2.5}}",
            "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/message\",\"params\":{\"level\":\"warning\",\"data\":{\"a\":1}}}"), http.sent);
        assertFalse(calls.get(0).progress(3, "after the answer"));
        assertEquals(3, http.sent.size());
        assertThrows(IllegalArgumentException.class, () -> calls.get(0).progress(Double.NaN, ""));

        // the connection is still checked when the progress stays the same
        assertEquals(2, http.checks);

        // nothing is sent that wasn't asked for
        sent.clear();
        var quiet = new Http(CALL_HEADERS);
        server.answer(CALL, quiet);
        assertEquals(List.of(false, false, false, false, false, false), sent);
        assertEquals(List.of(), quiet.sent);
        assertEquals(4, quiet.checks);
        assertFalse(calls.get(1).progress(9, "after the answer"));
        assertEquals(4, quiet.checks);
        assertEquals(2, http.checks);
    }

    @Test
    void testAWaitingHandlerNoticesALostConnection() {
        var http = new Http(CALL_HEADERS);
        var server = new McpServer("shop", "1").tool("find", t -> t.input(Json.parseObject("{\"type\": \"object\"}")).handler(call -> {
            var gone = new CountDownLatch(1);
            call.onCancelled(gone::countDown);
            assertEquals(1, http.checks);
            http.open = false;
            return McpResult.text("" + gone.await(5, TimeUnit.SECONDS));
        }));
        assertNull(server.answer(CALL, http).body());
        assertEquals(2, http.checks);

        // without HTTP, a connection that's gone ends everything anyway
        var local = new Http(Map.of()) {
            @Override
            public boolean isHttp() {
                return false;
            }
        };
        server.tool("quick", t -> t.handler(call -> {
            call.onCancelled(() -> {});
            call.progress(1, "");
            return McpResult.text("");
        }));
        var answer = server.answer(CALL.replace("\"find\"", "\"quick\"").replace("\"text\": \"chair\"", ""), local);
        assertFalse(Json.parseObject(answer.body()).getObject("result").getBoolean("isError"));
        assertEquals(0, local.checks);

        // not when that doesn't mean anything
        var earlier = new Http(Map.of("MCP-Protocol-Version", "2025-11-25"));
        assertReply(200, 0, server.answer("{\"jsonrpc\": \"2.0\", \"id\": 1, \"method\": \"tools/call\", \"params\": {\"name\": \"quick\"}}", earlier));
        assertEquals(0, earlier.checks);
    }

    @Test
    void testALostConnectionCancelsOnlyWithoutAHandshake() {
        var cancelled = new ArrayList<Boolean>();
        var server = new McpServer("shop", "1").tool("find", t -> t.input(Json.parseObject("{\"type\": \"object\"}")).handler(call -> {
            cancelled.add(call.isCancelled());
            assertFalse(call.progress(1, ""));
            cancelled.add(call.isCancelled());
            return McpResult.text("done");
        }));
        var http = new Http(CALL_HEADERS);
        http.open = false;
        assertNull(server.answer(CALL.replace("Capabilities\": {}", "Capabilities\": {}, \"progressToken\": 1"), http).body());
        assertEquals(List.of(false, true), cancelled);

        // also when it didn't ask for progress
        cancelled.clear();
        http = new Http(CALL_HEADERS);
        http.open = false;
        assertNull(server.answer(CALL, http).body());
        assertEquals(List.of(false, true), cancelled);

        cancelled.clear();
        http = new Http(Map.of("MCP-Protocol-Version", "2025-11-25"));
        http.open = false;
        assertReply(200, 0, server.answer("""
            {"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": "find", "_meta": {"progressToken": 1}}}""", http));
        assertEquals(List.of(false, false), cancelled);
        cancelled.clear();
        assertReply(200, 0, server.answer("""
            {"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": "find"}}""", http));
        assertEquals(List.of(false, false), cancelled);
    }
}
