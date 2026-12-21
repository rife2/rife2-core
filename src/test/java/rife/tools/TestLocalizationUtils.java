/*
 * Copyright 2001-2023 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.tools;

import org.junit.jupiter.api.Test;
import rife.config.RifeConfig;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.text.MessageFormat;
import java.util.*;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class TestLocalizationUtils {
    @Test
    void testExtractLocalizedUrl() {
        assertEquals("/root", Localization.extractLocalizedUrl("en:/root,nl:/wortel"));
        assertEquals("/logout", Localization.extractLocalizedUrl("nl:/afmelden,/logout,fr:/deconnection"));
        assertNull(Localization.extractLocalizedUrl(null));
        assertEquals("/root", Localization.extractLocalizedUrl("/root"));
        assertNull(Localization.extractLocalizedUrl("nl:/afmelden,fr:/deconnection"));
        assertEquals("http://www.uwyn.com", Localization.extractLocalizedUrl("http://www.uwyn.com"));
        assertEquals("http://www.uwyn.com", Localization.extractLocalizedUrl("fr:/racine,en:http://www.uwyn.com,nl:/wortel"));
    }

    @Test
    void testStringFromTheFirstBundleThatHoldsIt() {
        var own = new ListResourceBundle() {
            protected Object[][] getContents() {
                return new Object[][]{{"greeting", "Hey {0}"}, {"farewell", "Later"}};
            }
        };
        var original = new ListResourceBundle() {
            protected Object[][] getContents() {
                return new Object[][]{{"greeting", "Hello {0}"}, {"farewell", "Goodbye"}, {"thanks", "Thanks, {0}, it''s {1}"}};
            }
        };
        var bundles = Arrays.<ResourceBundle>asList(own, null, original);
        assertEquals("Hey Ann", Localization.getString(bundles, "greeting", new Object[]{"Ann"}));
        assertEquals("Later", Localization.getString(bundles, "farewell", null));
        assertEquals("Thanks, Ann, it's 1,234", Localization.getString(bundles, "thanks", new Object[]{"Ann", 1234}));
        assertEquals("Hey {0}", Localization.getString(bundles, "greeting", null));
        assertEquals("missing", Localization.getString(bundles, "missing", new Object[]{"Ann"}));
        assertEquals("missing", Localization.getString((Collection<ResourceBundle>) null, "missing", null));
    }

    @Test
    void testStringFormattedInTheLocaleOfItsBundle() {
        var french = new ListResourceBundle() {
            public Locale getLocale() {
                return Locale.FRENCH;
            }

            protected Object[][] getContents() {
                return new Object[][]{{"total", "Total : {0}"}};
            }
        };
        assertEquals("Total : 1\u202f234,5", Localization.getString(List.<ResourceBundle>of(french), "total", new Object[]{1234.5}));
    }

    @Test
    void testABundleKnowsItsLocale() {
        assertEquals(new Locale("fr", "BE"), Localization.getResourceBundle("localization.fallback", "fr", "BE").getLocale());
        assertEquals(Locale.FRENCH, Localization.getResourceBundle("localization.fallback", "fr").getLocale());
        assertEquals(Locale.FRENCH, Localization.getResourceBundle("localization/fallback", "fr").getLocale());
        assertEquals(Locale.FRENCH, Localization.getResourceBundle("localization.spaced name", "fr").getLocale());
        var french = Localization.getResourceBundle("localization.numbers", "fr");
        assertEquals("1\u202f234,5", Localization.getString(List.of(french), "number", new Object[]{1234.5}));
    }

    @Test
    void testATextLeftToTheBaseFileIsInTheDefaultLocale() {
        var bundles = List.of(Localization.getResourceBundle("localization.numbers", "fr"));
        assertEquals(Locale.FRENCH, Localization.getTextLocale(bundles, "number"));
        assertEquals(Localization.getLocale(), Localization.getTextLocale(bundles, "based"));
        assertNull(Localization.getTextLocale(bundles, "missing"));
        assertEquals(new MessageFormat("{0}", Localization.getLocale()).format(new Object[]{1234.5}), Localization.getString(bundles, "based", new Object[]{1234.5}));
        // the base file still formats the way it always did
        var previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.GERMANY);
            assertEquals("1.234,5", Localization.getString("localization.numbers", "based", new Object[]{1234.5}, "fr", null));
            assertEquals("1\u202f234,5", Localization.getString("localization.numbers", "number", new Object[]{1234.5}, "fr", null));
            assertEquals("1\u202f234,5", Localization.getString("localization.numbers", "typed", new Object[]{1234.5}, "fr", null));
        } finally {
            Locale.setDefault(previous);
        }
    }

    @Test
    void testLocalesWithoutFilesShareTheBundleTheyFallBackTo() {
        var previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.ENGLISH);
            var first = Localization.getResourceBundle("localization.fallback", new Locale("qa"));
            // a request can ask for any locale, the bundles only go by the files
            for (var i = 0; i < 1000; i++) {
                assertSame(first, Localization.getResourceBundle("localization.fallback", new Locale("q" + i)));
            }
            assertTrue(Localization.resourceBundleLocalesKept() <= 256);
            assertSame(first, Localization.getResourceBundle("localization.fallback", new Locale("qa")));
            assertNotSame(first, Localization.getResourceBundle("localization.fallback", "fr"));
        } finally {
            Locale.setDefault(previous);
        }
    }

    @Test
    void testRegionalBundleFallsBack() {
        var bundle = Localization.getResourceBundle("localization.fallback", "fr", "BE");
        assertEquals("be c", bundle.getString("c"));
        assertEquals("fr a", bundle.getString("a"));
        assertEquals("base b", bundle.getString("b"));
        assertEquals(Set.of("a", "b", "c"), new HashSet<>(Collections.list(bundle.getKeys())));
        assertEquals("base b", Localization.getString("localization.fallback", "b", "fr", "BE"));
    }

    @Test
    void testDefaultLocaleOnlyWithoutRequestedBundle() {
        var default_locale = Locale.getDefault();
        Locale.setDefault(new Locale("nl"));
        try {
            var french = Localization.getResourceBundle("localization.defaulted", "fr", null);
            assertEquals("fr a", french.getString("a"));
            assertEquals("base b", french.getString("b"));

            var german = Localization.getResourceBundle("localization.defaulted", "de", null);
            assertEquals("nl a", german.getString("a"));
            assertEquals("nl b", german.getString("b"));
        } finally {
            Locale.setDefault(default_locale);
        }
    }

    @Test
    void testExpiredChecksSeeChangedBundles()
    throws Exception {
        var classes = Path.of(TestLocalizationUtils.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var file = classes.resolve("TestExpiredBundle_en.properties");
        try (var saved = RifeConfig.instance().save()) {
            RifeConfig.global().setAutoReloadDelay(60000);
            Files.writeString(file, "key=first");
            assertEquals("first", Localization.getResourceBundle("TestExpiredBundle", Locale.ENGLISH).getString("key"));

            Files.writeString(file, "key=second");
            Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() + 5000));
            assertEquals("first", Localization.getResourceBundle("TestExpiredBundle", Locale.ENGLISH).getString("key"));

            Localization.expireResourceBundleChecks();
            assertEquals("second", Localization.getResourceBundle("TestExpiredBundle", Locale.ENGLISH).getString("key"));
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @Test
    void testALanguageFileAddedLaterIsFoundWhateverLocaleWasAskedForFirst()
    throws Exception {
        var classes = Path.of(TestLocalizationUtils.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var base = classes.resolve("TestAddedBundle.properties");
        var dutch = classes.resolve("TestAddedBundle_nl.properties");
        var previous = Locale.getDefault();
        try (var saved = RifeConfig.instance().save()) {
            Locale.setDefault(Locale.ENGLISH);
            RifeConfig.global().setAutoReloadDelay(60000);
            Files.writeString(base, "key=base");
            assertEquals("base", Localization.getResourceBundle("TestAddedBundle", Locale.ENGLISH).getString("key"));
            assertEquals("base", Localization.getResourceBundle("TestAddedBundle", new Locale("nl")).getString("key"));

            Files.writeString(dutch, "key=nl");
            Localization.expireResourceBundleChecks();
            Thread.sleep(2);
            // another locale that finds the same files looks again first
            assertEquals("base", Localization.getResourceBundle("TestAddedBundle", Locale.ENGLISH).getString("key"));
            assertEquals("nl", Localization.getResourceBundle("TestAddedBundle", new Locale("nl")).getString("key"));
        } finally {
            Locale.setDefault(previous);
            Files.deleteIfExists(base);
            Files.deleteIfExists(dutch);
        }
    }

    @Test
    void testReloadingBundleClosesItsSource()
    throws Exception {
        var closed = new boolean[1];
        var url = new URL(null, "test:bundle.properties", new URLStreamHandler() {
            protected URLConnection openConnection(URL u) {
                return new URLConnection(u) {
                    public void connect() {
                    }

                    public InputStream getInputStream() {
                        return new ByteArrayInputStream("key=value".getBytes(StandardCharsets.UTF_8)) {
                            public void close() {
                                closed[0] = true;
                            }
                        };
                    }
                };
            }
        });

        assertEquals("value", new ReloadingBundle(url, Locale.ROOT).getString("key"));
        assertTrue(closed[0]);
    }
}
