/*
 * Copyright 2001-2026 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.mcp;

import rife.json.Json;
import rife.json.JsonArray;
import rife.json.JsonObject;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * A Model Context Protocol (MCP) server, which offers tools and resources to
 * language models.
 * <p>For instance:
 * <pre>
 * var server = new McpServer("shop", "1.0")
 *     .instructions("Finds products in the shop.")
 *     .tool("find_products", t -&gt; t
 *         .description("Lists the products whose name contains a text")
 *         .input(Json.parseObject("""
 *             {"type": "object", "required": ["text"], "additionalProperties": false, "properties": {
 *               "text": {"type": "string", "minLength": 1, "description": "A part of the name"},
 *               "limit": {"type": "integer", "minimum": 1, "maximum": 50, "description": "10 when left out"}}}"""))
 *         .readOnly(true)
 *         .handler(call -&gt; McpResult.json(Map.of("products", products.find(
 *             call.arguments().getString("text"),
 *             call.arguments().getInt("limit", 10))))));</pre>
 * <p>The server keeps nothing between requests, and one instance can answer
 * many of them at the same time. Tools and resources can be registered while
 * it runs, but every client sees the same ones.
 *
 * @see McpStdio
 * @since 1.11.0
 */
public class McpServer {
    /**
     * The most recent revision of the protocol that the server answers.
     *
     * @since 1.11.0
     */
    public static final String PROTOCOL_VERSION = "2026-07-28";

    // earlier revisions require receiving batches, which this server doesn't do
    static final List<String> HANDSHAKE_VERSIONS = List.of("2025-11-25", "2025-06-18");

    // see McpTransport
    static final int TRANSPORT_VERSION = 1;

    private static final String SESSION_HEADER = "Mcp-Session-Id";
    private static final String META = "io.modelcontextprotocol/";
    static final Logger LOGGER = Logger.getLogger("rife.mcp");

    private final String name_;
    private final String version_;
    private volatile String title_ = null;
    private volatile String instructions_ = null;
    private volatile Duration listCaching_ = Duration.ZERO;
    private volatile boolean listCachingShared_ = false;
    private volatile Function<String, McpTool> unlistedTools_ = null;

    // replaced as a whole, requests read them while others are registered
    private volatile Map<String, McpTool> tools_ = new LinkedHashMap<>();
    private volatile Map<String, McpResource> resources_ = new LinkedHashMap<>();
    private volatile Function<String, McpResource> unlistedResources_ = null;
    // the ones over HTTP that a message can cancel
    private final Map<CallKey, McpCall> running_ = new ConcurrentHashMap<>();

    /**
     * Creates a new server without any tools or resources.
     *
     * @param name    the name that identifies the application
     * @param version the version of the application
     * @since 1.11.0
     */
    public McpServer(String name, String version) {
        if (null == name || name.isBlank()) throw new IllegalArgumentException("name can't be empty");
        if (null == version) throw new IllegalArgumentException("version can't be null");

        name_ = name;
        version_ = version;
    }

    // not the constant itself, since the compiler copies that into McpElement
    static int transportVersion() {
        return TRANSPORT_VERSION;
    }

    /**
     * Sets the title that people see.
     *
     * @param title the title
     * @return this server
     * @since 1.11.0
     */
    public McpServer title(String title) {
        title_ = title;
        return this;
    }

    /**
     * Sets the instructions that tell a model what the server is for and how
     * its tools work together.
     *
     * @param instructions the instructions
     * @return this server
     * @since 1.11.0
     */
    public McpServer instructions(String instructions) {
        instructions_ = instructions;
        return this;
    }

    /**
     * Registers a tool, which can't be changed afterwards.
     *
     * @param tool the tool
     * @return this server
     * @throws IllegalArgumentException when there's already a tool with that
     *                                  name, when it has no handler, or when a
     *                                  schema uses something that isn't
     *                                  supported
     * @since 1.11.0
     */
    public McpServer tool(McpTool tool) {
        if (null == tool) throw new IllegalArgumentException("tool can't be null");

        tool.register();
        synchronized (this) {
            tools_ = with(tools_, tool.name(), tool, "tool");
        }
        return this;
    }

