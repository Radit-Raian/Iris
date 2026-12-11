package com.iris.app

/**
 * Complete, on-device knowledge base for IRIS: every screen, feature, navigation path,
 * architecture component, AI provider, and honest pros & cons. Pure Kotlin/JVM so it works
 * offline and can be unit-tested directly.
 */
object AppKnowledge {
    private data class Entry(
        val id: String,
        val keywords: Regex,
        val summary: String,
        val prosAndCons: String,
        val navigation: String = ""
    )

    private val questionStart = Regex(
        "^(what|what's|whats|how|why|who|where|when|which|can|could|does|do|is|are|tell me|explain|describe|help|compare|list|give)\\b"
    )
    private val prosConsPattern = Regex(
        "\\b(pros?|cons?|pros and cons|pro and con|advantages?|disadvantages?|benefits?|drawbacks?|tradeoffs?|trade-offs?|strengths?|weakness(?:es)?|limits?|limitations?|good and bad|compare|comparison|versus|vs\\.?|better|worse)\\b"
    )
    private val navQuestionPattern = Regex(
        "\\b(how (?:do|can) i (?:get to|open|go to|use|find|reach|switch to)|where is|navigate to|how to open|how to use|which tab|what tab)\\b"
    )
    private val appContextPattern = Regex(
        "\\b(iris|iri|this app|the app|application|navbar|nav bar|navigation|home screen|homescreen|home tab|" +
            "explore|memories|discover|settings|text mode|vision mode|camera|ar|augmented reality|" +
            "object|detect|recogn|card|topic|interest|voice|speak|speech|gesture|swipe|hand|" +
            "offline|internet|ai|model|llm|gemini|groq|openrouter|gateway|memory|remember|learn|" +
            "privacy|private|permission|location|microphone|map|photo|image|ocr|equation|architecture|tech stack)\\b"
    )

