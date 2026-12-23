/*
 * Copyright 2001-2026 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.mcp;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.logging.Level;

/**
 * Serves an {@link McpServer} over standard input and output, for a client
 * that launches the application itself:
 * <pre>
 * new McpStdio(server).serve(System.in, System.out);</pre>
 * <p>Nothing else may be written to the output meanwhile. An application whose
 * code prints to {@code System.out} should keep the original stream for this,
 * and replace {@code System.out} with {@code System.err}.
 * <p>Tool calls and the reading of resources run on worker threads, a single
 * one by default. The other requests are answered while those run.
 *
 * @see McpServer
 * @since 1.11.0
 */
public class McpStdio {
    /**
     * The longest message that's accepted by default, in characters.
     *
     * @since 1.11.0
     */
    public static final int DEFAULT_MAX_MESSAGE_LENGTH = 4_000_000;

    private static final int CLEANUP_SECONDS = 5;

    private final McpServer server_;
    private int workers_ = 1;
    private Duration finishWithin_ = null;
    private int maxMessageLength_ = DEFAULT_MAX_MESSAGE_LENGTH;

    /**
     * Creates a new instance for a server.
     *
     * @param server the server to serve
     * @since 1.11.0
     */
    public McpStdio(McpServer server) {
        if (null == server) throw new IllegalArgumentException("server can't be null");

        server_ = server;
    }

    /**
     * Sets how many calls can run at the same time, the others wait for their
     * turn. It's 1 by default, so that calls never get in each other's way.
     *
     * @param count the number of worker threads
     * @return this instance
     * @since 1.11.0
     */
    public McpStdio workers(int count) {
        if (count < 1) throw new IllegalArgumentException("count has to be at least 1");

        workers_ = count;
        return this;
    }

    /**
     * Sets the longest message that's accepted.
     *
     * @param characters the number of characters
     * @return this instance
     * @see #DEFAULT_MAX_MESSAGE_LENGTH
     * @since 1.11.0
     */
    public McpStdio maxMessageLength(int characters) {
        if (characters < 1) throw new IllegalArgumentException("characters has to be at least 1");

        maxMessageLength_ = characters;
        return this;
    }

    /**
     * Sets how long the calls that were received can still run after the
     * input has ended. Those that aren't done by then are cancelled, and
     * {@link #serve} returns at most five seconds later.
     * <p>The input also ends when a client crashes. Without a limit, which is
     * the default, a call that waits then keeps the program running, and
     * whatever it uses.
     *
     * @param limit the limit, or {@code null} for none
     * @return this instance
     * @since 1.11.0
     */
    public McpStdio finishWithin(Duration limit) {
        if (limit != null && limit.isNegative()) throw new IllegalArgumentException("limit can't be negative");

        finishWithin_ = limit;
        return this;
    }

