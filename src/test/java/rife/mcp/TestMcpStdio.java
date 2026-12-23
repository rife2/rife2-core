/*
 * Copyright 2001-2026 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.mcp;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import rife.json.Json;
import rife.json.JsonObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
public class TestMcpStdio {
    private static final String INITIALIZE = """
        {"jsonrpc": "2.0", "id": 0, "method": "initialize", "params": {"protocolVersion": "2025-11-25", "capabilities": {}, "clientInfo": {"name": "c", "version": "1"}}}""";

    private final LinkedBlockingQueue<String> written_ = new LinkedBlockingQueue<>();
    private final CountDownLatch started_ = new CountDownLatch(1);
    private final CountDownLatch release_ = new CountDownLatch(1);
    private final LinkedBlockingQueue<String> events_ = new LinkedBlockingQueue<>();
    private final Map<String, McpCall> calls_ = new ConcurrentHashMap<>();
    private volatile boolean broken_ = false;
    private PipedOutputStream client_;
    private Thread serving_;
    private volatile Throwable failure_;

    private final OutputStream output_ = new OutputStream() {
        private final ByteArrayOutputStream line_ = new ByteArrayOutputStream();

        public void write(int b)
        throws IOException {
            if (broken_) {
                throw new IOException("closed");
            }
            if (b == '\n') {
                written_.add(line_.toString(StandardCharsets.UTF_8));
                line_.reset();
            } else {
                line_.write(b);
            }
        }
    };

    private McpServer server() {
        return new McpServer("shop", "1")
            .tool("wait", t -> t.handler(call -> {
                calls_.put("wait", call);
                call.onCancelled(Thread.currentThread()::interrupt);
                started_.countDown();
                try {
                    release_.await();
                } catch (InterruptedException e) {
                    events_.add("interrupted " + call.isCancelled());
                    throw e;
                }
                return McpResult.text("waited");
            }))
            .tool("quick", t -> t.handler(call -> {
                events_.add("quick " + Thread.currentThread().isInterrupted());
                return McpResult.text("quick");
            }));
    }

    @BeforeEach
    void setup()
    throws IOException {
        client_ = new PipedOutputStream();
    }

    @AfterEach
    void cleanup()
    throws Exception {
        release_.countDown();
        client_.close();
        if (serving_ != null) {
            serving_.join();
            if (failure_ != null) {
                throw new AssertionError(failure_);
            }
        }
    }

    private void serve(McpStdio stdio)
    throws IOException {
        var in = new PipedInputStream(client_, 65536);
        serving_ = new Thread(() -> {
            try {
                stdio.serve(in, output_);
            } catch (Throwable e) {
                failure_ = e;
            }
        });
        serving_.start();
    }

    private void send(String message)
    throws IOException {
        client_.write((message + "\n").getBytes(StandardCharsets.UTF_8));
        client_.flush();
    }

    private static String call(Object id, String tool) {
        return "{\"jsonrpc\": \"2.0\", \"id\": " + id + ", \"method\": \"tools/call\", \"params\": {\"name\": \"" + tool + "\", \"_meta\": {\"progressToken\": 5}}}";
    }

    private static String cancel(Object id) {
        return "{\"jsonrpc\": \"2.0\", \"method\": \"notifications/cancelled\", \"params\": {\"requestId\": " + id + "}}";
    }

    private JsonObject receive()
    throws InterruptedException {
        var message = written_.poll(10, TimeUnit.SECONDS);
        assertNotNull(message, "nothing was written");
        return Json.parseObject(message);
    }

    private String event()
    throws InterruptedException {
        return events_.poll(10, TimeUnit.SECONDS);
    }

    private void initialize()
    throws Exception {
        send(INITIALIZE);
        assertEquals("2025-11-25", receive().getObject("result").getString("protocolVersion"));
    }

    @Test
    void testRequestsAreAnsweredDuringACall()
    throws Exception {
        serve(new McpStdio(server()));
        initialize();
        send(call(1, "wait"));
        started_.await();
        send("{\"jsonrpc\": \"2.0\", \"id\": 2, \"method\": \"ping\"}");
        assertEquals(2, receive().getInt("id"));
        send("{\"jsonrpc\": \"2.0\", \"id\": 3, \"method\": \"tools/list\"}");
        assertEquals(3, receive().getInt("id"));
        release_.countDown();
        assertEquals(1, receive().getInt("id"));
    }

    @Test
    void testTheHandshakeComesFirst()
    throws Exception {
        serve(new McpStdio(server()));
        send("{\"jsonrpc\": \"2.0\", \"id\": 1, \"method\": \"tools/list\"}");
        assertEquals("The first request has to be initialize", receive().getObject("error").getString("message"));
        send(call(2, "quick"));
        assertEquals(-32600, receive().getObject("error").getInt("code"));
        send("{\"jsonrpc\": \"2.0\", \"id\": 3, \"method\": \"ping\"}");
        assertTrue(receive().containsKey("result"));
        // a request of the newest revision stands alone
        send("""
            {"jsonrpc": "2.0", "id": 4, "method": "server/discover", "params": {"_meta": {"io.modelcontextprotocol/protocolVersion": "2026-07-28", "io.modelcontextprotocol/clientCapabilities": {}}}}""");
        assertTrue(receive().containsKey("result"));
        initialize();
        send(call(5, "quick"));
        assertTrue(receive().containsKey("result"));
        assertEquals("quick false", event());
        assertNull(events_.poll());
    }

    @Test
    void testCancelledCalls()
    throws Exception {
        serve(new McpStdio(server()));
        initialize();
        send(call(1, "wait"));
        started_.await();
        send(call(2, "quick"));
        send(cancel(2));
        send(cancel("\"unknown\""));
        send(cancel("null"));
        // the same number, written in another way
        send(cancel("1.0"));
        assertEquals("interrupted true", event());
        send(call(3, "quick"));

        // neither cancelled call is answered, the one that waited never ran,
        // and the interruption doesn't reach the next one
        assertEquals(3, receive().getInt("id"));
        assertEquals("quick false", event());
        assertNull(events_.poll());
        assertFalse(calls_.get("wait").progress(1, "too late"));
        assertNull(written_.poll());
    }

    @Test
    void testACancelledRequestThatFailsIsntAnswered()
    throws Exception {
        serve(new McpStdio(server().unlistedTools(name -> {
            started_.countDown();
            try {
                release_.await();
            } catch (InterruptedException e) {
                events_.add("interrupted");
            }
            return null;
        })));
        initialize();
        send(call(1, "missing"));
        started_.await();
        send(cancel(1));
        // the answer to this one tells that the cancellation has arrived
        send("{\"jsonrpc\": \"2.0\", \"id\": 9, \"method\": \"ping\"}");
        assertEquals(9, receive().getInt("id"));
        release_.countDown();
        send(call(2, "quick"));
        assertEquals(2, receive().getInt("id"));
        assertEquals("quick false", event());
    }

    @Test
    void testAnIdCantBeUsedTwiceAtTheSameTime()
    throws Exception {
        serve(new McpStdio(server()));
        initialize();
        send(call(1, "wait"));
        started_.await();
        send(call(1, "quick"));
        assertEquals("There's already a request with this id", receive().getObject("error").getString("message"));
        release_.countDown();
        assertTrue(receive().containsKey("result"));
        send(call(1, "quick"));
        assertTrue(receive().containsKey("result"));
    }

    @Test
    void testCallsRunAtTheSameTimeWithMoreWorkers()
    throws Exception {
        serve(new McpStdio(server()).workers(2));
        initialize();
        send(call(1, "wait"));
        started_.await();
        send(call(2, "quick"));
        assertEquals(2, receive().getInt("id"));
        release_.countDown();
        assertEquals(1, receive().getInt("id"));
        assertThrows(IllegalArgumentException.class, () -> new McpStdio(server()).workers(0));
    }

    @Test
    void testReceivedCallsAreFinishedWhenTheInputEnds()
    throws Exception {
        serve(new McpStdio(server()));
        initialize();
        send(call(1, "wait"));
        started_.await();
        // the last line doesn't need an end
        client_.write(call(2, "quick").getBytes(StandardCharsets.UTF_8));
        client_.close();
        release_.countDown();
        assertEquals(1, receive().getInt("id"));
        assertEquals(2, receive().getInt("id"));
        serving_.join();
    }

    @Test
    void testALimitForTheLastCalls()
    throws Exception {
        serve(new McpStdio(server()).finishWithin(Duration.ofMillis(50)));
        initialize();
        send(call(1, "wait"));
        started_.await();
        send(call(2, "quick"));
        client_.close();
        serving_.join();
        assertEquals("interrupted true", event());
        assertNull(events_.poll());
        assertNull(written_.poll());
        assertThrows(IllegalArgumentException.class, () -> new McpStdio(server()).finishWithin(Duration.ofMillis(-1)));
    }

    @Test
    void testNoCallStartsWhileTheOthersAreCancelled()
    throws Exception {
        var slow = new CountDownLatch(1);
        var server = server().tool("slow", t -> t.handler(call -> {
            var thread = Thread.currentThread();
            call.onCancelled(() -> {
                // the worker of the first call has time for the next one
                try {
                    Thread.sleep(50);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                thread.interrupt();
            });
            slow.countDown();
            release_.await();
            return McpResult.text("");
        }));
        serve(new McpStdio(server).workers(2).finishWithin(Duration.ZERO));
        initialize();
        // the calls are cancelled in the order of these ids
        send(call(1, "wait"));
        send(call(2, "slow"));
        started_.await();
        slow.await();
        send(call(3, "quick"));
        client_.close();
        serving_.join();
        assertEquals("interrupted true", event());
        assertNull(events_.poll());
        assertNull(written_.poll());
    }

    @Test
    void testEverythingStopsWhenTheOutputIsGone()
    throws Exception {
        serve(new McpStdio(server()));
        initialize();
        send(call(1, "wait"));
        started_.await();
        send(call(2, "quick"));
        broken_ = true;
        assertFalse(calls_.get("wait").progress(1, "to nobody"));
        assertEquals("interrupted true", event());
        client_.close();
        serving_.join();
        assertNull(events_.poll());
        assertNull(written_.poll());
    }

    @Test
    void testAPrintStreamThatIsGone()
    throws Exception {
        // like System.out, which never throws
        var in = new PipedInputStream(client_, 65536);
        serving_ = new Thread(() -> {
            try {
                new McpStdio(server()).serve(in, new PrintStream(output_, true));
            } catch (Throwable e) {
                failure_ = e;
            }
        });
        serving_.start();
        initialize();
        send(call(1, "wait"));
        started_.await();
        broken_ = true;
        assertFalse(calls_.get("wait").progress(1, "to nobody"));
        assertEquals("interrupted true", event());
    }

    @Test
    void testInterruptedWhileTheLastCallsRun()
    throws Exception {
        serve(new McpStdio(server()));
        initialize();
        send(call(1, "wait"));
        started_.await();
        client_.close();
        serving_.interrupt();
        serving_.join();
        assertEquals("interrupted true", event());
        assertInstanceOf(InterruptedIOException.class, failure_);
        failure_ = null;
    }

    @Test
    void testMessagesFromSeveralThreads()
    throws Exception {
        serve(new McpStdio(new McpServer("shop", "1").tool("many", t -> t.handler(call -> {
            var threads = new ArrayList<Thread>();
            for (var i = 0; i < 4; ++i) {
                var thread = new Thread(() -> {
                    for (var j = 0; j < 50; ++j) {
                        call.log(McpLogLevel.INFO, "many", "x".repeat(200));
                        call.progress(j, null);
                    }
                });
                threads.add(thread);
                thread.start();
            }
            for (var thread : threads) {
                thread.join();
            }
            return McpResult.text("done");
        }))));
        initialize();
        send(call(1, "many"));
        var logs = 0;
        var last = -1L;
        JsonObject message;
        while (!(message = receive()).containsKey("result")) {
            if ("notifications/message".equals(message.getString("method"))) {
                logs += 1;
            } else {
                var progress = message.getObject("params").getLong("progress");
                assertTrue(progress > last);
                last = progress;
            }
        }
        assertEquals(200, logs);
        assertEquals(49, last);
    }

    @Test
    void testLogLevel()
    throws Exception {
        serve(new McpStdio(new McpServer("shop", "1").tool("log", t -> t.handler(call -> {
            call.log(McpLogLevel.DEBUG, null, "debug");
            call.log(McpLogLevel.INFO, null, "info");
            call.log(McpLogLevel.ERROR, null, "error");
            return McpResult.text("");
        }))));
        initialize();
        send(call(1, "log"));
        assertEquals("info", receive().getObject("params").getString("data"));
        assertEquals("error", receive().getObject("params").getString("data"));
        assertEquals(1, receive().getInt("id"));
        send("{\"jsonrpc\": \"2.0\", \"id\": 2, \"method\": \"logging/setLevel\", \"params\": {\"level\": \"warning\"}}");
        assertEquals(2, receive().getInt("id"));
        send(call(3, "log"));
        assertEquals("error", receive().getObject("params").getString("data"));
        assertEquals(3, receive().getInt("id"));
    }

    @Test
    void testLongMessagesAreRefused()
    throws Exception {
        var out = new ByteArrayOutputStream();
        var ping = "{\"jsonrpc\": \"2.0\", \"id\": 1, \"method\": \"ping\"}";
        new McpStdio(server()).maxMessageLength(ping.length()).serve(
            new ByteArrayInputStream((ping + " \n" + ping + "\r\n\n \n" + ping).getBytes(StandardCharsets.UTF_8)), out);
        // a carriage return counts too
        assertEquals(List.of(
            "{\"jsonrpc\":\"2.0\",\"error\":{\"code\":-32600,\"message\":\"The message is longer than " + ping.length() + " characters\"}}",
            "{\"jsonrpc\":\"2.0\",\"error\":{\"code\":-32600,\"message\":\"The message is longer than " + ping.length() + " characters\"}}",
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}"), out.toString(StandardCharsets.UTF_8).lines().toList());
    }

    @Test
    void testTextOutsideOfAscii()
    throws Exception {
        var out = new ByteArrayOutputStream();
        new McpStdio(new McpServer("shop", "1")).serve(
            new ByteArrayInputStream("{\"jsonrpc\": \"2.0\", \"id\": \"caf\u00e9 \u2615\", \"method\": \"ping\"}\n".getBytes(StandardCharsets.UTF_8)), out);
        assertEquals("caf\u00e9 \u2615", Json.parseObject(out.toString(StandardCharsets.UTF_8)).getString("id"));
    }
}
