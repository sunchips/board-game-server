package com.sanchitb.boardgame

import com.sanchitb.boardgame.api.VersionController
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.core.io.ByteArrayResource

class VersionControllerTest {

    private fun version(properties: String) =
        VersionController(ByteArrayResource(properties.toByteArray())).version()

    @Test
    fun `reports server and record commits separately`() {
        val version = version("git.commit=aaa\nrecord.commit=bbb\nbuild.time=now\n")

        assertEquals(mapOf("commit" to "aaa", "record_commit" to "bbb", "build_time" to "now"), version)
    }

    @Test
    fun `record commit is unknown when the build did not set it`() {
        assertEquals("unknown", version("git.commit=aaa\n")["record_commit"])
    }
}
