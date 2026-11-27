package com.ai.stargglechat.network

import org.junit.Assert.assertEquals
import org.junit.Test

class NetworkStatusClassifierTest {

    @Test
    fun `internet and validated is online`() {
        assertEquals(NetworkStatus.ONLINE, NetworkMonitor.classify(true, true))
    }

    @Test
    fun `internet without validation stays unknown so requests may still try`() {
        assertEquals(NetworkStatus.UNKNOWN, NetworkMonitor.classify(true, false))
    }

    @Test
    fun `no internet capability is offline`() {
        assertEquals(NetworkStatus.OFFLINE, NetworkMonitor.classify(false, true))
        assertEquals(NetworkStatus.OFFLINE, NetworkMonitor.classify(false, false))
    }
}
