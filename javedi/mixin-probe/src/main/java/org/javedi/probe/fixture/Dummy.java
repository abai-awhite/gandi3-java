package org.javedi.probe.fixture;

public final class Dummy {
    private int steps;

    public String step() {
        steps++;
        return "Hello Java #" + steps;
    }
}
