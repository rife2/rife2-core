/*
 * Copyright 2001-2023 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.config;

import org.junit.jupiter.api.Test;
import rife.config.exceptions.DateFormatInitializationException;
import rife.template.TemplateFactory;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

public class TestRifeConfig {
    private static ZonedDateTime makeZonedDateTime(int year, int month, int dayOfMonth, int hourOfDay, int minute) {
        return ZonedDateTime.of(year, month + 1, dayOfMonth, hourOfDay, minute, 0, 0, RifeConfig.tools().getDefaultZoneId());
    }

    @Test
    void testShortDateTimeFormatter() {
        try {
            switchLocale("US", "EN");

            var sf = RifeConfig.tools().getDefaultShortDateTimeFormatter();
            var formatted = sf.format(makeZonedDateTime(2004, Calendar.AUGUST, 31, 15, 53));

            assertEquals(formatted, "8/31/04");

            switchLocale("BE", "NL");

            sf = RifeConfig.tools().getDefaultShortDateTimeFormatter();
            formatted = sf.format(makeZonedDateTime(2004, Calendar.AUGUST, 31, 15, 53));

            assertEquals(formatted, "31/08/2004");

            switchLocale("ES", "ES");

            sf = RifeConfig.tools().getDefaultShortDateTimeFormatter();
            formatted = sf.format(makeZonedDateTime(2004, Calendar.AUGUST, 31, 15, 53));

            assertEquals(formatted, "31/8/04");

            switchDates("EEE, MMM d, yyyy", "EEE, d MMM yyyy HH:mm:ss");

            sf = RifeConfig.tools().getDefaultShortDateTimeFormatter();
            formatted = sf.format(makeZonedDateTime(2004, Calendar.AUGUST, 31, 15, 53));

            assertEquals(formatted, "mar, ago 31, 2004");

            try {
                switchDates("VvVv 999 uuuu", "WwWw, 82.2 cccc");

                sf = RifeConfig.tools().getDefaultShortDateTimeFormatter();
                formatted = sf.format(makeZonedDateTime(2004, Calendar.AUGUST, 31, 15, 53));
                fail();
            } catch (DateFormatInitializationException e) {
                assertTrue(true);
            }
        } finally {
            switchLocale(null, null);
            switchDates(null, null);
        }
    }

    @Test
    void testLongDateTimeFormatter() {
        try {
            switchLocale("US", "EN");

            var sf = RifeConfig.tools().getDefaultLongDateTimeFormatter();

            var formatted = sf.format(makeZonedDateTime(2004, Calendar.AUGUST, 31, 15, 53));

            if (Runtime.version().feature() >= 20 ) {
                assertEquals(formatted, "Aug 31, 2004, 3:53:00 PM");
            } else {
                assertEquals(formatted, "Aug 31, 2004, 3:53:00 PM");
            }

            switchLocale("BE", "NL");

            sf = RifeConfig.tools().getDefaultLongDateTimeFormatter();
            formatted = sf.format(makeZonedDateTime(2004, Calendar.AUGUST, 31, 15, 53));

            if (Runtime.version().feature() >= 22 ) {
                assertEquals(formatted, "31 aug 2004, 15:53:00");
            }
            else if (Runtime.version().feature() >= 20 ) {
                assertEquals(formatted, "31 aug 2004 15:53:00");
            } else {
                assertEquals(formatted, "31 aug. 2004 15:53:00");
            }

            switchLocale("ES", "ES");

            sf = RifeConfig.tools().getDefaultLongDateTimeFormatter();
            formatted = sf.format(makeZonedDateTime(2004, Calendar.AUGUST, 31, 15, 53));

            assertTrue(formatted.matches("31 ago 2004.*15:53:00"));

            switchDates("EEE, MMM d, yyyy", "EEE, d MMM yyyy HH:mm:ss");

            sf = RifeConfig.tools().getDefaultLongDateTimeFormatter();
            formatted = sf.format(makeZonedDateTime(2004, Calendar.AUGUST, 31, 15, 53));

            assertEquals(formatted, "mar, 31 ago 2004 15:53:00");

            try {
                switchDates("WwWw 999 uuuu", "VvVv, 82.2 cccc");

                sf = RifeConfig.tools().getDefaultLongDateTimeFormatter();
                formatted = sf.format(makeZonedDateTime(2004, Calendar.AUGUST, 31, 15, 53));
                fail();
            } catch (DateFormatInitializationException e) {
                assertTrue(true);
            }
        } finally {
            switchLocale(null, null);
            switchDates(null, null);
        }
    }

    public static Date makeDate(int year, int month, int date, int hourOfDay, int minute) {
        return RifeConfig.tools().getCalendarInstance(year, month, date, hourOfDay, minute, 0).getTime();
    }

    public static Date makeDate(int year, int month, int date, int hourOfDay, int minute, int seconds) {
        return RifeConfig.tools().getCalendarInstance(year, month, date, hourOfDay, minute, seconds).getTime();
    }

    @Test
    void testShortDateFormat() {
        try {
            switchLocale("US", "EN");

            var sf = RifeConfig.tools().getDefaultShortDateFormat();
            var formatted = sf.format(makeDate(2004, Calendar.AUGUST, 31, 15, 53));

            assertEquals(formatted, "8/31/04");

            switchLocale("BE", "NL");

            sf = RifeConfig.tools().getDefaultShortDateFormat();
            formatted = sf.format(makeDate(2004, Calendar.AUGUST, 31, 15, 53));

            assertEquals(formatted, "31/08/2004");

            switchLocale("ES", "ES");

            sf = RifeConfig.tools().getDefaultShortDateFormat();
            formatted = sf.format(makeDate(2004, Calendar.AUGUST, 31, 15, 53));

            assertEquals(formatted, "31/8/04");

            switchDates("EEE, MMM d, yyyy", "EEE, d MMM yyyy HH:mm:ss");

            sf = RifeConfig.tools().getDefaultShortDateFormat();
            formatted = sf.format(makeDate(2004, Calendar.AUGUST, 31, 15, 53));

            assertEquals(formatted, "mar, ago 31, 2004");

            try {
                switchDates("vvvv 999 uuuu", "vvvv, 82.2 cccc");

                sf = RifeConfig.tools().getDefaultShortDateFormat();
                formatted = sf.format(makeDate(2004, Calendar.AUGUST, 31, 15, 53));
                fail();
            } catch (DateFormatInitializationException e) {
                assertTrue(true);
            }
        } finally {
            switchLocale(null, null);
            switchDates(null, null);
        }
    }

    @Test
    void testLongDateFormat() {
        try {
            switchLocale("US", "EN");

            var sf = RifeConfig.tools().getDefaultLongDateFormat();

            var formatted = sf.format(makeDate(2004, Calendar.AUGUST, 31, 15, 53));

            if (Runtime.version().feature() >= 20 ) {
                assertEquals(formatted, "Aug 31, 2004, 3:53 PM");
            } else {
                assertEquals(formatted, "Aug 31, 2004, 3:53 PM");
            }

            switchLocale("BE", "NL");

            sf = RifeConfig.tools().getDefaultLongDateFormat();
            formatted = sf.format(makeDate(2004, Calendar.AUGUST, 31, 15, 53));

            if (Runtime.version().feature() >= 22 ) {
                assertEquals(formatted, "31 aug 2004, 15:53");
            }
            else if (Runtime.version().feature() >= 20 ) {
                assertEquals(formatted, "31 aug 2004 15:53");
            } else {
                assertEquals(formatted, "31 aug. 2004 15:53");
            }

            switchLocale("ES", "ES");

            sf = RifeConfig.tools().getDefaultLongDateFormat();
            formatted = sf.format(makeDate(2004, Calendar.AUGUST, 31, 15, 53));

            assertTrue(formatted.matches("31 ago 2004.*15:53"));

            switchDates("EEE, MMM d, yyyy", "EEE, d MMM yyyy HH:mm:ss");

            sf = RifeConfig.tools().getDefaultLongDateFormat();
            formatted = sf.format(makeDate(2004, Calendar.AUGUST, 31, 15, 53));

            assertEquals(formatted, "mar, 31 ago 2004 15:53:00");

            try {
                switchDates("wwww 999 uuuu", "vvvv, 82.2 cccc");

                sf = RifeConfig.tools().getDefaultLongDateFormat();
                formatted = sf.format(makeDate(2004, Calendar.AUGUST, 31, 15, 53));
                fail();
            } catch (DateFormatInitializationException e) {
                assertTrue(true);
            }
        } finally {
            switchLocale(null, null);
            switchDates(null, null);
        }
    }

    public static void switchLocale(String country, String language) {
        RifeConfig.tools().setDefaultCountry(country);
        RifeConfig.tools().setDefaultLanguage(language);
    }

    public static void switchDates(String shortDate, String longDate) {
        RifeConfig.tools().setDefaultShortDatePattern(shortDate);
        RifeConfig.tools().setDefaultLongDatePattern(longDate);
    }

    @Test
    void testInvalidPurgeScales() {
        var authentication = RifeConfig.authentication();
        var engine = RifeConfig.engine();
        var session_scale = authentication.getSessionPurgeScale();
        var remember_scale = authentication.getRememberPurgeScale();
        var token_scale = authentication.getTokenPurgeScale();
        var continuation_scale = engine.getContinuationPurgeScale();

        assertThrows(IllegalArgumentException.class, () -> authentication.setSessionPurgeScale(0));
        assertThrows(IllegalArgumentException.class, () -> authentication.setRememberPurgeScale(0));
        assertThrows(IllegalArgumentException.class, () -> authentication.setTokenPurgeScale(0));
        assertThrows(IllegalArgumentException.class, () -> engine.setContinuationPurgeScale(0));
        assertThrows(IllegalArgumentException.class, () -> engine.setContinuationPurgeScale(-1));

        assertEquals(session_scale, authentication.getSessionPurgeScale());
        assertEquals(remember_scale, authentication.getRememberPurgeScale());
        assertEquals(token_scale, authentication.getTokenPurgeScale());
        assertEquals(continuation_scale, engine.getContinuationPurgeScale());
    }

    @Test
    void testJavaScriptMimeType() {
        // the current standard type, like Jetty serves
        assertEquals("text/javascript", RifeConfig.Mime.getMimeType("js"));
        assertEquals("text/javascript", RifeConfig.Mime.getMimeType("mjs"));
    }

    @Test
    void testDefaultPassThroughSuffixesHaveContentTypes() {
        for (var suffix : RifeConfig.EngineConfig.DEFAULT_PASS_THROUGH_SUFFIXES) {
            assertNotNull(RifeConfig.Mime.getMimeType(suffix), suffix);
        }
        assertEquals("application/json", RifeConfig.Mime.getMimeType("json"));
    }

    @Test
    void testDefaultPassThroughSuffixesIncludeCurrentWebTypes() {
        for (var suffix : List.of("avif", "apng", "webp", "jxl", "woff", "woff2", "mjs", "wasm", "map", "webmanifest",
                                  "webm", "ogv", "m4v", "opus", "oga", "7z", "bz2", "tar", "tgz", "xz")) {
            assertTrue(RifeConfig.EngineConfig.DEFAULT_PASS_THROUGH_SUFFIXES.contains(suffix), suffix);
        }
    }

    @Test
    void testDefaultPassThroughSuffixesCantBeChanged() {
        var suffixes = new RifeConfig().engine.getPassThroughSuffixes();
        assertTrue(suffixes.contains("css"));
        assertThrows(UnsupportedOperationException.class, () -> suffixes.remove("css"));
        assertTrue(RifeConfig.EngineConfig.DEFAULT_PASS_THROUGH_SUFFIXES.contains("css"));
    }

    @Test
    void testTheLimitOfAllUploadedFilesFollowsTheOneOfASingleFile() {
        var engine = new RifeConfig().engine;
        assertEquals(20 * 1024 * 1024, engine.getFileUploadTotalSizeLimit());
        engine.setFileUploadSizeLimit(50);
        assertEquals(500, engine.getFileUploadTotalSizeLimit());
        engine.setFileUploadSizeLimit(Long.MAX_VALUE);
        assertEquals(Long.MAX_VALUE, engine.getFileUploadTotalSizeLimit());
        engine.setFileUploadTotalSizeLimit(0);
        assertEquals(0, engine.getFileUploadTotalSizeLimit());
        engine.setFileUploadSizeLimit(50).setFileUploadTotalSizeLimit(-1);
        assertEquals(500, engine.getFileUploadTotalSizeLimit());
        assertEquals(1000, engine.getMultipartPartLimit());
        assertEquals(2 * 1024 * 1024, engine.getMultipartTextSizeLimit());
    }

    @Test
    void testSaveRestoresEverySetting()
    throws Exception {
        var config = new RifeConfig();
        var originals = settingValues(config);

        try (var saved = config.save()) {
            changeEverySetting(config);
            assertNotEquals(originals, settingValues(config));
        }

        assertEquals(originals, settingValues(config));
    }

    @Test
    void testSaveRestoresSettingsChangedInPlace()
    throws Exception {
        var config = new RifeConfig();
        useChangeableValues(config);
        var originals = settingValues(config);

        var saved = config.save();
        changeEverySettingInPlace(config);
        assertNotEquals(originals, settingValues(config));
        saved.close();
        assertEquals(originals, settingValues(config));

        changeEverySettingInPlace(config);
        saved.close();
        assertEquals(originals, settingValues(config));
    }

    @Test
    void testSaveKeepsUnchangeableDefaults() {
        var config = new RifeConfig();
        try (var saved = config.save()) {
            config.engine.setPassThroughSuffixes(new HashSet<>(Set.of("changed")));
            config.engine.setGzipCompressionTypes(new ArrayList<>(List.of("changed")));
        }
        assertSame(RifeConfig.EngineConfig.DEFAULT_PASS_THROUGH_SUFFIXES, config.engine.getPassThroughSuffixes());
        assertSame(RifeConfig.EngineConfig.DEFAULT_GZIP_COMPRESSION_TYPES, config.engine.getGzipCompressionTypes());
    }

    @Test
    void testSaveKeepsResourceBundlesApart() {
        var config = new RifeConfig();
        config.template.setDefaultResourceBundles(TemplateFactory.HTML, List.of("before"));
        try (var saved = config.save()) {
            config.template.setDefaultResourceBundles(TemplateFactory.TXT, List.of("during"));
        }
        assertEquals(List.of("before"), config.template.getDefaultResourceBundles(TemplateFactory.HTML));
        assertNull(config.template.getDefaultResourceBundles(TemplateFactory.TXT));
    }

    @Test
    void testSaveCanBeClosedMoreThanOnce() {
        var config = new RifeConfig();
        var saved = config.save();
        config.engine.setProxyRootUrl("https://example.com");
        saved.close();
        config.engine.setProxyRootUrl("https://example.org");
        saved.close();
        assertNull(config.engine.getProxyRootUrl());
    }

    @Test
    void testWithSavedRestoresAfterException() {
        var config = new RifeConfig();
        var e = assertThrows(IOException.class, () -> config.withSaved(() -> {
            config.engine.setProxyRootUrl("https://example.com");
            throw new IOException("failed");
        }));
        assertEquals("failed", e.getMessage());
        assertNull(config.engine.getProxyRootUrl());

        config.withSaved(() -> config.engine.setProxyRootUrl("https://example.com"));
        assertNull(config.engine.getProxyRootUrl());
    }

    private static List<Object> sections(RifeConfig config)
    throws IllegalAccessException {
        var sections = new ArrayList<>();
        for (var field : RifeConfig.class.getFields()) {
            if (!Modifier.isStatic(field.getModifiers())) {
                sections.add(field.get(config));
            }
        }
        assertFalse(sections.isEmpty());
        return sections;
    }

    private static List<Field> settingFields(Object section) {
        var fields = new ArrayList<Field>();
        for (var field : section.getClass().getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers()) && !field.isSynthetic()) {
                field.setAccessible(true);
                fields.add(field);
            }
        }
        return fields;
    }

    private static Map<String, Object> settingValues(RifeConfig config)
    throws IllegalAccessException {
        var values = new LinkedHashMap<String, Object>();
        for (var section : sections(config)) {
            for (var field : settingFields(section)) {
                values.put(section.getClass().getSimpleName() + "." + field.getName(), copyValue(field.get(section)));
            }
        }
        return values;
    }

    private static void changeEverySetting(RifeConfig config)
    throws IllegalAccessException {
        for (var section : sections(config)) {
            for (var field : settingFields(section)) {
                var type = field.getType();
                Object value;
                if (type == int.class) value = ((int) field.get(section)) + 1;
                else if (type == long.class) value = ((long) field.get(section)) + 1;
                else if (type == boolean.class) value = !((boolean) field.get(section));
                else if (type == String.class) value = "changed";
                else if (type == Charset.class) value = StandardCharsets.UTF_16;
                else if (type == TimeZone.class) value = TimeZone.getTimeZone("Pacific/Chatham");
                else if (type == Set.class) value = Set.of("changed");
                else if (type == Collection.class) value = List.of("changed");
                else if (type == HashMap.class) value = new HashMap<>(Map.of("CHANGED", List.of("changed")));
                else throw new AssertionError("No changed value for " + field + " of type " + type);
                field.set(section, value);
            }
        }
    }
    private static Object copyValue(Object value) {
        if (value instanceof Set<?> set) return new HashSet<>(set);
        if (value instanceof Collection<?> collection) return new ArrayList<>(collection);
        if (value instanceof Map<?, ?> map) {
            var copy = new HashMap<Object, Object>();
            map.forEach((k, v) -> copy.put(k, copyValue(v)));
            return copy;
        }
        if (value instanceof TimeZone zone) return zone.getID() + " " + zone.getRawOffset();
        return value;
    }

    private static void useChangeableValues(RifeConfig config)
    throws IllegalAccessException {
        for (var section : sections(config)) {
            for (var field : settingFields(section)) {
                var type = field.getType();
                if (type == Set.class) field.set(section, new LinkedHashSet<>(List.of("before")));
                else if (type == Collection.class) field.set(section, new ArrayList<>(List.of("before")));
                else if (type == HashMap.class) field.set(section, new HashMap<>(Map.of("BEFORE", new ArrayList<>(List.of("before")))));
                else if (type == TimeZone.class) field.set(section, TimeZone.getTimeZone("Europe/Brussels"));
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void changeEverySettingInPlace(RifeConfig config)
    throws IllegalAccessException {
        for (var section : sections(config)) {
            for (var field : settingFields(section)) {
                var type = field.getType();
                var value = field.get(section);
                if (type == Set.class || type == Collection.class) {
                    ((Collection<String>) value).add("changed");
                } else if (type == HashMap.class) {
                    var map = (HashMap<String, Collection<String>>) value;
                    map.values().forEach(bundles -> bundles.add("changed"));
                    map.put("CHANGED", new ArrayList<>(List.of("changed")));
                } else if (type == TimeZone.class) {
                    ((TimeZone) value).setRawOffset(((TimeZone) value).getRawOffset() + 60 * 60 * 1000);
                } else if (type == int.class) field.set(section, ((int) value) + 1);
                else if (type == long.class) field.set(section, ((long) value) + 1);
                else if (type == boolean.class) field.set(section, !((boolean) value));
                else if (type == String.class) field.set(section, "changed");
                else if (type == Charset.class) field.set(section, StandardCharsets.UTF_16);
                else throw new AssertionError("Unknown whether " + field + " of type " + type + " can be changed in place");
            }
        }
    }

    @Test
    void testTokenSettings() {
        var authentication = RifeConfig.authentication();
        RifeConfig.instance().withSaved(() -> {
            authentication.setTableToken("Tokens").setTokenPurgeFrequency(3).setTokenPurgeScale(7);
            assertEquals("Tokens", authentication.getTableToken());
            assertEquals(3, authentication.getTokenPurgeFrequency());
            assertEquals(7, authentication.getTokenPurgeScale());
        });
        assertEquals("AuthToken", authentication.getTableToken());
        assertEquals(20, authentication.getTokenPurgeFrequency());
        assertEquals(1000, authentication.getTokenPurgeScale());
    }
}
