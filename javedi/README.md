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

## Author-defined Java blocks

Authors can implement `BlockExtension` and register Java commands and reporters. The desktop runtime loads these implementations from an extension directory. Packing includes the extension classes, their dependency JAR contents, and service declarations in the game JAR.

```java
package example;

import io.github.janedi.runtime.BlockExtension;
import io.github.janedi.runtime.BlockRegistry;

public final class ExampleExtension implements BlockExtension {
    @Override
    public void register(BlockRegistry registry) {
        registry.reporter("example_double", context -> context.number("VALUE") * 2);
        registry.command("example_move", context -> {
            context.target().x += context.number("DX");
        });
        registry.command("example_wait", context -> context.waitFor(context.number("SECONDS")));
    }
}
```

Create `META-INF/services/io.github.janedi.runtime.BlockExtension` in the extension JAR with the provider's fully qualified name on a line of its own.

```text
example.ExampleExtension
```

Use a unique extension ID and opcode names. The Gandi block declaration uses extension ID `example` and block opcode `double`, which serialize as `example_double`. Input names such as `VALUE` must match the Java implementation. `context.argument`, `context.text`, and `context.number` read inputs and menu fields. Commands can yield through `context.waitFor(seconds)`, including a zero-second wait that resumes on the next VM step.

### Try the included example

The example includes Java source, its service declaration, an editor extension script, and `examples/java-blocks.sb3`. Run the following commands from `javedi/` with JDK 25 installed.

```bash
./gradlew :lwjgl3:jar
bash examples/java-blocks/build.sh
java -jar lwjgl3/build/libs/javedi-1.0.0.jar examples/java-blocks.sb3 --extensions examples/java-blocks/build/extensions --headless --frames 3 --state
java -jar lwjgl3/build/libs/javedi-1.0.0.jar --pack examples/java-blocks.sb3 game.jar --extensions examples/java-blocks/build/extensions
java -jar game.jar --headless --frames 3 --state
```

On Windows PowerShell, build the example with the following command after building the runtime.

```powershell
.\examples\java-blocks\build.ps1
```

The build scripts accept an optional runtime JAR path as their first argument. They compile against that JAR and write `examples/java-blocks/build/extensions/example-blocks.jar`. Both runs above produce `result=42`, sprite `x=47`, and an empty `unsupportedOpcodes` array. Run `java -jar game.jar` to open the desktop game.

For Web editing, use `examples/java-blocks/editor-extension.js` as the Gandi custom extension source. In the editor's project file area, create `extension.js`, paste the script, and choose **添加到作品**. The example SB3 also records this script as a data URL in `extensionURLs`. Editor policies may restrict data URLs, so the project-file extension route is available. The Java source provides desktop execution, and the JavaScript source provides the block definitions and Web preview behavior. Keep their opcode names, input names, and behavior aligned, then use **保存到电脑** to export the edited SB3.

Put any separate Java dependency JARs alongside the extension JAR in the directory passed to `--extensions`. The extension JAR should contain its own classes and resources and compile against the runtime API. Packing reports duplicate file paths between the runtime and extension JARs. Give resources unique paths to avoid collisions. `META-INF/services` declarations are merged and deduplicated. Packing validates provider registration before writing the game JAR and preserves an existing output file.

The completed game includes these author extensions and can run using only its game JAR and Java 25. Player-installed `mods/` and Mixin integration remain a separate development task.

The Java runtime is kept under this directory so the existing Gandi 3 web editor at the repository root remains intact.
