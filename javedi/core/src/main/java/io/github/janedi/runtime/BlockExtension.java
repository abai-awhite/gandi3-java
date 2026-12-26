package io.github.janedi.runtime;

/** Registers Java implementations for custom SB3 opcodes. */
public interface BlockExtension {
    void register(BlockRegistry registry);
}
