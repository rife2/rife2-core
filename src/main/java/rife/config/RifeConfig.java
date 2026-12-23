/*
 * Copyright 2001-2023 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.config;

import rife.config.exceptions.DateFormatInitializationException;
import rife.template.TemplateFactory;
import rife.tools.Localization;
import rife.tools.StringUtils;

import java.io.File;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.*;

/**
 * Provides configuration over RIFE2 itself.
 *
 * @author Geert Bevin (gbevin[remove] at uwyn dot com)
 * @since 1.0
 */
public class RifeConfig {
    protected RifeConfig() {
    }

    /**
     * Returns the shared singleton instance of the
     * {@code RifeConfig} class.
     *
     * @return the singleton {@code RifeConfig} instance
     * @since 1.0
     */
    public static RifeConfig instance() {
        return RifeConfigSingleton.INSTANCE;
    }

    public static GlobalConfig global() {
        return instance().global;
    }

    public static AuthenticationConfig authentication() {
        return instance().authentication;
    }

    public static DatabaseConfig database() {
        return instance().database;
    }

    public static CmfConfig cmf() {
        return instance().cmf;
    }

    public static EngineConfig engine() {
        return instance().engine;
    }

    public static MigrationsConfig migrations() {
        return instance().migrations;
    }

    public static ResourcesConfig resources() {
        return instance().resources;
    }

    public static SchedulerConfig scheduler() {
        return instance().scheduler;
    }

    public static TemplateConfig template() {
        return instance().template;
    }

    public static ToolsConfig tools() {
        return instance().tools;
    }

    public static XmlConfig xml() {
        return instance().xml;
    }

    /**
     * Saves every setting of this {@code RifeConfig}, so that they can be
     * restored by closing the returned instance.
     * <p>
     * Since {@code RifeConfig} is shared by the whole JVM, tests use this to
     * undo the settings that they, or the sites they run, change:
     * <pre>
     * try (var saved = RifeConfig.instance().save()) {
     *     RifeConfig.engine().setProxyRootUrl("https://example.com");
     *     // ...
     * }
     * </pre>
     * <p>
     * Only the settings are restored, not what was already built from them,
     * like templates that were compiled. A setting that's generated when it's
     * first used, like the engine secret, goes back to not being set when it
     * wasn't, and is generated again. Code that runs at the same time on
     * other threads sees the changes too.
     *
     * @return the saved settings, that restore this {@code RifeConfig} when
     * they're closed
     * @see #withSaved
     * @since 1.11.0
     */
    public Saved save() {
        return new Saved(this);
    }

    /**
     * Runs an action and restores every setting of this {@code RifeConfig}
     * afterwards, also when the action throws.
     *
     * @param action the action to run
     * @param <E>    the type of exception that the action can throw
     * @throws E when the action threw it
     * @see #save
     * @since 1.11.0
     */
    public <E extends Exception> void withSaved(SavedAction<E> action)
    throws E {
        try (var saved = save()) {
            action.run();
        }
    }

    /**
     * An action that {@link #withSaved} runs.
     *
     * @param <E> the type of exception that the action can throw
     * @since 1.11.0
     */
    @FunctionalInterface
    public interface SavedAction<E extends Exception> {
        /**
         * Runs the action.
         *
         * @throws E when the action fails
         * @since 1.11.0
         */
        void run()
        throws E;
    }

    /**
     * The settings of a {@code RifeConfig}, saved by {@link #save}.
     *
     * @since 1.11.0
     */
    public static final class Saved implements AutoCloseable {
        private final RifeConfig config_;
        private final RifeConfig settings_ = new RifeConfig();

        private Saved(RifeConfig config) {
            config_ = config;
            settings_.copyFrom(config);
        }

        /**
         * Restores the saved settings. This can be called more than once.
         *
         * @since 1.11.0
         */
        @Override
        public void close() {
            config_.copyFrom(settings_);
        }
    }

    // a saved collection is copied, since setters keep the collection they're
    // given and getters return it, so it can be changed after it's saved;
    // the immutable defaults are kept as they are
    private static Collection<String> copyCollection(Collection<String> collection, Collection<String> unchangeable) {
        if (null == collection || collection == unchangeable) {
            return collection;
        }
        return new ArrayList<>(collection);
    }

    private static Set<String> copySet(Set<String> set, Set<String> unchangeable) {
        if (null == set || set == unchangeable) {
            return set;
        }
        return new LinkedHashSet<>(set);
    }

    private void copyFrom(RifeConfig other) {
        global.copyFrom(other.global);
        authentication.copyFrom(other.authentication);
        database.copyFrom(other.database);
        cmf.copyFrom(other.cmf);
        engine.copyFrom(other.engine);
        migrations.copyFrom(other.migrations);
        resources.copyFrom(other.resources);
        scheduler.copyFrom(other.scheduler);
        template.copyFrom(other.template);
        tools.copyFrom(other.tools);
        xml.copyFrom(other.xml);
    }

    public final GlobalConfig global = new GlobalConfig();
    public final AuthenticationConfig authentication = new AuthenticationConfig();
    public final DatabaseConfig database = new DatabaseConfig();
    public final CmfConfig cmf = new CmfConfig();
    public final EngineConfig engine = new EngineConfig();
    public final MigrationsConfig migrations = new MigrationsConfig();
    public final ResourcesConfig resources = new ResourcesConfig();
    public final SchedulerConfig scheduler = new SchedulerConfig();
    public final TemplateConfig template = new TemplateConfig();
    public final ToolsConfig tools = new ToolsConfig();
    public final XmlConfig xml = new XmlConfig();

    public class GlobalConfig {
        private String tempPath_ = StringUtils.stripFromEnd(System.getProperty("java.io.tmpdir"), File.separator);
        private int autoReloadDelay_ = DEFAULT_AUTO_RELOAD_DELAY;

        private void copyFrom(GlobalConfig other) {
            tempPath_ = other.tempPath_;
            autoReloadDelay_ = other.autoReloadDelay_;
        }

        public static final int DEFAULT_AUTO_RELOAD_DELAY = 10 * 1000;

        public String getTempPath() {
            return tempPath_;
        }

        public GlobalConfig setTempPath(String path) {
            if (null == path) throw new IllegalArgumentException("path can't be null.");
            if (path.isEmpty()) throw new IllegalArgumentException("path can't be empty.");
            tempPath_ = path;
            return this;
        }

        public int getAutoReloadDelay() {
            return autoReloadDelay_;
        }

        public GlobalConfig setAutoReloadDelay(int delay) {
            autoReloadDelay_ = delay;
            return this;
        }
    }

    public class AuthenticationConfig {
        private int loginMinimumLength_ = DEFAULT_LOGIN_MINIMUM_LENGTH;
        private int loginMaximumLength_ = DEFAULT_LOGIN_MAXIMUM_LENGTH;
        private int passwordMinimumLength_ = DEFAULT_PASSWORD_MINIMUM_LENGTH;
        private int passwordMaximumLength_ = DEFAULT_PASSWORD_MAXIMUM_LENGTH;
        private int roleNameMaximumLength_ = DEFAULT_ROLE_NAME_MAXIMUM_LENGTH;
        private long sessionDuration_ = DEFAULT_SESSION_DURATION;
        private int sessionPurgeFrequency_ = DEFAULT_SESSION_PURGE_FREQUENCY;
        private int sessionPurgeScale_ = DEFAULT_SESSION_PURGE_SCALE;
        private boolean sessionRestrictAuthData_ = DEFAULT_SESSION_RESTRICT_AUTH_DATA;
        private long rememberDuration_ = DEFAULT_REMEMBER_DURATION;
        private int rememberPurgeFrequency_ = DEFAULT_REMEMBER_PURGE_FREQUENCY;
        private int rememberPurgeScale_ = DEFAULT_REMEMBER_PURGE_SCALE;
        private int tokenPurgeFrequency_ = DEFAULT_TOKEN_PURGE_FREQUENCY;
        private int tokenPurgeScale_ = DEFAULT_TOKEN_PURGE_SCALE;
        private String tableRole_ = DEFAULT_TABLE_ROLE;
        private String sequenceRole_ = DEFAULT_SEQUENCE_ROLE;
        private String tableUser_ = DEFAULT_TABLE_USER;
        private String tableRoleLink_ = DEFAULT_TABLE_ROLELINK;
        private String tableAuthentication_ = DEFAULT_TABLE_AUTHENTICATION;
        private String tableRemember_ = DEFAULT_TABLE_REMEMBER;
        private String tableToken_ = DEFAULT_TABLE_TOKEN;

