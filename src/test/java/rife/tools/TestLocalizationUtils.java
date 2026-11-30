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
import java.util.*;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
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

        assertEquals("value", new ReloadingBundle(url).getString("key"));
        assertTrue(closed[0]);
    }
}
