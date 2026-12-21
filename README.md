# Aether TV

A Kotlin Android home launcher for television devices. It provides a TV home screen, app library, control overlay, and launcher settings, with separate core modules for preferences, TV input, installed apps, remote input, weather, and performance helpers.

## Build

Use JDK 17 and an Android SDK with API 34 installed:

```bash
./gradlew assembleDebug
```

The application modules and their boundaries are declared in `settings.gradle.kts`.
