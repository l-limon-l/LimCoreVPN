package com.limcore.vpn.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FadeEdgesTest {
    @Test fun onlyShadedPixelsBlockTouches() {
        val edges = FadeEdges(56f, 56f)
        assertTrue(edges.blocks(20f, 400f))
        assertFalse(edges.blocks(56f, 400f))
        assertFalse(edges.blocks(343f, 400f))
        assertTrue(edges.blocks(344f, 400f))
    }

    @Test fun listEndsRemainAccessible() {
        assertFalse(FadeEdges(0f, 56f).blocks(0f, 400f))
        assertFalse(FadeEdges(56f, 0f).blocks(399f, 400f))
        assertFalse(FadeEdges(0f, 0f).blocks(30f, 60f))
        assertFalse(FadeEdges(56f, 8f).blocks(390f, 400f))
        assertTrue(FadeEdges(56f, 8f).blocks(395f, 400f))
    }
}
