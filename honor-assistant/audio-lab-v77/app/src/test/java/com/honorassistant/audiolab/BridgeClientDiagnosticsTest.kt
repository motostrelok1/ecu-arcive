package com.honorassistant.audiolab

import java.io.EOFException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import org.junit.Assert.*
import org.junit.Test

class BridgeClientDiagnosticsTest {
    @Test fun classify() {
        val stage = BridgeStage.READ_CHALLENGE
        assertEquals(BridgeReason.TIMEOUT, bridgeFailure(stage, SocketTimeoutException()).reason)
        assertEquals(stage, bridgeFailure(stage, SocketTimeoutException()).stage)
        assertEquals(BridgeReason.REFUSED, bridgeFailure(BridgeStage.CONNECT, ConnectException("refused")).reason)
        assertEquals(BridgeReason.NO_ROUTE, bridgeFailure(BridgeStage.CONNECT, NoRouteToHostException()).reason)
        assertEquals(BridgeReason.PERMISSION, bridgeFailure(BridgeStage.CONNECT, SocketException("EACCES")).reason)
        assertEquals(BridgeReason.EOF, bridgeFailure(stage, EOFException()).reason)
    }

    @Test fun typedFailureKeepsStageAndDoesNotExposeSecret() {
        val failure = BridgeFailure(BridgeStage.VERIFY_SERVER, BridgeReason.TOKEN_MISMATCH)
        assertSame(failure, bridgeFailure(BridgeStage.CONNECT, failure))
        assertEquals("BRIDGE_STAGE=VERIFY_SERVER; BRIDGE_REASON=TOKEN_MISMATCH", bridgeFailureReport(failure))
        val secret = "private-input-must-not-be-logged"
        val report = bridgeFailureReport(SocketException(secret))
        assertTrue(report.contains("BRIDGE_REASON=SOCKET"))
        assertFalse(report.contains(secret))
    }
}
