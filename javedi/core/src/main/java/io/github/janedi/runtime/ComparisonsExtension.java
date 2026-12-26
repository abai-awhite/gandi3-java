package io.github.janedi.runtime;

/** 比较扩展的 JavaScript 标量语义。 */
public final class ComparisonsExtension {
    public ComparisonsExtension(BlockRegistry registry) {
        registry.reporter("nonameawacomparisons_true", context -> true);
        registry.reporter("nonameawacomparisons_false", context -> false);
        registry.reporter("nonameawacomparisons_equal", context ->
            JavaScriptValue.equal(context.argument("a"), context.argument("b")));
        registry.reporter("nonameawacomparisons_notEqual", context ->
            !JavaScriptValue.equal(context.argument("a"), context.argument("b")));
        registry.reporter("nonameawacomparisons_equalNegative", context -> {
            Object a = context.argument("a");
            if (Double.isNaN(JavaScriptValue.number(a))) return false;
            Object b = context.argument("b");
            double bNumber = JavaScriptValue.number(b);
            return !Double.isNaN(bNumber) && JavaScriptValue.equal(a, -bNumber);
        });
        registry.reporter("nonameawacomparisons_equalPlusMinus", context -> {
            Object a = context.argument("a");
            if (Double.isNaN(JavaScriptValue.number(a))) return false;
            Object b = context.argument("b");
            double bNumber = JavaScriptValue.number(b);
            return !Double.isNaN(bNumber)
                && (JavaScriptValue.equal(a, -bNumber) || JavaScriptValue.equal(a, b));
        });
        registry.reporter("nonameawacomparisons_almostEqual2n", context ->
            JavaScriptValue.round(JavaScriptValue.number(context.argument("a")))
                == JavaScriptValue.round(JavaScriptValue.number(context.argument("b"))));
        registry.reporter("nonameawacomparisons_almostEqual3n", context ->
            Math.abs(JavaScriptValue.number(context.argument("a")) - JavaScriptValue.number(context.argument("b")))
                <= JavaScriptValue.number(context.argument("c")));
        registry.reporter("nonameawacomparisons_equalOrGreater", context -> {
            Object a = context.argument("a");
            Object b = context.argument("b");
            return JavaScriptValue.lessOrEqual(b, a);
        });
        registry.reporter("nonameawacomparisons_equalOrLess", context ->
            JavaScriptValue.lessOrEqual(context.argument("a"), context.argument("b")));
        registry.reporter("nonameawacomparisons_between", context -> {
            Object a = context.argument("a");
            double b = JavaScriptValue.number(context.argument("b"));
            if (Double.isNaN(b)) b = 0;
            return JavaScriptValue.less(a, b) && JavaScriptValue.less(b, context.argument("c"));
        });
        registry.reporter("nonameawacomparisons_betweenEqual", context -> {
            Object a = context.argument("a");
            double b = JavaScriptValue.number(context.argument("b"));
            if (Double.isNaN(b)) b = 0;
            return JavaScriptValue.lessOrEqual(a, b) && JavaScriptValue.lessOrEqual(b, context.argument("c"));
        });
        registry.reporter("nonameawacomparisons_vertical", context -> {
            double a = JavaScriptValue.number(context.argument("a"));
            if (Double.isNaN(a)) return false;
            double b = JavaScriptValue.number(context.argument("b"));
            return !Double.isNaN(b) && (a - (b - 90)) % 180 == 0;
        });
        registry.reporter("nonameawacomparisons_segment", context -> distance(context, "x1", "y1", "x2", "y2"));
        registry.reporter("nonameawacomparisons_segment_one", context ->
            JavaScriptValue.equal(JavaScriptValue.round(distance(context, "x1", "y1", "x2", "y2")),
                context.argument("n")));
        registry.reporter("nonameawacomparisons_segment_two", context ->
            JavaScriptValue.round(distance(context, "x11", "y11", "x12", "y12"))
                == JavaScriptValue.round(distance(context, "x21", "y21", "x22", "y22")));
    }

    private static double distance(BlockRegistry.Context context, String x1, String y1, String x2, String y2) {
        double dx = JavaScriptValue.number(context.argument(x1)) - JavaScriptValue.number(context.argument(x2));
        double dy = JavaScriptValue.number(context.argument(y1)) - JavaScriptValue.number(context.argument(y2));
        return Math.sqrt(Math.pow(dx, 2) + Math.pow(dy, 2));
    }
}
