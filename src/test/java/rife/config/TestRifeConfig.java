/*
 * Copyright 2001-2023 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.config;

import org.junit.jupiter.api.Test;
import rife.config.exceptions.DateFormatInitializationException;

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
        var continuation_scale = engine.getContinuationPurgeScale();

        assertThrows(IllegalArgumentException.class, () -> authentication.setSessionPurgeScale(0));
        assertThrows(IllegalArgumentException.class, () -> authentication.setRememberPurgeScale(0));
        assertThrows(IllegalArgumentException.class, () -> engine.setContinuationPurgeScale(0));
        assertThrows(IllegalArgumentException.class, () -> engine.setContinuationPurgeScale(-1));

        assertEquals(session_scale, authentication.getSessionPurgeScale());
        assertEquals(remember_scale, authentication.getRememberPurgeScale());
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
}
