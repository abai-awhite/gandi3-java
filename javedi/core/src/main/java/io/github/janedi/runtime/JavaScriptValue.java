package io.github.janedi.runtime;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.regex.Pattern;

/** 社区编译配置使用的 JavaScript 标量转换，仅处理 VM 支持的标量值。 */
final class JavaScriptValue {
    private static final Pattern DECIMAL = Pattern.compile(
        "[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?");

    private JavaScriptValue() {
    }

    static String text(Object value) {
        if (!(value instanceof Number number)) return String.valueOf(value);
        double numeric = number.doubleValue();
        if (Double.isNaN(numeric)) return "NaN";
        if (numeric == Double.POSITIVE_INFINITY) return "Infinity";
        if (numeric == Double.NEGATIVE_INFINITY) return "-Infinity";
        if (numeric == 0) return "0";
        BigDecimal exact = new BigDecimal(numeric);
        BigDecimal decimal = exact;
        for (int precision = 1; precision <= 17; precision++) {
            BigDecimal candidate = exact.round(new MathContext(precision, RoundingMode.HALF_EVEN));
            if (candidate.doubleValue() == numeric) {
                decimal = candidate.stripTrailingZeros();
                break;
            }
        }
        double magnitude = Math.abs(numeric);
        if (magnitude >= 1e-6 && magnitude < 1e21) return decimal.toPlainString();
        String scientific = decimal.toString().replace('E', 'e');
        // BigDecimal 的 0.0000001 仍使用普通格式，需要按 JS 阈值输出指数。
        if (!scientific.contains("e")) {
            int exponent = decimal.precision() - decimal.scale() - 1;
            scientific = decimal.movePointLeft(exponent).toPlainString() + "e" + exponent;
        }
        return scientific;
    }

    static double number(Object value) {
        if (value == null) return 0;
        if (value instanceof Number number) return number.doubleValue();
        if (value instanceof Boolean bool) return bool ? 1 : 0;
        String text = trim(String.valueOf(value));
        if (text.isEmpty()) return 0;
        if (text.equals("Infinity") || text.equals("+Infinity")) return Double.POSITIVE_INFINITY;
        if (text.equals("-Infinity")) return Double.NEGATIVE_INFINITY;
        if (text.length() > 2 && text.charAt(0) == '0') {
            int radix = switch (text.charAt(1)) {
                case 'x', 'X' -> 16;
                case 'o', 'O' -> 8;
                case 'b', 'B' -> 2;
                default -> 0;
            };
            if (radix != 0) {
                String digits = text.substring(2);
                for (int index = 0; index < digits.length(); index++) {
                    char character = digits.charAt(index);
                    if (character > 127 || Character.digit(character, radix) < 0) return Double.NaN;
                }
                return new BigInteger(digits, radix).doubleValue();
            }
        }
        if (!DECIMAL.matcher(text).matches()) return Double.NaN;
        try {
            return Double.parseDouble(text);
        } catch (NumberFormatException invalid) {
            return Double.NaN;
        }
    }

    static int integer(Object value) {
        double number = number(value);
        if (Double.isNaN(number)) return 0;
        return (int) number;
    }

    static boolean equal(Object left, Object right) {
        if (left == null || right == null) return left == right;
        if (left instanceof String leftText && right instanceof String rightText) {
            return leftText.equals(rightText);
        }
        if (left instanceof Boolean && right instanceof Boolean) return left.equals(right);
        return number(left) == number(right);
    }

    static boolean less(Object left, Object right) {
        if (left instanceof String leftText && right instanceof String rightText) {
            return leftText.compareTo(rightText) < 0;
        }
        return number(left) < number(right);
    }

    static boolean lessOrEqual(Object left, Object right) {
        if (left instanceof String leftText && right instanceof String rightText) {
            return leftText.compareTo(rightText) <= 0;
        }
        return number(left) <= number(right);
    }

    static double round(double number) {
        if (!Double.isFinite(number) || number == 0) return number;
        if (number < 0 && number >= -0.5) return -0.0;
        double floor = Math.floor(number);
        return number - floor < 0.5 ? floor : floor + 1;
    }

    static String trim(String text) {
        int start = 0;
        int end = text.length();
        while (start < end && whitespace(text.charAt(start))) start++;
        while (end > start && whitespace(text.charAt(end - 1))) end--;
        return text.substring(start, end);
    }

    static boolean whitespace(char character) {
        return character == '\t' || character == '\n' || character == '\u000B'
            || character == '\f' || character == '\r' || character == '\u2028'
            || character == '\u2029' || character == '\uFEFF'
            || Character.getType(character) == Character.SPACE_SEPARATOR;
    }
}
