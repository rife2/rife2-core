/*
 * Copyright 2001-2026 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.mcp;

import rife.json.Json;
import rife.json.JsonArray;
import rife.json.JsonObject;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Collectors;

// The part of JSON Schema 2020-12 that tools use. A keyword that isn't
// checked is refused, and what's wrong with a value is told in sentences that
// a model can correct itself with.
class McpSchema {
    private static final int MAX_PROBLEMS = 10;
    private static final String DIALECT = "https://json-schema.org/draft/2020-12/schema";

    private static final Set<String> TYPES = Set.of("string", "integer", "number", "boolean", "object", "array", "null");
    private static final Set<String> DESCRIBING = Set.of(
        "title", "description", "default", "examples", "format", "deprecated", "readOnly", "writeOnly",
        "contentEncoding", "contentMediaType", "$comment");
    private static final Set<String> COUNTS = Set.of(
        "minLength", "maxLength", "minItems", "maxItems", "minProperties", "maxProperties");
    private static final Set<String> NUMBERS = Set.of(
        "minimum", "maximum", "exclusiveMinimum", "exclusiveMaximum", "multipleOf");

    // 'form' is whether the value belongs to another alternative altogether,
    // since its type or one of its fixed values is different
    private record Problem(boolean form, Supplier<String> message) {
    }

    // Only holds what's reported, since a hostile request can have a problem
    // for every few bytes.
    private static class Problems {
        private final List<Problem> first_ = new ArrayList<>();
        private long count_ = 0;
        private boolean form_ = false;

        void add(boolean form, Supplier<String> message) {
            count_ += 1;
            form_ |= form;
            if (first_.size() < MAX_PROBLEMS) {
                first_.add(new Problem(form, message));
            }
        }

        // only for others without a problem about their form
        void addAll(Problems others) {
            others.first_.forEach(p -> add(p.form(), p.message()));
            count_ += others.count_ - others.first_.size();
        }
    }

    private final JsonObject schema_;
    private final String name_;
    private final Map<String, Pattern> patterns_ = new HashMap<>();

    McpSchema(JsonObject schema, String name) {
        schema_ = schema;
        name_ = name;
        prepare(schema, "");
    }

    private IllegalArgumentException refused(String path, String reason) {
        return new IllegalArgumentException((path.isEmpty() ? "" : "At " + path + ", ") + name_ + " " + reason);
    }

    private void prepare(Object schema, String path) {
        if (schema instanceof Boolean && !path.isEmpty()) {
            return;
        }
        if (!(schema instanceof JsonObject object)) {
            throw refused(path, "has to be a JSON object");
        }

        for (var entry : object.entrySet()) {
            var keyword = entry.getKey();
            var value = entry.getValue();
            var at = path.isEmpty() ? keyword : path + "." + keyword;
            if (COUNTS.contains(keyword)) {
                if (!isInteger(value) || decimal(value).signum() < 0) {
                    throw refused(at, "needs a whole number");
                }
            } else if (NUMBERS.contains(keyword)) {
                if (!(value instanceof Number) || ("multipleOf".equals(keyword) && decimal(value).signum() <= 0)) {
                    throw refused(at, "needs a " + ("multipleOf".equals(keyword) ? "positive " : "") + "number");
                }
            } else {
                switch (keyword) {
                    case "type" -> prepareType(value, at);
                    case "properties" -> {
                        if (!(value instanceof JsonObject properties)) {
                            throw refused(at, "needs a JSON object");
                        }
                        properties.forEach((name, property) -> prepare(property, at + "." + name));
                    }
                    case "additionalProperties", "items" -> prepare(value, at);
                    case "required" -> {
                        if (!(value instanceof JsonArray names) || !names.stream().allMatch(String.class::isInstance)) {
                            throw refused(at, "needs a list of names");
                        }
                    }
                    case "enum" -> {
                        if (!(value instanceof JsonArray values) || values.isEmpty()) {
                            throw refused(at, "needs a list of values");
                        }
                    }
                    case "const" -> {
                    }
                    case "uniqueItems" -> {
                        if (!(value instanceof Boolean)) {
                            throw refused(at, "needs true or false");
                        }
                    }
                    case "pattern" -> {
                        if (!(value instanceof String pattern)) {
                            throw refused(at, "needs a regular expression");
                        }
                        try {
                            patterns_.put(pattern, Pattern.compile(endsExactly(pattern)));
                        } catch (PatternSyntaxException e) {
                            throw refused(at, "has an invalid regular expression: " + e.getDescription());
                        }
                    }
                    case "anyOf", "oneOf" -> {
                        if (!(value instanceof JsonArray schemas) || schemas.isEmpty()) {
                            throw refused(at, "needs a list of schemas");
                        }
                        for (var i = 0; i < schemas.size(); ++i) {
                            prepare(schemas.get(i), at + "[" + i + "]");
                        }
                    }
                    case "$schema" -> {
                        if (!path.isEmpty() || !(value instanceof String dialect) || !DIALECT.equals(dialect.replaceFirst("#$", ""))) {
                            throw refused(at, "can only use the JSON Schema dialect " + DIALECT);
                        }
                    }
                    default -> {
                        if (keyword.equals("x-mcp-header")) {
                            throw refused(at, "can't mirror arguments in headers, that isn't supported");
                        }
                        if (!DESCRIBING.contains(keyword) && !keyword.startsWith("x-")) {
                            throw refused(at, "uses the keyword '" + keyword + "', which isn't supported and would never be checked");
                        }
                    }
                }
            }
        }

        if (Boolean.FALSE.equals(object.get("additionalProperties")) && object.get("required") instanceof JsonArray names) {
            for (var name : names) {
                if (!(object.get("properties") instanceof JsonObject properties) || !properties.containsKey(name)) {
                    throw refused(path.isEmpty() ? "required" : path + ".required", "needs '" + name + "', which isn't one of the properties");
                }
            }
        }
    }

    private void prepareType(Object type, String path) {
        var types = type instanceof JsonArray list ? list : List.of(String.valueOf(type));
        if (types.isEmpty() || !types.stream().allMatch(TYPES::contains)) {
            throw refused(path, "has an unknown type");
        }
    }

    // In JSON Schema $ is only the end of the text, in Java it's also the place
    // before a last line break. Where (?m) gives it another meaning, it's kept.
    private static String endsExactly(String pattern) {
        if (pattern.indexOf('$') < 0 || pattern.matches("(?s).*\\(\\?[a-z]*m.*")) {
            return pattern;
        }
        var result = new StringBuilder();
        var brackets = 0;
        for (var i = 0; i < pattern.length(); ++i) {
            var c = pattern.charAt(i);
            if (c == '\\' && i + 1 < pattern.length()) {
                var end = pattern.charAt(i + 1) == 'Q' ? pattern.indexOf("\\E", i) : i;
                end = end < 0 ? pattern.length() : end + 2;
                result.append(pattern, i, end);
                i = end - 1;
                continue;
            }
            if (c == '[') brackets += 1;
            if (c == ']' && brackets > 0) brackets -= 1;
            result.append(c == '$' && brackets == 0 ? "\\z" : String.valueOf(c));
        }
        return result.toString();
    }

    // Adds what's wrong to the problems, and returns the value in which each
    // integer that was written like 3.0 is a long.
    Object check(Object value, String root, List<String> problems) {
        var found = new Problems();
        var checked = check(schema_, value, "", root, found);
        found.first_.forEach(p -> problems.add(p.message().get()));
        if (found.count_ > MAX_PROBLEMS) {
            problems.add("there are " + (found.count_ - MAX_PROBLEMS) + " more problems");
        }
        return checked;
    }

    private Object check(Object rule, Object value, String path, String root, Problems problems) {
        var subject = path.isEmpty() ? root : path;
        if (!(rule instanceof JsonObject schema)) {
            if (Boolean.FALSE.equals(rule)) {
                problems.add(true, () -> subject + " isn't accepted");
            }
            return McpArguments.wrap(value, path);
        }

        if (schema.containsKey("type") && types(schema).stream().noneMatch(t -> isType(value, t))) {
            problems.add(true, () -> subject + " has to be " + expected(schema));
            return value;
        }
        if (schema.containsKey("const") && !same(schema.get("const"), value)) {
            problems.add(true, () -> subject + " has to be " + Json.toString(schema.get("const")));
        }
        if (schema.containsKey("enum") && schema.getArray("enum").stream().noneMatch(v -> same(v, value))) {
            problems.add(true, () -> subject + " has to be " + oneOf(schema.getArray("enum").stream().map(Json::toString).toList()));
        }

        var checked = value;
        if (value instanceof Number) {
            checkNumber(schema, value, subject, problems);
            if (value instanceof Double && isInteger(value) && types(schema).contains("integer") && Math.abs((Double) value) < 0x1p63) {
                checked = ((Double) value).longValue();
            }
        } else if (value instanceof String text) {
            checkText(schema, text, subject, problems);
        } else if (value instanceof JsonArray list) {
            checked = checkList(schema, list, path, subject, root, problems);
        } else if (value instanceof JsonObject object) {
            checked = checkObject(schema, object, path, subject, root, problems);
        }

        for (var keyword : List.of("anyOf", "oneOf")) {
            if (schema.containsKey(keyword)) {
                checked = checkForms(schema.getArray(keyword), "oneOf".equals(keyword), checked, path, subject, root, problems);
            }
        }
        return checked;
    }

    private static void checkNumber(JsonObject schema, Object value, String subject, Problems problems) {
        var number = decimal(value);
        var minimum = schema.get("minimum");
        var maximum = schema.get("maximum");
        if (minimum != null && maximum != null && (number.compareTo(decimal(minimum)) < 0 || number.compareTo(decimal(maximum)) > 0)) {
            problems.add(false, () -> subject + " has to be from " + minimum + " to " + maximum);
        } else if (minimum != null && number.compareTo(decimal(minimum)) < 0) {
            problems.add(false, () -> subject + " has to be at least " + minimum);
        } else if (maximum != null && number.compareTo(decimal(maximum)) > 0) {
            problems.add(false, () -> subject + " can be at most " + maximum);
        }
        var above = schema.get("exclusiveMinimum");
        if (above != null && number.compareTo(decimal(above)) <= 0) {
            problems.add(false, () -> subject + " has to be more than " + above);
        }
        var below = schema.get("exclusiveMaximum");
        if (below != null && number.compareTo(decimal(below)) >= 0) {
            problems.add(false, () -> subject + " has to be less than " + below);
        }
        var multiple = schema.get("multipleOf");
        if (multiple != null && !isMultiple(number, decimal(multiple))) {
            problems.add(false, () -> subject + " has to be a multiple of " + multiple);
        }
    }

    // a remainder with a very large exponent would take forever to calculate
    private static boolean isMultiple(BigDecimal number, BigDecimal multiple) {
        if (Math.abs((long) number.scale() - multiple.scale()) > 400) {
            return number.signum() == 0;
        }
        return number.remainder(multiple).signum() == 0;
    }

    private void checkText(JsonObject schema, String text, String subject, Problems problems) {
        var length = text.codePointCount(0, text.length());
        if (schema.containsKey("minLength") && length < schema.getLong("minLength")) {
            problems.add(false, () -> subject + (schema.getLong("minLength") == 1 ? " can't be empty" : " has to have at least " + schema.getLong("minLength") + " characters"));
        }
        if (schema.containsKey("maxLength") && length > schema.getLong("maxLength")) {
            problems.add(false, () -> subject + " can have at most " + schema.getLong("maxLength") + " characters");
        }
        if (schema.get("pattern") instanceof String pattern && !patterns_.get(pattern).matcher(text).find()) {
            problems.add(false, () -> subject + " has to match the regular expression " + pattern +
                                     (schema.get("description") instanceof String description ? " (" + description + ")" : ""));
        }
    }

    private Object checkList(JsonObject schema, JsonArray list, String path, String subject, String root, Problems problems) {
        var fewer = schema.containsKey("minItems") && list.size() < schema.getLong("minItems");
        var more = schema.containsKey("maxItems") && list.size() > schema.getLong("maxItems");
        if (fewer || more) {
            problems.add(false, () -> subject + " has to be " + expected(schema, "array"));
        }
        if (Boolean.TRUE.equals(schema.get("uniqueItems"))) {
            // comparing each with all the others would take minutes for a long list
            var seen = new HashSet<String>();
            if (!list.stream().allMatch(item -> seen.add(canonical(item)))) {
                problems.add(false, () -> subject + " can't have the same value twice");
            }
        }
        if (!schema.containsKey("items")) {
            return McpArguments.wrap(list, path);
        }
        var checked = new McpArguments.Items(path.isEmpty() ? root : path);
        for (var i = 0; i < list.size(); ++i) {
            checked.append(check(schema.get("items"), list.get(i), (path.isEmpty() ? root : path) + "[" + i + "]", root, problems));
        }
        return checked;
    }

    private Object checkObject(JsonObject schema, JsonObject object, String path, String subject, String root, Problems problems) {
        if (schema.get("required") instanceof JsonArray required) {
            for (var name : required) {
                if (!object.containsKey(name)) {
                    problems.add(false, () -> within(path, (String) name) + " is required");
                }
            }
        }
        if (schema.containsKey("minProperties") && object.size() < schema.getLong("minProperties")) {
            problems.add(false, () -> subject + " can't have fewer than " + count(schema.getLong("minProperties"), "property", "properties"));
        }
        if (schema.containsKey("maxProperties") && object.size() > schema.getLong("maxProperties")) {
            problems.add(false, () -> subject + " can't have more than " + count(schema.getLong("maxProperties"), "property", "properties"));
        }

        var properties = schema.get("properties") instanceof JsonObject p ? p : new JsonObject();
        var additional = schema.containsKey("additionalProperties") ? schema.get("additionalProperties") : Boolean.TRUE;
        var checked = new McpArguments.Members(path);
        for (var entry : object.entrySet()) {
            var name = entry.getKey();
            if (properties.containsKey(name)) {
                checked.set(name, check(properties.get(name), entry.getValue(), within(path, name), root, problems));
            } else if (Boolean.FALSE.equals(additional)) {
                var accepts = properties.isEmpty() ? "nothing" : and(List.copyOf(properties.keySet()));
                problems.add(true, () -> "unknown " + (path.isEmpty() ? "argument" : "property") + " '" + name + "'" +
                                         (path.isEmpty() ? ", accepted: " : " in " + path + ", accepted: ") + accepts);
            } else {
                checked.set(name, check(additional, entry.getValue(), within(path, name), root, problems));
            }
        }
        return checked;
    }

    // When each form has another fixed text for the same property, like the name
    // of an operation, then that alone decides which one is meant. Returns its
    // index, -1 when it's none of them, and null without such a property.
    private static Integer chooseForm(JsonArray forms, Object value, String path, Problems problems) {
        if (!(value instanceof JsonObject object) || forms.size() < 2 ||
            !(forms.get(0) instanceof JsonObject first) || !(first.get("properties") instanceof JsonObject candidates)) {
            return null;
        }
        for (var name : candidates.keySet()) {
            var texts = new ArrayList<String>();
            for (var form : forms) {
                var text = fixedText(form, name);
                if (text != null && !texts.contains(text)) {
                    texts.add(text);
                }
            }
            if (texts.size() == forms.size()) {
                var index = object.get(name) instanceof String text ? texts.indexOf(text) : -1;
                if (index < 0) {
                    problems.add(true, () -> within(path, name) + " has to be " + oneOf(texts.stream().map(Json::toString).toList()));
                }
                return index;
            }
        }
        return null;
    }

    // null when the form doesn't require a single text for the property
    private static String fixedText(Object form, String name) {
        if (form instanceof JsonObject object &&
            object.get("required") instanceof JsonArray required && required.contains(name) &&
            object.get("properties") instanceof JsonObject properties &&
            properties.get(name) instanceof JsonObject property) {
            if (property.get("const") instanceof String text) {
                return text;
            }
            if (property.get("enum") instanceof JsonArray values && values.size() == 1 && values.get(0) instanceof String text) {
                return text;
            }
        }
        return null;
    }

    private Object checkForms(JsonArray forms, boolean onlyOne, Object value, String path, String subject, String root, Problems problems) {
        var chosen = chooseForm(forms, value, path, problems);
        if (chosen != null) {
            return chosen < 0 ? value : check(forms.get(chosen), value, path, root, problems);
        }

        Object result = null;
        var matches = 0;
        var candidates = new ArrayList<Problems>();
        var all = new ArrayList<Problems>();
        for (var form : forms) {
            var found = new Problems();
            var checked = check(form, value, path, root, found);
            if (found.count_ == 0) {
                if (matches == 0) {
                    result = checked;
                }
                matches += 1;
                if (!onlyOne) {
                    return result;
                }
            } else {
                all.add(found);
                if (!found.form_) {
                    candidates.add(found);
                }
            }
        }
        if (matches == 1) {
            return result;
        }

        if (matches > 1) {
            problems.add(false, () -> subject + " matches more than one of the forms it can have");
        } else if (candidates.size() == 1) {
            // the one that was meant
            problems.addAll(candidates.get(0));
        } else if (forms.stream().allMatch(f -> f instanceof JsonObject o && o.containsKey("type")) &&
                   forms.stream().noneMatch(f -> types((JsonObject) f).stream().anyMatch(t -> isType(value, t)))) {
            problems.add(true, () -> subject + " has to be " + or(forms.stream().map(f -> expected((JsonObject) f)).distinct().toList()));
        } else {
            problems.add(false, () -> subject + " doesn't have one of the forms it can have: " +
                                     or(all.stream().map(f -> f.first_.get(0).message().get()).distinct().toList()));
        }
        return value;
    }

    private static List<String> types(JsonObject schema) {
        var type = schema.get("type");
        if (type instanceof JsonArray types) {
            return types.stream().map(String::valueOf).toList();
        }
        return type == null ? List.of() : List.of((String) type);
    }

    private static boolean isType(Object value, String type) {
        return switch (type) {
            case "string" -> value instanceof String;
            case "integer" -> isInteger(value);
            case "number" -> value instanceof Number;
            case "boolean" -> value instanceof Boolean;
            case "object" -> value instanceof JsonObject;
            case "array" -> value instanceof JsonArray;
            default -> value == null;
        };
    }

    private static boolean isInteger(Object value) {
        return value instanceof Long || (value instanceof Double number && number == Math.rint(number));
    }

    private static BigDecimal decimal(Object number) {
        return number instanceof Double value ? BigDecimal.valueOf(value) : new BigDecimal(number.toString());
    }

    private static boolean same(Object a, Object b) {
        return canonical(a).equals(canonical(b));
    }

    // 1 and 1.0 are the same in JSON, and so are objects in another order
    private static String canonical(Object value) {
        if (value instanceof Number) {
            var number = decimal(value);
            return number.signum() == 0 ? "0" : number.stripTrailingZeros().toString();
        }
        if (value instanceof JsonArray list) {
            return list.stream().map(McpSchema::canonical).collect(Collectors.joining(",", "[", "]"));
        }
        if (value instanceof JsonObject object) {
            return new TreeMap<>(object).entrySet().stream()
                .map(e -> Json.toString(e.getKey()) + ":" + canonical(e.getValue()))
                .collect(Collectors.joining(",", "{", "}"));
        }
        return Json.toString(value);
    }

    private static String expected(JsonObject schema) {
        return or(types(schema).stream().map(t -> expected(schema, t)).toList());
    }

    private static String expected(JsonObject schema, String type) {
        return switch (type) {
            case "string" -> "a text";
            case "integer" -> "a whole number";
            case "number" -> "a number";
            case "boolean" -> "true or false";
            case "object" -> "an object";
            case "array" -> {
                var items = schema.get("items") instanceof JsonObject i ? plural(types(i)) : "items";
                var least = schema.get("minItems");
                var most = schema.get("maxItems");
                if (least != null && most != null) {
                    yield same(least, most) ? "a list of " + least + " " + items : "a list of " + least + " to " + most + " " + items;
                }
                if (least != null) {
                    yield "a list of at least " + least + " " + items;
                }
                yield most != null ? "a list of at most " + most + " " + items : "a list of " + items;
            }
            default -> "null";
        };
    }

    private static String plural(List<String> types) {
        if (types.size() != 1) {
            return "items";
        }
        return switch (types.get(0)) {
            case "string" -> "texts";
            case "integer" -> "whole numbers";
            case "number" -> "numbers";
            case "object" -> "objects";
            case "array" -> "lists";
            default -> "items";
        };
    }

    static String within(String path, String name) {
        return path.isEmpty() ? name : path + "." + name;
    }

    private static String count(long count, String one, String many) {
        return count + " " + (count == 1 ? one : many);
    }

    private static String oneOf(List<String> values) {
        return values.size() == 1 ? values.get(0) : "one of " + or(values);
    }

    private static String or(List<String> parts) {
        return join(parts, " or ");
    }

    private static String and(List<String> parts) {
        return join(parts, " and ");
    }

    private static String join(List<String> parts, String last) {
        if (parts.size() < 2) {
            return String.join("", parts);
        }
        return String.join(", ", parts.subList(0, parts.size() - 1)) + last + parts.get(parts.size() - 1);
    }
}
