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
 * to reduce accidental substring matches. This is a rule-based baseline, not a trained or validated classifier.
 */
object EmergencyTriageEngine {

    // Unambiguous, high-specificity single emergency keywords (Exact word matches only)
    private val SECURITY_KEYWORDS = setOf(
        "kidnap", "kidnapped", "abduct", "abducted", "hostage", "terrorist", "dacoit",
        "robber", "dakoo", "qatal", "bhatta", "extortion", "assault", "ambush", "اغوا", "یرغمال"
    )

    private val ACCIDENT_KEYWORDS = setOf(
        "accident", "accidents", "collision", "overturned", "takkur", "takkar", "derailment", "حادثہ", "ٹکر"
    )

    private val MEDICAL_KEYWORDS = setOf(
        "ambulance", "unconscious", "behosh", "fracture", "paramedic", "cardiac",
        "stroke", "casualty", "casualties", "trauma", "bleeding", "ایمبولینس", "بےہوش", "زخمی"
    )

    private val FIRE_KEYWORDS = setOf(
        "explosion", "explosions", "dhamaka", "ignited", "blaze", "firestorm", "دھماکہ"
    )

    private val DAMAGE_KEYWORDS = setOf(
        "earthquake", "zalzala", "landslide", "landslides", "sinkhole", "collapsed", "debris", "زلزلہ", "ملبہ"
    )

    private val TRAPPED_KEYWORDS = setOf(
        "entrapment", "suffocating", "submerged"
    )

    private val FLOOD_KEYWORDS = setOf("flood", "flooding", "sailab", "سیلاب")
    private val URDU_PHRASES = linkedMapOf(
        "آگ لگ گئی" to "FIRE", "آگ لگی" to "FIRE",
        "سانس نہیں آ رہی" to "MEDICAL", "خون بہہ رہا ہے" to "MEDICAL",
        "ایمبولینس چاہیے" to "MEDICAL", "بے ہوش" to "MEDICAL",
        "مدد کریں" to "MEDICAL", "مدد چاہیے" to "MEDICAL", "بچاؤ" to "MEDICAL",
        "چھت گر گئی" to "DAMAGE", "ملبے میں پھنس" to "TRAPPED",
        "پانی بڑھ رہا ہے" to "FLOOD", "پھنس گئے" to "TRAPPED", "پھنس گیا" to "TRAPPED"
    )

    // Multi-Word Distress Intent Phrases (Natural Sentence Understanding with word boundaries)
    private val DISTRESS_PHRASES_CRITICAL = listOf(
        "medical assistance", "need doctor", "need ambulance", "need medic",
        "first aid", "send help", "urgent help", "critical condition",
        "unconscious person", "heart attack", "heavy bleeding", "bleeding profusely",
        "someone is injured", "person hurt", "emergency rescue", "fire in building",
        "cant breathe", "can't breathe", "suffocating", "severe pain",
        "bachao", "khoon nikal", "behosh ho", "madad karo", "madad chahiye", "emergency hai", "aag lagi",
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
        if (text.startsWith("🆘") || (text.contains("EMERGENCY BROADCAST") &&
                !text.startsWith("⚠️") && !text.startsWith("📢"))) {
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
            .replace(Regex("[\\u064B-\\u065F\\u0670\\u0640]"), "")
            .replace('ي', 'ی').replace('ك', 'ک')
        val tokens = lower.split(Regex("[^\\p{L}\\p{N}\\p{M}]+")).filter { it.isNotEmpty() }
        for ((phrase, category) in URDU_PHRASES) {
            if (containsWholePhrase(lower, phrase)) {
                val critical = category == "FIRE" || category == "MEDICAL"
                return TriageResult(category, if (critical) "CRITICAL" else "HIGH",
                    if (category == "FIRE") "🔥" else if (critical) "🚑" else "⚠️",
                    "Rule-based alert: $category")
            }
        }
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
                    summary = if (cat == "FIRE") "RULE ALERT: Fire Hazard" else "RULE ALERT: Medical / Casualty Risk"
                )
            }
        }

        for (phrase in DISTRESS_PHRASES_HIGH) {
            if (containsWholePhrase(lower, phrase)) {
                return TriageResult(
                    category = "TRAPPED",
                    urgencyLevel = "HIGH",
                    badgeIcon = "🧱",
                    summary = "RULE ALERT: Entrapment / Hazard"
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
                summary = "RULE ALERT: Medical / Urgent Assistance"
            )
        }

        // 4. Exact Token-Set Matching (Zero false positives on substring occurrences like "will", "first", "can")
        val hasSecurity = tokens.any { SECURITY_KEYWORDS.contains(it) }
        val hasAccident = tokens.any { ACCIDENT_KEYWORDS.contains(it) }
        val hasMedical = tokens.any { MEDICAL_KEYWORDS.contains(it) }
        val hasFire = tokens.any { FIRE_KEYWORDS.contains(it) }
        val hasDamage = tokens.any { DAMAGE_KEYWORDS.contains(it) }
        val hasTrapped = tokens.any { TRAPPED_KEYWORDS.contains(it) }
        val hasFlood = tokens.any { FLOOD_KEYWORDS.contains(it) }

        // 5. Fuzzy Anchors for specific severe typos on long words
        val fuzzyCategory = checkFuzzyAnchors(tokens)

        return when {
            hasFire -> TriageResult(
                category = "FIRE",
                urgencyLevel = "CRITICAL",
                badgeIcon = "🔥",
                summary = "RULE ALERT: Fire Hazard"
            )
            hasMedical || fuzzyCategory == "MEDICAL" -> TriageResult(
                category = "MEDICAL",
                urgencyLevel = "CRITICAL",
                badgeIcon = "🚑",
                summary = "RULE ALERT: Medical / Casualty Risk"
            )
            hasSecurity || fuzzyCategory == "SECURITY" -> TriageResult(
                category = "SECURITY",
                urgencyLevel = "CRITICAL",
                badgeIcon = "🚨",
                summary = "RULE ALERT: Security Threat"
            )
            hasAccident || fuzzyCategory == "ACCIDENT" -> TriageResult(
                category = "ACCIDENT",
                urgencyLevel = "CRITICAL",
                badgeIcon = "💥",
                summary = "RULE ALERT: Accident / Collision"
            )
            hasDamage || fuzzyCategory == "DAMAGE" -> TriageResult(
                category = "DAMAGE",
                urgencyLevel = "HIGH",
                badgeIcon = "🏚️",
                summary = "RULE ALERT: Structural Damage"
            )
            hasFlood -> TriageResult("FLOOD", "HIGH", "🌊", "Rule-based flood alert")
            hasTrapped -> TriageResult(
                category = "TRAPPED",
                urgencyLevel = "HIGH",
                badgeIcon = "🧱",
                summary = "RULE ALERT: Entrapment / Hazard"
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
        val pattern = "(?<![\\p{L}\\p{N}\\p{M}])" + Regex.escape(phrase) + "(?![\\p{L}\\p{N}\\p{M}])"
        return Regex(pattern, RegexOption.IGNORE_CASE).containsMatchIn(text)
    }

    private fun checkFuzzyAnchors(tokens: List<String>): String? {
        for (token in tokens) {
            if (token.length < 6 || !token.all { it in 'a'..'z' }) continue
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
