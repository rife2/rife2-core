/*
 * Copyright 2001-2026 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.mcp;

import rife.json.Json;
import rife.json.JsonObject;

import java.util.function.Predicate;
import java.util.logging.Level;
import java.util.regex.Pattern;

/**
 * Something that a model can do through an {@link McpServer}.
 * <p>The model picks a tool by its name and description, and learns from the
 * input schema what to send. The arguments of a call are checked against that
 * schema before the handler runs, and the model is told in plain sentences
 * what was wrong with them.
 * <p>A tool can't be changed anymore once it's registered.
 *
 * @since 1.11.0
 */
public class McpTool {
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_.-]{1,128}");

    private final String name_;
    private String title_ = null;
    private String description_ = null;
    private JsonObject input_ = new JsonObject()
        .set("type", "object")
        .set("additionalProperties", false);
    private JsonObject output_ = null;
    private final JsonObject annotations_ = new JsonObject();
    private McpHandler handler_ = null;
    private Predicate<McpCall> available_ = null;
    private McpSchema inputSchema_ = null;
    private McpSchema outputSchema_ = null;
    private volatile boolean registered_ = false;

    /**
     * Creates a new tool.
     *
     * @param name the name of the tool, 1 to 128 letters, digits, underscores,
     *             dashes and dots
     * @throws IllegalArgumentException when the name isn't valid
     * @since 1.11.0
     */
    public McpTool(String name) {
        if (!isValidName(name)) {
            throw new IllegalArgumentException("Invalid tool name '" + name + "', it can have 1 to 128 letters, digits, underscores, dashes and dots");
        }
        name_ = name;
    }

    static boolean isValidName(String name) {
        return name != null && NAME.matcher(name).matches();
    }

    /**
     * Retrieves the name of the tool.
     *
     * @return the name
     * @since 1.11.0
     */
    public String name() {
        return name_;
    }

    /**
     * Sets the title that people see.
     *
     * @param title the title
     * @return this tool
     * @since 1.11.0
     */
    public McpTool title(String title) {
        ensureNotRegistered();
        title_ = title;
        return this;
    }

    /**
     * Sets the description that the model reads to decide when and how to
     * use the tool.
     *
     * @param description the description
     * @return this tool
     * @since 1.11.0
     */
    public McpTool description(String description) {
        ensureNotRegistered();
        description_ = description;
        return this;
    }

    /**
     * Sets the JSON schema of the arguments.
     * <p>Without one, the tool accepts no arguments.
     * <p>These keywords are checked: {@code type}, {@code properties},
     * {@code required}, {@code additionalProperties}, {@code items},
     * {@code enum}, {@code const}, {@code minimum}, {@code maximum},
     * {@code exclusiveMinimum}, {@code exclusiveMaximum}, {@code multipleOf},
     * {@code minLength}, {@code maxLength}, {@code pattern},
     * {@code minItems}, {@code maxItems}, {@code uniqueItems},
     * {@code minProperties}, {@code maxProperties}, {@code anyOf} and
     * {@code oneOf}. Keywords that only describe, like {@code description},
     * {@code default} and {@code format}, are passed on to the client. A
     * default isn't filled in for the handler. Any other keyword is refused
     * when the tool is registered, so that a rule is never published without
     * being checked.
     * <p>Arguments with a name that isn't in the schema are only refused when
     * it says {@code "additionalProperties": false}.
     *
     * @param schema the schema, whose type has to be {@code object}
     * @return this tool
     * @since 1.11.0
     */
    public McpTool input(JsonObject schema) {
        if (null == schema) throw new IllegalArgumentException("schema can't be null");
        ensureNotRegistered();
        input_ = copy(schema);
        return this;
    }

    /**
     * Sets the JSON schema of the structured results.
     * <p>The same keywords can be used as for the input. A result that didn't
     * fail then has to be a structured one that matches the schema, otherwise
     * the client gets an internal error and the reason is logged.
     * <p>Clients on a revision before 2026-07-28 are only told about a schema
     * whose type is {@code object}.
     *
     * @param schema the schema
     * @return this tool
     * @since 1.11.0
     */
    public McpTool output(JsonObject schema) {
        if (null == schema) throw new IllegalArgumentException("schema can't be null");
        ensureNotRegistered();
        output_ = copy(schema);
        return this;
    }

    /**
     * Sets whether the tool changes nothing.
     * <p>This and the three other hints tell a client how careful it should
     * be. Nothing enforces them, and they're only sent when they're set. A
     * client assumes the worst for one that isn't.
     *
     * @param flag {@code true} when the tool changes nothing
     * @return this tool
     * @since 1.11.0
     */
    public McpTool readOnly(boolean flag) {
        return annotation("readOnlyHint", flag);
    }

    /**
     * Sets whether the tool can destroy something, which only means something
     * for a tool that isn't read-only.
     *
     * @param flag {@code false} when the tool only adds things
     * @return this tool
     * @see #readOnly
     * @since 1.11.0
     */
    public McpTool destructive(boolean flag) {
        return annotation("destructiveHint", flag);
    }

    /**
     * Sets whether calling the tool again with the same arguments changes
     * nothing more.
     *
     * @param flag {@code true} when it doesn't
     * @return this tool
     * @see #readOnly
     * @since 1.11.0
     */
    public McpTool idempotent(boolean flag) {
        return annotation("idempotentHint", flag);
    }

    /**
     * Sets whether the tool reaches beyond the application, like to the web.
     *
     * @param flag {@code false} when it only works with its own data
     * @return this tool
     * @see #readOnly
     * @since 1.11.0
     */
    public McpTool openWorld(boolean flag) {
        return annotation("openWorldHint", flag);
    }

    /**
     * Sets what answers the calls, which is required.
     *
     * @param handler the handler
     * @return this tool
     * @since 1.11.0
     */
    public McpTool handler(McpHandler handler) {
        ensureNotRegistered();
        handler_ = handler;
        return this;
    }

    /**
     * Sets who can use this tool. For the others it isn't in the list, and
     * calling it answers that there's no such tool:
     * <pre>
     * .availableTo(call -&gt; isEmployee(McpElement.context(call)))</pre>
     * <p>By default everybody can who reaches the server. The condition is
     * asked for each list and each call, so it has to be quick. The call that
     * it gets has no arguments. When it fails, nobody can use the tool, which
     * is also what happens when it needs the context of a request on stdio.
     *
     * @param condition the condition
     * @return this tool
     * @since 1.11.0
     */
    public McpTool availableTo(Predicate<McpCall> condition) {
        if (null == condition) throw new IllegalArgumentException("condition can't be null");
        ensureNotRegistered();
        available_ = condition;
        return this;
    }

    boolean isAvailable(McpCall call) {
        try {
            return available_ == null || available_.test(call);
        } catch (RuntimeException e) {
            McpServer.LOGGER.log(Level.WARNING, "The tool '" + name_ + "' is hidden, since the condition of availableTo failed", e);
            return false;
        }
    }

    private McpTool annotation(String name, boolean flag) {
        ensureNotRegistered();
        annotations_.set(name, flag);
        return this;
    }

    private void ensureNotRegistered() {
        if (registered_) {
            throw new IllegalStateException("The tool '" + name_ + "' can't be changed anymore, it's already registered");
        }
    }

    private static JsonObject copy(JsonObject json) {
        return Json.parseObject(json.toString());
    }

    synchronized McpTool register() {
        if (registered_) {
            return this;
        }
        if (null == handler_) {
            throw new IllegalArgumentException("The tool '" + name_ + "' has no handler");
        }
        if (!"object".equals(input_.get("type"))) {
            throw new IllegalArgumentException("The type of the input schema of the tool '" + name_ + "' has to be object");
        }
        inputSchema_ = new McpSchema(input_, "the input schema of the tool '" + name_ + "'");
        if (output_ != null) {
            outputSchema_ = new McpSchema(output_, "the output schema of the tool '" + name_ + "'");
        }
        registered_ = true;
        return this;
    }

    McpSchema inputSchema() {
        return inputSchema_;
    }

    McpSchema outputSchema() {
        return outputSchema_;
    }

    McpResult call(McpCall call)
    throws Exception {
        return handler_.call(call);
    }

    JsonObject toJson(boolean onlyObjects) {
        var json = new JsonObject().set("name", name_);
        if (title_ != null) json.set("title", title_);
        if (description_ != null) json.set("description", description_);
        json.set("inputSchema", input_);
        if (output_ != null && (!onlyObjects || "object".equals(output_.get("type")))) {
            json.set("outputSchema", output_);
        }
        if (!annotations_.isEmpty()) json.set("annotations", annotations_);
        return json;
    }
}
