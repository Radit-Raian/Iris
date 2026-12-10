# 🌸 IRIS

### See the world in a different light.

---

## A little about IRIS

An iris is both a flower and the colored part of the eye. The flower is often associated with hope, wisdom, and discovery; the eye's iris helps regulate how much light reaches the retina. Together, they suggest two ideas at the heart of this project: **beauty and vision**.

IRIS began with a question: what if looking at the world could be a way to learn about it? An unfamiliar object might invite a question. An everyday place might hold a story. A little curiosity can turn an ordinary moment into an opportunity to discover something new.

**IRIS brings digital information into the camera view, connecting what you learn with the things around you.** It is an Android augmented-reality project that uses the phone's camera, on-device machine learning, and ARCore to make exploration visual and interactive.

Instead of looking away from your surroundings to search, you can discover supported objects, place information cards in the scene, and follow a question while the real world stays in view.

**Because seeing is only the beginning of understanding.**

## What you can do

### 🔍 Discover supported objects

Point the camera at an object and IRIS can identify supported classes using its on-device vision models. Recognition depends on the object, lighting, distance, and camera view; IRIS will not recognize every object.

### 🪟 Explore in augmented reality

Tap a recognized object to place an information card at a point in the scene. Cards use ARCore world anchors, so they stay at their placed physical locations as you move the phone. Explore an object, ask a follow-up, or dismiss a card with the supported touch and hand gestures.

### 💾 Keep your discoveries

Save cards to your personal library, search saved cards, and revisit them on the AR card wall.

### 📖 Read text and equations

In Text mode, point the camera at printed text or a common equation. IRIS uses on-device text recognition to identify lines you can tap to hear, with a built-in guide for supported formulas.

### 🎙️ Talk with Iri

Iri is IRIS's voice companion. Ask questions, use supported voice commands to manage cards and topics, or ask about something in view. Iri speaks with Android text-to-speech and listens through Android's speech-recognition service. Available recognition features can vary by device and installed speech services.

Iri can remember details you explicitly share, such as “I like astronomy,” and recent voice questions. This memory stays in the app's private storage on your device; it is not used to train a model. You can ask what Iri remembers or tell Iri to forget it.

### 📍 Find nearby places

Ask for nearby categories such as restaurants, cafés, parks, pharmacies, or hospitals. Place results appear as expandable cards inside IRIS. Place data comes from OpenStreetMap; travel suggestions can also include current weather information.

## How IRIS gets information

Object detection and text recognition run on the device. For additional facts, IRIS can look up summaries from Wikipedia when online. Nearby-place searches use OpenStreetMap data, and travel suggestions may request weather from Open-Meteo. These lookups need an internet connection and can be unavailable or delayed.

IRIS is an evolving assistant, not a general-purpose large language model. Its answers come from built-in facts, saved cards, and the online sources described above.

## Privacy notes

- Camera frames are used by the on-device vision pipeline to recognize objects and text.
- Voice input uses Android's speech-recognition service; the service's handling of audio depends on the device and provider.
- Personal details and recent questions that Iri remembers are stored locally in the app.
- Online lookups send the relevant search text or location to the service needed to answer the request.

## The philosophy behind IRIS

Technology should not always demand our attention. Sometimes, it should help us pay more attention to the world around us. IRIS explores how augmented reality and machine learning can make information easier to reach while keeping the physical world at the center of the experience.

There is still so much to explore, understand, and appreciate in the ordinary. IRIS is one way to look closer.

## The journey ahead

IRIS is an evolving project. Its long-term vision is a more intelligent, spatial, and context-aware companion that connects useful information with the physical things around us. Every improvement is a step toward making that interaction feel more natural.

## Build

IRIS is an Android app built with Kotlin, ARCore, ML Kit, and MediaPipe. The checked-in Gradle wrapper uses Gradle 8.9; Android Gradle Plugin 8.7.3 and Kotlin 2.0.21 are configured by the project. Java 17 or newer is required.

```bash
./gradlew assembleDebug
```

The build produces architecture-specific debug APKs in `app/build/outputs/apk/debug/`. ARCore must be supported and installed on the Android device. The app requests camera and microphone access, and requests location access when you ask for nearby places.

## A different perspective

An iris flower reminds us to appreciate the beauty around us. The iris of the eye reminds us of the extraordinary ability to see. IRIS brings these ideas together in an attempt to make every glance an opportunity for discovery.

**Look closer. Stay curious. See differently.**

### IRIS — Where curiosity meets reality. 👁️
