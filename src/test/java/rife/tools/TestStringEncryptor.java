/*
 * Copyright 2001-2023 Geert Bevin (gbevin[remove] at uwyn dot com)
 * Licensed under the Apache License, Version 2.0 (the "License")
 */
package rife.tools;

import java.security.NoSuchAlgorithmException;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class TestStringEncryptor {
    @Test
    void testAdaptiveEncrypt() {
        var encrypted_value_sha = "SHA:Hw/gszrpwzs0GnKTaKbwetEqBb0=";
        var encrypted_value_shahex = "SHAHEX:1F0FE0B33AE9C33B341A729368A6F07AD12A05BD";
        var encrypted_value_shahlo = "SHAHLO:1f0fe0b33ae9c33b341a729368a6f07ad12a05bd";
        var encrypted_value_md5 = "MD5:JZ3Y+j2LYEvTmtYRY1Khsw==";
        var encrypted_value_md5hex = "MD5HEX:259DD8FA3D8B604BD39AD6116352A1B3";
        var encrypted_value_md5hlo = "MD5HLO:259dd8fa3d8b604bd39ad6116352a1b3";
        var encrypted_value_obf = "OBF:1w261wtu1ugo1vo41vmy1uh21wuk1w1c";
        var encrypted_value_wrp = "WRP:XRadzcqykoN26sWuGe0j85TRoOaErinQr0+QKWsy1hlTMJdtRMkLUo+A4S/Wr3xcj+Va6jc0XLGfcWusuNMrcg==";
        var encrypted_value_wrphex = "WRPHEX:5D169DCDCAB2928376EAC5AE19ED23F394D1A0E684AE29D0AF4F90296B32D6195330976D44C90B528F80E12FD6AF7C5C8FE55AEA37345CB19F716BACB8D32B72";
        var encrypted_value_wrphlo = "WRPHLO:5d169dcdcab2928376eac5ae19ed23f394d1a0e684ae29d0af4f90296b32d6195330976d44c90b528f80e12fd6af7c5c8fe55aea37345cb19f716bacb8d32b72";
        var encrypted_value_none = "thevalue";
        var value = "thevalue";

        try {
            assertEquals(encrypted_value_sha, StringEncryptor.adaptiveEncrypt(value, "SHA:123"));
            assertEquals(encrypted_value_shahex, StringEncryptor.adaptiveEncrypt(value, "SHAHEX:123"));
            assertEquals(encrypted_value_shahlo, StringEncryptor.adaptiveEncrypt(value, "SHAHLO:123"));
            assertEquals(encrypted_value_md5, StringEncryptor.adaptiveEncrypt(value, "MD5:123"));
            assertEquals(encrypted_value_md5hex, StringEncryptor.adaptiveEncrypt(value, "MD5HEX:123"));
            assertEquals(encrypted_value_md5hlo, StringEncryptor.adaptiveEncrypt(value, "MD5HLO:123"));
            assertEquals(encrypted_value_obf, StringEncryptor.adaptiveEncrypt(value, "OBF:123"));
            assertEquals(encrypted_value_wrp, StringEncryptor.adaptiveEncrypt(value, "WRP:123"));
            assertEquals(encrypted_value_wrphex, StringEncryptor.adaptiveEncrypt(value, "WRPHEX:123"));
            assertEquals(encrypted_value_wrphlo, StringEncryptor.adaptiveEncrypt(value, "WRPHLO:123"));
            var encrypted_drupal = StringEncryptor.adaptiveEncrypt(value, "$S$");
            assertNotEquals(encrypted_drupal, value);
            assertTrue(StringEncryptor.matches(value, encrypted_drupal));
            assertEquals(encrypted_value_none, StringEncryptor.adaptiveEncrypt(value, "123"));
        } catch (NoSuchAlgorithmException e) {
            fail();
        }
    }

    @Test
    void testEncryptorInstance() {
        var encrypted_value_sha = "SHA:Hw/gszrpwzs0GnKTaKbwetEqBb0=";
        var encrypted_value_shahex = "SHAHEX:1F0FE0B33AE9C33B341A729368A6F07AD12A05BD";
        var encrypted_value_shahlo = "SHAHLO:1f0fe0b33ae9c33b341a729368a6f07ad12a05bd";
        var encrypted_value_md5 = "MD5:JZ3Y+j2LYEvTmtYRY1Khsw==";
        var encrypted_value_md5hex = "MD5HEX:259DD8FA3D8B604BD39AD6116352A1B3";
        var encrypted_value_md5hlo = "MD5HLO:259dd8fa3d8b604bd39ad6116352a1b3";
        var encrypted_value_obf = "OBF:1w261wtu1ugo1vo41vmy1uh21wuk1w1c";
        var encrypted_value_wrp = "WRP:XRadzcqykoN26sWuGe0j85TRoOaErinQr0+QKWsy1hlTMJdtRMkLUo+A4S/Wr3xcj+Va6jc0XLGfcWusuNMrcg==";
        var encrypted_value_wrphex = "WRPHEX:5D169DCDCAB2928376EAC5AE19ED23F394D1A0E684AE29D0AF4F90296B32D6195330976D44C90B528F80E12FD6AF7C5C8FE55AEA37345CB19F716BACB8D32B72";
        var encrypted_value_wrphlo = "WRPHLO:5d169dcdcab2928376eac5ae19ed23f394d1a0e684ae29d0af4f90296b32d6195330976d44c90b528f80e12fd6af7c5c8fe55aea37345cb19f716bacb8d32b72";
        var value = "thevalue";

        try {
            assertEquals(encrypted_value_sha, StringEncryptor.SHA.encrypt(value));
            assertEquals(encrypted_value_shahex, StringEncryptor.SHAHEX.encrypt(value));
            assertEquals(encrypted_value_shahlo, StringEncryptor.SHAHLO.encrypt(value));
            assertEquals(encrypted_value_md5, StringEncryptor.MD5.encrypt(value));
            assertEquals(encrypted_value_md5hex, StringEncryptor.MD5HEX.encrypt(value));
            assertEquals(encrypted_value_md5hlo, StringEncryptor.MD5HLO.encrypt(value));
            assertEquals(encrypted_value_obf, StringEncryptor.OBF.encrypt(value));
            assertEquals(encrypted_value_wrp, StringEncryptor.WHIRLPOOL.encrypt(value));
            assertEquals(encrypted_value_wrphex, StringEncryptor.WHIRLPOOLHEX.encrypt(value));
            assertEquals(encrypted_value_wrphlo, StringEncryptor.WHIRLPOOLHLO.encrypt(value));
            var encrypted_drupal = StringEncryptor.DRUPAL.encrypt(value);
            assertNotEquals(encrypted_drupal, value);
            assertTrue(StringEncryptor.matches(value, encrypted_drupal));
            assertNull(StringEncryptor.getEncryptor("BLAH"));
        } catch (NoSuchAlgorithmException e) {
            fail();
        }
    }

    @Test
    void testGetEncryptor() {
        var encrypted_value_sha = "SHA:Hw/gszrpwzs0GnKTaKbwetEqBb0=";
        var encrypted_value_shahex = "SHAHEX:1F0FE0B33AE9C33B341A729368A6F07AD12A05BD";
        var encrypted_value_shahlo = "SHAHLO:1f0fe0b33ae9c33b341a729368a6f07ad12a05bd";
        var encrypted_value_md5 = "MD5:JZ3Y+j2LYEvTmtYRY1Khsw==";
        var encrypted_value_md5hex = "MD5HEX:259DD8FA3D8B604BD39AD6116352A1B3";
        var encrypted_value_md5hlo = "MD5HLO:259dd8fa3d8b604bd39ad6116352a1b3";
        var encrypted_value_obf = "OBF:1w261wtu1ugo1vo41vmy1uh21wuk1w1c";
        var encrypted_value_wrp = "WRP:XRadzcqykoN26sWuGe0j85TRoOaErinQr0+QKWsy1hlTMJdtRMkLUo+A4S/Wr3xcj+Va6jc0XLGfcWusuNMrcg==";
        var encrypted_value_wrphex = "WRPHEX:5D169DCDCAB2928376EAC5AE19ED23F394D1A0E684AE29D0AF4F90296B32D6195330976D44C90B528F80E12FD6AF7C5C8FE55AEA37345CB19F716BACB8D32B72";
        var encrypted_value_wrphlo = "WRPHLO:5d169dcdcab2928376eac5ae19ed23f394d1a0e684ae29d0af4f90296b32d6195330976d44c90b528f80e12fd6af7c5c8fe55aea37345cb19f716bacb8d32b72";
        var value = "thevalue";

        try {
            assertEquals(encrypted_value_sha, StringEncryptor.getEncryptor(StringEncryptor.SHA.getIdentifier()).encrypt(value));
            assertEquals(encrypted_value_shahex, StringEncryptor.getEncryptor(StringEncryptor.SHAHEX.getIdentifier()).encrypt(value));
            assertEquals(encrypted_value_shahlo, StringEncryptor.getEncryptor(StringEncryptor.SHAHLO.getIdentifier()).encrypt(value));
            assertEquals(encrypted_value_md5, StringEncryptor.getEncryptor(StringEncryptor.MD5.getIdentifier()).encrypt(value));
            assertEquals(encrypted_value_md5hex, StringEncryptor.getEncryptor(StringEncryptor.MD5HEX.getIdentifier()).encrypt(value));
            assertEquals(encrypted_value_md5hlo, StringEncryptor.getEncryptor(StringEncryptor.MD5HLO.getIdentifier()).encrypt(value));
            assertEquals(encrypted_value_obf, StringEncryptor.getEncryptor(StringEncryptor.OBF.getIdentifier()).encrypt(value));
            assertEquals(encrypted_value_wrp, StringEncryptor.getEncryptor(StringEncryptor.WHIRLPOOL.getIdentifier()).encrypt(value));
            assertEquals(encrypted_value_wrphex, StringEncryptor.getEncryptor(StringEncryptor.WHIRLPOOLHEX.getIdentifier()).encrypt(value));
            assertEquals(encrypted_value_wrphlo, StringEncryptor.getEncryptor(StringEncryptor.WHIRLPOOLHLO.getIdentifier()).encrypt(value));
            var encrypted_drupal = StringEncryptor.getEncryptor(StringEncryptor.DRUPAL.getIdentifier()).encrypt(value);
            assertNotEquals(encrypted_drupal, value);
            assertTrue(StringEncryptor.matches(value, encrypted_drupal));
            assertNull(StringEncryptor.getEncryptor("BLAH"));
        } catch (NoSuchAlgorithmException e) {
            fail();
        }
    }

    @Test
    void testEncryptPlain() {
        var value = "somevalue";

        try {
            var encrypted = StringEncryptor.autoEncrypt(value);
            assertEquals(encrypted, value);
            assertTrue(StringEncryptor.matches(value, encrypted));
        } catch (NoSuchAlgorithmException e) {
            fail();
        }
    }

    @Test
    void testEncryptOBF() {
        var value = "somevalue";
        var value2 = "somevalue";
        var value3 = "somevalue2";
        var value4 = "SHA:somevalue";

        try {
            var encrypted = StringEncryptor.autoEncrypt("OBF:" + value);
            assertTrue(StringEncryptor.matches(value2, encrypted));
            assertFalse(StringEncryptor.matches(value3, encrypted));
            assertFalse(StringEncryptor.matches(value4, encrypted));

            assertEquals(StringEncryptor.deobfuscate(encrypted), value);
        } catch (NoSuchAlgorithmException e) {
            fail();
        }
    }

    @Test
    void testEncryptMD5() {
        var value = "MD5:somevalue";
        var value2 = "somevalue";
        var value3 = "somevalue2";
        var value4 = "SHA:somevalue";

        try {
            var encrypted = StringEncryptor.autoEncrypt(value);
            assertTrue(StringEncryptor.matches(value2, encrypted));
            assertFalse(StringEncryptor.matches(value3, encrypted));
            assertFalse(StringEncryptor.matches(value4, encrypted));
        } catch (NoSuchAlgorithmException e) {
            fail();
        }
    }

    @Test
    void testEncryptMD5HEX() {
        var value = "MD5HEX:somevalue";
        var value2 = "somevalue";
        var value3 = "somevalue2";
        var value4 = "SHA:somevalue";

        try {
            var encrypted = StringEncryptor.autoEncrypt(value);
            assertTrue(StringEncryptor.matches(value2, encrypted));
            assertFalse(StringEncryptor.matches(value3, encrypted));
            assertFalse(StringEncryptor.matches(value4, encrypted));
        } catch (NoSuchAlgorithmException e) {
            fail();
        }
    }

    @Test
    void testEncryptMD5HLO() {
        var value = "MD5HLO:somevalue";
        var value2 = "somevalue";
        var value3 = "somevalue2";
        var value4 = "SHA:somevalue";

        try {
            var encrypted = StringEncryptor.autoEncrypt(value);
            assertTrue(StringEncryptor.matches(value2, encrypted));
            assertFalse(StringEncryptor.matches(value3, encrypted));
            assertFalse(StringEncryptor.matches(value4, encrypted));
        } catch (NoSuchAlgorithmException e) {
            fail();
        }
    }

    @Test
    void testEncryptSHA() {
        var value = "SHA:somevalue";
        var value2 = "somevalue";
        var value3 = "somevalue2";
        var value4 = "MD5:somevalue";

        try {
            var encrypted = StringEncryptor.autoEncrypt(value);
            assertTrue(StringEncryptor.matches(value2, encrypted));
            assertFalse(StringEncryptor.matches(value3, encrypted));
            assertFalse(StringEncryptor.matches(value4, encrypted));
        } catch (NoSuchAlgorithmException e) {
            fail();
        }
    }

    @Test
    void testEncryptSHAHEX() {
        var value = "SHAHEX:somevalue";
        var value2 = "somevalue";
        var value3 = "somevalue2";
        var value4 = "MD5HEX:somevalue";

        try {
            var encrypted = StringEncryptor.autoEncrypt(value);
            assertTrue(StringEncryptor.matches(value2, encrypted));
            assertFalse(StringEncryptor.matches(value3, encrypted));
            assertFalse(StringEncryptor.matches(value4, encrypted));
        } catch (NoSuchAlgorithmException e) {
            fail();
        }
    }

    @Test
    void testEncryptSHAHLO() {
        var value = "SHAHLO:somevalue";
        var value2 = "somevalue";
        var value3 = "somevalue2";
        var value4 = "MD5HEX:somevalue";

        try {
            var encrypted = StringEncryptor.autoEncrypt(value);
            assertTrue(StringEncryptor.matches(value2, encrypted));
            assertFalse(StringEncryptor.matches(value3, encrypted));
            assertFalse(StringEncryptor.matches(value4, encrypted));
        } catch (NoSuchAlgorithmException e) {
            fail();
        }
    }

    @Test
    void testEncryptWRP() {
        var value = "WRP:somevalue";
        var value2 = "somevalue";
        var value3 = "somevalue2";
        var value4 = "MD5:somevalue";

        try {
            var encrypted = StringEncryptor.autoEncrypt(value);
            assertTrue(StringEncryptor.matches(value2, encrypted));
            assertFalse(StringEncryptor.matches(value3, encrypted));
            assertFalse(StringEncryptor.matches(value4, encrypted));
        } catch (NoSuchAlgorithmException e) {
            fail();
        }
    }

    @Test
    void testEncryptWRPHEX() {
        var value = "WRPHEX:somevalue";
        var value2 = "somevalue";
        var value3 = "somevalue2";
        var value4 = "MD5HEX:somevalue";

        try {
            var encrypted = StringEncryptor.autoEncrypt(value);
            assertTrue(StringEncryptor.matches(value2, encrypted));
            assertFalse(StringEncryptor.matches(value3, encrypted));
            assertFalse(StringEncryptor.matches(value4, encrypted));
        } catch (NoSuchAlgorithmException e) {
            fail();
        }
    }

    @Test
    void testEncryptWRPHLO() {
        var value = "WRPHLO:somevalue";
        var value2 = "somevalue";
        var value3 = "somevalue2";
        var value4 = "MD5HEX:somevalue";

        try {
            var encrypted = StringEncryptor.autoEncrypt(value);
            assertTrue(StringEncryptor.matches(value2, encrypted));
            assertFalse(StringEncryptor.matches(value3, encrypted));
            assertFalse(StringEncryptor.matches(value4, encrypted));
        } catch (NoSuchAlgorithmException e) {
            fail();
        }
    }

    @Test
    void testEncryptDRUPAL() {
        var value = "$S$somevalue";
        var value2 = "somevalue";
        var value3 = "somevalue2";
        var value4 = "$S$somevalue";

        try {
            var encrypted = StringEncryptor.autoEncrypt(value);
            assertTrue(StringEncryptor.matches(value2, encrypted));
            assertFalse(StringEncryptor.matches(value3, encrypted));
            assertFalse(StringEncryptor.matches(value4, encrypted));
        } catch (NoSuchAlgorithmException e) {
            fail();
        }
    }

    @Test
    void testEncryptPBKDF2()
    throws NoSuchAlgorithmException {
        // a new value uses the full iteration count and a random salt
        var encrypted = StringEncryptor.autoEncrypt("PBKDF2:secret");
        var parts = encrypted.split(":");
        assertEquals(4, parts.length, encrypted);
        assertEquals("PBKDF2", parts[0]);
        assertEquals(String.valueOf(StringEncryptor.PBKDF2_ITERATIONS), parts[1]);
        assertEquals(16, java.util.Base64.getDecoder().decode(parts[2]).length);
        assertEquals(32, java.util.Base64.getDecoder().decode(parts[3]).length);

        // stored values are checked with their own iteration count and
        // salt, which a few iterations keep quick to test
        var salt = "c2FsdHNhbHRzYWx0c2FsdA==";
        var stored = StringEncryptor.PBKDF2.encrypt("secret", "PBKDF2:1000:" + salt + ":");
        assertTrue(stored.startsWith("PBKDF2:1000:" + salt + ":"), stored);
        assertEquals(stored, StringEncryptor.PBKDF2.encrypt("secret", stored));
        assertTrue(StringEncryptor.matches("secret", stored));
        assertFalse(StringEncryptor.matches("Secret", stored));
        assertFalse(StringEncryptor.matches("secret", stored.replace(":1000:", ":1001:")));
        assertNotEquals(stored, StringEncryptor.PBKDF2.encrypt("secret", "PBKDF2:1000:b3RoZXJzYWx0b3RoZXJzYQ==:"));

        // a stored value that can't be read matches nothing
        for (var unreadable : new String[]{"PBKDF2:", "PBKDF2:1000", "PBKDF2:x:" + salt + ":h", "PBKDF2:0:" + salt + ":h",
                                           "PBKDF2:10000001:" + salt + ":h", "PBKDF2:1000::h", "PBKDF2:1000:!!:h", "PBKDF2:1000:" + salt + ":h:x"}) {
            assertNull(StringEncryptor.PBKDF2.encrypt("secret", unreadable), unreadable);
            assertFalse(StringEncryptor.matches("secret", unreadable), unreadable);
        }
    }

    @Test
    void testObfuscateNonAscii()
    throws Exception {
        var value = "caf\u00e9 \u2615";
        var obfuscated = StringEncryptor.obfuscate(value);
        assertTrue(obfuscated.startsWith("OBFU:"));
        assertEquals(value, StringEncryptor.deobfuscate(obfuscated));
        assertEquals(obfuscated, StringEncryptor.OBF.encrypt(value));
        assertEquals(obfuscated, StringEncryptor.OBFU.encrypt(value));
        assertEquals(obfuscated, StringEncryptor.autoEncrypt("OBF:" + value));
        assertTrue(StringEncryptor.matches(value, obfuscated));
        assertFalse(StringEncryptor.matches("caf\u00e9 \u2614", obfuscated));

        // values that the original format represents keep it
        assertEquals("OBF:1w261wtu1ugo1vo41vmy1uh21wuk1w1c", StringEncryptor.OBF.encrypt("thevalue"));
    }

    @Test
    void testObfuscateWithSingleByteDefaultCharset()
    throws Exception {
        // values that the original format represents keep their output
        assertEquals("14ah1shm1shw143p", obfuscationInLatin1("obfuscate", "caf%C3%A9"));
        assertEquals("caf\u00e9", obfuscationInLatin1("deobfuscate", "14ah1shm1shw143p"));
        // the original format can't represent this value, it now round-trips
        assertEquals("\u00e0z", obfuscationInLatin1("roundtrip", "%C3%A0z"));
        // and the value that the original format stored for it still matches
        assertEquals("true", obfuscationInLatin1("matches", "%C3%A0z", "OBF:16ud172x"));
        // a value stored under another default charset keeps matching
        assertEquals("true", obfuscationInLatin1("matches", "caf%C3%A9", StringEncryptor.OBF.encrypt("caf\u00e9")));
    }

    private static String obfuscationInLatin1(String... arguments)
    throws Exception {
        var command = new java.util.ArrayList<>(java.util.List.of(
            java.nio.file.Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-Dfile.encoding=ISO-8859-1", "-cp", System.getProperty("java.class.path"), ObfuscationPrinter.class.getName()));
        command.addAll(java.util.List.of(arguments));
        var process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        var output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(process.waitFor(30, java.util.concurrent.TimeUnit.SECONDS));
        return output;
    }
}
