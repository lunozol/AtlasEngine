# Atlas Engine Documentation

Atlas Engine is a Java 25 rendering library for Minecraft/Fabric clients. It separates a portable rendering API from its Minecraft backend so Java projects can implement their own backend or use the supplied Fabric adapter.

## Modules and artifacts

| Module | Maven coordinate | Purpose |
| --- | --- | --- |
| `renderer-core` | `io.github:atlas-engine-core` | Backend-neutral `Canvas2D` API, rendering SPI, geometry, animation, and MSDF atlas conversion. It has no Minecraft, Fabric, or Mojang classes. |
| `renderer-fabric` | `io.github:atlas-engine-fabric` | Client-only Minecraft/Fabric renderer. Fabric Loom nests the core artifact in the adapter. |

The core API is in `io.github.atlas.engine.render.api`. The Minecraft adapter is in `io.github.atlas.engine.render`.

## Requirements

- JDK 25
- Minecraft 26.3
- Fabric Loader 0.20.1
- Fabric API 0.165.0+26.3

Minecraft and Fabric versions are configured in the root `gradle.properties`. Keep the adapter versions aligned with the consuming mod. The core can be used without Minecraft or Fabric.

## Build and test

Run from the repository root:

```text
./gradlew clean build
./gradlew test
```

On Windows, use `gradlew.bat`. The build produces both modules' JARs and source JARs. Run the Fabric adapter in the configured game environment with:

```text
./gradlew :renderer-fabric:runClient
```

Publish both artifacts to Maven Local for local integration:

```text
./gradlew :renderer-core:publishToMavenLocal :renderer-fabric:publishToMavenLocal
```

Remote publication is optional. Configure `MAVEN_REPOSITORY_URL`; if authentication is required, also set `MAVEN_USERNAME` and `MAVEN_PASSWORD`, then run:

```text
./gradlew :renderer-core:publish :renderer-fabric:publish
```

## Gradle consumers

### Portable Java backend

Implement `CanvasBackend` in the consuming application, then install it with `Canvas2D.installBackend(...)` before calling `Canvas2D`. Core consumers need no Minecraft/Fabric repository or runtime:

```gradle
repositories {
    mavenCentral()
    mavenLocal() // local development; omit for a hosted Maven repository
}

dependencies {
    implementation 'io.github:atlas-engine-core:1.0.0-SNAPSHOT'
}
```

The API's public dependency is JOML. Gson is an implementation dependency. A custom backend supplies the drawing, transform, clipping, font, and flush behavior defined by `CanvasBackend`.

### Fabric client backend

A Fabric mod using the supplied backend should use Fabric Loom and the matching Minecraft/Fabric versions. Add the adapter as a mod dependency:

```gradle
repositories {
    mavenCentral()
    mavenLocal() // local development; omit for a hosted Maven repository
}

dependencies {
    modImplementation 'io.github:atlas-engine-fabric:1.0.0-SNAPSHOT'
}
```

The adapter's client entrypoint installs the `CanvasBackend`. Use `Canvas2D` only on the client render thread and after Fabric has initialized the adapter. Minecraft/Fabric classes are supplied by the running game; they are not copied into the core or shaded into the adapter.

For Maven or another Java build tool, use the same coordinates and configure the repository that hosts the published artifacts.

## Canvas2D basics

All geometry uses GUI-local coordinates and colors are ARGB integers. `Canvas2D.push()` and `pop()` save and restore the pose, opacity, and layer. Always pair them, including on exceptions:

```java
Canvas2D.push();
try {
    Canvas2D.translate(x, y);
    Canvas2D.rotate((float) Math.toRadians(-8));

    Canvas2D.roundedRect()
            .position(0, 0)
            .size(160, 36)
            .radius(8)
            .color(0xFF30252B)
            .shadow(ShadowSpec.dropShadow(0, 2, 8, 0x70000000))
            .draw();

    Canvas2D.text("Atlas Engine")
            .position(10, 9)
            .size(16)
            .font(MsdfFontManager.GOOGLE_SANS)
            .color(0xFFFFFFFF)
            .draw();
} finally {
    Canvas2D.pop();
}
```

`rotate(float radians)` rotates counterclockwise around the local origin. Translate to the desired pivot before rotating. Use `CornerRadii.of(topLeft, topRight, bottomRight, bottomLeft)` for individual rounded-rectangle corners. Builders also support gradients, shadows, backdrop blur, strokes, horizontal fills, and background/screen/foreground layers.

### Rounded clipping

Rounded scissors intersect with the active clip and capture the current pose when pushed. Their stack is independent of the pose stack, so pair `pushScissor` with `popScissor` separately:

```java
Canvas2D.pushScissor(left, top, width, height, radius);
try {
    Canvas2D.text("Clipped content").position(left, top).draw();
} finally {
    Canvas2D.popScissor();
}
```

The radius and bounds use GUI-local units. Rotated clips are represented by a screen-aligned bounding box. Bounds and radius must be finite, radius must be nonnegative, and nonpositive width or height clips everything.

### Recording and flushing

- `Canvas2D.begin()` resets the pose, opacity, layer, saved scopes, and scissors. `begin(Matrix4f)` starts with a copied pose.
- `Canvas2D.end()` marks recording complete; it does not itself flush GPU work.
- `Canvas2D.flush()` asks the installed backend to flush queued work.
- `Canvas2D.push()`/`pop()` restore pose, global alpha, and layer. Scissors use their separate push/pop methods.

The Fabric adapter integrates queued rendering with Minecraft's GUI rendering lifecycle. Custom backends define their own flush and lifecycle behavior.

## Fonts

The Fabric adapter bundles Google Sans and a PT Serif source font with a derived MSDF atlas. Access the bundled fonts by `MsdfFontManager.GOOGLE_SANS` and `MsdfFontManager.ATLAS_SERIF`. The derived PT Serif atlas is branded **Atlas Serif** because “PT Serif” is a Reserved Font Name under its upstream license.

Font license and attribution files ship in `renderer-fabric/src/main/resources/assets/atlas/fonts/licenses/`. The repository's MIT license applies to the engine code; it does not replace the separate font licenses or Google Sans trademark notice.

## License

The engine code is licensed under the MIT license in the repository root `LICENSE`. Third-party font assets retain their own license terms and notices.