    private val entries = listOf(
        Entry(
            id = "gemini",
            keywords = Regex("\\bgemini\\b"),
            summary = "In IRIS, Gemini is the primary provider for deep multi-turn conversations, card follow-up questions, and consented card-crop image understanding via the secure gateway.",
            prosAndCons = "Gemini's pros are strong reasoning, multimodal image-crop understanding, and solid conversational nuance. Its cons are stricter free-tier rate limits, slightly higher cloud latency than Groq, and requiring internet plus the gateway."
        ),
        Entry(
            id = "groq",
            keywords = Regex("\\bgroq\\b"),
            summary = "In IRIS, Groq leads fast_chat requests for quick voice replies and short factual answers, and serves as a fallback for conversations and object cards.",
            prosAndCons = "Groq's pros are ultra-low latency and snappy spoken replies. Its main con in IRIS is that it is text-only in the gateway, so image-crop analysis goes to Gemini or OpenRouter instead."
        ),
        Entry(
            id = "openrouter",
            keywords = Regex("\\bopenrouter\\b"),
            summary = "In IRIS, OpenRouter leads object_explanation requests for tapped AR cards and provides both text and vision fallback when Gemini or Groq hit limits.",
            prosAndCons = "OpenRouter's pros are multi-model routing resilience, support for both text and vision, and reliable fallback. Its cons are that free-tier model speed and availability can fluctuate."
        ),
        Entry(
            id = "ai",
            keywords = Regex("\\b(ai|ais|artificial intelligence|model|models|llm|provider|providers|gateway|cloud)\\b"),
            summary = "IRIS connects through a secure backend gateway to three active AIs: Gemini (deep conversation and consented crop vision), Groq (ultra-fast short replies), and OpenRouter (object card explanations and text/vision fallback), alongside on-device offline facts and learned memory. Say 'ask all AIs' or 'second opinion' to query all three together.",
            prosAndCons = "Pros: each AI handles what it does best, failures automatically fall back across all three, and Iri learns from every reply on-device. Gemini brings multimodal reasoning (con: tighter rate limits), Groq brings speed (con: text-only here), OpenRouter brings flexible fallback and card explanations (con: variable free-tier speed), and offline mode stays private and instant (con: narrower knowledge than cloud LLMs).",
            navigation = "Open the Settings tab (gear icon) to configure or check your AI gateway URL."
        ),
        Entry(
            id = "learning",
            keywords = Regex("\\b(learn|learning|smarter|smart|memory|remember|interaction memory|remembered)\\b"),
            summary = "Iri learns in two ways on-device: it remembers personal likes and facts you share, and it distills insights returned by Gemini, Groq, and OpenRouter into local InteractionMemory so future prompts across all AIs—and offline lookups—benefit from past answers.",
            prosAndCons = "Pros: Iri gets smarter across sessions, shares knowledge across all three AIs, remembers answers even offline, and keeps memory private on your phone. Cons: local learned storage is capped to keep the app lightweight, and clearing memory erases learned history.",
            navigation = "Say 'what have you learned' to review learned insights, or clear memory anytime in Settings."
        ),
        Entry(
            id = "home",
            keywords = Regex("\\b(home|home screen|homescreen|home tab|vision mode|live camera|point at)\\b"),
            summary = "Home is the first tab in the navbar (house icon) and the main camera screen where IRIS opens after topics. Point your phone at supported objects and tap one to anchor an AR information card, or ask Iri by voice.",
            prosAndCons = "Pros: fast on-device detection, private camera processing, ARCore world anchors keep cards pinned in 3D space, and works offline. Cons: limited to EfficientDet Lite0's supported object classes, and accuracy depends on lighting, distance, and ARCore surface tracking.",
            navigation = "Tap the first Home (house) icon in the navbar or say 'go home' or 'back to camera'."
        ),
        Entry(
            id = "explore",
            keywords = Regex("\\b(explore|nearby|place|places|map|globe|osm|openstreetmap|photon|radius|restaurant|cafe|park|tourist)\\b"),
            summary = "Explore opens a rotating AR globe prompt and searches nearby places via OpenStreetMap and Photon, starting at a 1 km radius (expanding to any distance you say up to 100 km when needed). Results appear as an ARCore-anchored map, location pins, and a swipeable card carousel.",
            prosAndCons = "Pros: free rich place data, dynamic custom search radii up to 100 km, and AR-anchored map pins plus swipeable cards. Cons: requires internet and location permission, and result detail depends on OpenStreetMap coverage in your area.",
            navigation = "Tap the second Explore (globe) icon in the navbar or say 'open explore' or 'explore places'."
        ),
        Entry(
            id = "memories",
            keywords = Regex("\\b(memories|memory gallery|saved card|saved cards|library|cardstore|3d space)\\b"),
            summary = "Memories arranges your saved cards in 3D space around you using CardStore and MemoriesView. You can search by topic or place, swipe through a card carousel, hear cards read aloud, share them, or unsave them.",
            prosAndCons = "Pros: works completely offline, keeps your saved cards private on-device, and offers an immersive 3D spatial layout. Cons: cards are stored locally on this phone only, with no cross-device cloud sync.",
            navigation = "Tap the third Memories (mind/bubbles) icon in the navbar or say 'open memories' or 'show my cards'."
        ),
        Entry(
            id = "discover",
            keywords = Regex("\\b(discover|ping|sonar|radar)\\b"),
            summary = "Discover sends an animated sonar ping across the live camera view, scans for prominent objects around you, and automatically highlights and opens AR cards for noteworthy items.",
            prosAndCons = "Pros: hands-free multi-object discovery without having to tap each object individually. Cons: depends on steady camera panning, good lighting, and supported object classes.",
            navigation = "Tap the fourth Discover (target/radar) icon in the navbar or say 'open discover'."
        ),
        Entry(
            id = "settings",
            keywords = Regex("\\b(settings|gateway|endpoint|app check|appcheck)\\b"),
            summary = "Settings lets you set or reset the HTTPS AI gateway URL, trigger 'Talk with Iri', and clear Iri's local personal and learned memory.",
            prosAndCons = "Pros: keeps provider API keys completely off the APK on your gateway server and gives one-tap memory clearing. Cons: production builds require Firebase App Check and a reachable HTTPS gateway for cloud AI.",
            navigation = "Tap the fifth Settings (gear) icon in the navbar or say 'open settings'."
        ),
        Entry(
            id = "text",
            keywords = Regex("\\b(text mode|ocr|read text|printed|equation|equations|ml kit)\\b"),
            summary = "Text mode uses on-device Google ML Kit text recognition to highlight printed text and common equations in blue boxes; tap any highlighted line to hear it read or solved aloud.",
            prosAndCons = "Pros: fast, offline, and private with zero image upload. Cons: must be activated by voice, and glare, curved surfaces, or messy handwriting can reduce OCR accuracy.",
            navigation = "Say 'text mode', 'switch to text', or 'read text' to enter, and 'go home' or 'vision' to return."
        ),
        Entry(
            id = "gestures",
            keywords = Regex("\\b(gesture|gestures|swipe|hand|air swipe)\\b"),
            summary = "IRIS uses MediaPipe hand gesture recognition so you can swipe your hand in the air to dismiss the focused AR card hands-free.",
            prosAndCons = "Pros: convenient touch-free card dismissal while holding or moving around. Cons: requires your hand to be clearly visible in good lighting and only supports dismissal gestures.",
            navigation = "Swipe your hand across the camera view while a card is open on Home or Discover."
        ),
        Entry(
            id = "topics",
            keywords = Regex("\\b(topic|topics|interest|interests|topicpanel|honeycomb)\\b"),
            summary = "The opening TopicPanel offers 13 built-in topics—Art History, Chemistry, Biology, Botany, Physics, Space, Music, History, Food, Design, Trains, Aviation, and XR—plus up to 4 custom voice topics so Iri connects object cards to what you care about.",
            prosAndCons = "Pros: personalizes every card and explanation to your interests and can be edited anytime by voice. Cons: custom topics are capped at 4 alongside the 13 built-in pills.",
            navigation = "Select topics on launch or say 'add topic', 'change my topic to Space', or 'remove the topic Space'."
        ),
        Entry(
            id = "cards",
            keywords = Regex("\\b(card|cards|anchor|ar|augmented reality|object|detect|recogn)\\b"),
            summary = "Tapping a recognized object on Home places an ARCore-anchored card at its real-world 3D position. Each card supports heart-saving to Memories, speaker read-aloud, chat follow-up, sharing, closing, and optional consented crop analysis.",
            prosAndCons = "Pros: cards stay pinned in real-world 3D space, combine offline Knowledge facts with OpenRouter/AI explanations, and work offline. Cons: object detection relies on EfficientDet Lite0's supported classes, and ARCore anchors can drift in dim or featureless rooms."
        ),
        Entry(
            id = "voice",
            keywords = Regex("\\b(voice|listen|speech|microphone|speak|talk|command|commands|navigate)\\b"),
            summary = "Tap Iri's glowing flower orb to speak naturally using Android speech recognition and text-to-speech. You can navigate tabs ('go home', 'open explore', 'open memories', 'open discover', 'open settings', 'text mode'), ask about objects, manage topics, search nearby places, or say 'ask all AIs'.",
            prosAndCons = "Pros: full hands-free control across navigation, Q&A, topics, and cards. Cons: depends on Android's speech-recognition service, microphone permission, and reasonably clear audio.",
            navigation = "Tap the floating Iri orb near the bottom-right corner above the navbar."
        ),
        Entry(
            id = "architecture",
            keywords = Regex("\\b(architecture|structure|code|technology|tech stack|components|built|files|classes)\\b"),
            summary = "IRIS is a Kotlin Android app paired with an optional Node.js AI gateway. MainActivity coordinates ARCore, camera frames, and navigation; OverlayView renders HUD cards and the 5-tab navbar; TopicPanel handles interests; Guide and NearbyMapTexture handle Explore; CardStore, Library, and MemoriesView power Memories; DiscoverFx handles Discover; MediaPipe runs object detection, classification, and hand gestures; ML Kit reads text; Knowledge, AppKnowledge, and InteractionMemory store offline and cross-AI learned facts; and AiClient connects to the backend UnifiedAiEngine across Gemini, Groq, and OpenRouter.",
            prosAndCons = "Pros: modular split keeps heavy vision/AR offline on-device while isolating all cloud API keys safely on the Node.js gateway. Cons: full cloud and map features require network access and optional gateway/App Check setup."
        ),
        Entry(
            id = "privacy",
            keywords = Regex("\\b(privacy|private|permission|permissions|data|photo|image|security|safe|upload)\\b"),
            summary = "IRIS processes live camera frames, OCR, gestures, and personal/learned memory on your phone. Live video is never uploaded; image analysis always asks confirmation first and sends only the selected card crop.",
            prosAndCons = "Pros: strong on-device privacy, server-side API keys, and Firebase App Check protection in production. Cons: location, microphone, and camera permissions are required for Explore, voice, and AR respectively."
        ),
        Entry(
            id = "offline",
            keywords = Regex("\\b(offline|no internet|without internet|network|connection|airplane)\\b"),
            summary = "Without internet, Home camera recognition, ARCore cards, built-in Knowledge facts, AppKnowledge help, previously AI-learned insights in InteractionMemory, Text mode OCR, and saved Memories all keep working.",
            prosAndCons = "Pros: core vision, AR, OCR, saved cards, and learned facts remain available offline. Cons: fresh cloud AI replies, Wikipedia lookups, and Explore nearby-place map searches require an internet connection."
        )
    )

