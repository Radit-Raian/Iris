# Project IRIS v0.4

IRIS is an Android AR camera assistant. The live camera view is rendered by ARCore and remains active behind the app's overlays.

## Modes

- **Vision:** EfficientDet object detections, with center-crop EfficientNet suggestions labeled as possibilities.
- **Explore:** Pin detected objects to ARCore anchors. Real hand swipes dismiss pinned cards.
- **Cards:** Search saved photocards and view them on the AR wall. Tap a card's heart to save a copy.
- **Text:** Read highlighted printed lines with ML Kit text recognition. Tap a line to hear it; recognized equations are matched against the built-in formula guide.

Most object recognition and hand tracking run on-device. Iri can optionally look up information, weather, and nearby places using network services; offline facts remain available.

## Build

Use the checked-in Gradle 8.9 wrapper (`./gradlew`). The Android Gradle Plugin is 8.7.3, Kotlin is 2.0.21, and Java 17 or newer is required. `./gradlew assembleDebug` creates architecture-specific APKs under `app/build/outputs/apk/debug/`.

## Metrics

The app writes periodic performance and device metrics to `Android/data/com.iris.app/files/metrics.csv`.
