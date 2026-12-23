/*
 * Copyright 2001-2026 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.mcp;

import rife.json.JsonObject;

import java.io.Serial;

/**
 * Answers a request with a protocol error.
 * <p>Protocol errors are for the client and may never be shown to the model.
 * Throw an {@link McpToolException} when the model should learn why its call
 * failed.
 *
 * @since 1.11.0
 */
public class McpException extends RuntimeException {
    @Serial private static final long serialVersionUID = 5311967309842711360L;

    /**
     * The message isn't a valid request.
     *
     * @since 1.11.0
     */
    public static final int INVALID_REQUEST = -32600;

    /**
     * The server doesn't have the method.
     *
     * @since 1.11.0
     */
    public static final int METHOD_NOT_FOUND = -32601;

    /**
     * The parameters of the request are wrong.
     *
     * @since 1.11.0
     */
    public static final int INVALID_PARAMS = -32602;

    /**
     * The server failed.
     *
     * @since 1.11.0
     */
    public static final int INTERNAL_ERROR = -32603;

    static final int PARSE_ERROR = -32700;
    static final int RESOURCE_NOT_FOUND = -32002;
    static final int HEADER_MISMATCH = -32020;
    static final int UNSUPPORTED_VERSION = -32022;

    private final int code_;
    private final int status_;
    private final transient JsonObject data_;

    /**
     * Creates a new exception.
     *
     * @param code    the code of the error, one of the constants of this class
     *                or your own outside the range from -32768 to -32000 that
     *                the protocol reserves
     * @param message the message that the client gets
     * @since 1.11.0
     */
    public McpException(int code, String message) {
        this(code, message, statusOf(code), null);
    }

    McpException(int code, String message, JsonObject data) {
        this(code, message, statusOf(code), data);
    }

    McpException(int code, String message, int status, JsonObject data) {
        super(message);
        code_ = code;
        status_ = status;
        data_ = data;
    }

    /**
     * Retrieves the code of the error.
     *
     * @return the code
     * @since 1.11.0
     */
    public int code() {
        return code_;
    }

    int status() {
        return status_;
    }

    JsonObject data() {
        return data_;
    }

    private static int statusOf(int code) {
        return switch (code) {
            case PARSE_ERROR, INVALID_REQUEST, INVALID_PARAMS -> 400;
            case METHOD_NOT_FOUND -> 404;
            default -> 200;
        };
    }
}
