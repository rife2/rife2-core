/*
 * Copyright 2001-2026 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.mcp;

import rife.json.JsonObject;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Base64;

/**
 * A text that a client can read from an {@link McpServer}.
 * <p>A resource can't be changed anymore once it's registered.
 *
 * @since 1.11.0
 */
public class McpResource {
    private final String uri_;
    private final String name_;
    private String title_ = null;
    private String description_ = null;
    private String mimeType_ = null;
    private McpResourceReader reader_ = null;
    private McpBinaryReader binaryReader_ = null;
    private volatile boolean registered_ = false;

    /**
     * Creates a new resource.
     *
     * @param uri  the absolute URI that identifies the resource, with a scheme
     *             that you choose, like {@code shop://catalog}
     * @param name the name of the resource
     * @throws IllegalArgumentException when the URI isn't absolute or the name
     *                                  is empty
     * @since 1.11.0
     */
    public McpResource(String uri, String name) {
        if (null == uri) throw new IllegalArgumentException("uri can't be null");
        if (null == name || name.isBlank()) throw new IllegalArgumentException("name can't be empty");
        if (!isValidUri(uri)) throw new IllegalArgumentException("The URI '" + uri + "' of a resource has to be valid and absolute, like shop://catalog");

        uri_ = uri;
        name_ = name;
    }

    static boolean isValidUri(String uri) {
        try {
            return new URI(uri).isAbsolute();
        } catch (URISyntaxException e) {
            return false;
        }
    }

    /**
     * Retrieves the URI of the resource.
     *
     * @return the URI
     * @since 1.11.0
     */
    public String uri() {
        return uri_;
    }

    /**
     * Sets the title that people see.
     *
     * @param title the title
     * @return this resource
     * @since 1.11.0
     */
    public McpResource title(String title) {
        ensureNotRegistered();
        title_ = title;
        return this;
    }

    /**
     * Sets the description of what the resource contains.
     *
     * @param description the description
     * @return this resource
     * @since 1.11.0
     */
    public McpResource description(String description) {
        ensureNotRegistered();
        description_ = description;
        return this;
    }

    /**
     * Sets the MIME type of the text.
     *
     * @param mimeType the MIME type
     * @return this resource
     * @since 1.11.0
     */
    public McpResource mimeType(String mimeType) {
        ensureNotRegistered();
        mimeType_ = mimeType;
        return this;
    }

    /**
     * Sets what reads the text. This or {@link #binaryReader} is required.
     *
     * @param reader the reader
     * @return this resource
     * @since 1.11.0
     */
    public McpResource reader(McpResourceReader reader) {
        ensureNotRegistered();
        reader_ = reader;
        return this;
    }

    /**
     * Sets what reads the bytes of a resource that isn't a text, instead of
     * {@link #reader}.
     *
     * @param reader the reader
     * @return this resource
     * @since 1.11.0
     */
    public McpResource binaryReader(McpBinaryReader reader) {
        ensureNotRegistered();
        binaryReader_ = reader;
        return this;
    }

    private void ensureNotRegistered() {
        if (registered_) {
            throw new IllegalStateException("The resource '" + uri_ + "' can't be changed anymore, it's already registered");
        }
    }

    McpResource register() {
        if (reader_ != null && binaryReader_ != null) {
            throw new IllegalArgumentException("The resource '" + uri_ + "' has two readers");
        }
        if (null == reader_ && null == binaryReader_) {
            throw new IllegalArgumentException("The resource '" + uri_ + "' has no reader");
        }
        registered_ = true;
        return this;
    }

    // null when it doesn't exist
    JsonObject read(McpCall call)
    throws Exception {
        if (reader_ != null) {
            var text = reader_.read(call);
            return text == null ? null : contents("text", text);
        }
        var bytes = binaryReader_.read(call);
        return bytes == null ? null : contents("blob", Base64.getEncoder().encodeToString(bytes));
    }

    JsonObject toJson() {
        var json = new JsonObject()
            .set("uri", uri_)
            .set("name", name_);
        if (title_ != null) json.set("title", title_);
        if (description_ != null) json.set("description", description_);
        if (mimeType_ != null) json.set("mimeType", mimeType_);
        return json;
    }

    private JsonObject contents(String key, String value) {
        var contents = new JsonObject().set("uri", uri_);
        if (mimeType_ != null) contents.set("mimeType", mimeType_);
        contents.set(key, value);
        return new JsonObject().array("contents", c -> c.append(contents));
    }
}
