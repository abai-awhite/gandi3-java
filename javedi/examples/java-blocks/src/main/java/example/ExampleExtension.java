package example;

import io.github.janedi.runtime.BlockExtension;
import io.github.janedi.runtime.BlockRegistry;

public final class ExampleExtension implements BlockExtension {
    @Override
    public void register(BlockRegistry registry) {
        registry.reporter("example_double", context -> context.number("VALUE") * 2);
        registry.command("example_move", context -> {
            double distance = context.number("DX");
            context.target().x += distance;
        });
        registry.command("example_wait", context -> context.waitFor(context.number("SECONDS")));
    }
}