    private val overallSummary =
        "IRIS is a camera-based augmented-reality learning app with five navbar tabs: Home (live camera object recognition and AR cards), Explore (nearby places and AR map), Memories (3D saved-cards gallery), Discover (sonar object scan), and Settings (AI gateway and memory), plus voice-activated Text mode, hand-swipe gestures, and multi-AI learning across Gemini, Groq, and OpenRouter."

    private val overallProsAndCons =
        "Overall pros: on-device privacy for camera frames and memory, offline support for vision/AR/OCR/Memories, spatial 3D card anchoring, and three complementary AIs (Gemini, Groq, OpenRouter) that Iri learns from over time. Overall cons: object detection is bounded by EfficientDet Lite0's supported classes and lighting, ARCore tracking needs textured well-lit surfaces, and Explore plus fresh cloud AI answers require internet and permissions."

    fun isAppQuestion(query: String): Boolean {
        val q = query.trim().lowercase().replace(Regex("[?!.,]+$"), "")
        if (q.isBlank()) return false
        val hasIntent = questionStart.containsMatchIn(q) ||
            prosConsPattern.containsMatchIn(q) ||
            navQuestionPattern.containsMatchIn(q) ||
            Regex("\\b(help|features|capabilities|about iris|about iri|how iris|how iri)\\b").containsMatchIn(q)
        return hasIntent && appContextPattern.containsMatchIn(q)
    }

