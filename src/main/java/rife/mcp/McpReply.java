/*
 * Copyright 2001-2026 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.mcp;

// status is the HTTP status, body the JSON of the answer or null for none
record McpReply(int status, String body) {
    static final McpReply NONE = new McpReply(202, null);
}
