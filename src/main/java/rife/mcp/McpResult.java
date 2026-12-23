/*
 * Copyright 2001-2026 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.mcp;

import rife.json.Json;
import rife.json.JsonArray;
import rife.json.JsonObject;

import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * The result of a tool call.
 * <p>The model reads the text. A structured result also gives the client the
 * JSON value itself, which has to match the output schema of the tool when it
 * has one.
 *
 * @since 1.11.0
 */
public class McpResult {
    private static final Map<String, List<String>> REQUIRED = Map.of(
        "text", List.of("text"),
        "image", List.of("data", "mimeType"),
        "audio", List.of("data", "mimeType"),
        "resource", List.of("resource"),
        "resource_link", List.of("uri", "name"));

    private final JsonArray content_ = new JsonArray();
    private final boolean isStructured_;
    private final Object structured_;
    private boolean failed_ = false;

    private McpResult(boolean isStructured, Object structured, String text) {
        isStructured_ = isStructured;
        structured_ = structured;
        content_.object(c -> c
            .set("type", "text")
            .set("text", text));
    }

    /**
     * Creates a result with a text.
     *
     * @param text the text that the model reads
     * @return the new result
     * @since 1.11.0
     */
    public static McpResult text(String text) {
        if (null == text) throw new IllegalArgumentException("text can't be null");

        return new McpResult(false, null, text);
    }

    /**
     * Creates a structured result, whose text is the same JSON.
     *
     * @param value a JSON object or array, a bean, a record, a map, a
     *              collection or a simple value
     * @return the new result
     * @since 1.11.0
     */
    public static McpResult json(Object value) {
        var json = Json.toString(value);
        return new McpResult(true, Json.parse(json), readable(json));
    }

    // JSON escapes punctuation like curly quotes and the euro sign, which a
    // model would read as it's written
    private static String readable(String json) {
        if (!json.contains("\\u")) {
            return json;
        }
        var result = new StringBuilder(json.length());
        for (var i = 0; i < json.length(); ++i) {
            var c = json.charAt(i);
            if (c != '\\') {
                result.append(c);
                continue;
            }
            if (json.charAt(i + 1) == 'u') {
                var escaped = (char) Integer.parseInt(json, i + 2, i + 6, 16);
                if (escaped > ' ' && !Character.isSurrogate(escaped)) {
                    result.append(escaped);
                    i += 5;
                    continue;
                }
            }
            result.append(c).append(json.charAt(++i));
        }
        return result.toString();
    }

    /**
     * Creates a structured result with another text, for when the model is
     * better off with a sentence than with JSON.
     * <p>Some clients only give the text to the model and others only the JSON
     * value, so neither should leave out something important.
     *
     * @param value a JSON object or array, a bean, a record, a map, a
     *              collection or a simple value
     * @param text  the text that the model reads
     * @return the new result
     * @since 1.11.0
     */
    public static McpResult json(Object value, String text) {
        if (null == text) throw new IllegalArgumentException("text can't be null");

        return new McpResult(true, Json.parse(Json.toString(value)), text);
    }

    /**
     * Adds an image after the text.
     *
     * @param mimeType the type of the image, like {@code image/png}
     * @param image    the image
     * @return this result
     * @since 1.11.0
     */
    public McpResult image(String mimeType, byte[] image) {
        if (null == mimeType) throw new IllegalArgumentException("mimeType can't be null");
        if (null == image) throw new IllegalArgumentException("image can't be null");
        return content(new JsonObject()
            .set("type", "image")
            .set("mimeType", mimeType)
            .set("data", Base64.getEncoder().encodeToString(image)));
    }

    /**
     * Adds another block of content after the text, like a link to a resource:
     * <pre>
     * McpResult.text("The report is ready")
     *     .content(new JsonObject()
     *         .set("type", "resource_link")
     *         .set("uri", "shop://reports/7")
     *         .set("name", "report-7"));</pre>
     *
     * @param block the block, as the protocol describes it
     * @return this result
     * @throws IllegalArgumentException when the block has no type, or none of
     *                                  what its type needs
     * @see #image
     * @since 1.11.0
     */
    public McpResult content(JsonObject block) {
        if (null == block || !(block.get("type") instanceof String type)) {
            throw new IllegalArgumentException("A block of content needs a type");
        }
        for (var member : REQUIRED.getOrDefault(type, List.of())) {
            if (block.get(member) == null) {
                throw new IllegalArgumentException("A block of content with the type " + type + " needs a " + member);
            }
        }
        content_.append(Json.parse(block.toString()));
        return this;
    }

    /**
     * Sets whether the call failed.
     * <p>Throwing an {@link McpToolException} is simpler when there's only a
     * message to give.
     *
     * @param failed {@code true} when the call failed
     * @return this result
     * @since 1.11.0
     */
    public McpResult failed(boolean failed) {
        failed_ = failed;
        return this;
    }

    boolean isFailed() {
        return failed_;
    }

    boolean isStructured() {
        return isStructured_;
    }

    Object structured() {
        return structured_;
    }

    // the revisions before 2026-07-28 only know structured objects
    JsonObject toJson(boolean onlyObjects) {
        var json = new JsonObject().set("content", content_);
        if (isStructured_ && (!onlyObjects || structured_ instanceof JsonObject)) {
            json.set("structuredContent", structured_);
        }
        return json.set("isError", failed_);
    }
}
