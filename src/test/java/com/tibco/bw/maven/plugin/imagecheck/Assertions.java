package com.tibco.bw.maven.plugin.imagecheck;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.function.ThrowingRunnable;

/** JUnit 5 style assertions (message last) over the JUnit 4 of this project. */
public final class Assertions {

    private Assertions() {
    }

    public static void assertEquals(Object expected, Object actual) {
        Assert.assertEquals(expected, actual);
    }

    public static void assertEquals(Object expected, Object actual, String message) {
        Assert.assertEquals(message, expected, actual);
    }

    public static void assertEquals(long expected, long actual) {
        Assert.assertEquals(expected, actual);
    }

    public static void assertEquals(long expected, long actual, String message) {
        Assert.assertEquals(message, expected, actual);
    }

    public static void assertTrue(boolean condition) {
        Assert.assertTrue(condition);
    }

    public static void assertTrue(boolean condition, String message) {
        Assert.assertTrue(message, condition);
    }

    public static void assertFalse(boolean condition) {
        Assert.assertFalse(condition);
    }

    public static void assertFalse(boolean condition, String message) {
        Assert.assertFalse(message, condition);
    }

    public static void assertNotNull(Object o) {
        Assert.assertNotNull(o);
    }

    public static void assertArrayEquals(byte[] expected, byte[] actual) {
        Assert.assertArrayEquals(expected, actual);
    }

    public static <T extends Throwable> T assertThrows(Class<T> type, ThrowingRunnable r) {
        return Assert.assertThrows(type, r);
    }

    public static void assumeTrue(boolean condition, String message) {
        Assume.assumeTrue(message, condition);
    }
}