    /**
     * Registers a tool that's set up by a lambda.
     *
     * @param name  the name of the tool
     * @param setup sets up the tool
     * @return this server
     * @throws IllegalArgumentException for the same reasons as
     *                                  {@link #tool(McpTool)}
     * @since 1.11.0
     */
    public McpServer tool(String name, Consumer<McpTool> setup) {
        if (null == setup) throw new IllegalArgumentException("setup can't be null");

        var tool = new McpTool(name);
        setup.accept(tool);
        return tool(tool);
    }

    /**
     * Sets what finds a tool that's called without being registered.
     * <p>This is for an application where tools appear that clients don't know
     * about yet. They aren't part of the list of tools.
     *
     * @param lookup returns the tool with a name, or {@code null} when there's
     *               none
     * @return this server
     * @since 1.11.0
     */
    public McpServer unlistedTools(Function<String, McpTool> lookup) {
        unlistedTools_ = lookup;
        return this;
    }

    /**
     * Registers a resource, which can't be changed afterwards.
     *
     * @param resource the resource
     * @return this server
     * @throws IllegalArgumentException when there's already a resource with
     *                                  that URI, or when it has no reader
     * @since 1.11.0
     */
    public McpServer resource(McpResource resource) {
        if (null == resource) throw new IllegalArgumentException("resource can't be null");

        resource.register();
        synchronized (this) {
            resources_ = with(resources_, resource.uri(), resource, "resource");
        }
        return this;
    }

    /**
     * Sets what finds a resource that's read without being registered.
     * <p>This is for resources that come and go, or that are too many to
     * list, like the pictures of a gallery. Clients learn about them from what
     * a tool answers. They aren't part of the list of resources.
     * <p>The URI is what the client sent, so the lookup has to check it.
     *
     * @param lookup returns the resource with a URI, or {@code null} when
     *               there's none
     * @return this server
     * @since 1.11.0
     */
    public McpServer unlistedResources(Function<String, McpResource> lookup) {
        unlistedResources_ = lookup;
        return this;
    }

    private static <T> Map<String, T> with(Map<String, T> existing, String key, T value, String kind) {
        var result = new LinkedHashMap<>(existing);
        if (result.putIfAbsent(key, value) != null) {
            throw new IllegalArgumentException("There's already a " + kind + " '" + key + "'");
        }
        return result;
    }

    /**
     * Sets how long a client may keep the lists of tools and resources before
     * it asks for them again. By default, it may not keep them.
     *
     * @param duration how long the lists stay the same
     * @return this server
     * @see #cacheListsShared
     * @since 1.11.0
     */
    public McpServer cacheLists(Duration duration) {
        return cacheLists(duration, false);
    }

    /**
     * Sets how long the lists of tools and resources may be kept, also by a
     * cache that serves several clients.
     * <p>The answer to a request with an {@code Authorization} header is never
     * shared.
     *
     * @param duration how long the lists stay the same
     * @return this server
     * @see #cacheLists
     * @since 1.11.0
     */
    public McpServer cacheListsShared(Duration duration) {
        return cacheLists(duration, true);
    }

    private McpServer cacheLists(Duration duration, boolean shared) {
        if (null == duration || duration.isNegative()) throw new IllegalArgumentException("duration can't be null or negative");

        listCachingShared_ = shared;
        listCaching_ = duration;
        return this;
    }

    /**
     * Answers a single message, which is meant for tests.
     * <p>A test can call a tool this way without a thread, a stream or a site:
     * <pre>
     * var answer = Json.parseObject(server.answer("""
     *     {"jsonrpc": "2.0", "id": 1, "method": "tools/call",
     *      "params": {"name": "find_products", "arguments": {"text": "chair"}}}"""));</pre>
     * <p>Every message stands alone, an {@code initialize} request doesn't
     * have to come first. Progress and log messages aren't sent anywhere.
     *
     * @param message the JSON of the message
     * @return the JSON of the answer; or
     * <p>{@code null} when the message needs none
     * @since 1.11.0
     */
    public String answer(String message) {
        return answer(McpMessage.parse(message), new McpTransport() {}, null).body();
    }

    // the id of a session can end up in a log, so it's not enough on its own
    private record CallKey(String session, String authorization, Object id) {
    }

    // called by McpElement
    McpReply answer(String message, McpTransport transport) {
        return answer(McpMessage.parse(message), transport, null);
    }

    // The revisions with a handshake have a session on stdio, otherwise it's null.
    static class Session {
        volatile boolean initialized = false;
        volatile McpLogLevel logLevel = McpLogLevel.INFO;
    }

