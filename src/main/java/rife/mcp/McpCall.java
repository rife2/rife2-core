/*
 * Copyright 2001-2026 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.mcp;

import rife.json.Json;
import rife.json.JsonObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.logging.Level;

/**
 * A call of a tool, or a request to read a resource.
 * <p>Messages can be sent to the client from any thread while the call runs.
 * Nothing is sent anymore after its answer, or once it's cancelled.
 *
 * @since 1.11.0
 */
public class McpCall {
    private static final long CHECK_INTERVAL = 1100;

    private final String name_;
    private final JsonObject arguments_;
    private final McpTransport transport_;
    private final Object progressToken_;
    private final McpLogLevel logLevel_;
    private final boolean goneIsCancelled_;

    // not a monitor, since a virtual thread that waits for one holds on to
    // its carrier thread before Java 24
    private final ReentrantLock lock_ = new ReentrantLock();
    private double lastProgress_ = Double.NEGATIVE_INFINITY;
    private boolean over_ = false;
    private boolean watched_ = false;
    private final CountDownLatch done_ = new CountDownLatch(1);
    // apart from the other one, which can be held while a client is slow
    private final ReentrantLock cancelLock_ = new ReentrantLock();
    private final List<Runnable> onCancelled_ = new ArrayList<>();
    private boolean ended_ = false;
    private volatile boolean cancelled_ = false;

    McpCall(String name, JsonObject arguments, McpTransport transport, Object progressToken, McpLogLevel logLevel, boolean goneIsCancelled) {
        name_ = name;
        arguments_ = arguments;
        transport_ = transport;
        progressToken_ = progressToken;
        logLevel_ = logLevel;
        goneIsCancelled_ = goneIsCancelled;
    }

    /**
     * Retrieves the name of the tool, or the URI of the resource.
     *
     * @return the name or the URI
     * @since 1.11.0
     */
    public String name() {
        return name_;
    }

    /**
     * Retrieves the arguments of the call, which match the input schema of
     * the tool.
     * <p>An argument that's left out isn't there, also when the schema has a
     * default for it. Use the methods that take a default value, like
     * {@code arguments().getInt("limit", 10)}.
     *
     * @return the arguments, which are empty for a resource
     * @since 1.11.0
     */
    public JsonObject arguments() {
        return arguments_;
    }

    /**
     * Tells the client how far the call is, when the total isn't known.
     *
     * @param progress how far the call is, in any unit
     * @param message  what's going on, or {@code null}
     * @return whether it was sent, see {@link #progress(double, double, String)}
     * @since 1.11.0
     */
    public boolean progress(double progress, String message) {
        return sendProgress(progress, null, message);
    }

    /**
     * Tells the client how far the call is.
     * <p>This is only sent when the client asked for it, and when the progress
     * is higher than what was sent before.
     *
     * @param progress how far the call is, in the same unit as the total
     * @param total    where the call ends
     * @param message  what's going on, or {@code null}
     * @return {@code true} when it was sent; or
     * <p>{@code false} otherwise, which doesn't mean that the call should
     * stop, see {@link #isCancelled} for that
     * @throws IllegalArgumentException when a number isn't finite
     * @since 1.11.0
     */
    public boolean progress(double progress, double total, String message) {
        return sendProgress(progress, total, message);
    }

    private boolean sendProgress(double progress, Double total, String message) {
        if (!Double.isFinite(progress) || (total != null && !Double.isFinite(total))) {
            throw new IllegalArgumentException("The progress and its total have to be finite numbers");
        }

        lock_.lock();
        try {
            if (null == progressToken_) {
                check();
                return false;
            }
            if (progress <= lastProgress_) {
                check();
                return false;
            }
            var params = new JsonObject()
                .set("progressToken", progressToken_)
                .set("progress", number(progress));
            if (total != null) params.set("total", number(total));
            if (message != null) params.set("message", message);
            if (!send("notifications/progress", params)) {
                return false;
            }
            lastProgress_ = progress;
            return true;
        } finally {
            lock_.unlock();
        }
    }

    // whole numbers are sent without a fraction
    private static Object number(double value) {
        if (value == Math.rint(value) && Math.abs(value) < 1L << 53) {
            return (long) value;
        }
        return value;
    }

