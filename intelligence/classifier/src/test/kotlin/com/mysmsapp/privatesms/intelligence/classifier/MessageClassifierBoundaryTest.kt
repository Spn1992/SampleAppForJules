package com.mysmsapp.privatesms.intelligence.classifier

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MessageClassifierBoundaryTest {
    @Test
    fun `intelligence classifier boundary initializes in bootstrap ready state`() {
        val boundary = object : MessageClassifierBoundary {}
        assertEquals(ClassificationStage.BOOTSTRAP_READY, boundary.moduleStatus)
    }
}
