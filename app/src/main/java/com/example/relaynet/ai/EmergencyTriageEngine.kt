package com.example.relaynet.ai

import java.util.Locale

data class TriageResult(
    val category: String,       // "SECURITY", "ACCIDENT", "MEDICAL", "FIRE", "DAMAGE", "TRAPPED", "CHAT"
    val urgencyLevel: String,   // "CRITICAL", "HIGH", "NORMAL"
    val badgeIcon: String,      // "🚨", "💥", "🚑", "🔥", "🏚️", "🧱", "🆘", "💬"
    val summary: String,
    val isEmergency: Boolean = urgencyLevel != "NORMAL"
)

/**
 * Intelligent Edge NLP Triage Engine running 100% locally on device (Zero Internet, Zero Cloud).
 * Uses exact token-boundary matching and multi-token semantic phrase analysis
 * to ensure zero false positives on common words (e.g., "will", "first", "can", "hardware", "jaise", "aage").
 */
object EmergencyTriageEngine {

    // Unambiguous, high-specificity single emergency keywords (Exact word matches only)
    private val SECURITY_KEYWORDS = setOf(
        "kidnap", "kidnapped", "abduct", "abducted", "hostage", "terrorist", "dacoit",
        "robber", "dakoo", "qatal", "bhatta", "extortion", "assault", "ambush"
    )

    private val ACCIDENT_KEYWORDS = setOf(
        "accident", "accidents", "collision", "overturned", "takkur", "takkar", "derailment"
    )

    private val MEDICAL_KEYWORDS = setOf(
        "ambulance", "unconscious", "behosh", "fracture", "paramedic", "cardiac",
        "stroke", "casualty", "casualties", "trauma", "bleeding"
    )

    private val FIRE_KEYWORDS = setOf(
        "explosion", "explosions", "dhamaka", "ignited", "blaze", "firestorm"
    )

    private val DAMAGE_KEYWORDS = setOf(
        "earthquake", "zalzala", "landslide", "landslides", "sinkhole", "collapsed", "debris"
    )

    private val TRAPPED_KEYWORDS = setOf(
        "entrapment", "suffocating", "submerged"
    )

    // Multi-Word Distress Intent Phrases (Natural Sentence Understanding with word boundaries)
    private val DISTRESS_PHRASES_CRITICAL = listOf(
        "medical assistance", "need doctor", "need ambulance", "need medic",
        "first aid", "send help", "urgent help", "critical condition",
        "unconscious person", "heart attack", "heavy bleeding", "bleeding profusely",
        "someone is injured", "person hurt", "emergency rescue", "fire in building",
        "cant breathe", "can't breathe", "suffocating", "severe pain",
        "bachao", "khoon nikal", "behosh ho", "madad karo", "emergency hai", "aag lagi",
        "chot lag gayi", "zakhmi ho gaye", "doctor chahiye", "ambulance bulao",
        "gari ulti", "gari takkar", "gari crash"
    )

    private val DISTRESS_PHRASES_HIGH = listOf(
        "trapped under", "stuck inside", "water rising", "landslide blocked",
        "roof collapsed", "under rubble", "phansa hua", "fans gaye", "rasta band",
        "sailab aa gaya", "out of water", "cannot escape", "short circuit",
        "gas leak", "cylinder blast"
    )

    // Typo-tolerant anchors for specific unambiguous long emergency words
    private val FUZZY_ANCHORS = mapOf(
        "kidnapped" to "SECURITY",
        "accident" to "ACCIDENT",
        "collision" to "ACCIDENT",
        "ambulance" to "MEDICAL",
        "unconscious" to "MEDICAL",
        "earthquake" to "DAMAGE"
    )

