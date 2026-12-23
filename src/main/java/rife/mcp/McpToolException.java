/*
 * Copyright 2001-2026 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.mcp;

import java.io.Serial;

/**
 * Tells the model why a tool call failed.
 * <p>The message is sent to the model, so write it for that reader: say what
 * was wrong and what to do instead.
 *
 * @since 1.11.0
 */
public class McpToolException extends Exception {
    @Serial private static final long serialVersionUID = 4182340237711620921L;

    /**
     * Creates a new exception.
     *
     * @param message the message that the model reads
     * @since 1.11.0
     */
    public McpToolException(String message) {
        super(message);
    }

    /**
     * Creates a new exception with a cause, which isn't sent.
     *
     * @param message the message that the model reads
     * @param cause   the cause of the failure
     * @since 1.11.0
     */
    public McpToolException(String message, Throwable cause) {
        super(message, cause);
    }
}