        private void copyFrom(AuthenticationConfig other) {
            loginMinimumLength_ = other.loginMinimumLength_;
            loginMaximumLength_ = other.loginMaximumLength_;
            passwordMinimumLength_ = other.passwordMinimumLength_;
            passwordMaximumLength_ = other.passwordMaximumLength_;
            roleNameMaximumLength_ = other.roleNameMaximumLength_;
            sessionDuration_ = other.sessionDuration_;
            sessionPurgeFrequency_ = other.sessionPurgeFrequency_;
            sessionPurgeScale_ = other.sessionPurgeScale_;
            sessionRestrictAuthData_ = other.sessionRestrictAuthData_;
            rememberDuration_ = other.rememberDuration_;
            rememberPurgeFrequency_ = other.rememberPurgeFrequency_;
            rememberPurgeScale_ = other.rememberPurgeScale_;
            tokenPurgeFrequency_ = other.tokenPurgeFrequency_;
            tokenPurgeScale_ = other.tokenPurgeScale_;
            tableRole_ = other.tableRole_;
            sequenceRole_ = other.sequenceRole_;
            tableUser_ = other.tableUser_;
            tableRoleLink_ = other.tableRoleLink_;
            tableAuthentication_ = other.tableAuthentication_;
            tableRemember_ = other.tableRemember_;
            tableToken_ = other.tableToken_;
        }

        public static final int DEFAULT_LOGIN_MINIMUM_LENGTH = 5;
        public static final int DEFAULT_LOGIN_MAXIMUM_LENGTH = 40;
        public static final int DEFAULT_PASSWORD_MINIMUM_LENGTH = 5;
        public static final int DEFAULT_PASSWORD_MAXIMUM_LENGTH = 100;
        public static final int DEFAULT_ROLE_NAME_MAXIMUM_LENGTH = 20;
        public static final long DEFAULT_SESSION_DURATION = 1000 * 60 * 20;        // 20 minutes
        public static final int DEFAULT_SESSION_PURGE_FREQUENCY = 20;              // 20 out of 1000 times, means 1/50th of the time
        public static final int DEFAULT_SESSION_PURGE_SCALE = 1000;
        public static final boolean DEFAULT_SESSION_RESTRICT_AUTH_DATA = true;
        public static final long DEFAULT_REMEMBER_DURATION = 1000L * 60L * 60L * 24L * 30L * 3L;    // 3 months
        public static final int DEFAULT_REMEMBER_PURGE_FREQUENCY = 20;             // 20 out of 1000 times, means 1/50th of the time
        public static final int DEFAULT_REMEMBER_PURGE_SCALE = 1000;
        public static final int DEFAULT_TOKEN_PURGE_FREQUENCY = 20;                // 20 out of 1000 times, means 1/50th of the time
        public static final int DEFAULT_TOKEN_PURGE_SCALE = 1000;
        public static final String DEFAULT_TABLE_ROLE = "AuthRole";
        public static final String DEFAULT_SEQUENCE_ROLE = "SEQ_AUTHROLE";
        public static final String DEFAULT_TABLE_USER = "AuthUser";
        public static final String DEFAULT_TABLE_ROLELINK = "AuthRoleLink";
        public static final String DEFAULT_TABLE_AUTHENTICATION = "Authentication";
        public static final String DEFAULT_TABLE_REMEMBER = "AuthRemember";
        public static final String DEFAULT_TABLE_TOKEN = "AuthToken";

        public int getLoginMinimumLength() {
            return loginMinimumLength_;
        }

        public AuthenticationConfig setLoginMinimumLength(int length) {
            loginMinimumLength_ = length;
            return this;
        }

        public int getLoginMaximumLength() {
            return loginMaximumLength_;
        }

        public AuthenticationConfig setLoginMaximumLength(int length) {
            loginMaximumLength_ = length;
            return this;
        }

        public int getPasswordMinimumLength() {
            return passwordMinimumLength_;
        }

        public AuthenticationConfig setPasswordMinimumLength(int length) {
            passwordMinimumLength_ = length;
            return this;
        }

        public int getPasswordMaximumLength() {
            return passwordMaximumLength_;
        }

        public AuthenticationConfig setPasswordMaximumLength(int length) {
            passwordMaximumLength_ = length;
            return this;
        }

        public int getRoleNameMaximumLength() {
            return roleNameMaximumLength_;
        }

        public AuthenticationConfig setRoleNameMaximumLength(int length) {
            roleNameMaximumLength_ = length;
            return this;
        }

        public long getSessionDuration() {
            return sessionDuration_;
        }

        public AuthenticationConfig setSessionDuration(long duration) {
            sessionDuration_ = duration;
            return this;
        }

        public int getSessionPurgeFrequency() {
            return sessionPurgeFrequency_;
        }

        public AuthenticationConfig setSessionPurgeFrequency(int frequency) {
            sessionPurgeFrequency_ = frequency;
            return this;
        }

        public int getSessionPurgeScale() {
            return sessionPurgeScale_;
        }

        public AuthenticationConfig setSessionPurgeScale(int scale) {
            if (scale <= 0) throw new IllegalArgumentException("scale has to be bigger than 0.");
            sessionPurgeScale_ = scale;
            return this;
        }

        public boolean getSessionRestrictAuthData() {
            return sessionRestrictAuthData_;
        }

        public AuthenticationConfig setSessionRestrictAuthData(boolean restrict) {
            sessionRestrictAuthData_ = restrict;
            return this;
        }

        public long getRememberDuration() {
            return rememberDuration_;
        }

        public AuthenticationConfig setRememberDuration(long duration) {
            rememberDuration_ = duration;
            return this;
        }

        public int getRememberPurgeFrequency() {
            return rememberPurgeFrequency_;
        }

        public AuthenticationConfig setRememberPurgeFrequency(int frequency) {
            rememberPurgeFrequency_ = frequency;
            return this;
        }

        public int getRememberPurgeScale() {
            return rememberPurgeScale_;
        }

        public AuthenticationConfig setRememberPurgeScale(int scale) {
            if (scale <= 0) throw new IllegalArgumentException("scale has to be bigger than 0.");
            rememberPurgeScale_ = scale;
            return this;
        }

        public int getTokenPurgeFrequency() {
            return tokenPurgeFrequency_;
        }

        public AuthenticationConfig setTokenPurgeFrequency(int frequency) {
            tokenPurgeFrequency_ = frequency;
            return this;
        }

        public int getTokenPurgeScale() {
            return tokenPurgeScale_;
        }

        public AuthenticationConfig setTokenPurgeScale(int scale) {
            if (scale <= 0) throw new IllegalArgumentException("scale has to be bigger than 0.");
            tokenPurgeScale_ = scale;
            return this;
        }

        public String getTableRole() {
            return tableRole_;
        }

        public AuthenticationConfig setTableRole(String name) {
            tableRole_ = name;
            return this;
        }

        public String getSequenceRole() {
            return sequenceRole_;
        }

        public AuthenticationConfig setSequenceRole(String name) {
            sequenceRole_ = name;
            return this;
        }

        public String getTableUser() {
            return tableUser_;
        }

        public AuthenticationConfig setTableUser(String name) {
            tableUser_ = name;
            return this;
        }

        public String getTableRoleLink() {
            return tableRoleLink_;
        }

        public AuthenticationConfig setTableRoleLink(String name) {
            tableRoleLink_ = name;
            return this;
        }

        public String getTableAuthentication() {
            return tableAuthentication_;
        }

        public AuthenticationConfig setTableAuthentication(String name) {
            tableAuthentication_ = name;
            return this;
        }

        public String getTableRemember() {
            return tableRemember_;
        }

        public AuthenticationConfig setTableRemember(String name) {
            tableRemember_ = name;
            return this;
        }

        public String getTableToken() {
            return tableToken_;
        }

        public AuthenticationConfig setTableToken(String name) {
            tableToken_ = name;
            return this;
        }
    }

