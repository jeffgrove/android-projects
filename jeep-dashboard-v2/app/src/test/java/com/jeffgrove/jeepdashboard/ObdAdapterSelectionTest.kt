package com.jeffgrove.jeepdashboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ObdAdapterSelectionTest {
    private val elm = PairedDevice("ELM327 v1.4b", "AA:00")
    private val audio = PairedDevice("Headphones", "BB:00")
    private val another = PairedDevice("OBDLink MX+", "CC:00")

    @Test
    fun uniquelyIdentifiableObdAdapterIsSelected() {
        assertEquals(elm, ObdAdapterSelection.choose(listOf(audio, elm), null, null))
    }

    @Test
    fun unrelatedOrAmbiguousDevicesAreNotSelectedAutomatically() {
        assertNull(ObdAdapterSelection.choose(listOf(audio), null, null))
        assertNull(ObdAdapterSelection.choose(listOf(elm, another), null, null))
        assertNull(ObdAdapterSelection.choose(emptyList(), null, null))
    }

    @Test
    fun rememberedAdapterTakesPriorityOverNameHeuristics() {
        val renamed = PairedDevice("My adapter", elm.address)
        assertEquals(renamed, ObdAdapterSelection.choose(listOf(renamed, another), null, elm.address))
    }

    @Test
    fun currentManualSelectionTakesPriorityOverRememberedAdapter() {
        assertEquals(another, ObdAdapterSelection.choose(listOf(elm, another), another.address, elm.address))
    }

    @Test
    fun removedAdapterDoesNotPreventRecognizingAUniqueReplacement() {
        assertEquals(another, ObdAdapterSelection.choose(listOf(audio, another), null, elm.address))
    }
}
