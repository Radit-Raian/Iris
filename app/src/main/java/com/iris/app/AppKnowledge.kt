package com.iris.app

/** Accurate, on-device answers to questions about IRIS itself. */
object AppKnowledge {
    private val questionStart = Regex("^(what|what's|whats|how|why|who|where|when|which|can|could|does|do|is|are|tell me|explain|describe|help)\\b")

    fun answer(query: String): String? {
        val q = query.trim().lowercase().replace(Regex("[?!.,]+$"), "")
        if (!questionStart.containsMatchIn(q) && !Regex("\\b(help|features|capabilities|about iris|about iri)\\b").containsMatchIn(q)) return null
        val appContext = Regex("\\b(iris|iri|app|application|camera|ar|augmented reality|object|detect|recogn|card|topic|voice|speak|offline|internet|ai|model|memory|text mode|location|place|privacy|photo|image)\\b").containsMatchIn(q)
        if (!appContext) return null

        return when {
            Regex("\\b(feature|capabilit|what can|what does|what do you|what is iris|what's iris|what is iri|what's iri|about iris|about iri)\\b").containsMatchIn(q) ->
                "IRIS is a camera-based augmented-reality learning app. Its navigation has Explore for nearby places, Memories for saved cards, Discover for camera-based object exploration, and Settings for the AI gateway and personal memory. I can recognize supported objects on your phone, place information cards in the AR scene, explain objects, save and find cards, read printed text and common equations, and answer by voice. Cloud AI is optional; the camera, object recognition, AR, and saved cards keep working offline."
            Regex("\\b(architecture|structure|code|technology|tech stack|components|built)\\b").containsMatchIn(q) ->
                "IRIS is an Android app written in Kotlin. MainActivity coordinates the camera, ARCore session, object recognition, and app actions. MediaPipe runs the on-device EfficientDet Lite0 detector and EfficientNet Lite0 classifier; ML Kit reads text, and the gesture recognizer handles supported hand actions. OverlayView draws the existing camera interface and cards, while TopicPanel handles opening interests. CardStore keeps saved cards on-device, Knowledge contains offline facts, InteractionMemory stores details you explicitly share, Guide handles built-in help and place searches, and Iri manages speech recognition and text-to-speech. AiClient talks to the optional server-side AI gateway."
            Regex("\\b(topic|interest)\\b").containsMatchIn(q) ->
                "Topics are optional interests such as Space, Biology, Physics, or Art History. They help me connect recognized objects to what you like. Choose one or more at the opening panel, then say ‘let's move on’ or ‘start exploring’. Later, say ‘add a topic’, ‘change my topic to Space’, or ‘remove the topic Space’."
            Regex("\\b(card|anchor|ar|augmented reality|place|position)\\b").containsMatchIn(q) ->
                "Tap a recognized object in the camera view to create its information card in the AR scene. The card is attached to an ARCore world anchor, so it stays at that real-world position as you move the phone. You can read, save, dismiss, and revisit cards in your library."
            Regex("\\b(voice|listen|speech|microphone|speak|talk|command)\\b").containsMatchIn(q) ->
                "Tap my iris icon and speak naturally. I use the phone's speech-recognition service to hear you and Android text-to-speech to reply. You can ask about objects and IRIS features, manage cards, or add, change, and remove topics by voice. Say ‘stop listening’ to end hands-free listening."
            Regex("\\b(offline|internet|network|connection)\\b").containsMatchIn(q) ->
                "Without internet, on-device object recognition, the camera, AR cards, saved cards, and built-in object facts remain available. Cloud AI and online lookups need a connection."
            Regex("\\b(ai|model|llm|provider|gemini|groq|openrouter|cloud)\\b").containsMatchIn(q) ->
                "When its secure AI gateway is configured, Iri can use Gemini, Groq, or OpenRouter. The gateway chooses a provider for the task and can fall back to another configured provider. Provider keys stay on the server. Without the gateway or internet, IRIS keeps its on-device recognition, AR, saved cards, and built-in answers."
            Regex("\\b(memory|remember|learn|privacy|private|data|photo|image|camera)\\b").containsMatchIn(q) ->
                "I remember personal details only when you explicitly share them, and that memory is stored on this device. Camera frames are processed on the phone; image analysis asks before sending the selected card crop, and does not upload the live camera view."
            Regex("\\b(text|equation|read|ocr)\\b").containsMatchIn(q) ->
                "Switch to Text mode and point the camera at printed text or a supported common equation. IRIS recognizes the text on-device; tap a line to hear it read aloud."
            Regex("\\b(location|nearby|place|map|travel|weather)\\b").containsMatchIn(q) ->
                "Say you want to explore places and Iri opens a rotating globe, then asks what kind of place you want. Name a category such as restaurants or cafés; IRIS searches within 1 kilometre, places the locations as AR pins, and shows the closest results using the same floating cards as object discovery. Tap a pin to highlight its card. If nothing is found within 1 kilometre — tourist spots often need more room — Iri asks whether to search a wider area instead of listing preset distances, and you simply say how far to search, in kilometres or metres. Location permission is needed."
            Regex("\\b(object|recogn|detect|fan|ac|air conditioner|calendar|light)\\b").containsMatchIn(q) ->
                "IRIS uses on-device vision models to recognize supported object classes, so it cannot promise to detect every object. Results depend on lighting, distance, and camera view. Tap a recognized object to make a card; when a card is selected, you can ask me to look at it and approve sending only that crop to Gemini for a visual answer."
            else ->
                "IRIS uses the camera and on-device vision to help explore supported objects, places information cards in AR, and lets you ask Iri questions by voice. It also includes saved cards, text reading, nearby-place search, and optional cloud AI. Which part would you like to know about?"
        }
    }
}