    public class CmfConfig {
        private String sequenceContentRepository_ = DEFAULT_SEQUENCE_CONTENT_REPOSITORY;
        private String sequenceContentInfo_ = DEFAULT_SEQUENCE_CONTENT_INFO;
        private String tableContentRepository_ = DEFAULT_TABLE_CONTENT_REPOSITORY;
        private String tableContentInfo_ = DEFAULT_TABLE_CONTENT_INFO;
        private String tableContentAttribute_ = DEFAULT_TABLE_CONTENT_ATTRIBUTE;
        private String tableContentProperty_ = DEFAULT_TABLE_CONTENT_PROPERTY;
        private String tableContentStoreImage_ = DEFAULT_TABLE_CONTENT_STORE_IMAGE;
        private String tableContentStoreText_ = DEFAULT_TABLE_CONTENT_STORE_TEXT;
        private String tableContentStoreRawInfo_ = DEFAULT_TABLE_CONTENT_STORE_RAW_INFO;
        private String tableContentStoreRawChunk_ = DEFAULT_TABLE_CONTENT_STORE_RAW_CHUNK;

        private void copyFrom(CmfConfig other) {
            sequenceContentRepository_ = other.sequenceContentRepository_;
            sequenceContentInfo_ = other.sequenceContentInfo_;
            tableContentRepository_ = other.tableContentRepository_;
            tableContentInfo_ = other.tableContentInfo_;
            tableContentAttribute_ = other.tableContentAttribute_;
            tableContentProperty_ = other.tableContentProperty_;
            tableContentStoreImage_ = other.tableContentStoreImage_;
            tableContentStoreText_ = other.tableContentStoreText_;
            tableContentStoreRawInfo_ = other.tableContentStoreRawInfo_;
            tableContentStoreRawChunk_ = other.tableContentStoreRawChunk_;
        }

        public static final String DEFAULT_SEQUENCE_CONTENT_REPOSITORY = "SEQ_CONTENT_REPOSITORY";
        public static final String DEFAULT_SEQUENCE_CONTENT_INFO = "SEQ_CONTENT_INFO";
        public static final String DEFAULT_TABLE_CONTENT_REPOSITORY = "ContentRepository";
        public static final String DEFAULT_TABLE_CONTENT_INFO = "ContentInfo";
        public static final String DEFAULT_TABLE_CONTENT_ATTRIBUTE = "ContentAttribute";
        public static final String DEFAULT_TABLE_CONTENT_PROPERTY = "ContentProperty";
        public static final String DEFAULT_TABLE_CONTENT_STORE_IMAGE = "ContentStoreImage";
        public static final String DEFAULT_TABLE_CONTENT_STORE_TEXT = "ContentStoreText";
        public static final String DEFAULT_TABLE_CONTENT_STORE_RAW_INFO = "ContentStoreRawInfo";
        public static final String DEFAULT_TABLE_CONTENT_STORE_RAW_CHUNK = "ContentStoreRawChunk";

        public String getSequenceContentRepository() {
            return sequenceContentRepository_;
        }

        public CmfConfig setSequenceContentRepository(String sequence) {
            sequenceContentRepository_ = sequence;
            return this;
        }

        public String getSequenceContentInfo() {
            return sequenceContentInfo_;
        }

        public CmfConfig setSequenceContentInfo(String sequence) {
            sequenceContentInfo_ = sequence;
            return this;
        }

        public String getTableContentRepository() {
            return tableContentRepository_;
        }

        public CmfConfig setTableContentRepository(String table) {
            tableContentRepository_ = table;
            return this;
        }

        public String getTableContentInfo() {
            return tableContentInfo_;
        }

        public CmfConfig setTableContentInfo(String table) {
            tableContentInfo_ = table;
            return this;
        }

        public String getTableContentAttribute() {
            return tableContentAttribute_;
        }

        public CmfConfig setTableContentAttribute(String table) {
            tableContentAttribute_ = table;
            return this;
        }

        public String getTableContentProperty() {
            return tableContentProperty_;
        }

        public CmfConfig setTableContentProperty(String table) {
            tableContentProperty_ = table;
            return this;
        }

        public String getTableContentStoreImage() {
            return tableContentStoreImage_;
        }

        public CmfConfig setTableContentStoreImage(String table) {
            tableContentStoreImage_ = table;
            return this;
        }

        public String getTableContentStoreText() {
            return tableContentStoreText_;
        }

        public CmfConfig setTableContentStoreText(String table) {
            tableContentStoreText_ = table;
            return this;
        }

        public String getTableContentStoreRawInfo() {
            return tableContentStoreRawInfo_;
        }

        public CmfConfig setTableContentStoreRawInfo(String table) {
            tableContentStoreRawInfo_ = table;
            return this;
        }

        public String getTableContentStoreRawChunk() {
            return tableContentStoreRawChunk_;
        }

        public CmfConfig setTableContentStoreRawChunk(String table) {
            tableContentStoreRawChunk_ = table;
            return this;
        }
    }

    public class DatabaseConfig {
        private int transactionTimeout_ = DEFAULT_TRANSACTION_TIMEOUT;
        private boolean sqlDebugTrace_ = DEFAULT_SQL_DEBUG_TRACE;

        private void copyFrom(DatabaseConfig other) {
            transactionTimeout_ = other.transactionTimeout_;
            sqlDebugTrace_ = other.sqlDebugTrace_;
        }

        private static final int DEFAULT_TRANSACTION_TIMEOUT = 0;    // 0 seconds : turned off
        private static final boolean DEFAULT_SQL_DEBUG_TRACE = false;

        public int getTransactionTimeout() {
            return transactionTimeout_;
        }

        public DatabaseConfig setTransactionTimeout(int timeout) {
            transactionTimeout_ = timeout;
            return this;
        }

        public boolean getSqlDebugTrace() {
            return sqlDebugTrace_;
        }

        public DatabaseConfig setSqlDebugTrace(boolean flag) {
            sqlDebugTrace_ = flag;
            return this;
        }
    }

    public class EngineConfig {
        private long continuationDuration_ = DEFAULT_CONTINUATION_DURATION;
        private int continuationPurgeFrequency_ = DEFAULT_CONTINUATION_PURGE_FREQUENCY;
        private int continuationPurgeScale_ = DEFAULT_CONTINUATION_PURGE_SCALE;
        private String defaultContentType_ = DEFAULT_DEFAULT_CONTENT_TYPE;
        private boolean prettyEngineExceptions_ = DEFAULT_PRETTY_ENGINE_EXCEPTIONS;
        private boolean logEngineExceptions_ = DEFAULT_LOG_ENGINE_EXCEPTIONS;
        private String fileUploadPath_ = DEFAULT_FILE_UPLOAD_PATH;
        private long fileUploadSizeLimit_ = DEFAULT_FILE_UPLOAD_SIZE_LIMIT;
        private boolean fileUploadSizeCheck_ = DEFAULT_FILE_UPLOAD_SIZE_CHECK;
        private boolean fileUploadSizeException_ = DEFAULT_FILE_UPLOAD_SIZE_EXCEPTION;
        private long fileUploadTotalSizeLimit_ = DEFAULT_FILE_UPLOAD_TOTAL_SIZE_LIMIT;
        private int multipartPartLimit_ = DEFAULT_MULTIPART_PART_LIMIT;
        private long multipartTextSizeLimit_ = DEFAULT_MULTIPART_TEXT_SIZE_LIMIT;
        private boolean globalNoCacheHeaders_ = DEFAULT_GLOBAL_NO_CACHE_HEADERS;
        private boolean gzipCompression_ = DEFAULT_GZIP_COMPRESSION;
        private Collection<String> gzipCompressionTypes_ = DEFAULT_GZIP_COMPRESSION_TYPES;
        private String proxyRootUrl_ = DEFAULT_PROXY_ROOT_URL;
        private String webappContextPath_ = DEFAULT_WEBAPP_CONTEXT_PATH;
        private Set<String> passThroughSuffixes = DEFAULT_PASS_THROUGH_SUFFIXES;
        private Charset requestEncoding_ = DEFAULT_REQUEST_ENCODING;
        private Charset responseEncoding_ = DEFAULT_RESPONSE_ENCODING;
        private String csrfCookieName_ = DEFAULT_CSRF_COOKIE_NAME;
        private String csrfParameterName_ = DEFAULT_CSRF_PARAMETER_NAME;
        private String csrfHeaderName_ = DEFAULT_CSRF_HEADER_NAME;
        private String secret_ = null;

