/*
 * Copyright 2001-2026 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.mcp;

import java.util.Locale;

/**
 * The severities of the log messages that a call can send with
 * {@link McpCall#log}, from the least to the most severe.
 *
 * @since 1.11.0
 */
public enum McpLogLevel {
    /** Detailed information for debugging. */
    DEBUG,
    /** General information, like the output of a command. */
    INFO,
    /** Normal but significant events. */
    NOTICE,
    /** Something that may be a problem. */
    WARNING,
    /** Something that failed. */
    ERROR,
    /** A critical failure. */
    CRITICAL,
    /** Something that needs action immediately. */
    ALERT,
    /** The system can't be used. */
    EMERGENCY;

    String identifier() {
        return name().toLowerCase(Locale.ROOT);
    }

    static McpLogLevel of(Object identifier) {
        for (var level : values()) {
            if (level.identifier().equals(identifier)) {
                return level;
            }
        }
        return null;
    }
}
