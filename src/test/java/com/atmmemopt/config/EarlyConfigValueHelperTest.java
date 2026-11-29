package com.atmmemopt.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class EarlyConfigValueHelperTest {

    @Test
    void stripsMatchingSurroundingQuotes() {
        assertEquals("kubejs:shaped", EarlyConfigValueHelper.unquote("\"kubejs:shaped\""));
        assertEquals("kubejs:shaped", EarlyConfigValueHelper.unquote("'kubejs:shaped'"));
        assertEquals("kubejs:shaped", EarlyConfigValueHelper.unquote("  \"kubejs:shaped\"  "));
        assertEquals("kubejs:shaped,create:sequenced_assembly",
                EarlyConfigValueHelper.unquote("\"kubejs:shaped,create:sequenced_assembly\""));
        assertEquals("", EarlyConfigValueHelper.unquote("\"\""));
    }

    @Test
    void leavesUnquotedAndMismatchedValuesTrimmed() {
        assertEquals("kubejs:shaped", EarlyConfigValueHelper.unquote(" kubejs:shaped "));
        assertEquals("true", EarlyConfigValueHelper.unquote(" true "));
        assertEquals("2000", EarlyConfigValueHelper.unquote("2000"));
        assertEquals("\"kubejs:shaped'", EarlyConfigValueHelper.unquote("\"kubejs:shaped'"));
        assertEquals("\"kubejs:shaped", EarlyConfigValueHelper.unquote("\"kubejs:shaped"));
        assertEquals("kubejs:shaped\"", EarlyConfigValueHelper.unquote("kubejs:shaped\""));
        assertNull(EarlyConfigValueHelper.unquote(null));
    }
}
