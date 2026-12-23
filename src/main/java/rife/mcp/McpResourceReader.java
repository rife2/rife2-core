/*
 * Copyright 2001-2026 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.mcp;

/**
 * Reads the text of an {@link McpResource}.
 *
 * @since 1.11.0
 */
@FunctionalInterface
public interface McpResourceReader {
    /**
     * Reads the resource.
     *
     * @param call the request to read it, whose name is the URI of the
     *             resource
     * @return the text of the resource; or
     * <p>{@code null} when it doesn't exist, or shouldn't seem to exist for
     * the one who asks
     * @throws McpException when the client has to get a particular protocol
     *                      error
     * @throws Exception    when something else went wrong, this is logged and
     *                      the client only learns that there was an internal
     *                      error
     * @since 1.11.0
     */
    String read(McpCall call)
    throws Exception;
}
