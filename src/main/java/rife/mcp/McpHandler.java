/*
 * Copyright 2001-2026 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.mcp;

/**
 * Answers the calls of an {@link McpTool}.
 * <p>One handler answers all the calls of its tool, and they can arrive at
 * the same time on different threads.
 *
 * @since 1.11.0
 */
@FunctionalInterface
public interface McpHandler {
    /**
     * Answers a call.
     * <p>The arguments have already been checked against the input schema of
     * the tool.
     *
     * @param call the call to answer
     * @return the result of the call
     * @throws McpToolException when the call can't be answered for a reason
     *                          that the model can read and act on
     * @throws McpException     when the client has to get a protocol error
     * @throws Exception        when something else went wrong, this is logged
     *                          and the client only learns that there was an
     *                          internal error
     * @since 1.11.0
     */
    McpResult call(McpCall call)
    throws Exception;
}
