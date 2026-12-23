/*
 * Copyright 2001-2026 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.mcp;

// What a transport supplies for a single message. This and McpReply are all
// that the element in rife2 uses of core, increase McpServer.TRANSPORT_VERSION
// when they change.
interface McpTransport {
    // the value of an HTTP header, or null when there is none
    default String header(String name) {
        return null;
    }

    default boolean isHttp() {
        return false;
    }

    // what McpElement.context returns
    default Object context() {
        return null;
    }

    // whether notifications can be sent before the answer
    default boolean canSend() {
        return false;
    }

    // false when the client is gone, the calls of one message never overlap
    default boolean send(String message) {
        return false;
    }

    // Finds out whether the client is still there while there's nothing to tell
    // it, by sending something that it ignores. True when that isn't possible.
    default boolean isThere() {
        return true;
    }

    // the client has to send this id with everything that follows
    default void startSession(String id) {
    }

    // the handler is about to run
    default void started(McpCall call) {
    }
}
