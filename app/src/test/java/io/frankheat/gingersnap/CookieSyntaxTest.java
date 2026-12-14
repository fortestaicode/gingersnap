package io.frankheat.gingersnap;

import org.junit.Test;
import static org.junit.Assert.*;

public class CookieSyntaxTest {
    private CookieSyntax.Result check(String attributes) {
        return CookieSyntax.check("session", "value", attributes, false);
    }

    private void invalid(String attributes, String message) {
        var result = check(attributes);
        assertFalse(attributes, result.valid());
        assertTrue(result.attributesError(), result.attributesError().contains(message));
    }

    @Test
    public void ordinaryAndExtendedAttributesRemainUsable() {
        assertTrue(
                check(
                                "Path=/; Domain=.example.test; Secure; HttpOnly; SameSite=None; Priority=High; Partitioned;")
                        .valid());
        assertTrue(
                check(" path = /folder name; DOMAIN = EXAMPLE.test; samesite = lax; secure ")
                        .valid());
        var extension = check("Path=/; Future-Attribute=some=value");
        assertTrue(extension.valid());
        assertTrue(extension.hint().contains("Unknown attribute"));
        var duplicate = check("SameSite=None; SameSite=Lax");
        assertTrue(duplicate.valid());
        assertTrue(duplicate.hint().contains("Duplicate"));
    }

    @Test
    public void malformedNamesValuesAndFlagsHavePreciseErrors() {
        for (String flag : new String[] {"Secure", "HttpOnly", "Partitioned"})
            invalid(flag + "=true", "flag");
        invalid("Path: /", "attribute name");
        invalid("SameSite=Other", "SameSite");
        invalid("Priority=Urgent", "Priority");
        invalid("SameSite", "requires a value");
        invalid("Domain=", "requires a value");
        invalid("Path=folder", "Path must start");
        invalid("Path=/\r\nSecure", "single line");
        invalid("Domain=exämple.test", "ASCII");
        var bad = CookieSyntax.check("bad;name", "bad value", "Secure=true", false);
        assertNotNull(bad.nameError());
        assertNotNull(bad.valueError());
        assertNotNull(bad.attributesError());
        try {
            bad.requireValid();
            fail();
        } catch (CookieSyntax.Invalid error) {
            assertEquals(CookieSyntax.Field.NAME, error.field);
        }
    }

    @Test
    public void secureDependenciesAndPrefixesAreCheckedWithoutChangingNames() {
        invalid("SameSite=None", "requires Secure");
        invalid("Partitioned", "requires Secure");
        assertFalse(CookieSyntax.check("__Secure-id", "x", "Path=/", false).valid());
        assertFalse(CookieSyntax.check("__HOST-id", "x", "Secure; Path=/folder", false).valid());
        assertFalse(
                CookieSyntax.check("__Host-id", "x", "Secure; Path=/; Domain=example.test", false)
                        .valid());
        assertTrue(
                CookieSyntax.check("__Host-id", "x", "Secure; Path=/; Domain=example.test", true)
                        .valid());
        assertFalse(
                CookieSyntax.check("__Host-id", "x", "Secure; Path=/; Domain=.example.test", true)
                        .valid());
        assertFalse(CookieSyntax.check("__Http-id", "x", "Secure", false).valid());
        assertTrue(
                CookieSyntax.check("__Host-Http-id", "x", "Secure; HttpOnly; Path=/", false)
                        .valid());
    }

    @Test
    public void domainsRejectUrlsPortsAndMalformedLabelsButAcceptHostOnlyLiterals() {
        for (String host :
                new String[] {
                    "example.test",
                    ".example.test",
                    "localhost",
                    "127.0.0.1",
                    "[::1]",
                    "::1",
                    "xn--exmple-cua.test"
                }) assertTrue(host, check("Domain=" + host).valid());
        for (String host :
                new String[] {
                    "https://example.test",
                    "example.test:443",
                    "[::1]:443",
                    "-bad.test",
                    "bad-.test",
                    "a..test",
                    "example.test.",
                    "..example.test",
                    "a".repeat(64) + ".test"
                }) invalid("Domain=" + host, "hostname");
    }

    @Test
    public void maxAgeAllowsExpiryAndLargeIntegersWithoutOverflow() {
        for (String seconds : new String[] {"3600", "0", "-1", "0001", "9".repeat(100)})
            assertTrue(check("Max-Age=" + seconds).valid());
        for (String seconds : new String[] {"+1", "1.5", "1e3", "3600s", "1 2", "-"})
            invalid("Max-Age=" + seconds, "integer");
    }

    @Test
    public void expiresAcceptsBrowserDateFormsAndRejectsImpossibleDates() {
        for (String date :
                new String[] {
                    "Wed, 21 Oct 2037 07:28:00 GMT",
                    "Wednesday, 21-Oct-37 07:28:00 GMT",
                    "Wed Oct 21 07:28:00 2037",
                    "Thu, 01 Jan 1970 00:00:00 GMT",
                    "Wed, 29 Feb 2024 12:00:00 GMT"
                }) assertTrue(date, check("Expires=" + date).valid());
        for (String date :
                new String[] {
                    "tomorrow",
                    "Wed, 31 Feb 2037 07:28:00 GMT",
                    "Wed, 29 Feb 2025 07:28:00 GMT",
                    "Wed, 21 Oct 2037 24:28:00 GMT",
                    "Wed, 21 Oct 1600 07:28:00 GMT",
                    "Wed, 21 Oct 2037 07:28:60 GMT",
                    "21 Oct 2037"
                }) invalid("Expires=" + date, "valid cookie date");
    }

    @Test
    public void valuesRetainValidQuotingAndNamelessCookies() {
        assertTrue(CookieSyntax.check("name", "\"value=part\"", "", false).valid());
        assertTrue(CookieSyntax.check("name", "\"\"", "", false).valid());
        assertTrue(CookieSyntax.check("", "nameless", "Path=/", false).valid());
        for (String value :
                new String[] {
                    "\"unterminated",
                    "two words",
                    "a;b",
                    "a,b",
                    "a\\b",
                    "\"inner\"quote\"",
                    "a\nSet-Cookie: bad=1"
                }) assertNotNull(value, CookieSyntax.check("name", value, "", false).valueError());
    }
}
