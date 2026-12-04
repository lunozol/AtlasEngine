# AtlasEngine
Rendering engine for Minecraft 26.3 supporting both Vulkan and OpenGL

This rendering engine is completely vibecoded, feel free to use it (follow LICENSE) as long as you don't go around lying that you have a powerful rendering engine for Minecraft when you took a vibecoded rendering engine from github.

Developed by Gemini 3.8 Flash & GPT 6.1 Sol

Atlas Engine transfer and documentation assistance: OpenAI Codex (GPT-6 Luna).

## Engine modules

- `renderer-core`: backend-neutral Java API, rendering SPI, geometry, animation, and MSDF atlas conversion. No Minecraft, Fabric, or Mojang classes; JOML is its public API dependency.
- `renderer-fabric`: client-only Minecraft/Fabric adapter. It installs the GPU backend and bundles the core JAR.

## Build

Use JDK 25. From this directory, run:

```text
./gradlew build
./gradlew test
```

On Windows, use `gradlew.bat`. Minecraft and Fabric versions are in `gradle.properties`.

## Gradle consumers

For local development, publish the artifacts to Maven Local:

```text
./gradlew :renderer-core:publishToMavenLocal :renderer-fabric:publishToMavenLocal
```

Then declare the appropriate dependency:

```gradle
repositories {
    mavenCentral()
    mavenLocal()
}

dependencies {
    implementation 'io.github:atlas-engine-core:1.0.0-SNAPSHOT'
    // Fabric client mod instead:
    // modImplementation 'io.github:atlas-engine-fabric:1.0.0-SNAPSHOT'
}
```

Remote Maven publishing is configurable through `MAVEN_REPOSITORY_URL`, `MAVEN_USERNAME`, and `MAVEN_PASSWORD`. See [DOCUMENTATION.md](DOCUMENTATION.md) for API usage and integration details.

## Licenses

The engine code is licensed under the repository's MIT `LICENSE`. Bundled Google Sans and PT Serif assets have separate OFL notices and attribution under `renderer-fabric/src/main/resources/assets/atlas/fonts/licenses/`.
