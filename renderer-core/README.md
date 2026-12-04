# Atlas Engine

The renderer is split into two artifacts:

- `io.github:atlas-engine-core`: portable Java API, backend SPI, geometry, animation, and MSDF atlas conversion. It has no Minecraft, Fabric, or Mojang classes in its bytecode. JOML is its only public API dependency.
- `io.github:atlas-engine-fabric`: client-only Fabric adapter for the Minecraft version configured by this repository. It supplies GPU rendering, font resources, lifecycle hooks, rounded scissors, and pipeline integration. Minecraft and Fabric APIs are runtime-provided; they are not shaded into the artifact. The core JAR is nested by Fabric Loom.

## Gradle consumers

Use the core alone to implement a custom `CanvasBackend`:

```gradle
repositories {
    mavenCentral()
    mavenLocal() // omit when consuming from your published Maven repository
}

dependencies {
    implementation 'io.github:atlas-engine-core:1.0.0-SNAPSHOT'
}
```

A Fabric mod using the bundled Minecraft backend should use Fabric Loom and the matching adapter version:

```gradle
dependencies {
    modImplementation 'io.github:atlas-engine-fabric:1.0.0-SNAPSHOT'
}
```

The adapter is built for the Minecraft and Fabric API versions in this repository's `gradle.properties`. Keep those versions aligned with the consuming mod. The adapter installs the backend during its client entrypoint; call `Canvas2D` from the client render thread after initialization. Minecraft/Fabric classes are supplied by the consuming game runtime, never copied into either renderer artifact.

## Other Java build tools

Both artifacts are ordinary Maven publications. Add the configured Maven repository to the consuming build and declare the same coordinates as dependencies. `renderer-core` works without Fabric or Minecraft; `renderer-fabric` requires a Fabric/Minecraft runtime and should only be loaded as a Fabric client mod.

## Publishing

Publish locally for development:

```text
./gradlew :renderer-core:publishToMavenLocal :renderer-fabric:publishToMavenLocal
```

For a Maven repository, set `MAVEN_REPOSITORY_URL`, `MAVEN_USERNAME`, and `MAVEN_PASSWORD`, then run:

```text
./gradlew :renderer-core:publish :renderer-fabric:publish
```

The core and adapter publish source JARs and Maven metadata. Minecraft/Fabric versions remain adapter/runtime concerns rather than core dependencies.

## License

The engine code is licensed under MIT; see the repository root `LICENSE`. Bundled fonts retain their separate upstream licenses and notices under `renderer-fabric/src/main/resources/assets/atlas/fonts/licenses/`.
