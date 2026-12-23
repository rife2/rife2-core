/*
 * Copyright 2001-2026 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.engine;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

public class TestUploadedFile {
    @TempDir
    Path directory_;

    private int warningsWhileClosing(UploadedFile file) {
        var warnings = new ArrayList<LogRecord>();
        var handler = new Handler() {
            public void publish(LogRecord record) { warnings.add(record); }
            public void flush() { }
            public void close() { }
        };
        var logger = Logger.getLogger("rife.engine");
        logger.addHandler(handler);
        try {
            file.close();
            file.close();
        } finally {
            logger.removeHandler(handler);
        }
        return warnings.size();
    }

    private UploadedFile uploaded(Path path)
    throws Exception {
        Files.writeString(path, "content");
        var file = new UploadedFile("doc.txt", "text/plain");
        file.setTempFile(path.toFile());
        return file;
    }

    @Test
    void testCloseDeletesTheFile()
    throws Exception {
        var path = directory_.resolve("upload");
        assertEquals(0, warningsWhileClosing(uploaded(path)));
        assertFalse(Files.exists(path));
        assertEquals(0, warningsWhileClosing(new UploadedFile("empty", "text/plain")));
    }

    @Test
    void testCloseLeavesAFileThatWasMoved()
    throws Exception {
        var path = directory_.resolve("upload");
        var file = uploaded(path);
        var moved = directory_.resolve("moved");
        Files.move(path, moved);
        assertEquals(0, warningsWhileClosing(file));
        assertEquals("content", Files.readString(moved));
    }

    private static Thread exitHook()
    throws Exception {
        var field = UploadedFile.class.getDeclaredField("exitHook_");
        field.setAccessible(true);
        return (Thread) field.get(null);
    }

    // runs in its own JVM, with a directory as its argument
    public static class FilesUntilExit {
        private static UploadedFile open(Path path)
        throws Exception {
            Files.writeString(path, "content");
            var file = new UploadedFile("doc.txt", "text/plain");
            file.setTempFile(path.toFile());
            return file;
        }

        public static void main(String[] arguments)
        throws Exception {
            var directory = Path.of(arguments[0]);
            var closed = open(directory.resolve("closed"));
            if (exitHook().getContextClassLoader() != null) throw new IllegalStateException("the hook keeps the application");
            closed.close();
            if (exitHook() != null) throw new IllegalStateException("the hook stayed");
            Files.writeString(directory.resolve("closed"), "in its place");

            open(directory.resolve("open"));
            var moved = open(directory.resolve("moving"));
            Files.move(moved.getFile().toPath(), directory.resolve("moved"));

            // can't be deleted when it's closed, only later
            var refused = open(directory.resolve("refused"));
            Files.delete(directory.resolve("refused"));
            Files.createDirectory(directory.resolve("refused"));
            var inside = Files.createFile(directory.resolve("refused").resolve("inside"));
            Logger.getLogger("rife.engine").setLevel(Level.OFF);
            refused.close();
            Files.delete(inside);

            // a server that still handles its requests while the JVM exits
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try {
                    Thread.sleep(200);
                    if (Files.exists(directory.resolve("open"))) {
                        Files.createFile(directory.resolve("still-there"));
                    }
                    open(directory.resolve("late"));
                    open(directory.resolve("late-closed")).close();
                } catch (Exception e) {
                    e.printStackTrace();
                }
            }));
        }
    }

    @Test
    void testFilesThatNothingClosesAreDeletedWhenTheJvmExits()
    throws Exception {
        var output = directory_.resolve("output");
        var files = Files.createDirectory(directory_.resolve("files"));
        var process = new ProcessBuilder(ProcessHandle.current().info().command().orElseThrow(),
            "-ea", "-cp", System.getProperty("java.class.path"), FilesUntilExit.class.getName(), files.toString())
            .redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            assertTrue(process.waitFor(60, TimeUnit.SECONDS));
        } finally {
            process.destroyForcibly();
        }
        assertEquals(0, process.exitValue(), Files.readString(output));
        assertEquals("", Files.readString(output));
        assertEquals(Set.of("closed", "moved", "still-there"), Set.of(files.toFile().list()));
        assertEquals("in its place", Files.readString(files.resolve("closed")));
    }

    @Test
    void testCloseReportsAFileThatCantBeDeleted()
    throws Exception {
        var path = directory_.resolve("upload");
        var file = uploaded(path);
        // a directory that isn't empty can't be deleted on any platform
        Files.delete(path);
        Files.createDirectory(path);
        Files.createFile(path.resolve("inside"));
        assertEquals(2, warningsWhileClosing(file));
        // the hook would keep the classes of an undeployed application
        assertNull(exitHook());
    }
}
