package com.example.relaynet.util

import com.example.relaynet.ai.EmergencyTriageEngine as AiTriageEngine
import com.example.relaynet.ai.TriageResult as AiTriageResult

enum class IncidentPriority(val code: String, val label: String, val level: Int) {
    P0("P0", "CRITICAL / LIFE THREAT", 0),
    P1("P1", "HIGH / TRAPPED / HAZARD", 1),
    P2("P2", "NORMAL / LOGISTICS", 2);

    companion object {
        fun fromUrgency(urgency: String): IncidentPriority = when (urgency) {
            "CRITICAL" -> P0
            "HIGH" -> P1
            else -> P2
        }
    }
}

data class TriageResult(
    val priority: IncidentPriority,
    val matchedKeywords: List<String>,
    val formattedPayload: String
)

object EmergencyTriageEngine {

    fun classifyMessage(text: String): TriageResult {
        val aiResult = AiTriageEngine.classifyEmergency(text)
        val priority = IncidentPriority.fromUrgency(aiResult.urgencyLevel)

        return TriageResult(
            priority = priority,
            matchedKeywords = listOf(aiResult.category),
            formattedPayload = text // Preserve user's original text cleanly
        )
    }

    fun formatTriagePayload(text: String, priority: IncidentPriority): String {
        if (text.contains("[P0") || text.contains("[P1") || text.contains("[P2")) {
            return text
        }
        return when (priority) {
            IncidentPriority.P0 -> "🆘 [P0-CRITICAL] $text"
            IncidentPriority.P1 -> "⚠️ [P1-HIGH] $text"
            IncidentPriority.P2 -> "📢 [P2-NORMAL] $text"
        }
    }
}