    /**
     * Answers messages until the input ends.
     * <p>The calls that were received by then are still finished and
     * answered, unless {@link #finishWithin} sets a limit. When the output can't be written anymore, the client is gone:
     * the calls that wait are dropped, and those that run are cancelled.
     *
     * @param in  the stream to read messages from, one on each line
     * @param out the stream to write messages to
     * @throws IOException            when the input can't be read
     * @throws InterruptedIOException when this thread is interrupted while it
     *                                waits for the last calls, which are then
     *                                cancelled
     * @since 1.11.0
     */
    public void serve(InputStream in, OutputStream out)
    throws IOException {
        new Connection(out).serve(new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8)));
    }

    private class Connection {
        private final OutputStream out_;
        private final ReentrantLock writeLock_ = new ReentrantLock();
        private final McpServer.Session session_ = new McpServer.Session();
        private final Map<Object, Request> requests_ = new ConcurrentHashMap<>();
        private volatile boolean gone_ = false;
        private volatile boolean stopping_ = false;

        Connection(OutputStream out) {
            out_ = out;
        }

        void serve(Reader reader)
        throws IOException {
            var workers = Executors.newFixedThreadPool(workers_, task -> {
                var thread = new Thread(task, "rife-mcp");
                thread.setDaemon(true);
                return thread;
            });
            try {
                var line = new StringBuilder();
                Boolean complete;
                while (!gone_ && (complete = readLine(reader, line)) != null) {
                    if (!complete) {
                        write(McpServer.error(null, 0, McpException.INVALID_REQUEST, "The message is longer than " + maxMessageLength_ + " characters", null).body());
                        continue;
                    }
                    if (line.toString().isBlank()) {
                        continue;
                    }
                    var message = McpMessage.parse(line.toString());
                    if (!message.isCall()) {
                        if (message.cancelled() != null) {
                            var request = requests_.get(message.cancelled());
                            if (request != null) {
                                request.cancel();
                            }
                        }
                        write(server_.answer(message, new McpTransport() {}, session_).body());
                        continue;
                    }
                    var request = new Request(message);
                    if (requests_.putIfAbsent(McpMessage.key(message.id()), request) != null) {
                        write(McpServer.error(message.id(), 0, McpException.INVALID_REQUEST, "There's already a request with this id", null).body());
                        continue;
                    }
                    workers.execute(request);
                }
            } finally {
                workers.shutdown();
                try {
                    var limit = finishWithin_;
                    if (limit == null) {
                        while (!workers.awaitTermination(1, TimeUnit.HOURS)) {
                            // the calls that were received are finished, however long they take
                        }
                    } else if (!workers.awaitTermination(limit.toMillis(), TimeUnit.MILLISECONDS)) {
                        cancelAll();
                        // they can still clean up, the threads don't keep the program running
                        workers.awaitTermination(CLEANUP_SECONDS, TimeUnit.SECONDS);
                    }
                } catch (InterruptedException e) {
                    cancelAll();
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("Interrupted while the last MCP calls were running");
                }
            }
        }

        // Reads a line without its end. Returns false when it was too long,
        // the rest of it is then skipped, and null at the end of the input.
        private Boolean readLine(Reader reader, StringBuilder line)
        throws IOException {
            line.setLength(0);
            var length = 0L;
            int c;
            while ((c = reader.read()) != -1 && c != '\n') {
                length += 1;
                if (length <= maxMessageLength_) {
                    line.append((char) c);
                }
            }
            if (c == -1 && length == 0) {
                return null;
            }
            return length <= maxMessageLength_;
        }

        private void cancelAll() {
            // when a call ends, the next one would start before it's cancelled
            stopping_ = true;
            requests_.values().forEach(Request::cancel);
        }

        private boolean write(String message) {
            if (message == null) {
                return !gone_;
            }
            writeLock_.lock();
            try {
                if (gone_) {
                    return false;
                }
                out_.write((message + "\n").getBytes(StandardCharsets.UTF_8));
                out_.flush();
                // System.out never throws
                if (out_ instanceof PrintStream stream && stream.checkError()) {
                    throw new IOException("The output can't be written to anymore");
                }
                return true;
            } catch (IOException e) {
                McpServer.LOGGER.log(Level.FINE, "The MCP client is gone", e);
                gone_ = true;
            } finally {
                writeLock_.unlock();
            }
            cancelAll();
            return false;
        }

        private class Request implements Runnable, McpTransport {
            private final McpMessage message_;
            private final ReentrantLock lock_ = new ReentrantLock();
            private McpCall call_ = null;
            private boolean cancelled_ = false;

            Request(McpMessage message) {
                message_ = message;
            }

            @Override
            public void run() {
                lock_.lock();
                try {
                    if (cancelled_ || gone_ || stopping_) {
                        requests_.remove(McpMessage.key(message_.id()));
                        return;
                    }
                } finally {
                    lock_.unlock();
                }

                String answer = null;
                try {
                    answer = server_.answer(message_, this, session_).body();
                } finally {
                    requests_.remove(McpMessage.key(message_.id()));
                    lock_.lock();
                    try {
                        if (cancelled_) {
                            answer = null;
                        }
                    } finally {
                        lock_.unlock();
                    }
                    write(answer);
                }
            }

            void cancel() {
                lock_.lock();
                try {
                    cancelled_ = true;
                    if (call_ != null) {
                        call_.cancel();
                    }
                } finally {
                    lock_.unlock();
                }
            }

            @Override
            public void started(McpCall call) {
                lock_.lock();
                try {
                    call_ = call;
                    if (cancelled_) {
                        call.cancel();
                    }
                } finally {
                    lock_.unlock();
                }
            }

            @Override
            public boolean canSend() {
                return true;
            }

            @Override
            public boolean send(String message) {
                return write(message);
            }
        }
    }
}
