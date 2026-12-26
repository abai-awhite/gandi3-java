package io.github.janedi.runtime;

import java.util.ArrayList;
import java.util.Locale;

/** Implements the string reporter compatibility subset declared by strmani.json. */
public final class StringsExtension {
    private static final int MAX_PAD_LENGTH = 1_000_000;

    public StringsExtension(BlockRegistry registry) {
        registry.reporter("strmani_length", context -> text(context, "STR").length());
        registry.reporter("strmani_strictlyequal", context -> text(context, "STR").equals(text(context, "STR2")));
        registry.reporter("strmani_reversal", context -> reverse(text(context, "STR")));
        registry.reporter("strmani_strPalindrome", context -> {
            String value = text(context, "STR");
            return value.equals(reverse(value));
        });
        registry.reporter("strmani_indexOf", context -> find(text(context, "STR"), text(context, "STR2"), shiftedIndex(context.argument("NUM"), false), false));
        registry.reporter("strmani_lastIndexOf", context -> find(text(context, "STR"), text(context, "STR2"), shiftedIndex(context.argument("NUM"), true), true));
        registry.reporter("strmani_indexOfDefault", context -> find(text(context, "STR"), text(context, "STR2"), 0, false));
        registry.reporter("strmani_lastIndexOfDefault", context -> {
            String value = text(context, "STR");
            return find(value, text(context, "STR2"), value.length() - 1, true);
        });
        registry.reporter("strmani_charAt", context -> {
            String value = text(context, "STR");
            int index = shiftedIndex(context.argument("NUM"), false);
            return index < 0 || index >= value.length() ? "" : value.substring(index, index + 1);
        });
        registry.reporter("strmani_slicetwo", context -> {
            String value = text(context, "STR");
            int start = sliceIndex(shiftedIndex(context.argument("NUM1"), false), value.length());
            int end = sliceIndex(integer(context, "NUM2"), value.length());
            return value.substring(start, Math.max(start, end));
        });
        registry.reporter("strmani_sliceone", context -> {
            String value = text(context, "STR");
            return value.substring(sliceIndex(shiftedIndex(context.argument("NUM"), false), value.length()));
        });
        registry.reporter("strmani_substr", context -> {
            String value = text(context, "STR");
            int start = sliceIndex(shiftedIndex(context.argument("NUM1"), false), value.length());
            int length = integer(context, "NUM2");
            if (length <= 0) return "";
            return value.substring(start, (int) Math.min(value.length(), (long) start + length));
        });
        registry.reporter("strmani_replace", context -> replace(text(context, "STR"), text(context, "STR2"), text(context, "STR3"), false));
        registry.reporter("strmani_replaceAll", context -> replace(text(context, "STR"), text(context, "STR2"), text(context, "STR3"), true));
        registry.reporter("strmani_replaceType", context -> switch (text(context, "TYPE")) {
            case "first" -> replace(text(context, "STR"), text(context, "STR2"), text(context, "STR3"), false);
            case "all" -> replace(text(context, "STR"), text(context, "STR2"), text(context, "STR3"), true);
            default -> null;
        });
        registry.reporter("strmani_toUpperCase", context -> text(context, "STR").toUpperCase(Locale.ROOT));
        registry.reporter("strmani_toLowerCase", context -> text(context, "STR").toLowerCase(Locale.ROOT));
        registry.reporter("strmani_toggleCase", context -> switch (text(context, "TYPE")) {
            case "upper" -> text(context, "STR").toUpperCase(Locale.ROOT);
            case "lower" -> text(context, "STR").toLowerCase(Locale.ROOT);
            default -> null;
        });
        registry.reporter("strmani_padStart", context -> pad(text(context, "STR"), integer(context, "NUM"), text(context, "STR2"), true));
        registry.reporter("strmani_padEnd", context -> pad(text(context, "STR"), integer(context, "NUM"), text(context, "STR2"), false));
        registry.reporter("strmani_padType", context -> switch (text(context, "TYPE")) {
            case "start" -> pad(text(context, "STR"), integer(context, "NUM"), text(context, "STR2"), true);
            case "end" -> pad(text(context, "STR"), integer(context, "NUM"), text(context, "STR2"), false);
            default -> null;
        });
        registry.reporter("strmani_includes", context -> text(context, "STR").contains(text(context, "STR2")));
        registry.reporter("strmani_includesNum", context -> {
            String value = text(context, "STR");
            int position = integer(context, "NUM");
            return value.indexOf(text(context, "STR2"), clampIndex(position, value.length())) >= 0;
        });
        registry.reporter("strmani_startsWith", context -> text(context, "STR").startsWith(text(context, "STR2")));
        registry.reporter("strmani_endsWith", context -> text(context, "STR").endsWith(text(context, "STR2")));
        registry.reporter("strmani_typeWith", context -> switch (text(context, "TYPE")) {
            case "start" -> text(context, "STR").startsWith(text(context, "STR2"));
            case "end" -> text(context, "STR").endsWith(text(context, "STR2"));
            default -> null;
        });
        registry.reporter("strmani_splittojson", context -> jsonArray(split(text(context, "STR"), text(context, "STR2"))));
        registry.reporter("strmani_split", context -> jsonArray(split(text(context, "STR"), text(context, "STR2"))));
        registry.reporter("strmani_splitlength", context -> split(text(context, "STR"), text(context, "STR2")).size());
        registry.reporter("strmani_deleteSpace", context -> text(context, "STR").replaceAll(
            "(?<![^\\n\\r\\u2028\\u2029])[\\s\\p{Zs}\\uFEFF\\u2028\\u2029]+|"
                + "[\\s\\p{Zs}\\uFEFF\\u2028\\u2029]+(?=[\\n\\r\\u2028\\u2029]|\\z)", ""));
    }

