/*
 * Copyright 2001-2026 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.mcp;

import org.junit.jupiter.api.Test;
import rife.json.Json;
import rife.json.JsonObject;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class TestMcpSchema {
    private static List<String> problems(String schema, String value) {
        var problems = new ArrayList<String>();
        new McpSchema(Json.parseObject(schema), "the schema").check(Json.parse(value), "the arguments", problems);
        return problems;
    }

    private static void accepts(String schema, String... values) {
        for (var value : values) {
            assertEquals(List.of(), problems(schema, value), value);
        }
    }

    private static void refuses(String schema, String value, String... problems) {
        assertEquals(List.of(problems), problems(schema, value));
    }

    private static String property(String schema) {
        return "{\"type\": \"object\", \"properties\": {\"x\": " + schema + "}}";
    }

    @Test
    void testTypes() {
        refuses(property("{\"type\": \"string\"}"), "{\"x\": 1}", "x has to be a text");
        refuses(property("{\"type\": \"integer\"}"), "{\"x\": 1.5}", "x has to be a whole number");
        refuses(property("{\"type\": \"integer\"}"), "{\"x\": \"1\"}", "x has to be a whole number");
        refuses(property("{\"type\": \"number\"}"), "{\"x\": true}", "x has to be a number");
        refuses(property("{\"type\": \"boolean\"}"), "{\"x\": \"true\"}", "x has to be true or false");
        refuses(property("{\"type\": \"object\"}"), "{\"x\": []}", "x has to be an object");
        refuses(property("{\"type\": \"array\"}"), "{\"x\": {}}", "x has to be a list of items");
        refuses(property("{\"type\": \"null\"}"), "{\"x\": 0}", "x has to be null");
        refuses(property("{\"type\": \"string\"}"), "{\"x\": null}", "x has to be a text");
        refuses(property("{\"type\": [\"string\", \"null\"]}"), "{\"x\": 1}", "x has to be a text or null");
        accepts(property("{\"type\": [\"string\", \"null\"]}"), "{\"x\": null}", "{\"x\": \"a\"}", "{}");
        accepts(property("{\"type\": \"number\"}"), "{\"x\": 1}", "{\"x\": 1.5}");
        accepts(property("true"), "{\"x\": 1}");
        refuses(property("false"), "{\"x\": 1}", "x isn't accepted");
    }

    @Test
    void testAWholeNumberWithAFractionBecomesALong() {
        var schema = new McpSchema(Json.parseObject("""
            {"type": "object", "properties": {
              "whole": {"type": "integer"}, "number": {"type": "number"},
              "list": {"type": "array", "items": {"anyOf": [{"type": "integer"}, {"type": "string"}]}}}}"""), "the schema");
        var problems = new ArrayList<String>();
        var checked = (JsonObject) schema.check(Json.parse("{\"whole\": 3.0, \"number\": 3.0, \"list\": [4.0, \"a\"], \"more\": 5.0}"), "", problems);
        assertEquals(List.of(), problems);
        assertEquals(3L, checked.get("whole"));
        assertEquals(3.0, checked.get("number"));
        assertEquals(4L, checked.getArray("list").get(0));
        assertEquals(5.0, checked.get("more"));
    }

    @Test
    void testNumbers() {
        refuses(property("{\"minimum\": 1, \"maximum\": 50}"), "{\"x\": 51}", "x has to be from 1 to 50");
        refuses(property("{\"minimum\": 1}"), "{\"x\": 0.5}", "x has to be at least 1");
        refuses(property("{\"maximum\": 1.5}"), "{\"x\": 2}", "x can be at most 1.5");
        refuses(property("{\"exclusiveMinimum\": 1}"), "{\"x\": 1.0}", "x has to be more than 1");
        refuses(property("{\"exclusiveMaximum\": 1}"), "{\"x\": 1}", "x has to be less than 1");
        refuses(property("{\"multipleOf\": 0.05}"), "{\"x\": 0.12}", "x has to be a multiple of 0.05");
        accepts(property("{\"multipleOf\": 0.05}"), "{\"x\": 0.15}", "{\"x\": 1}", "{\"x\": 0}");
        accepts(property("{\"minimum\": 1, \"maximum\": 50}"), "{\"x\": 1}", "{\"x\": 50}", "{\"x\": \"text\"}");
        // more digits than a double has
        refuses(property("{\"maximum\": 9007199254740992}"), "{\"x\": 9007199254740993}", "x can be at most 9007199254740992");
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> problems(property("{\"multipleOf\": 1e-300}"), "{\"x\": 1e300}"));
    }

    @Test
    void testTexts() {
        refuses(property("{\"minLength\": 1}"), "{\"x\": \"\"}", "x can't be empty");
        refuses(property("{\"minLength\": 3}"), "{\"x\": \"ab\"}", "x has to have at least 3 characters");
        refuses(property("{\"maxLength\": 1}"), "{\"x\": \"ab\"}", "x can have at most 1 characters");
        // one character that Java stores as two
        accepts(property("{\"maxLength\": 1}"), "{\"x\": \"\ud83d\ude00\"}");
        refuses(property("{\"pattern\": \"^[A-Z]+$\"}"), "{\"x\": \"Ab\"}", "x has to match the regular expression ^[A-Z]+$");
        accepts(property("{\"pattern\": \"[0-9]\"}"), "{\"x\": \"room 7\"}", "{\"x\": 7}");
    }

    @Test
    void testLists() {
        var cell = property("{\"type\": \"array\", \"items\": {\"type\": \"integer\"}, \"minItems\": 2, \"maxItems\": 2}");
        accepts(cell, "{\"x\": [1, 2]}");
        refuses(cell, "{\"x\": [1]}", "x has to be a list of 2 whole numbers");
        refuses(cell, "{\"x\": 5}", "x has to be a list of 2 whole numbers");
        refuses(cell, "{\"x\": [1, \"b\"]}", "x[1] has to be a whole number");
        refuses(property("{\"minItems\": 1}"), "{\"x\": []}", "x has to be a list of at least 1 items");
        refuses(property("{\"maxItems\": 1}"), "{\"x\": [1, 2]}", "x has to be a list of at most 1 items");
        refuses(property("{\"minItems\": 1, \"maxItems\": 3}"), "{\"x\": []}", "x has to be a list of 1 to 3 items");
        refuses(property("{\"uniqueItems\": true}"), "{\"x\": [{\"a\": 1, \"b\": 2}, {\"b\": 2, \"a\": 1.0}]}", "x can't have the same value twice");
        accepts(property("{\"uniqueItems\": true}"), "{\"x\": [1, \"1\", [1], true, null]}");
    }

    @Test
    void testALongListOfUniqueItemsIsCheckedQuickly() {
        var list = new StringBuilder("{\"x\": [0");
        for (var i = 1; i < 100_000; ++i) {
            list.append(',').append(i);
        }
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> accepts(property("{\"uniqueItems\": true}"), list + "]}"));
    }

    @Test
    void testObjects() {
        var schema = """
            {"type": "object", "required": ["name", "size"], "additionalProperties": false, "properties": {
              "name": {"type": "string"}, "size": {"type": "integer"},
              "options": {"type": "object", "required": ["kind"], "additionalProperties": false, "properties": {"kind": {"type": "string"}}},
              "labels": {"type": "object", "additionalProperties": {"type": "string"}}}}""";
        accepts(schema, "{\"name\": \"a\", \"size\": 1, \"options\": {\"kind\": \"b\"}, \"labels\": {\"c\": \"d\"}}");
        refuses(schema, "{}", "name is required", "size is required");
        refuses(schema, "{\"name\": \"a\", \"size\": 1, \"amount\": 2}", "unknown argument 'amount', accepted: name, size, options and labels");
        refuses(schema, "{\"name\": \"a\", \"size\": 1, \"options\": {\"type\": 2}}", "options.kind is required", "unknown property 'type' in options, accepted: kind");
        refuses(schema, "{\"name\": \"a\", \"size\": 1, \"labels\": {\"c\": 1}}", "labels.c has to be a text");
        refuses("{\"type\": \"object\", \"additionalProperties\": false}", "{\"a\": 1}", "unknown argument 'a', accepted: nothing");
        refuses(property("{\"minProperties\": 1}"), "{\"x\": {}}", "x can't have fewer than 1 property");
        refuses(property("{\"maxProperties\": 0}"), "{\"x\": {\"a\": 1}}", "x can't have more than 0 properties");
        refuses("{\"type\": \"object\", \"minProperties\": 1}", "{}", "the arguments can't have fewer than 1 property");
    }

    @Test
    void testFixedValues() {
        refuses(property("{\"enum\": [\"fdm\", \"resin\", 3]}"), "{\"x\": \"wood\"}", "x has to be one of \"fdm\", \"resin\" or 3");
        accepts(property("{\"enum\": [\"fdm\", 3, null]}"), "{\"x\": 3.0}", "{\"x\": null}", "{\"x\": \"fdm\"}");
        refuses(property("{\"const\": \"a\"}"), "{\"x\": \"b\"}", "x has to be \"a\"");
        accepts(property("{\"const\": [1, {\"a\": 2}]}"), "{\"x\": [1.0, {\"a\": 2}]}");
        accepts(property("{\"const\": null}"), "{\"x\": null}");
        refuses(property("{\"const\": null}"), "{\"x\": 0}", "x has to be null");
    }

    @Test
    void testForms() {
        var start = property("{\"anyOf\": [{\"type\": \"string\"}, {\"type\": \"array\", \"items\": {\"type\": \"integer\"}, \"minItems\": 2, \"maxItems\": 2}]}");
        accepts(start, "{\"x\": \"hall\"}", "{\"x\": [1, 2]}");
        refuses(start, "{\"x\": true}", "x has to be a text or a list of 2 whole numbers");
        // it's told about the form that it tried
        refuses(start, "{\"x\": [1, 2, 3]}", "x has to be a list of 2 whole numbers");

        var step = property("""
            {"oneOf": [
              {"type": "object", "required": ["do", "size"], "properties": {"do": {"const": "room"}, "size": {"type": "integer"}}},
              {"type": "object", "required": ["do", "side"], "properties": {"do": {"const": "door"}, "side": {"type": "string"}}}]}""");
        accepts(step, "{\"x\": {\"do\": \"room\", \"size\": 1}}");
        refuses(step, "{\"x\": {\"do\": \"door\"}}", "x.side is required");
        refuses(step, "{\"x\": {\"do\": \"hole\", \"size\": 1, \"side\": \"N\"}}", "x.do has to be one of \"room\" or \"door\"");
        // only the one that's meant counts, also when something else is wrong
        refuses(step, "{\"x\": {\"do\": \"room\", \"size\": \"1\"}}", "x.size has to be a whole number");
        refuses(step, "{\"x\": {\"size\": 1}}", "x.do has to be one of \"room\" or \"door\"");
        refuses(step.replace("\"const\": \"door\"", "\"enum\": [\"door\"]"), "{\"x\": {\"do\": \"door\", \"side\": 1}}", "x.side has to be a text");
        refuses(step.replace("oneOf", "anyOf"), "{\"x\": {\"do\": \"room\", \"size\": \"1\"}}", "x.size has to be a whole number");
        refuses(step, "{\"x\": 1}", "x has to be an object");
        // not when a form can do without it, or when two have the same one
        accepts(step.replace("\"do\", \"side\"", "\"side\""), "{\"x\": {\"side\": \"N\"}}");
        accepts(step.replace("\"door\"", "\"room\""), "{\"x\": {\"do\": \"room\", \"side\": \"N\"}}");

        refuses(property("{\"oneOf\": [{\"type\": \"integer\"}, {\"type\": \"number\"}]}"), "{\"x\": 1}", "x matches more than one of the forms it can have");
        accepts(property("{\"anyOf\": [{\"type\": \"integer\"}, {\"type\": \"number\"}]}"), "{\"x\": 1}");
    }

    @Test
    void testManyProblemsAreCut() {
        var problems = problems("{\"type\": \"object\", \"additionalProperties\": {\"type\": \"string\"}}",
            "{\"a\":1,\"b\":1,\"c\":1,\"d\":1,\"e\":1,\"f\":1,\"g\":1,\"h\":1,\"i\":1,\"j\":1,\"k\":1,\"l\":1}");
        assertEquals(11, problems.size());
        assertEquals("there are 2 more problems", problems.get(10));
    }

    private static void refusesSchema(String schema, String message) {
        assertEquals(message, assertThrows(IllegalArgumentException.class, () -> new McpSchema(Json.parseObject(schema), "the schema")).getMessage());
    }

    @Test
    void testKeywordsThatWouldNotBeCheckedAreRefused() {
        refusesSchema("{\"$ref\": \"#/$defs/a\"}", "At $ref, the schema uses the keyword '$ref', which isn't supported and would never be checked");
        refusesSchema(property("{\"allOf\": []}"), "At properties.x.allOf, the schema uses the keyword 'allOf', which isn't supported and would never be checked");
        refusesSchema(property("{\"type\": \"array\", \"items\": {\"not\": {}}}"), "At properties.x.items.not, the schema uses the keyword 'not', which isn't supported and would never be checked");
        refusesSchema(property("{\"anyOf\": [{\"if\": {}}]}"), "At properties.x.anyOf[0].if, the schema uses the keyword 'if', which isn't supported and would never be checked");
        refusesSchema("{\"additionalProperties\": {\"minimun\": 1}}", "At additionalProperties.minimun, the schema uses the keyword 'minimun', which isn't supported and would never be checked");
        refusesSchema(property("{\"x-mcp-header\": \"Region\"}"), "At properties.x.x-mcp-header, the schema can't mirror arguments in headers, that isn't supported");
        refusesSchema("{\"$schema\": \"http://json-schema.org/draft-07/schema#\"}", "At $schema, the schema can only use the JSON Schema dialect https://json-schema.org/draft/2020-12/schema");
    }

    @Test
    void testOnlyTheProblemsThatAreReportedAreKept() {
        // built in full, the messages would be 2 GB
        var schema = "{\"type\": \"array\", \"items\": {\"type\": \"string\", \"pattern\": \"^a$\", \"description\": \"" + "x".repeat(10_000) + "\"}}";
        var found = problems(schema, "[" + "\"\",".repeat(199_999) + "\"\"]");
        assertEquals(11, found.size());
        assertEquals("there are 199990 more problems", found.get(10));

        // also those of the form that was meant
        found = problems("{\"anyOf\": [{\"type\": \"string\"}, " + schema + "]}", "[" + "\"\",".repeat(19) + "\"\"]");
        assertEquals("there are 10 more problems", found.get(10));

        // a wrong type after the first ten still means that it's another form
        found = problems("{\"anyOf\": [{\"type\": \"string\"}, " + schema + "]}", "[" + "\"\",".repeat(19) + "1]");
        assertEquals(1, found.size());
    }

    @Test
    void testTheEndOfAPattern() {
        accepts("{\"pattern\": \"^a$\"}", "\"a\"");
        refuses("{\"pattern\": \"^a$\"}", "\"a\\n\"", "the arguments has to match the regular expression ^a$");
        accepts("{\"pattern\": \"^[$a]+$|^(b$|c)\"}", "\"a$\"", "\"b\"", "\"cd\"");
        refuses("{\"pattern\": \"^(b$|c$)\"}", "\"b\\n\"", "the arguments has to match the regular expression ^(b$|c$)");
        refuses("{\"pattern\": \"^[a]$\"}", "\"a\\n\"", "the arguments has to match the regular expression ^[a]$");
        accepts("{\"pattern\": \"^\\\\$5$\"}", "\"$5\"");
        accepts("{\"pattern\": \"^\\\\Q$5\\\\E$\"}", "\"$5\"");
        refuses("{\"pattern\": \"^\\\\Q$5\\\\E$\"}", "\"$5\\n\"", "the arguments has to match the regular expression ^\\Q$5\\E$");
        accepts("{\"pattern\": \"(?m)^a$\"}", "\"b\\na\\nc\"");
    }

    @Test
    void testThePatternIsExplained() {
        refuses(property("{\"pattern\": \"^a$\", \"description\": \"An a\"}"), "{\"x\": \"b\"}", "x has to match the regular expression ^a$ (An a)");
        refuses(property("{\"pattern\": \"^a$\"}"), "{\"x\": \"b\"}", "x has to match the regular expression ^a$");
    }

    @Test
    void testMistakesInASchemaAreRefused() {
        refusesSchema("{\"type\": \"text\"}", "At type, the schema has an unknown type");
        refusesSchema("{\"type\": []}", "At type, the schema has an unknown type");
        refusesSchema(property("{\"pattern\": \"(\"}"), "At properties.x.pattern, the schema has an invalid regular expression: Unclosed group");
        refusesSchema(property("{\"minLength\": -1}"), "At properties.x.minLength, the schema needs a whole number");
        refusesSchema(property("{\"minimum\": \"1\"}"), "At properties.x.minimum, the schema needs a number");
        refusesSchema(property("{\"multipleOf\": 0}"), "At properties.x.multipleOf, the schema needs a positive number");
        refusesSchema(property("{\"enum\": []}"), "At properties.x.enum, the schema needs a list of values");
        refusesSchema("{\"required\": \"x\"}", "At required, the schema needs a list of names");
        refusesSchema("{\"required\": [\"x\"], \"additionalProperties\": false}", "At required, the schema needs 'x', which isn't one of the properties");
        refusesSchema(property("{\"required\": [\"a\", \"b\"], \"additionalProperties\": false, \"properties\": {\"a\": true}}"), "At properties.x.required, the schema needs 'b', which isn't one of the properties");
        refusesSchema("{\"properties\": []}", "At properties, the schema needs a JSON object");
        refusesSchema(property("\"string\""), "At properties.x, the schema has to be a JSON object");
    }

    @Test
    void testKeywordsThatDescribeArePassedOn() {
        accepts("""
            {"$schema": "https://json-schema.org/draft/2020-12/schema", "$comment": "c", "title": "t", "description": "d", "type": "object",
             "properties": {"x": {"format": "email", "default": 1, "examples": [1], "deprecated": true, "x-order": 1}}}""", "{\"x\": \"no email\"}");
    }
}