    McpReply answer(McpMessage message, McpTransport transport, Session session) {
        var id = message.id();
        try {
            if (message.error() != null) {
                throw message.error();
            }
            if (!message.isRequest()) {
                if (message.cancelled() != null && transport.isHttp()) {
                    var call = running_.get(new CallKey(transport.header(SESSION_HEADER), transport.header("Authorization"), message.cancelled()));
                    if (call != null) {
                        call.cancel();
                    }
                }
                return McpReply.NONE;
            }
            var result = standsAlone(message, transport)
                ? answerAlone(message, transport)
                : answerAfterHandshake(message, transport, session);
            if (result == null) {
                return McpReply.NONE;
            }
            return new McpReply(200, new JsonObject()
                .set("jsonrpc", "2.0")
                .set("id", id)
                .set("result", result)
                .toString());
        } catch (McpException e) {
            // the revisions with a handshake only use other statuses for what
            // concerns HTTP itself
            var status = e.code() != McpException.UNSUPPORTED_VERSION && e.code() != McpException.HEADER_MISMATCH && message.error() == null && !standsAlone(message, transport) ? 200 : e.status();
            return error(id, status, e.code(), e.getMessage(), e.data());
        } catch (Exception | StackOverflowError | OutOfMemoryError | LinkageError | AssertionError e) {
            var name = message.params().get("tools/call".equals(message.method()) ? "name" : "uri");
            LOGGER.log(Level.SEVERE, "Couldn't answer the MCP request " + message.method() + (name == null ? "" : " for " + Json.toString(name)), e);
            return error(id, 200, McpException.INTERNAL_ERROR, "Internal error", null);
        }
    }

    static McpReply error(Object id, int status, int code, String message, JsonObject data) {
        var error = new JsonObject()
            .set("code", code)
            .set("message", String.valueOf(message));
        if (data != null) {
            error.set("data", data);
        }
        var answer = new JsonObject().set("jsonrpc", "2.0");
        if (id != null) {
            answer.set("id", id);
        }
        return new McpReply(status, answer.set("error", error).toString());
    }

    // whether a request is of a revision without a handshake
    private static boolean standsAlone(McpMessage message, McpTransport transport) {
        if (message.params().get("_meta") instanceof JsonObject meta && meta.containsKey(META + "protocolVersion")) {
            return true;
        }
        if ("server/discover".equals(message.method())) {
            return true;
        }
        if (!transport.isHttp() || "initialize".equals(message.method())) {
            return false;
        }
        var version = transport.header("MCP-Protocol-Version");
        if (version != null) {
            return version.compareTo(PROTOCOL_VERSION) >= 0;
        }
        return transport.header("Mcp-Method") != null;
    }

    private JsonObject answerAlone(McpMessage message, McpTransport transport)
    throws Exception {
        var params = message.params();
        if (!(params.get("_meta") instanceof JsonObject meta) ||
            !(meta.get(META + "protocolVersion") instanceof String version)) {
            throw invalidParams("The _meta of the params has no " + META + "protocolVersion");
        }
        requireHeader(transport, "MCP-Protocol-Version", version);
        if (!PROTOCOL_VERSION.equals(version)) {
            throw unsupported(version);
        }
        if (!(meta.get(META + "clientCapabilities") instanceof JsonObject)) {
            throw invalidParams("The _meta of the params has no " + META + "clientCapabilities");
        }
        requireHeader(transport, "Mcp-Method", message.method());

        var result = switch (message.method()) {
            case "server/discover" -> {
                var discovered = new JsonObject()
                    .array("supportedVersions", v -> supportedVersions().forEach(v::append))
                    .set("capabilities", capabilities(true));
                if (instructions_ != null) discovered.set("instructions", instructions_);
                yield cached(discovered, transport);
            }
            case "tools/list" -> cached(listTools(params, transport, false), transport);
            case "resources/list" -> cached(listResources(params), transport);
            case "resources/templates/list" -> cached(listTemplates(params), transport);
            case "tools/call" -> {
                requireHeader(transport, "Mcp-Name", nameOf(params, "name", "tool name"));
                yield callTool(message, transport, McpLogLevel.of(meta.get(META + "logLevel")), false);
            }
            case "resources/read" -> {
                requireHeader(transport, "Mcp-Name", nameOf(params, "uri", "resource URI"));
                var contents = readResource(message, transport, McpLogLevel.of(meta.get(META + "logLevel")), false);
                yield contents == null ? null : contents.set("ttlMs", 0).set("cacheScope", "private");
            }
            default -> throw new McpException(McpException.METHOD_NOT_FOUND, "Method not found: " + message.method());
        };
        return result == null ? null : result
            .set("resultType", "complete")
            .object("_meta", m -> m.set(META + "serverInfo", serverInfo()));
    }