        private void copyFrom(EngineConfig other) {
            continuationDuration_ = other.continuationDuration_;
            continuationPurgeFrequency_ = other.continuationPurgeFrequency_;
            continuationPurgeScale_ = other.continuationPurgeScale_;
            defaultContentType_ = other.defaultContentType_;
            prettyEngineExceptions_ = other.prettyEngineExceptions_;
            logEngineExceptions_ = other.logEngineExceptions_;
            fileUploadPath_ = other.fileUploadPath_;
            fileUploadSizeLimit_ = other.fileUploadSizeLimit_;
            fileUploadSizeCheck_ = other.fileUploadSizeCheck_;
            fileUploadSizeException_ = other.fileUploadSizeException_;
            fileUploadTotalSizeLimit_ = other.fileUploadTotalSizeLimit_;
            multipartPartLimit_ = other.multipartPartLimit_;
            multipartTextSizeLimit_ = other.multipartTextSizeLimit_;
            globalNoCacheHeaders_ = other.globalNoCacheHeaders_;
            gzipCompression_ = other.gzipCompression_;
            gzipCompressionTypes_ = copyCollection(other.gzipCompressionTypes_, DEFAULT_GZIP_COMPRESSION_TYPES);
            proxyRootUrl_ = other.proxyRootUrl_;
            webappContextPath_ = other.webappContextPath_;
            passThroughSuffixes = copySet(other.passThroughSuffixes, DEFAULT_PASS_THROUGH_SUFFIXES);
            requestEncoding_ = other.requestEncoding_;
            responseEncoding_ = other.responseEncoding_;
            csrfCookieName_ = other.csrfCookieName_;
            csrfParameterName_ = other.csrfParameterName_;
            csrfHeaderName_ = other.csrfHeaderName_;
            secret_ = other.secret_;
        }

        /**
         * The default duration is 20 minutes.
         *
         * @since 1.0
         */
        public static final long DEFAULT_CONTINUATION_DURATION = 1200000;

        /**
         * The default frequency is every 20 times out of the scale, with the
         * default scale of 1000 this means, 1/50th of the time.
         *
         * @since 1.0
         */
        public static final int DEFAULT_CONTINUATION_PURGE_FREQUENCY = 20;

        /**
         * The default purge scale is 1000.
         *
         * @since 1.0
         */
        public static final int DEFAULT_CONTINUATION_PURGE_SCALE = 1000;

        public static final String DEFAULT_DEFAULT_CONTENT_TYPE = "text/html";
        public static final boolean DEFAULT_PRETTY_ENGINE_EXCEPTIONS = true;
        public static final boolean DEFAULT_LOG_ENGINE_EXCEPTIONS = true;
        public static final String DEFAULT_FILE_UPLOAD_PATH = null;
        public static final String DEFAULT_FILE_UPLOAD_RIFE_FOLDER = "rife_uploads";
        public static final long DEFAULT_FILE_UPLOAD_SIZE_LIMIT = 1024 * 1024 * 2;    // 2MB
        public static final boolean DEFAULT_FILE_UPLOAD_SIZE_CHECK = true;
        public static final boolean DEFAULT_FILE_UPLOAD_SIZE_EXCEPTION = false;
        /**
         * Stands for 10 times the limit of a single file.
         *
         * @see #setFileUploadTotalSizeLimit(long)
         * @since 1.11.0
         */
        public static final long DEFAULT_FILE_UPLOAD_TOTAL_SIZE_LIMIT = -1;
        public static final int DEFAULT_MULTIPART_PART_LIMIT = 1000;
        public static final long DEFAULT_MULTIPART_TEXT_SIZE_LIMIT = 1024 * 1024 * 2;    // 2MB
        public static final boolean DEFAULT_GLOBAL_NO_CACHE_HEADERS = false;
        public static final String DEFAULT_CSRF_COOKIE_NAME = "csrfToken";
        public static final String DEFAULT_CSRF_PARAMETER_NAME = "csrfToken";
        public static final String DEFAULT_CSRF_HEADER_NAME = "X-CSRF-Token";
        public static final boolean DEFAULT_GZIP_COMPRESSION = true;
        public static final Collection<String> DEFAULT_GZIP_COMPRESSION_TYPES = List.of(
            "text/html",
            "text/xml",
            "text/plain",
            "text/css",
            "text/javascript",
            "application/json",
            "application/xml",
            "application/xhtml+xml",
            "image/svg+xml"
        );
        public static final String DEFAULT_PROXY_ROOT_URL = null;
        public static final String DEFAULT_WEBAPP_CONTEXT_PATH = null;
        public static final Set<String> DEFAULT_PASS_THROUGH_SUFFIXES = Set.of(
            "7z",
            "aac",
            "apng",
            "arj",
            "avi",
            "avif",
            "bmp",
            "bz2",
            "class",
            "css",
            "flac",
            "gif",
            "gz",
            "htc",
            "htm",
            "html",
            "ico",
            "jar",
            "jpeg",
            "jpg",
            "js",
            "jxl",
            "m4a",
            "m4v",
            "map",
            "mjs",
            "mov",
            "mp3",
            "mp4",
            "mpg",
            "oga",
            "ogg",
            "ogv",
            "opus",
            "otf",
            "png",
            "svg",
            "swf",
            "tar",
            "tgz",
            "ttf",
            "txt",
            "wasm",
            "wav",
            "webm",
            "webmanifest",
            "webp",
            "wma",
            "woff",
            "woff2",
            "xz",
            "z",
            "zip"
        );

        public static final Charset DEFAULT_REQUEST_ENCODING = StandardCharsets.UTF_8;
        public static final Charset DEFAULT_RESPONSE_ENCODING = StandardCharsets.UTF_8;

        public String getDefaultContentType() {
            return defaultContentType_;
        }

        public EngineConfig setDefaultContentType(String type) {
            if (null == type) throw new IllegalArgumentException("type can't be null.");
            if (type.isEmpty()) throw new IllegalArgumentException("type can't be empty.");
            defaultContentType_ = type;
            return this;
        }

        /**
         * Retrieves the name of the cookie that holds the CSRF token.
         * <p>This defaults to {@link #DEFAULT_CSRF_COOKIE_NAME}.
         *
         * @return the name of the CSRF token cookie
         * @see #setCsrfCookieName(String)
         * @since 1.10
         */
        public String getCsrfCookieName() {
            return csrfCookieName_;
        }

        public EngineConfig setCsrfCookieName(String name) {
            if (null == name) throw new IllegalArgumentException("name can't be null.");
            if (name.isEmpty()) throw new IllegalArgumentException("name can't be empty.");
            csrfCookieName_ = name;
            return this;
        }

        /**
         * Retrieves the name of the request parameter that submits the CSRF
         * token.
         * <p>This defaults to {@link #DEFAULT_CSRF_PARAMETER_NAME}.
         *
         * @return the name of the CSRF token parameter
         * @see #setCsrfParameterName(String)
         * @since 1.10
         */
        public String getCsrfParameterName() {
            return csrfParameterName_;
        }

        public EngineConfig setCsrfParameterName(String name) {
            if (null == name) throw new IllegalArgumentException("name can't be null.");
            if (name.isEmpty()) throw new IllegalArgumentException("name can't be empty.");
            csrfParameterName_ = name;
            return this;
        }

        /**
         * Retrieves the name of the request header that submits the CSRF
         * token.
         * <p>This defaults to {@link #DEFAULT_CSRF_HEADER_NAME}.
         *
         * @return the name of the CSRF token header
         * @see #setCsrfHeaderName(String)
         * @since 1.10
         */
        public String getCsrfHeaderName() {
            return csrfHeaderName_;
        }

        public EngineConfig setCsrfHeaderName(String name) {
            if (null == name) throw new IllegalArgumentException("name can't be null.");
            if (name.isEmpty()) throw new IllegalArgumentException("name can't be empty.");
            csrfHeaderName_ = name;
            return this;
        }

        /**
         * Retrieves the secret that the engine uses to sign values, like
         * the CSRF tokens of users that are logged in.
         * <p>There's no secret by default, which means that nothing will
         * be signed.
         *
         * @return the secret; or
         * <p>{@code null} when no secret has been set
         * @see #setSecret(String)
         * @since 1.11.0
         */
        public String getSecret() {
            return secret_;
        }

