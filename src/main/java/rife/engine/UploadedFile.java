/*
 * Copyright 2001-2023 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.engine;

import rife.config.RifeConfig;
import rife.tools.ExceptionUtils;

import java.io.File;
import java.util.HashSet;
import java.util.Set;
import java.util.logging.Logger;

/**
 * An {@code UploadedFile} instance is created by the web engine when
 * files are uploaded through a multipart request.
 * <p>The uploaded files can be retrieved through the
 * {@code Context#file} method and its siblings.
 * <p>The temporary file is deleted when the request ends. Move or copy it
 * before that when you want to keep it, or when another thread or a later
 * request still needs it. A file that's still there when the JVM exits is
 * deleted then.
 *
 * @author Geert Bevin (gbevin[remove] at uwyn dot com)
 * @since 1.0
 */
public class UploadedFile implements Cloneable, AutoCloseable {
    // File.deleteOnExit() remembers every file until the JVM exits, while
    // these are forgotten when they're deleted; the shutdown hook is only
    // there while there are files, so that it doesn't keep the classes of an
    // undeployed web application in memory
    private static final Set<File> openFiles_ = new HashSet<>();
    private static Thread exitHook_ = null;

    private File tempFile_ = null;
    private String filename_ = null;
    private String contentType_ = null;
    private boolean sizeExceeded_ = false;

    /**
     * Create a new instance.
     * <p>This is an internal method, not intended to be used outside RIFE2.
     *
     * @param filename the file name that was uploaded
     * @param contentType the content type of the file
     * @since 1.0
     */
    public UploadedFile(String filename, String contentType) {
        filename_ = filename;
        contentType_ = contentType;
    }

    /**
     * Close the uploaded file and remove any temporary resources that were created.
     * <p>The web engine does this when the request ends. A file that was
     * moved somewhere else is left alone. A file that can't be deleted is
     * logged, and tried again when the JVM exits.
     *
     * @since 1.0
     */
    @Override
    public void close() {
        if (null == tempFile_) {
            return;
        }

        if (!tempFile_.delete() &&
            tempFile_.exists()) {
            // Windows doesn't delete a file that is still being read
            Logger.getLogger("rife.engine").warning("Couldn't delete the uploaded file '" + tempFile_ + "', it will be tried again when the JVM exits.");
            tempFile_.deleteOnExit();
        }
        forget(tempFile_);
    }

    private static void deleteWhenExiting(File file) {
        synchronized (openFiles_) {
            if (null == exitHook_) {
                // doesn't hold on to the application of the current thread
                var hook = new Thread(null, UploadedFile::handOverOpenFiles, "rife-uploaded-files", 0, false);
                hook.setContextClassLoader(null);
                try {
                    Runtime.getRuntime().addShutdownHook(hook);
                } catch (IllegalStateException e) {
                    // the JVM is exiting already
                    file.deleteOnExit();
                    return;
                }
                exitHook_ = hook;
            }
            openFiles_.add(file);
        }
    }

    private static void forget(File file) {
        synchronized (openFiles_) {
            openFiles_.remove(file);
            if (openFiles_.isEmpty() && exitHook_ != null) {
                try {
                    Runtime.getRuntime().removeShutdownHook(exitHook_);
                } catch (IllegalStateException e) {
                    // the JVM is exiting already
                }
                exitHook_ = null;
            }
        }
    }

    // the JVM deletes these after all the shutdown hooks are done, so that a
    // server can still finish its requests
    private static void handOverOpenFiles() {
        synchronized (openFiles_) {
            openFiles_.forEach(File::deleteOnExit);
            openFiles_.clear();
            exitHook_ = null;
        }
    }

    /**
     * Register a particular file as being the temporary file used for storage.
     * <p>This is an internal method, not intended to be used outside RIFE2.
     *
     * @param tempFile the temporary file that is being used
     * @since 1.0
     */
    public void setTempFile(File tempFile) {
        assert tempFile != null;
        assert tempFile.exists();
        assert tempFile.isFile();
        assert tempFile.canRead();

        tempFile_ = tempFile;
        deleteWhenExiting(tempFile);
    }

    /**
     * Indicates whether the maximum file size was exceeded during upload.
     * <p>This is an internal method, not intended to be used outside RIFE2.
     *
     * @param exceeded {@code true} if the maximum upload size was exceeded;
     *                             {@code false} otherwise
     * @since 1.0
     */
    public void setSizeExceeded(boolean exceeded) {
        sizeExceeded_ = exceeded;
    }

    /**
     * Retrieves the content type of the file.
     *
     * @return the content type of the uploaded file
     * @since 1.0
     */
    public String getContentType() {
        return contentType_;
    }

    /**
     * Retrieves the name of the file that was selected on the client when
     * uploading.
     *
     * @return the name of the original file that was uploaded
     * @since 1.0
     */
    public String getName() {
        return filename_;
    }

    /**
     * Retrieves the temporary file on the server that was created for the
     * upload.
     * <p>There's no file when the upload exceeded the size limit, check
     * {@link #wasSizeExceeded()} first.
     *
     * @return the temporary uploaded file; or
     * <p>{@code null} if the upload exceeded the size limit
     * @since 1.0
     */
    public File getFile() {
        return tempFile_;
    }

    /**
     * Indicates whether the uploaded file exceeded the file {@link
     * RifeConfig.EngineConfig#getFileUploadSizeLimit() upload size limit}.
     * <p>If the limit was exceeded, the temporary file will be
     * {@code null} and deleted from the server.
     *
     * @return {@code true} if the upload file size limit was exceeded;
     * or
     * <p>{@code false} otherwise
     * @since 1.0
     */
    public boolean wasSizeExceeded() {
        return sizeExceeded_;
    }

    public UploadedFile clone() {
        try {
            return (UploadedFile) super.clone();
        } catch (CloneNotSupportedException e) {
            Logger.getLogger("rife.engine").severe(ExceptionUtils.getExceptionStackTrace(e));
            return null;
        }
    }
}

