package com.jsolaresc.launcher

import org.junit.Assert.assertEquals
import org.junit.Test

class VersionNameTest {
    @Test fun nombres() {
        assertEquals(listOf("0.1.111", "1.0.0", "1.0.1"), listOf(111, 112, 113).map(::versionName))
    }
}