        /**
         * Sets the secret that the engine uses to sign values, like the
         * CSRF tokens of users that are logged in.
         * <p>The secret has to be at least 32 bytes long, and you should
         * keep it out of your sources, for instance by reading it from an
         * environment variable. All the instances of your application have
         * to use the same secret, and it has to stay the same when your
         * application restarts, otherwise the pages that your users had
         * open while logged in can't submit their forms anymore.
         *
         * @param secret the secret; or {@code null} to sign nothing
         * @return this engine configuration
         * @see #getSecret()
         * @since 1.11.0
         */
        public EngineConfig setSecret(String secret) {
            if (secret != null && secret.getBytes(StandardCharsets.UTF_8).length < 32) throw new IllegalArgumentException("secret has to be at least 32 bytes long.");
            secret_ = secret;
            return this;
        }

        public boolean getPrettyEngineExceptions() {
            return prettyEngineExceptions_;
        }

        public EngineConfig setPrettyEngineExceptions(boolean flag) {
            prettyEngineExceptions_ = flag;
            return this;
        }

        public boolean getLogEngineExceptions() {
            return logEngineExceptions_;
        }

        public EngineConfig setLogEngineExceptions(boolean flag) {
            logEngineExceptions_ = flag;
            return this;
        }

        public String getFileUploadPath() {
            return Objects.requireNonNullElseGet(fileUploadPath_, () -> RifeConfig.this.global.getTempPath() + File.separator + DEFAULT_FILE_UPLOAD_RIFE_FOLDER);
        }

        public EngineConfig setFileUploadPath(String path) {
            if (path != null &&
                path.isEmpty()) throw new IllegalArgumentException("path can't be empty.");
            fileUploadPath_ = path;
            return this;
        }

        public long getFileUploadSizeLimit() {
            return fileUploadSizeLimit_;
        }

        public EngineConfig setFileUploadSizeLimit(long limit) {
            fileUploadSizeLimit_ = limit;
            return this;
        }

        public boolean getFileUploadSizeCheck() {
            return fileUploadSizeCheck_;
        }

        public EngineConfig setFileUploadSizeCheck(boolean flag) {
            fileUploadSizeCheck_ = flag;
            return this;
        }

        public boolean getFileUploadSizeException() {
            return fileUploadSizeException_;
        }

        public EngineConfig setFileUploadSizeException(boolean flag) {
            fileUploadSizeException_ = flag;
            return this;
        }

        /**
         * Retrieves how large all the uploaded files of one request can be
         * together.
         *
         * @return the limit in bytes, which is 10 times the
         * {@linkplain #getFileUploadSizeLimit() limit of a single file} when
         * it hasn't been set
         * @see #setFileUploadTotalSizeLimit(long)
         * @since 1.11.0
         */
        public long getFileUploadTotalSizeLimit() {
            if (fileUploadTotalSizeLimit_ >= 0) {
                return fileUploadTotalSizeLimit_;
            }
            return fileUploadSizeLimit_ > Long.MAX_VALUE / 10 ? Long.MAX_VALUE : fileUploadSizeLimit_ * 10;
        }

        /**
         * Sets how large all the uploaded files of one request can be
         * together. A larger request is answered with {@code 413}.
         * <p>A file that's dropped because it's larger than the
         * {@linkplain #setFileUploadSizeLimit(long) limit of a single file}
         * doesn't count. Neither limit applies when the
         * {@linkplain #setFileUploadSizeCheck(boolean) size check} is turned
         * off.
         *
         * @param limit the limit in bytes, or a negative number for 10 times
         *              the limit of a single file, which is the default
         * @return this configuration instance
         * @see #getFileUploadTotalSizeLimit()
         * @since 1.11.0
         */
        public EngineConfig setFileUploadTotalSizeLimit(long limit) {
            fileUploadTotalSizeLimit_ = limit;
            return this;
        }

        /**
         * Retrieves how many parts a multipart request can have.
         *
         * @return the number of parts, or a negative number for no limit
         * @see #setMultipartPartLimit(int)
         * @since 1.11.0
         */
        public int getMultipartPartLimit() {
            return multipartPartLimit_;
        }

        /**
         * Sets how many parts a multipart request can have, where each value
         * and each file is a part. A request with more parts is answered with
         * {@code 400}.
         *
         * @param limit the number of parts, or a negative number for no limit
         *              (defaults to {@code 1000})
         * @return this configuration instance
         * @see #getMultipartPartLimit()
         * @since 1.11.0
         */
        public EngineConfig setMultipartPartLimit(int limit) {
            multipartPartLimit_ = limit;
            return this;
        }

        /**
         * Retrieves how large everything that isn't the content of a file can
         * be in a multipart request.
         *
         * @return the limit in bytes, or a negative number for no limit
         * @see #setMultipartTextSizeLimit(long)
         * @since 1.11.0
         */
        public long getMultipartTextSizeLimit() {
            return multipartTextSizeLimit_;
        }

        /**
         * Sets how large everything that isn't the content of a file can be
         * in a multipart request: the text fields, and the headers of all the
         * parts. A larger request is answered with {@code 400}, since this is
         * kept in memory.
         *
         * @param limit the limit in bytes, or a negative number for no limit
         *              (defaults to 2 MiB)
         * @return this configuration instance
         * @see #getMultipartTextSizeLimit()
         * @since 1.11.0
         */
        public EngineConfig setMultipartTextSizeLimit(long limit) {
            multipartTextSizeLimit_ = limit;
            return this;
        }

        public long getContinuationDuration() {
            return continuationDuration_;
        }

        public EngineConfig setContinuationDuration(long duration) {
            continuationDuration_ = duration;
            return this;
        }

        public int getContinuationPurgeFrequency() {
            return continuationPurgeFrequency_;
        }

        public EngineConfig setContinuationPurgeFrequency(int frequency) {
            continuationPurgeFrequency_ = frequency;
            return this;
        }

        public int getContinuationPurgeScale() {
            return continuationPurgeScale_;
        }

        public EngineConfig setContinuationPurgeScale(int scale) {
            if (scale <= 0) throw new IllegalArgumentException("scale has to be bigger than 0.");
            continuationPurgeScale_ = scale;
            return this;
        }

        public boolean getGlobalNoCacheHeaders() {
            return globalNoCacheHeaders_;
        }

        public EngineConfig setGlobalNoCacheHeaders(boolean flag) {
            globalNoCacheHeaders_ = flag;
            return this;
        }

        public boolean getGzipCompression() {
            return gzipCompression_;
        }

        public EngineConfig setGzipCompression(boolean flag) {
            gzipCompression_ = flag;
            return this;
        }

        public Collection<String> getGzipCompressionTypes() {
            return gzipCompressionTypes_;
        }

        public EngineConfig setGzipCompressionTypes(Collection<String> types) {
            gzipCompressionTypes_ = types;
            return this;
        }

        public String getProxyRootUrl() {
            return proxyRootUrl_;
        }

        public EngineConfig setProxyRootUrl(String url) {
            proxyRootUrl_ = url;
            return this;
        }

        public String getWebappContextPath() {
            return webappContextPath_;
        }

        public EngineConfig setWebappContextPath(String path) {
            webappContextPath_ = path;
            return this;
        }

        public Set<String> getPassThroughSuffixes() {
            return passThroughSuffixes;
        }

        public EngineConfig setPassThroughSuffixes(Set<String> suffixes) {
            passThroughSuffixes = suffixes;
            return this;
        }

        public Charset getRequestEncoding() {
            return requestEncoding_;
        }

        public EngineConfig setRequestEncoding(Charset encoding) {
            requestEncoding_ = encoding;
            return this;
        }

        public Charset getResponseEncoding() {
            return responseEncoding_;
        }

        public EngineConfig setResponseEncoding(Charset encoding) {
            responseEncoding_ = encoding;
            return this;
        }
    }

