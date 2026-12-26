package io.github.janedi.runtime;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class JavaScriptValueTest {
    @Test void numericInputsFollowJavaScriptNumberConversion() {
        assertEquals(0, JavaScriptValue.number(" \uFEFF\u00A0 "));
        assertEquals(16, JavaScriptValue.number("0x10"));
        assertEquals(8, JavaScriptValue.number("0o10"));
        assertEquals(2, JavaScriptValue.number("0b10"));
        assertEquals(1, JavaScriptValue.number(true));
        assertEquals(Double.POSITIVE_INFINITY, JavaScriptValue.number("+Infinity"));
        assertTrue(Double.isNaN(JavaScriptValue.number("12d")));
        assertTrue(Double.isNaN(JavaScriptValue.number("0x1p2")));
        assertTrue(Double.isNaN(JavaScriptValue.number("-0x10")));
        assertTrue(Double.isNaN(JavaScriptValue.number("garbage")));
        assertEquals(-2, JavaScriptValue.integer(-2.9));
        assertEquals(0, JavaScriptValue.integer("NaN"));
        assertEquals(Integer.MAX_VALUE, JavaScriptValue.integer("Infinity"));
    }

    @Test void numericTextMatchesCommonJavaScriptFormatting() {
        assertEquals("1", JavaScriptValue.text(1.0));
        assertEquals("0", JavaScriptValue.text(-0.0));
        assertEquals("0.000001", JavaScriptValue.text(1e-6));
        assertEquals("1e-7", JavaScriptValue.text(1e-7));
        assertEquals("100000000000000000000", JavaScriptValue.text(1e20));
        assertEquals("1e+21", JavaScriptValue.text(1e21));
        assertEquals("NaN", JavaScriptValue.text(Double.NaN));
    }

    @Test void comparisonsKeepStringAndNumericSemantics() {
        assertFalse(JavaScriptValue.equal("01", "1"));
        assertTrue(JavaScriptValue.equal("01", 1));
        assertTrue(JavaScriptValue.equal(false, ""));
        assertFalse(JavaScriptValue.equal(Double.NaN, Double.NaN));
        assertTrue(JavaScriptValue.less("10", "2"));
        assertFalse(JavaScriptValue.less("10", 2));
        assertFalse(JavaScriptValue.lessOrEqual("invalid", 0));
        assertEquals(Double.doubleToRawLongBits(-0.0),
            Double.doubleToRawLongBits(JavaScriptValue.round(-0.5)));
        assertEquals(Double.POSITIVE_INFINITY, JavaScriptValue.round(Double.POSITIVE_INFINITY));
    }
}
