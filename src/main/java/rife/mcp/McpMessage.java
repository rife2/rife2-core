/*
 * Copyright 2001-2026 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.mcp;

import rife.json.Json;
import rife.json.JsonObject;
import rife.json.JsonParseException;

// A message that was received. When it isn't valid, error tells why and the
// id is only there when it could be read. A message without a method is one
// that needs no answer.
record McpMessage(Object id, String method, JsonObject params, McpException error) {
    static McpMessage parse(String text) {
        Object parsed;
        try {
            parsed = Json.parse(text);
        } catch (JsonParseException e) {
            return invalid(null, McpException.PARSE_ERROR, "Parse error");
        }
        if (!(parsed instanceof JsonObject message)) {
            return invalid(null, McpException.INVALID_REQUEST, "Invalid request");
        }
        var id = isId(message.get("id")) ? message.get("id") : null;
        if (!"2.0".equals(message.get("jsonrpc"))) {
            return invalid(id, McpException.INVALID_REQUEST, "Invalid request");
        }
        if (!(message.get("method") instanceof String method)) {
            // clients of the earlier revisions may send answers, though this
            // server never asks them anything
            if (id != null && !message.containsKey("method") && (message.containsKey("result") || message.containsKey("error"))) {
                return new McpMessage(null, null, new JsonObject(), null);
            }
            return invalid(id, McpException.INVALID_REQUEST, "Invalid request");
        }
        var params = message.get("params") instanceof JsonObject p ? p : new JsonObject();
        if (!message.containsKey("id")) {
            return new McpMessage(null, method, params, null);
        }
        if (id == null) {
            return invalid(null, McpException.INVALID_REQUEST, "The id of a request has to be a text or a whole number of at most 64 bits");
        }
        if (message.get("params") != null && !(message.get("params") instanceof JsonObject)) {
            return invalid(id, McpException.INVALID_PARAMS, "The params have to be an object");
        }
        return new McpMessage(id, method, params, null);
    }

    static McpMessage invalid(Object id, int code, String message) {
        return new McpMessage(id, null, new JsonObject(), new McpException(code, message));
    }

    private static boolean isId(Object id) {
        return id instanceof String || id instanceof Long || (id instanceof Double number && number == Math.rint(number) && Math.abs(number) < 0x1p63);
    }

    // the same whole number can be written in two ways
    static Object key(Object id) {
        return id instanceof Number number ? (Object) number.doubleValue() : id;
    }

    // the key of the request that this message cancels, null when it doesn't
    Object cancelled() {
        return "notifications/cancelled".equals(method) ? key(params.get("requestId")) : null;
    }

    boolean isRequest() {
        return id != null && error == null;
    }

    // whether application code answers it, which can take long
    boolean isCall() {
        return isRequest() && ("tools/call".equals(method) || "resources/read".equals(method));
    }
}
