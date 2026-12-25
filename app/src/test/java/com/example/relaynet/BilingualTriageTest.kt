package com.example.relaynet

import com.example.relaynet.ai.EmergencyTriageEngine
import org.junit.Assert.*
import org.junit.Test

class BilingualTriageTest {
    @Test fun detectsUrduScriptFire() {
        assertEquals("FIRE", EmergencyTriageEngine.classifyEmergency("عمارت میں آگ لگ گئی ہے").category)
    }
    @Test fun detectsUrduFlood() {
        assertEquals("FLOOD", EmergencyTriageEngine.classifyEmergency("ہمارے علاقے میں سیلاب ہے").category)
    }
    @Test fun detectsEnglishAndRomanUrdu() {
        assertEquals("MEDICAL", EmergencyTriageEngine.classifyEmergency("Need ambulance").category)
        assertEquals("FIRE", EmergencyTriageEngine.classifyEmergency("aag lagi hai").category)
    }
    @Test fun normalWordIsNotEmergency() {
        assertFalse(EmergencyTriageEngine.classifyEmergency("Hardware meeting today").isEmergency)
        assertFalse(EmergencyTriageEngine.classifyEmergency("آج موسم اچھا ہے").isEmergency)
    }
}