    public class Mime {
        private static final Map<String, String> DEFAULT_MIME_MAPPING = new HashMap<>() {{
            put("ez", "application/andrew-inset");
            put("jnlp", "application/jnlp");
            put("hqx", "application/mac-binhex40");
            put("cpt", "application/mac-compactpro");
            put("mathml", "application/mathml+xml");
            put("bin", "application/octet-stream");
            put("dms", "application/octet-stream");
            put("lha", "application/octet-stream");
            put("lzh", "application/octet-stream");
            put("exe", "application/octet-stream");
            put("class", "application/octet-stream");
            put("so", "application/octet-stream");
            put("dll", "application/octet-stream");
            put("dmg", "application/octet-stream");
            put("oda", "application/oda");
            put("ogg", "application/ogg");
            put("pdf", "application/pdf");
            put("ai", "application/postscript");
            put("eps", "application/postscript");
            put("ps", "application/postscript");
            put("rdf", "application/rdf+xml");
            put("smi", "application/smil");
            put("smil", "application/smil");
            put("gram", "application/srgs");
            put("grxml", "application/srgs+xml");
            put("mif", "application/vnd.mif");
            put("xls", "application/vnd.ms-excel");
            put("ppt", "application/vnd.ms-powerpoint");
            put("rm", "application/vnd.rn-realmedia");
            put("bcpio", "application/x-bcpio");
            put("vcd", "application/x-cdlink");
            put("pgn", "application/x-chess-pgn");
            put("cpio", "application/x-cpio");
            put("csh", "application/x-csh");
            put("dcr", "application/x-director");
            put("dir", "application/x-director");
            put("dxr", "application/x-director");
            put("dvi", "application/x-dvi");
            put("spl", "application/x-futuresplash");
            put("gtar", "application/x-gtar");
            put("hdf", "application/x-hdf");
            put("skp", "application/x-koan");
            put("skd", "application/x-koan");
            put("skt", "application/x-koan");
            put("skm", "application/x-koan");
            put("latex", "application/x-latex");
            put("nc", "application/x-netcdf");
            put("cdf", "application/x-netcdf");
            put("sh", "application/x-sh");
            put("shar", "application/x-shar");
            put("swf", "application/x-shockwave-flash");
            put("sit", "application/x-stuffit");
            put("sv4cpio", "application/x-sv4cpio");
            put("sv4crc", "application/x-sv4crc");
            put("tar", "application/x-tar");
            put("tcl", "application/x-tcl");
            put("tex", "application/x-tex");
            put("texinfo", "application/x-texinfo");
            put("texi", "application/x-texinfo");
            put("t", "application/x-troff");
            put("tr", "application/x-troff");
            put("roff", "application/x-troff");
            put("man", "application/x-troff-man");
            put("me", "application/x-troff-me");
            put("ms", "application/x-troff-ms");
            put("ustar", "application/x-ustar");
            put("src", "application/x-wais-source");
            put("xhtml", "application/xhtml+xml");
            put("xht", "application/xhtml+xml");
            put("xslt", "application/xslt+xml");
            put("xml", "application/xml");
            put("xsl", "application/xml");
            put("dtd", "application/xml-dtd");
            put("zip", "application/zip");
            put("au", "audio/basic");
            put("snd", "audio/basic");
            put("mid", "audio/midi");
            put("midi", "audio/midi");
            put("kar", "audio/midi");
            put("mpga", "audio/mpeg");
            put("mp2", "audio/mpeg");
            put("mp3", "audio/mpeg");
            put("aif", "audio/x-aiff");
            put("aiff", "audio/x-aiff");
            put("aifc", "audio/x-aiff");
            put("m3u", "audio/x-mpegurl");
            put("ram", "audio/x-pn-realaudio");
            put("ra", "audio/x-pn-realaudio");
            put("wav", "audio/x-wav");
            put("pdb", "chemical/x-pdb");
            put("xyz", "chemical/x-xyz");
            put("bmp", "image/bmp");
            put("cgm", "image/cgm");
            put("gif", "image/gif");
            put("ief", "image/ief");
            put("jpeg", "image/jpeg");
            put("jpg", "image/jpeg");
            put("jpe", "image/jpeg");
            put("png", "image/png");
            put("svg", "image/svg+xml");
            put("tiff", "image/tiff");
            put("tif", "image/tiff");
            put("djvu", "image/vnd.djvu");
            put("djv", "image/vnd.djvu");
            put("wbmp", "image/vnd.wap.wbmp");
            put("ras", "image/x-cmu-raster");
            put("ico", "image/x-icon");
            put("pnm", "image/x-portable-anymap");
            put("pbm", "image/x-portable-bitmap");
            put("pgm", "image/x-portable-graymap");
            put("ppm", "image/x-portable-pixmap");
            put("rgb", "image/x-rgb");
            put("xbm", "image/x-xbitmap");
            put("xpm", "image/x-xpixmap");
            put("xwd", "image/x-xwindowdump");
            put("igs", "model/iges");
            put("iges", "model/iges");
            put("msh", "model/mesh");
            put("mesh", "model/mesh");
            put("silo", "model/mesh");
            put("wrl", "model/vrml");
            put("vrml", "model/vrml");
            put("ics", "text/calendar");
            put("ifb", "text/calendar");
            put("css", "text/css");
            put("html", "text/html");
            put("htm", "text/html");
            put("js", "text/javascript");
            put("mjs", "text/javascript");
            put("asc", "text/plain");
            put("txt", "text/plain");
            put("rtx", "text/richtext");
            put("rtf", "text/rtf");
            put("sgml", "text/sgml");
            put("sgm", "text/sgml");
            put("tsv", "text/tab-separated-values");
            put("wml", "text/vnd.wap.wml");
            put("wmls", "text/vnd.wap.wmlscript");
            put("etx", "text/x-setext");
            put("htc", "text/x-component");
            put("mpeg", "video/mpeg");
            put("mpg", "video/mpeg");
            put("mpe", "video/mpeg");
            put("qt", "video/quicktime");
            put("mov", "video/quicktime");
            put("mxu", "video/vnd.mpegurl");
            put("m4u", "video/vnd.mpegurl");
            put("avi", "video/x-msvideo");
            put("movie", "video/x-sgi-movie");
            put("ice", "x-conference/x-cooltalk");
            put("7z", "application/x-7z-compressed");
            put("aac", "audio/aac");
            put("apng", "image/apng");
            put("arj", "application/x-arj");
            put("avif", "image/avif");
            put("bz2", "application/x-bzip2");
            put("flac", "audio/flac");
            put("gz", "application/gzip");
            put("jar", "application/java-archive");
            put("json", "application/json");
            put("jxl", "image/jxl");
            put("m4a", "audio/mp4");
            put("m4v", "video/mp4");
            put("map", "application/json");
            put("mp4", "video/mp4");
            put("oga", "audio/ogg");
            put("ogv", "video/ogg");
            put("opus", "audio/ogg");
            put("otf", "font/otf");
            put("tgz", "application/gzip");
            put("ttf", "font/ttf");
            put("wasm", "application/wasm");
            put("webm", "video/webm");
            put("webmanifest", "application/manifest+json");
            put("webp", "image/webp");
            put("wma", "audio/x-ms-wma");
            put("woff", "font/woff");
            put("woff2", "font/woff2");
            put("xz", "application/x-xz");
            put("z", "application/x-compress");
        }};

        public static String getMimeType(String extension) {
            return DEFAULT_MIME_MAPPING.get(extension);
        }
    }

    public class MigrationsConfig {
        private String stateResource_ = DEFAULT_STATE_RESOURCE;

        private void copyFrom(MigrationsConfig other) {
            stateResource_ = other.stateResource_;
        }

        public static final String DEFAULT_STATE_RESOURCE = "rife/migrations/version";

        public String getStateResource() {
            return stateResource_;
        }

        public MigrationsConfig setStateResource(String name) {
            if (null == name) throw new IllegalArgumentException("name can't be null.");
            if (name.isEmpty()) throw new IllegalArgumentException("name can't be empty.");
            stateResource_ = name;
            return this;
        }
    }

    public class ResourcesConfig {
        private String tableResources_ = DEFAULT_TABLE_RESOURCES;

        private void copyFrom(ResourcesConfig other) {
            tableResources_ = other.tableResources_;
        }

        private static final String DEFAULT_TABLE_RESOURCES = "Resources";

        public String getTableResources() {
            return tableResources_;
        }

        public ResourcesConfig setTableResources(String name) {
            tableResources_ = name;
            return this;
        }
    }

    public class SchedulerConfig {
        private int taskTypeMaximumLength_ = DEFAULT_TASK_TYPE_MAXIMUM_LENGTH;
        private int taskFrequencyMaximumLength_ = DEFAULT_TASK_FREQUENCY_MAXIMUM_LENGTH;
        private int taskoptionValueMaximumLength_ = DEFAULT_TASKOPTION_VALUE_MAXIMUM_LENGTH;
        private int taskoptionNameMaximumLength_ = DEFAULT_TASKOPTION_NAME_MAXIMUM_LENGTH;
        private String tableTask_ = DEFAULT_TABLE_TASK;
        private String sequenceTask_ = DEFAULT_SEQUENCE_TASK;
        private String tableTaskOption_ = DEFAULT_TABLE_TASKOPTION;