    fun answer(query: String): String? {
        val q = query.trim().lowercase().replace(Regex("[?!.,]+$"), "")
        if (!isAppQuestion(q)) return null

        val wantsProsCons = prosConsPattern.containsMatchIn(q)
        val wantsNav = navQuestionPattern.containsMatchIn(q)
        val matched = entries.firstOrNull { it.keywords.containsMatchIn(q) }
        if (matched == null) {
            return when {
                wantsProsCons -> "$overallSummary $overallProsAndCons"
                else -> "$overallSummary Say 'pros and cons of' any tab or AI provider to hear its tradeoffs."
            }
        }
        return formatEntry(matched, wantsProsCons, wantsNav)
    }

    private fun formatEntry(entry: Entry, wantsProsCons: Boolean, wantsNav: Boolean): String {
        val parts = mutableListOf<String>()
        if (wantsNav && entry.navigation.isNotBlank()) {
            parts += entry.navigation
            parts += entry.summary
        } else {
            parts += entry.summary
            if (wantsProsCons) parts += entry.prosAndCons
            else if (entry.navigation.isNotBlank()) parts += entry.navigation
        }
        if (wantsProsCons && wantsNav && entry.navigation.isNotBlank() && entry.prosAndCons !in parts) {
            parts += entry.prosAndCons
        }
        return parts.joinToString(" ")
    }
}
