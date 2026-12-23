/*
 * Copyright 2001-2026 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.mcp;

import rife.json.JsonArray;
import rife.json.JsonObject;

import java.io.Serial;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Date;
import java.util.function.Supplier;

// The objects and lists inside the arguments of a call. What the schema lets
// through can still not be what the handler asks for. A number that doesn't fit
// would otherwise silently become another one, which can be the id of something
// else, and a date that doesn't exist would be an internal error.
class McpArguments {
    // its message is for the model
    static class Refused extends RuntimeException {
        @Serial private static final long serialVersionUID = 6102348837516604278L;

        Refused(String message) {
            super(message);
        }
    }

    private McpArguments() {
    }

    // for the parts that the schema says nothing about
    static Object wrap(Object value, String path) {
        if (value instanceof JsonObject object) {
            var members = new Members(path);
            object.forEach((name, member) -> members.set(name, wrap(member, McpSchema.within(path, name))));
            return members;
        }
        if (value instanceof JsonArray list) {
            var items = new Items(path);
            for (var i = 0; i < list.size(); ++i) {
                items.append(wrap(list.get(i), path + "[" + i + "]"));
            }
            return items;
        }
        return value;
    }

    private static void checkWhole(Object value, String path) {
        if (value instanceof Double number && number != Math.rint(number)) {
            throw new Refused(path + " has to be a whole number");
        }
    }

    private static void checkBoolean(Object value, String path) {
        if (value != null && !(value instanceof Boolean) && !"true".equals(value) && !"false".equals(value)) {
            throw new Refused(path + " has to be true or false");
        }
    }

    private static void checkInt(Object value, String path) {
        checkWhole(value, path);
        if (value instanceof Number number && Math.abs(number.doubleValue()) >= 1L << 31 && number.doubleValue() != Integer.MIN_VALUE) {
            throw new Refused(path + " has to be from " + Integer.MIN_VALUE + " to " + Integer.MAX_VALUE);
        }
    }

    private static void checkLong(Object value, String path) {
        checkWhole(value, path);
        if (value instanceof Double number && Math.abs(number) >= 0x1p63) {
            throw new Refused(path + " has to be from " + Long.MIN_VALUE + " to " + Long.MAX_VALUE);
        }
    }

    private static <T> T convert(String path, String description, Supplier<T> conversion) {
        try {
            return conversion.get();
        } catch (IllegalArgumentException | ClassCastException e) {
            throw new Refused(path + " isn't a valid " + description);
        }
    }

    static class Members extends JsonObject {
        @Serial private static final long serialVersionUID = 1862093347718205516L;

        private final String path_;

        Members(String path) {
            path_ = path;
        }

        @Override
        public JsonObject getObject(String name) {
            return convert(McpSchema.within(path_, name), "object", () -> super.getObject(name));
        }

        @Override
        public JsonArray getArray(String name) {
            return convert(McpSchema.within(path_, name), "list", () -> super.getArray(name));
        }

        @Override
        public boolean getBoolean(String name, boolean defaultValue) {
            checkBoolean(get(name), McpSchema.within(path_, name));
            return super.getBoolean(name, defaultValue);
        }

        @Override
        public int getInt(String name, int defaultValue) {
            checkInt(get(name), McpSchema.within(path_, name));
            return convert(McpSchema.within(path_, name), "whole number", () -> super.getInt(name, defaultValue));
        }

        @Override
        public long getLong(String name, long defaultValue) {
            checkLong(get(name), McpSchema.within(path_, name));
            return convert(McpSchema.within(path_, name), "whole number", () -> super.getLong(name, defaultValue));
        }

        @Override
        public double getDouble(String name, double defaultValue) {
            return convert(McpSchema.within(path_, name), "number", () -> super.getDouble(name, defaultValue));
        }

        @Override
        public Date getDate(String name) {
            return convert(McpSchema.within(path_, name), "date and time", () -> super.getDate(name));
        }

        @Override
        public Instant getInstant(String name) {
            return convert(McpSchema.within(path_, name), "date and time", () -> super.getInstant(name));
        }

        @Override
        public LocalDate getLocalDate(String name) {
            return convert(McpSchema.within(path_, name), "date", () -> super.getLocalDate(name));
        }

        @Override
        public LocalDateTime getLocalDateTime(String name) {
            return convert(McpSchema.within(path_, name), "date and time", () -> super.getLocalDateTime(name));
        }

        @Override
        public LocalTime getLocalTime(String name) {
            return convert(McpSchema.within(path_, name), "time", () -> super.getLocalTime(name));
        }
    }

    static class Items extends JsonArray {
        @Serial private static final long serialVersionUID = 7730915426611938402L;

        private final String path_;

        Items(String path) {
            path_ = path;
        }

        @Override
        public JsonObject getObject(int index) {
            return convert(path_ + "[" + index + "]", "object", () -> super.getObject(index));
        }

        @Override
        public JsonArray getArray(int index) {
            return convert(path_ + "[" + index + "]", "list", () -> super.getArray(index));
        }

        @Override
        public boolean getBoolean(int index) {
            checkBoolean(get(index), path_ + "[" + index + "]");
            return super.getBoolean(index);
        }

        @Override
        public int getInt(int index) {
            checkInt(get(index), path_ + "[" + index + "]");
            return convert(path_ + "[" + index + "]", "whole number", () -> super.getInt(index));
        }

        @Override
        public long getLong(int index) {
            checkLong(get(index), path_ + "[" + index + "]");
            return convert(path_ + "[" + index + "]", "whole number", () -> super.getLong(index));
        }

        @Override
        public double getDouble(int index) {
            return convert(path_ + "[" + index + "]", "number", () -> super.getDouble(index));
        }

        @Override
        public Date getDate(int index) {
            return convert(path_ + "[" + index + "]", "date and time", () -> super.getDate(index));
        }

        @Override
        public Instant getInstant(int index) {
            return convert(path_ + "[" + index + "]", "date and time", () -> super.getInstant(index));
        }

        @Override
        public LocalDate getLocalDate(int index) {
            return convert(path_ + "[" + index + "]", "date", () -> super.getLocalDate(index));
        }

        @Override
        public LocalDateTime getLocalDateTime(int index) {
            return convert(path_ + "[" + index + "]", "date and time", () -> super.getLocalDateTime(index));
        }

        @Override
        public LocalTime getLocalTime(int index) {
            return convert(path_ + "[" + index + "]", "time", () -> super.getLocalTime(index));
        }
    }
}