        private void copyFrom(SchedulerConfig other) {
            taskTypeMaximumLength_ = other.taskTypeMaximumLength_;
            taskFrequencyMaximumLength_ = other.taskFrequencyMaximumLength_;
            taskoptionValueMaximumLength_ = other.taskoptionValueMaximumLength_;
            taskoptionNameMaximumLength_ = other.taskoptionNameMaximumLength_;
            tableTask_ = other.tableTask_;
            sequenceTask_ = other.sequenceTask_;
            tableTaskOption_ = other.tableTaskOption_;
        }

        public static final int DEFAULT_TASK_TYPE_MAXIMUM_LENGTH = 255;
        public static final int DEFAULT_TASK_FREQUENCY_MAXIMUM_LENGTH = 255;
        public static final int DEFAULT_TASKOPTION_VALUE_MAXIMUM_LENGTH = 255;
        public static final int DEFAULT_TASKOPTION_NAME_MAXIMUM_LENGTH = 255;
        public static final String DEFAULT_TABLE_TASK = "SchedTask";
        public static final String DEFAULT_SEQUENCE_TASK = "SEQ_SCHEDTASK";
        public static final String DEFAULT_TABLE_TASKOPTION = "SchedTaskOption";

        public int getTaskTypeMaximumLength() {
            return taskTypeMaximumLength_;
        }

        public SchedulerConfig setTaskTypeMaximumLength(int length) {
            taskTypeMaximumLength_ = length;
            return this;
        }

        public int getTaskFrequencyMaximumLength() {
            return taskFrequencyMaximumLength_;
        }

        public SchedulerConfig setTaskFrequencyMaximumLength(int length) {
            taskFrequencyMaximumLength_ = length;
            return this;
        }

        public int getTaskOptionValueMaximumLength() {
            return taskoptionValueMaximumLength_;
        }

        public SchedulerConfig setTaskOptionValueMaximumLength(int length) {
            taskoptionValueMaximumLength_ = length;
            return this;
        }

        public int getTaskOptionNameMaximumLength() {
            return taskoptionNameMaximumLength_;
        }

        public SchedulerConfig setTaskOptionNameMaximumLength(int length) {
            taskoptionNameMaximumLength_ = length;
            return this;
        }

        public String getTableTask() {
            return tableTask_;
        }

        public SchedulerConfig setTableTask(String name) {
            tableTask_ = name;
            return this;
        }

        public String getSequenceTask() {
            return sequenceTask_;
        }

        public SchedulerConfig setSequenceTask(String name) {
            sequenceTask_ = name;
            return this;
        }

        public String getTableTaskOption() {
            return tableTaskOption_;
        }

        public SchedulerConfig setTableTaskOption(String name) {
            tableTaskOption_ = name;
            return this;
        }
    }

    public class TemplateConfig {
        private boolean autoReload_ = DEFAULT_TEMPLATE_AUTO_RELOAD;
        private String generationPath_ = null;
        private boolean generateClasses_ = DEFAULT_GENERATE_CLASSES;
        private String defaultEncoding_ = null;
        private HashMap<String, Collection<String>> defaultResourceBundles_ = null;

        private void copyFrom(TemplateConfig other) {
            autoReload_ = other.autoReload_;
            generationPath_ = other.generationPath_;
            generateClasses_ = other.generateClasses_;
            defaultEncoding_ = other.defaultEncoding_;
            defaultResourceBundles_ = null;
            if (other.defaultResourceBundles_ != null) {
                defaultResourceBundles_ = new HashMap<>();
                other.defaultResourceBundles_.forEach((type, bundles) -> defaultResourceBundles_.put(type, copyCollection(bundles, null)));
            }
        }

        public static final boolean DEFAULT_TEMPLATE_AUTO_RELOAD = true;
        public static final String DEFAULT_TEMPLATES_RIFE_FOLDER = "rife_templates";
        public static final boolean DEFAULT_GENERATE_CLASSES = false;

        public boolean getAutoReload() {
            return autoReload_;
        }

        public TemplateConfig setAutoReload(boolean flag) {
            autoReload_ = flag;
            return this;
        }

        public String getGenerationPath() {
            var generation_path = generationPath_;

            if (null == generation_path || generation_path.isEmpty()) {
                return RifeConfig.this.global.getTempPath() + File.separator + DEFAULT_TEMPLATES_RIFE_FOLDER;
            }

            generation_path += File.separator;

            return generation_path;
        }

        public TemplateConfig setGenerationPath(String path) {
            generationPath_ = path;
            return this;
        }

        public boolean getGenerateClasses() {
            return generateClasses_;
        }

        public TemplateConfig setGenerateClasses(boolean generate) {
            generateClasses_ = generate;
            return this;
        }

        public String getDefaultEncoding() {
            return defaultEncoding_;
        }

        public TemplateConfig setDefaultEncoding(String encoding) {
            defaultEncoding_ = encoding;
            return this;
        }

        public Collection<String> getDefaultResourceBundles(TemplateFactory factory) {
            Collection<String> result = null;

            if (defaultResourceBundles_ != null) {
                result = defaultResourceBundles_.get(factory.getIdentifierUppercase());
            }

            return result;
        }

        public String getDefaultResourceBundle(TemplateFactory factory) {
            var result = getDefaultResourceBundles(factory);
            if (null == result || result.isEmpty()) {
                return null;
            }
            return result.iterator().next();
        }

        public TemplateConfig setDefaultResourceBundles(TemplateFactory factory, Collection<String> bundles) {
            if (null == defaultResourceBundles_) {
                defaultResourceBundles_ = new HashMap<>();
            }

            defaultResourceBundles_.put(factory.getIdentifierUppercase(), bundles);

            return this;
        }
    }

    public class ToolsConfig {
        private boolean resourceBundleAutoReload_ = DEFAULT_RESOURCE_BUNDLE_AUTO_RELOAD;
        private String defaultResourceBundle_ = DEFAULT_RESOURCE_BUNDLE;
        private String defaultLanguage_ = DEFAULT_DEFAULT_LANGUAGE;
        private String defaultCountry_ = DEFAULT_DEFAULT_COUNTRY;
        private TimeZone defaultTimeZone_ = null;
        private String defaultShortDateFormat_;
        private String defaultInputDateFormat_ = DEFAULT_INPUT_DATE_FORMAT;
        private String defaultInputTimeFormat_ = DEFAULT_INPUT_TIME_FORMAT;
        private String defaultLongDateFormat_;
        private int maxVisualUrlLength_ = DEFAULT_MAX_VISUAL_URL_LENGTH;

        private void copyFrom(ToolsConfig other) {
            resourceBundleAutoReload_ = other.resourceBundleAutoReload_;
            defaultResourceBundle_ = other.defaultResourceBundle_;
            defaultLanguage_ = other.defaultLanguage_;
            defaultCountry_ = other.defaultCountry_;
            defaultTimeZone_ = other.defaultTimeZone_ == null ? null : (TimeZone) other.defaultTimeZone_.clone();
            defaultShortDateFormat_ = other.defaultShortDateFormat_;
            defaultInputDateFormat_ = other.defaultInputDateFormat_;
            defaultInputTimeFormat_ = other.defaultInputTimeFormat_;
            defaultLongDateFormat_ = other.defaultLongDateFormat_;
            maxVisualUrlLength_ = other.maxVisualUrlLength_;
        }

        public static final boolean DEFAULT_RESOURCE_BUNDLE_AUTO_RELOAD = true;
        public static final String DEFAULT_RESOURCE_BUNDLE = null;
        public static final String DEFAULT_DEFAULT_LANGUAGE = "en";
        public static final String DEFAULT_DEFAULT_COUNTRY = null;
        public static final String DEFAULT_INPUT_DATE_FORMAT = "yyyy-MM-dd HH:mm";
        public static final String DEFAULT_INPUT_TIME_FORMAT = "HH:mm";
        public static final int DEFAULT_MAX_VISUAL_URL_LENGTH = 70;

        public boolean getResourceBundleAutoReload() {
            return resourceBundleAutoReload_;
        }

        public ToolsConfig setResourceBundleAutoReload(boolean flag) {
            resourceBundleAutoReload_ = flag;
            return this;
        }

