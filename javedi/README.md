# javedi Java Runtime

`javedi` runs Gandi/Scratch `.sb3` projects as native desktop applications with Java 25, libGDX, LWJGL3, and OpenGL.

## Build

```bash
./gradlew test
./gradlew :lwjgl3:jar
```

The runnable desktop JAR is written to `lwjgl3/build/libs/`.

## Run an SB3 project

```bash
java -jar lwjgl3/build/libs/javedi-1.0.0.jar examples/native-demo.sb3 --headless --frames 120 --state
java -jar lwjgl3/build/libs/javedi-1.0.0.jar examples/native-demo.sb3 --frames 120
```

## Pack a project into a runnable JAR

```bash
java -jar lwjgl3/build/libs/javedi-1.0.0.jar --pack examples/native-demo.sb3 game.jar
java -jar game.jar
```

The Java runtime is kept under this directory so the existing Gandi 3 web editor at the repository root remains intact.