    fun classifyEmergency(text: String): TriageResult {
        // Bypass Walkie-Talkie Voice payload (base64 audio) or transient stream packets
        if (text.startsWith("🎤") || text.startsWith("📞")) {
            return TriageResult(
                category = "CHAT",
                urgencyLevel = "NORMAL",
                badgeIcon = "🎙️",
                summary = "Voice Transmission"
            )
        }

        // 1. Check explicit SOS tags
        if (text.startsWith("🆘") || text.contains("EMERGENCY BROADCAST")) {
            return TriageResult(
                category = "BROADCAST_SOS",
                urgencyLevel = "CRITICAL",
                badgeIcon = "🆘",
                summary = "EMERGENCY BROADCAST"
            )
        }
        if (text.startsWith("⚠️")) {
            return TriageResult(
                category = "HAZARD_ALERT",
                urgencyLevel = "HIGH",
                badgeIcon = "⚠️",
                summary = "HIGH PRIORITY HAZARD"
            )
        }

        val lower = text.lowercase(Locale.ROOT).trim()
        val tokens = lower.split(Regex("[^a-zA-Z0-9]+")).filter { it.isNotEmpty() }
        val tokenSet = tokens.toSet()

        // 2. Semantic Multi-Word Phrase Check (Exact whole phrase containment)
        for (phrase in DISTRESS_PHRASES_CRITICAL) {
            if (containsWholePhrase(lower, phrase)) {
                val cat = when {
                    phrase.contains("fire") || phrase.contains("aag") -> "FIRE"
                    phrase.contains("ambulance") || phrase.contains("doctor") || phrase.contains("medic") ||
                    phrase.contains("first aid") || phrase.contains("bleed") || phrase.contains("injured") ||
                    phrase.contains("pain") || phrase.contains("khoon") || phrase.contains("behosh") ||
                    phrase.contains("assistance") -> "MEDICAL"
                    else -> "MEDICAL"
                }
                val icon = if (cat == "FIRE") "🔥" else "🚑"
                return TriageResult(
                    category = cat,
                    urgencyLevel = "CRITICAL",
                    badgeIcon = icon,
                    summary = if (cat == "FIRE") "AI DETECTED: Fire Hazard" else "AI DETECTED: Medical / Casualty Risk"
                )
            }
        }

        for (phrase in DISTRESS_PHRASES_HIGH) {
            if (containsWholePhrase(lower, phrase)) {
                return TriageResult(
                    category = "TRAPPED",
                    urgencyLevel = "HIGH",
                    badgeIcon = "🧱",
                    summary = "AI DETECTED: Entrapment / Hazard"
                )
            }
        }

        // 3. Composite Intent: explicit need/want + life-saving target
        val hasNeed = tokenSet.contains("need") || tokenSet.contains("chahiye") || tokenSet.contains("urgent")
        val hasTarget = tokenSet.contains("doctor") || tokenSet.contains("ambulance") || tokenSet.contains("medic") ||
                        tokenSet.contains("madad") || tokenSet.contains("blood") || tokenSet.contains("rescue")
        if (hasNeed && hasTarget) {
            return TriageResult(
                category = "MEDICAL",
                urgencyLevel = "CRITICAL",
                badgeIcon = "🚑",
                summary = "AI DETECTED: Medical / Urgent Assistance"
            )
        }

        // 4. Exact Token-Set Matching (Zero false positives on substring occurrences like "will", "first", "can")
        val hasSecurity = tokens.any { SECURITY_KEYWORDS.contains(it) }
        val hasAccident = tokens.any { ACCIDENT_KEYWORDS.contains(it) }
        val hasMedical = tokens.any { MEDICAL_KEYWORDS.contains(it) }
        val hasFire = tokens.any { FIRE_KEYWORDS.contains(it) }
        val hasDamage = tokens.any { DAMAGE_KEYWORDS.contains(it) }
        val hasTrapped = tokens.any { TRAPPED_KEYWORDS.contains(it) }

        // 5. Fuzzy Anchors for specific severe typos on long words
        val fuzzyCategory = checkFuzzyAnchors(tokens)

        return when {
            hasFire -> TriageResult(
                category = "FIRE",
                urgencyLevel = "CRITICAL",
                badgeIcon = "🔥",
                summary = "AI DETECTED: Fire Hazard"
            )
            hasMedical || fuzzyCategory == "MEDICAL" -> TriageResult(
                category = "MEDICAL",
                urgencyLevel = "CRITICAL",
                badgeIcon = "🚑",
                summary = "AI DETECTED: Medical / Casualty Risk"
            )
            hasSecurity || fuzzyCategory == "SECURITY" -> TriageResult(
                category = "SECURITY",
                urgencyLevel = "CRITICAL",
                badgeIcon = "🚨",
                summary = "AI DETECTED: Security Threat"
            )
            hasAccident || fuzzyCategory == "ACCIDENT" -> TriageResult(
                category = "ACCIDENT",
                urgencyLevel = "CRITICAL",
                badgeIcon = "💥",
                summary = "AI DETECTED: Accident / Collision"
            )
            hasDamage || fuzzyCategory == "DAMAGE" -> TriageResult(
                category = "DAMAGE",
                urgencyLevel = "HIGH",
                badgeIcon = "🏚️",
                summary = "AI DETECTED: Structural Damage"
            )
            hasTrapped -> TriageResult(
                category = "TRAPPED",
                urgencyLevel = "HIGH",
                badgeIcon = "🧱",
                summary = "AI DETECTED: Entrapment / Hazard"
            )
            else -> TriageResult(
                category = "CHAT",
                urgencyLevel = "NORMAL",
                badgeIcon = "💬",
                summary = "Normal Mesh Message"
            )
        }
    }

    private fun containsWholePhrase(text: String, phrase: String): Boolean {
        val pattern = "\\b" + Regex.escape(phrase) + "\\b"
        return Regex(pattern, RegexOption.IGNORE_CASE).containsMatchIn(text)
    }

    private fun checkFuzzyAnchors(tokens: List<String>): String? {
        for (token in tokens) {
            if (token.length < 6) continue
            for ((anchor, category) in FUZZY_ANCHORS) {
                if (Math.abs(token.length - anchor.length) <= 1) {
                    if (levenshteinDistance(token, anchor) <= 1) {
                        return category
                    }
                }
            }
        }
        return null
    }

    private fun levenshteinDistance(s1: String, s2: String): Int {
        val m = s1.length
        val n = s2.length
        val dp = Array(m + 1) { IntArray(n + 1) }
        for (i in 0..m) dp[i][0] = i
        for (j in 0..n) dp[0][j] = j
        for (i in 1..m) {
            for (j in 1..n) {
                val cost = if (s1[i - 1] == s2[j - 1]) 0 else 1
                dp[i][j] = minOf(
                    dp[i - 1][j] + 1,
                    dp[i][j - 1] + 1,
                    dp[i - 1][j - 1] + cost
                )
            }
        }
        return dp[m][n]
    }
}