        public String getDefaultResourceBundle() {
            return defaultResourceBundle_;
        }

        public ToolsConfig setDefaultResourceBundle(String name) {
            if (name != null &&
                name.isEmpty()) throw new IllegalArgumentException("name can't be empty.");
            defaultResourceBundle_ = name;
            return this;
        }

        public String getDefaultLanguage() {
            return defaultLanguage_;
        }

        public ToolsConfig setDefaultLanguage(String abbreviation) {
            if (abbreviation != null &&
                abbreviation.isEmpty()) throw new IllegalArgumentException("abbreviation can't be empty.");

            defaultLanguage_ = Objects.requireNonNullElse(abbreviation, DEFAULT_DEFAULT_LANGUAGE);
            return this;
        }

        public String getDefaultCountry() {
            return defaultCountry_;
        }

        public ToolsConfig setDefaultCountry(String countryCode) {
            if (null != countryCode &&
                countryCode.isEmpty()) throw new IllegalArgumentException("countryCode can't be empty.");

            if (null == countryCode) {
                defaultCountry_ = DEFAULT_DEFAULT_COUNTRY;
            } else {
                defaultCountry_ = countryCode;
            }
            return this;
        }

        public TimeZone getDefaultTimeZone() {
            TimeZone result = defaultTimeZone_;

            if (null == result) {
                result = TimeZone.getDefault();
            }

            return result;
        }

        public ZoneId getDefaultZoneId() {
            return getDefaultTimeZone().toZoneId();
        }

        public ToolsConfig setDefaultTimeZone(TimeZone timeZone) {
            defaultTimeZone_ = timeZone;
            return this;
        }

        public DateFormat getSimpleDateFormat(String pattern) {
            try {
                var sf = new SimpleDateFormat(pattern, Localization.getLocale());
                sf.setTimeZone(getDefaultTimeZone());
                return sf;
            } catch (IllegalArgumentException e) {
                throw new DateFormatInitializationException(e.getMessage());
            }
        }

        public DateTimeFormatter getDateTimeFormatter(String pattern) {
            try {
                return DateTimeFormatter.ofPattern(pattern, Localization.getLocale()).withZone(getDefaultZoneId());
            } catch (IllegalArgumentException e) {
                throw new DateFormatInitializationException(e.getMessage());
            }
        }

        public Calendar getCalendarInstance(int year, int month, int date, int hourOfDay, int minute, int seconds) {
            return getCalendarInstance(year, month, date, hourOfDay, minute, seconds, 0);
        }

        public Calendar getCalendarInstance(int year, int month, int date, int hourOfDay, int minute, int seconds, int milliseconds) {
            var cal = getCalendarInstance();
            cal.set(year, month, date, hourOfDay, minute, seconds);
            cal.set(Calendar.MILLISECOND, milliseconds);
            return cal;
        }

        public Calendar getCalendarInstance() {
            return GregorianCalendar.getInstance(RifeConfig.tools().getDefaultTimeZone(), Localization.getLocale());
        }

        public Calendar getSystemCalendarInstance(int year, int month, int date, int hourOfDay, int minute, int seconds) {
            return getSystemCalendarInstance(year, month, date, hourOfDay, minute, seconds, 0);
        }

        public Calendar getSystemCalendarInstance(int year, int month, int date, int hourOfDay, int minute, int seconds, int milliseconds) {
            var cal = getSystemCalendarInstance();
            cal.set(year, month, date, hourOfDay, minute, seconds);
            cal.set(Calendar.MILLISECOND, milliseconds);
            return cal;
        }

        public Calendar getSystemCalendarInstance() {
            return GregorianCalendar.getInstance(TimeZone.getDefault(), Localization.getLocale());
        }

        public DateFormat getDefaultShortDateFormat() {
            if (defaultShortDateFormat_ != null) {
                return getSimpleDateFormat(defaultShortDateFormat_);
            } else {
                if (0 != getDefaultLanguage().compareToIgnoreCase(DEFAULT_DEFAULT_LANGUAGE)) {
                    var sf = DateFormat.getDateInstance(DateFormat.SHORT, Localization.getLocale());
                    sf.setTimeZone(getDefaultTimeZone());
                    return sf;
                }

                var sf = DateFormat.getDateInstance(DateFormat.SHORT, Locale.ENGLISH);
                sf.setTimeZone(getDefaultTimeZone());
                return sf;
            }
        }

        public DateTimeFormatter getDefaultShortDateTimeFormatter() {
            if (defaultShortDateFormat_ != null) {
                return getDateTimeFormatter(defaultShortDateFormat_);
            } else {
                return DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT).localizedBy(Localization.getLocale()).withZone(getDefaultZoneId());
            }
        }

        public ToolsConfig setDefaultShortDatePattern(String pattern) {
            if (null != pattern &&
                pattern.isEmpty()) throw new IllegalArgumentException("format can't be empty.");
            defaultShortDateFormat_ = pattern;
            return this;
        }

        public DateFormat getDefaultLongDateFormat() {
            if (defaultLongDateFormat_ != null) {
                return getSimpleDateFormat(defaultLongDateFormat_);
            } else {
                if (0 != getDefaultLanguage().compareToIgnoreCase(DEFAULT_DEFAULT_LANGUAGE)) {
                    var sf = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, Localization.getLocale());
                    sf.setTimeZone(getDefaultTimeZone());
                    return sf;
                }

                var sf = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, Locale.ENGLISH);
                sf.setTimeZone(getDefaultTimeZone());
                return sf;
            }
        }

        public DateTimeFormatter getDefaultLongDateTimeFormatter() {
            if (defaultLongDateFormat_ != null) {
                return getDateTimeFormatter(defaultLongDateFormat_);
            } else {
                return DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM).localizedBy(Localization.getLocale()).withZone(getDefaultZoneId());
            }
        }

        public ToolsConfig setDefaultLongDatePattern(String pattern) {
            if (null != pattern &&
                pattern.isEmpty()) throw new IllegalArgumentException("format can't be empty.");
            defaultLongDateFormat_ = pattern;
            return this;
        }

        public DateFormat getDefaultInputDateFormat() {
            return getSimpleDateFormat(defaultInputDateFormat_);
        }

        public DateTimeFormatter getDefaultInputDateTimeFormatter() {
            return getDateTimeFormatter(defaultInputDateFormat_);
        }

        public ToolsConfig setDefaultInputDatePattern(String pattern) {
            if (null != pattern &&
                pattern.isEmpty()) throw new IllegalArgumentException("format can't be empty.");
            defaultInputDateFormat_ = pattern;
            return this;
        }

        public DateFormat getDefaultInputTimeFormat() {
            return getSimpleDateFormat(defaultInputTimeFormat_);
        }

        public DateTimeFormatter getDefaultInputTimeFormatter() {
            return getDateTimeFormatter(defaultInputTimeFormat_);
        }

        public ToolsConfig setDefaultInputTimeFormat(String format) {
            if (null != format &&
                format.isEmpty()) throw new IllegalArgumentException("format can't be empty.");
            defaultInputTimeFormat_ = format;
            return this;
        }

        public DateFormat getConcisePreciseDateFormat() {
            return getSimpleDateFormat("yyyyMMddHHmmssSSSZ");
        }

        public DateFormat getConcisePreciseTimeFormat() {
            return getSimpleDateFormat("HHmmssSSSZ");
        }

        public DateTimeFormatter getConcisePreciseDateTimeFormatter() {
            return getDateTimeFormatter("yyyyMMddHHmmssSSSZ");
        }

        public DateTimeFormatter getConcisePreciseTimeFormatter() {
            return getDateTimeFormatter("HHmmssSSSZ");
        }

        public int getMaxVisualUrlLength() {
            return maxVisualUrlLength_;
        }

        public ToolsConfig setMaxVisualUrlLength(int length) {
            maxVisualUrlLength_ = length;
            return this;
        }
    }

    public class XmlConfig {
        private boolean xmlValidation_ = DEFAULT_XML_VALIDATION;

        private void copyFrom(XmlConfig other) {
            xmlValidation_ = other.xmlValidation_;
        }

        private static final boolean DEFAULT_XML_VALIDATION = false;

        public boolean getXmlValidation() {
            return xmlValidation_;
        }

        public XmlConfig setXmlValidation(boolean flag) {
            xmlValidation_ = flag;
            return this;
        }
    }
}