    /**
     * Sends a log message to the client.
     * <p>This is only sent when the client wants messages of this level. Over
     * HTTP, the clients on a revision before 2026-07-28 never get any. The
     * protocol has deprecated log messages, so prefer {@link #progress} for
     * what a person should see.
     *
     * @param level  the severity of the message
     * @param logger the name of what sends it, or {@code null}
     * @param data   the message, or another value that can be turned into JSON
     * @return whether it was sent
     * @since 1.11.0
     */
    public boolean log(McpLogLevel level, String logger, Object data) {
        if (null == level) throw new IllegalArgumentException("level can't be null");
        if (null == logLevel_ || level.compareTo(logLevel_) < 0) {
            return false;
        }

        var params = new JsonObject().set("level", level.identifier());
        if (logger != null) params.set("logger", logger);
        params.set("data", Json.parse(Json.toString(data)));

        lock_.lock();
        try {
            return send("notifications/message", params);
        } finally {
            lock_.unlock();
        }
    }

    // only called with the lock
    private boolean send(String method, JsonObject params) {
        if (over_ || cancelled_ || !transport_.canSend()) {
            return false;
        }
        var sent = transport_.send(new JsonObject()
            .set("jsonrpc", "2.0")
            .set("method", method)
            .set("params", params)
            .toString());
        if (!sent && goneIsCancelled_) {
            cancel();
        }
        return sent;
    }

    /**
     * Indicates whether the client doesn't need the answer anymore, so that
     * a long call can stop.
     * <p>How that's found out depends on the client:
     * <ul>
     * <li>on stdio, it says so or it's gone
     * <li>over HTTP with revision 2026-07-28, it closes the connection. That's
     * only noticed when something is sent, so call {@link #progress} regularly,
     * also when the client didn't ask for progress, or use
     * {@link #onCancelled}, which checks it about every second.
     * <li>over HTTP with an earlier revision, it says so. A connection that's
     * lost doesn't cancel a call there. When the client asked for progress,
     * {@link #progress} returns {@code false} from then on. The message only works when it reaches the
     * same instance of the application.
     * </ul>
     * <p>None of these is certain, so a call that can take very long also needs
     * its own limit.
     *
     * @return {@code true} when the call was cancelled
     * @see #onCancelled
     * @since 1.11.0
     */
    public boolean isCancelled() {
        return cancelled_;
    }

    /**
     * Adds what has to happen as soon as the call is cancelled, for a handler
     * that waits for something else and can't check {@link #isCancelled} in
     * the meantime. For instance to interrupt itself:
     * <pre>
     * call.onCancelled(Thread.currentThread()::interrupt);</pre>
     * <p>RIFE2 never interrupts a handler on its own, since that can close
     * the files of an embedded database that others are using too.
     * <p>The action runs in another thread most of the time and has to be
     * quick, since other messages of the client can be waiting for it. It runs
     * once at most, right away when the call is already cancelled and never
     * after the handler has returned. It can't send anything with this call.
     *
     * @param action the action
     * @since 1.11.0
     */
    public void onCancelled(Runnable action) {
        if (null == action) throw new IllegalArgumentException("action can't be null");

        boolean watch;
        cancelLock_.lock();
        try {
            onCancelled_.add(action);
            runOnCancelled();
            watch = goneIsCancelled_ && !watched_;
            watched_ = true;
        } finally {
            cancelLock_.unlock();
        }
        if (watch && check()) {
            var watcher = new Thread(this::watch, "rife-mcp-watcher");
            watcher.setDaemon(true);
            watcher.start();
        }
    }

    // a handler that waits sends nothing, so the client is checked meanwhile
    private void watch() {
        try {
            while (!done_.await(CHECK_INTERVAL, TimeUnit.MILLISECONDS) && check()) {
                // the client is still there
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // false when there's nothing to check anymore
    private boolean check() {
        lock_.lock();
        try {
            if (over_ || cancelled_) {
                return false;
            }
            if (goneIsCancelled_ && !transport_.isThere()) {
                cancel();
                return false;
            }
            return true;
        } finally {
            lock_.unlock();
        }
    }

    // only called with the cancel lock
    private void runOnCancelled() {
        while (cancelled_ && !ended_ && !onCancelled_.isEmpty()) {
            try {
                onCancelled_.remove(0).run();
            } catch (RuntimeException e) {
                McpServer.LOGGER.log(Level.WARNING, "The onCancelled action of the call of " + name_ + " failed", e);
            }
        }
    }

    void cancel() {
        cancelLock_.lock();
        try {
            if (!ended_) {
                cancelled_ = true;
                runOnCancelled();
            }
        } finally {
            cancelLock_.unlock();
        }
    }

    // Called by the thread of the handler, false when the answer shouldn't be
    // sent anymore.
    boolean finish() {
        lock_.lock();
        try {
            over_ = true;
            done_.countDown();
        } finally {
            lock_.unlock();
        }
        cancelLock_.lock();
        try {
            ended_ = true;
            if (cancelled_) {
                // the thread goes on with something else
                Thread.interrupted();
            }
            return !cancelled_;
        } finally {
            cancelLock_.unlock();
        }
    }

    Object context() {
        return transport_.context();
    }
}