    private static String text(BlockRegistry.Context context, String name) {
        return JavaScriptValue.text(context.argument(name));
    }

    private static int integer(BlockRegistry.Context context, String name) {
        return JavaScriptValue.integer(context.argument(name));
    }

    private static int find(String value, String search, int from, boolean last) {
        from = clampIndex(from, value.length());
        int index = last ? value.lastIndexOf(search, from) : value.indexOf(search, from);
        return index < 0 ? -1 : index + 1;
    }

    private static int shiftedIndex(Object value, boolean lastIndex) {
        double position = JavaScriptValue.number(value) - 1;
        if (Double.isNaN(position)) return lastIndex ? Integer.MAX_VALUE : 0;
        if (position >= Integer.MAX_VALUE) return Integer.MAX_VALUE;
        if (position <= Integer.MIN_VALUE) return Integer.MIN_VALUE;
        return (int) position;
    }

    private static int clampIndex(int index, int length) {
        return Math.max(0, Math.min(index, length));
    }

    private static int sliceIndex(int index, int length) {
        return index < 0 ? Math.max(length + index, 0) : Math.min(index, length);
    }

    private static String reverse(String value) {
        char[] units = value.toCharArray();
        for (int left = 0, right = units.length - 1; left < right; left++, right--) {
            char temporary = units[left];
            units[left] = units[right];
            units[right] = temporary;
        }
        return new String(units);
    }

    private static String replace(String value, String search, String replacement, boolean all) {
        if (search.isEmpty()) {
            if (!all) return expandReplacement(replacement, value, 0, 0) + value;
            StringBuilder output = new StringBuilder();
            for (int i = 0; i <= value.length(); i++) {
                output.append(expandReplacement(replacement, value, i, i));
                if (i < value.length()) output.append(value.charAt(i));
            }
            return output.toString();
        }
        int match = value.indexOf(search);
        if (match < 0) return value;
        StringBuilder output = new StringBuilder(value.length());
        int cursor = 0;
        do {
            output.append(value, cursor, match);
            output.append(expandReplacement(replacement, value, match, match + search.length()));
            cursor = match + search.length();
            if (!all) break;
            match = value.indexOf(search, cursor);
        } while (match >= 0);
        output.append(value, cursor, value.length());
        return output.toString();
    }

    private static String expandReplacement(String replacement, String value, int start, int end) {
        StringBuilder output = new StringBuilder(replacement.length());
        for (int i = 0; i < replacement.length(); i++) {
            char current = replacement.charAt(i);
            if (current != '$' || i + 1 >= replacement.length()) {
                output.append(current);
                continue;
            }
            char next = replacement.charAt(i + 1);
            switch (next) {
                case '$' -> { output.append('$'); i++; }
                case '&' -> { output.append(value, start, end); i++; }
                case '`' -> { output.append(value, 0, start); i++; }
                case '\'' -> { output.append(value, end, value.length()); i++; }
                default -> output.append('$');
            }
        }
        return output.toString();
    }

    private static String pad(String value, int target, String pad, boolean start) {
        if (target <= value.length()) return value;
        if (pad.isEmpty()) return value;
        if (target > MAX_PAD_LENGTH) throw new IllegalArgumentException("String padding length exceeds " + MAX_PAD_LENGTH);
        int count = target - value.length();
        StringBuilder fill = new StringBuilder(count);
        while (fill.length() < count) fill.append(pad);
        fill.setLength(count);
        return start ? fill.append(value).toString() : value + fill;
    }

    private static ArrayList<String> split(String value, String separator) {
        ArrayList<String> parts = new ArrayList<>();
        if (separator.isEmpty()) {
            for (int i = 0; i < value.length(); i++) parts.add(value.substring(i, i + 1));
            return parts;
        }
        int cursor = 0;
        int match;
        while ((match = value.indexOf(separator, cursor)) >= 0) {
            parts.add(value.substring(cursor, match));
            cursor = match + separator.length();
        }
        parts.add(value.substring(cursor));
        return parts;
    }

    private static String jsonArray(ArrayList<String> values) {
        StringBuilder json = new StringBuilder("[");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) json.append(',');
            json.append('"');
            String value = values.get(i);
            for (int j = 0; j < value.length(); j++) {
                char c = value.charAt(j);
                switch (c) {
                    case '"' -> json.append("\\\"");
                    case '\\' -> json.append("\\\\");
                    case '\b' -> json.append("\\b");
                    case '\f' -> json.append("\\f");
                    case '\n' -> json.append("\\n");
                    case '\r' -> json.append("\\r");
                    case '\t' -> json.append("\\t");
                    default -> {
                        if (Character.isHighSurrogate(c) && j + 1 < value.length()
                            && Character.isLowSurrogate(value.charAt(j + 1))) {
                            json.append(c).append(value.charAt(++j));
                        } else if (c < 0x20 || Character.isSurrogate(c)) {
                            json.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                        } else json.append(c);
                    }
                }
            }
            json.append('"');
        }
        return json.append(']').toString();
    }
}
