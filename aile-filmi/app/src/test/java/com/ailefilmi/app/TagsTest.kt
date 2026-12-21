package com.ailefilmi.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TagsTest {
    @Test
    fun describesDominantScenes() {
        val tags = List(6) { Tags.BEACH } + List(5) { Tags.CAKE or Tags.PARTY } + List(9) { 0 }
        assertEquals("Deniz · Doğum günü", Tags.describe(tags))
        assertNull(Tags.describe(List(20) { 0 }))
        assertNull(Tags.describe(listOf(Tags.SNOW) + List(30) { 0 }))
    }
}
