# javedi Java Runtime

`javedi` runs Gandi/Scratch `.sb3` projects as native desktop applications with Java 25, libGDX, LWJGL3, and OpenGL.

## From Gandi 3 to a native game

1. Open your project in the Gandi 3 editor.
2. Open the project menu and choose **保存到电脑** to download the project as an `.sb3` file.
3. Put the downloaded file next to the runtime JAR, or use its full path in the commands below.
4. Run the project directly, or package it into a standalone game JAR.

For example, if the downloaded project is named `my-game.sb3`:

```bash
java -jar javedi-1.0.0.jar my-game.sb3
java -jar javedi-1.0.0.jar --pack my-game.sb3 my-game.jar
java -jar my-game.jar
```

The standalone JAR contains both the Java runtime and the SB3 project. It can be copied to another computer with Java 25 installed.

## Download the runtime

Download `javedi-1.0.0.jar` from the [Java Runtime Test v0.1.0 pre-release](https://github.com/abai-awhite/gandi3-java/releases/tag/java-test-v0.1.0). The release includes the latest verified runtime build and example test results.

## Build from source

Requires Java 25.

```bash
./gradlew test
./gradlew :lwjgl3:jar
```

On Windows PowerShell:

```powershell
.\gradlew.bat test
.\gradlew.bat :lwjgl3:jar
```

The runnable desktop JAR is written to `lwjgl3/build/libs/`.

## Run an SB3 project

Open a desktop window:

```bash
java -jar lwjgl3/build/libs/javedi-1.0.0.jar examples/native-demo.sb3
```

Run without opening a window and print the final VM state:

```bash
java -jar lwjgl3/build/libs/javedi-1.0.0.jar examples/native-demo.sb3 --headless --frames 120 --state
```

## Pack a project into a runnable JAR

```bash
java -jar lwjgl3/build/libs/javedi-1.0.0.jar --pack examples/native-demo.sb3 game.jar
java -jar game.jar
```

The Java runtime is kept under this directory so the existing Gandi 3 web editor at the repository root remains intact.