    private JsonObject answerAfterHandshake(McpMessage message, McpTransport transport, Session session)
    throws Exception {
        var params = message.params();
        var method = message.method();
        if ("initialize".equals(method)) {
            return initialize(params, transport, session);
        }
        if (transport.isHttp()) {
            var version = transport.header("MCP-Protocol-Version");
            if (version == null) {
                throw new McpException(McpException.HEADER_MISMATCH, "The MCP-Protocol-Version header is missing, this server supports " +
                                                                     String.join(", ", supportedVersions()), 400, null);
            }
            if (!HANDSHAKE_VERSIONS.contains(version)) {
                throw unsupported(version);
            }
        }
        if ("ping".equals(method)) {
            return new JsonObject();
        }
        if (session != null && !session.initialized) {
            throw new McpException(McpException.INVALID_REQUEST, "The first request has to be initialize");
        }
        var log_level = session == null ? null : session.logLevel;
        return switch (method) {
            case "tools/list" -> listTools(params, transport, true);
            case "tools/call" -> {
                nameOf(params, "name", "tool name");
                yield callTool(message, transport, log_level, true);
            }
            case "resources/list" -> listResources(params);
            case "resources/templates/list" -> listTemplates(params);
            case "resources/read" -> {
                nameOf(params, "uri", "resource URI");
                yield readResource(message, transport, log_level, true);
            }
            case "logging/setLevel" -> {
                if (transport.isHttp()) {
                    throw methodNotFound(method);
                }
                var level = McpLogLevel.of(params.get("level"));
                if (level == null) {
                    throw invalidParams("Unknown log level");
                }
                if (session != null) {
                    session.logLevel = level;
                }
                yield new JsonObject();
            }
            default -> throw methodNotFound(method);
        };
    }

    private JsonObject initialize(JsonObject params, McpTransport transport, Session session) {
        if (!(params.get("protocolVersion") instanceof String asked) ||
            !(params.get("capabilities") instanceof JsonObject) ||
            !(params.get("clientInfo") instanceof JsonObject client) ||
            !(client.get("name") instanceof String) ||
            !(client.get("version") instanceof String)) {
            throw invalidParams("The params need a protocolVersion, capabilities, and a clientInfo with a name and a version");
        }
        if (session != null) {
            session.initialized = true;
        }
        if (transport.isHttp()) {
            // nothing is remembered about it, it only tells apart the requests
            // that clients cancel
            transport.startSession(UUID.randomUUID().toString());
        }
        var result = new JsonObject()
            .set("protocolVersion", HANDSHAKE_VERSIONS.contains(asked) ? asked : HANDSHAKE_VERSIONS.get(0))
            .set("capabilities", capabilities(!transport.isHttp()))
            .set("serverInfo", serverInfo());
        if (instructions_ != null) result.set("instructions", instructions_);
        return result;
    }

    private static McpException invalidParams(String message) {
        return new McpException(McpException.INVALID_PARAMS, message);
    }

    private static McpException methodNotFound(String method) {
        return new McpException(McpException.METHOD_NOT_FOUND, "Method not found: " + method);
    }

    private static List<String> supportedVersions() {
        var versions = new ArrayList<String>();
        versions.add(PROTOCOL_VERSION);
        versions.addAll(HANDSHAKE_VERSIONS);
        return versions;
    }

    private static McpException unsupported(String version) {
        return new McpException(McpException.UNSUPPORTED_VERSION, "Unsupported protocol version", 400, new JsonObject()
            .array("supported", s -> supportedVersions().forEach(s::append))
            .set("requested", version));
    }

