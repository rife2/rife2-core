/*
 * Copyright 2001-2026 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */

/**
 * Provides a server for the Model Context Protocol (MCP), which lets a
 * language model use an application through tools and read its resources.
 * <p>The starting point is {@link rife.mcp.McpServer}, on which tools and
 * resources are registered. {@link rife.mcp.McpStdio} serves it over standard
 * input and output. The full RIFE2 framework also has an {@code McpElement}
 * in this package, which serves it at a route of a web application.
 * <p>The server answers the 2026-07-28 revision of the protocol, and the
 * 2025-11-25 and 2025-06-18 revisions that open with an {@code initialize}
 * request.
 * <p>MCP support is experimental and its API may still change.
 *
 * @since 1.11.0
 */
package rife.mcp;
