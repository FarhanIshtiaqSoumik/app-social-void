package com.socialvoid.app

import com.socialvoid.app.core.common.AppError
import com.socialvoid.app.core.common.ErrorCode
import com.socialvoid.app.core.common.toAppError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class AppErrorTest {
    @Test fun `network failures are retryable network errors`() {
        assertEquals(ErrorCode.NETWORK_ERROR, UnknownHostException().toAppError().code)
        assertEquals(ErrorCode.NETWORK_TIMEOUT, SocketTimeoutException().toAppError().code)
        assertTrue(IOException("x").toAppError().retryable)
    }

    @Test fun `every code has a user message`() {
        ErrorCode.entries.forEach { assertTrue(it.name, AppError.of(it).message.isNotBlank()) }
    }

    @Test fun `app errors pass through`() {
        val e = AppError.of(ErrorCode.RATE_LIMITED)
        assertEquals(e, e.toAppError())
    }
}