    private static void requireHeader(McpTransport transport, String name, String expected) {
        if (!transport.isHttp()) {
            return;
        }
        var value = transport.header(name);
        if (value == null) {
            throw new McpException(McpException.HEADER_MISMATCH, "The " + name + " header is missing", 400, null);
        }
        if (!expected.equals("Mcp-Name".equals(name) ? decode(value) : value)) {
            throw new McpException(McpException.HEADER_MISMATCH, "The " + name + " header doesn't match the request", 400, null);
        }
    }

    // values with characters that a header can't have arrive as =?base64?...?=
    private static String decode(String value) {
        if (value.startsWith("=?base64?") && value.endsWith("?=") && value.length() >= 11) {
            try {
                return new String(Base64.getDecoder().decode(value.substring(9, value.length() - 2)), StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
        return value;
    }

    private JsonObject capabilities(boolean logging) {
        var capabilities = new JsonObject();
        if (hasTools()) capabilities.set("tools", new JsonObject());
        if (hasResources()) capabilities.set("resources", new JsonObject());
        if (logging && !capabilities.isEmpty()) capabilities.set("logging", new JsonObject());
        return capabilities;
    }

    private boolean hasTools() {
        return !tools_.isEmpty() || unlistedTools_ != null;
    }

    private boolean hasResources() {
        return !resources_.isEmpty() || unlistedResources_ != null;
    }

    private JsonObject serverInfo() {
        var info = new JsonObject().set("name", name_);
        if (title_ != null) info.set("title", title_);
        return info.set("version", version_);
    }

    private JsonObject cached(JsonObject result, McpTransport transport) {
        var shared = listCachingShared_ && transport.header("Authorization") == null;
        return result
            .set("ttlMs", listCaching_.toMillis())
            .set("cacheScope", shared ? "public" : "private");
    }

    private static void refuseCursor(JsonObject params) {
        if (params.get("cursor") != null) {
            throw invalidParams("Unknown cursor, the list has a single page");
        }
    }

    private JsonObject listTools(JsonObject params, McpTransport transport, boolean onlyObjects) {
        if (!hasTools()) {
            throw methodNotFound("tools/list");
        }
        refuseCursor(params);
        var tools = new JsonArray();
        for (var tool : tools_.values()) {
            if (tool.isAvailable(new McpCall(tool.name(), new JsonObject(), transport, null, null, false))) {
                tools.append(tool.toJson(onlyObjects));
            }
        }
        return new JsonObject().set("tools", tools);
    }

    private JsonObject listResources(JsonObject params) {
        if (!hasResources()) {
            throw methodNotFound("resources/list");
        }
        refuseCursor(params);
        var resources = new JsonArray();
        resources_.values().forEach(r -> resources.append(r.toJson()));
        return new JsonObject().set("resources", resources);
    }

    // there are none, but clients ask for them when there are resources
    private JsonObject listTemplates(JsonObject params) {
        if (!hasResources()) {
            throw methodNotFound("resources/templates/list");
        }
        refuseCursor(params);
        return new JsonObject().set("resourceTemplates", new JsonArray());
    }

    private static String nameOf(JsonObject params, String key, String description) {
        if (!(params.get(key) instanceof String name)) {
            throw invalidParams("The params have no " + description);
        }
        return name;
    }

    private McpTool findTool(String name) {
        var tool = tools_.get(name);
        var unlisted = unlistedTools_;
        if (tool == null && unlisted != null && McpTool.isValidName(name)) {
            tool = unlisted.apply(name);
            if (tool != null) {
                if (!tool.name().equals(name)) {
                    throw new IllegalStateException("The lookup of unlistedTools gave '" + tool.name() + "' for '" + name + "'");
                }
                tool.register();
            }
        }
        if (tool == null) {
            throw unknownTool(name);
        }
        return tool;
    }

    private static McpException unknownTool(String name) {
        return invalidParams("Unknown tool: " + name);
    }

    private McpCall startCall(String name, JsonObject arguments, McpMessage message, McpTransport transport, McpLogLevel logLevel, boolean handshake) {
        var token = message.params().get("_meta") instanceof JsonObject meta ? meta.get("progressToken") : null;
        // with a handshake, a lost connection doesn't mean that the call is cancelled
        var call = new McpCall(name, arguments, transport, token instanceof String || token instanceof Number ? token : null, logLevel, !handshake && transport.isHttp());
        transport.started(call);
        return call;
    }

    // Makes the call known to the message that cancels it, which is another
    // request over HTTP. Null without a session, ids are only unique in one.
    private CallKey announce(McpMessage message, McpTransport transport, McpCall call, boolean handshake) {
        var session = handshake && transport.isHttp() ? transport.header(SESSION_HEADER) : null;
        if (session == null) {
            return null;
        }
        var key = new CallKey(session, transport.header("Authorization"), McpMessage.key(message.id()));
        return running_.putIfAbsent(key, call) == null ? key : null;
    }

    // false when the call was cancelled
    private boolean finish(McpCall call, CallKey key) {
        if (key != null) {
            running_.remove(key);
        }
        return call.finish();
    }

    // null when the call was cancelled
    private JsonObject callTool(McpMessage message, McpTransport transport, McpLogLevel logLevel, boolean handshake)
    throws Exception {
        var params = message.params();
        var tool = findTool(params.getString("name"));
        if (!tool.isAvailable(new McpCall(tool.name(), new JsonObject(), transport, null, null, false))) {
            throw unknownTool(tool.name());
        }
        if (params.get("arguments") != null && !(params.get("arguments") instanceof JsonObject)) {
            throw invalidParams("The arguments have to be an object");
        }
        var problems = new ArrayList<String>();
        var arguments = (JsonObject) tool.inputSchema().check(
            params.get("arguments") instanceof JsonObject a ? a : new JsonObject(), "the input", problems);
        if (!problems.isEmpty()) {
            return McpResult.text(String.join("\n", problems)).failed(true).toJson(handshake);
        }

        var call = startCall(tool.name(), arguments, message, transport, logLevel, handshake);
        var key = announce(message, transport, call, handshake);
        McpResult result;
        try {
            result = tool.call(call);
        } catch (McpToolException e) {
            result = McpResult.text(e.getMessage() == null ? "The tool failed" : e.getMessage()).failed(true);
        } catch (McpArguments.Refused e) {
            result = McpResult.text(e.getMessage()).failed(true);
        } catch (Exception | Error e) {
            if (!finish(call, key)) {
                LOGGER.log(Level.FINE, "The cancelled call of the tool " + tool.name() + " ended", e);
                return null;
            }
            throw e;
        }
        if (!finish(call, key)) {
            return null;
        }
        if (result == null) {
            throw new IllegalStateException("The handler of the tool '" + tool.name() + "' returned null");
        }
        checkOutput(tool, result);
        return result.toJson(handshake);
    }

    private static void checkOutput(McpTool tool, McpResult result) {
        if (tool.outputSchema() == null || result.isFailed()) {
            return;
        }
        if (!result.isStructured()) {
            throw new IllegalStateException("The tool '" + tool.name() + "' has an output schema, its result has to be made with McpResult.json");
        }
        var problems = new ArrayList<String>();
        tool.outputSchema().check(result.structured(), "the result", problems);
        if (!problems.isEmpty()) {
            throw new IllegalStateException("The result of the tool '" + tool.name() + "' doesn't match its output schema: " + String.join(", ", problems));
        }
    }

    // null when the request was cancelled
    private JsonObject readResource(McpMessage message, McpTransport transport, McpLogLevel logLevel, boolean handshake)
    throws Exception {
        var params = message.params();
        var uri = params.getString("uri");
        var resource = resources_.get(uri);
        var unlisted = unlistedResources_;
        if (resource == null && unlisted != null && McpResource.isValidUri(uri)) {
            resource = unlisted.apply(uri);
            if (resource != null) {
                if (!resource.uri().equals(uri)) {
                    throw new IllegalStateException("The lookup of unlistedResources gave '" + resource.uri() + "' for '" + uri + "'");
                }
                resource.register();
            }
        }
        JsonObject contents = null;
        if (resource != null) {
            var call = startCall(uri, new JsonObject(), message, transport, logLevel, handshake);
            var key = announce(message, transport, call, handshake);
            try {
                contents = resource.read(call);
            } catch (Exception | Error e) {
                if (!finish(call, key)) {
                    LOGGER.log(Level.FINE, "The cancelled reading of the resource " + uri + " ended", e);
                    return null;
                }
                throw e;
            }
            if (!finish(call, key)) {
                return null;
            }
        }
        if (contents == null) {
            throw new McpException(handshake ? McpException.RESOURCE_NOT_FOUND : McpException.INVALID_PARAMS, "Resource not found: " + uri, new JsonObject().set("uri", uri));
        }
        return contents;
    }
}
