package io.github.janedi.runtime;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ComparisonsExtensionTest {
    private Object report(String opcode, Map<String, String> arguments) throws Exception {
        StringBuilder variables = new StringBuilder("\"result\":[\"result\",0]");
        StringBuilder inputs = new StringBuilder();
        for (var entry : arguments.entrySet()) {
            String name = entry.getKey();
            variables.append(",\"").append(name).append("\":[\"").append(name).append("\",")
                .append(entry.getValue()).append(']');
            if (inputs.length() > 0) inputs.append(',');
            inputs.append('"').append(name).append("\":[2,[12,\"").append(name)
                .append("\",\"").append(name).append("\"]]");
        }
        String json = "{\"targets\":[{\"variables\":{" + variables + "},\"blocks\":{" +
            "\"hat\":{\"opcode\":\"event_whenflagclicked\",\"next\":\"set\"}," +
            "\"set\":{\"opcode\":\"data_setvariableto\",\"next\":null," +
            "\"fields\":{\"VARIABLE\":[\"result\",\"result\"]},\"inputs\":{\"VALUE\":[2,\"report\"]}}," +
            "\"report\":{\"opcode\":\"nonameawacomparisons_" + opcode + "\",\"inputs\":{" + inputs + "}}}}]}";
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("project.json"));
            zip.write(json.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        Sb3Project project = Sb3Project.load(bytes.toByteArray());
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        assertTrue(vm.unsupportedOpcodes.isEmpty(), vm.unsupportedOpcodes.toString());
        return project.targets.get(0).variables.get("result").value;
    }

    @Test
    void evaluatesEqualityAndRounding() throws Exception {
        assertEquals(true, report("true", Map.of()));
        assertEquals(false, report("false", Map.of()));
        assertEquals(true, report("equal", Map.of("a", "true", "b", "1")));
        assertEquals(false, report("equal", Map.of("a", "\"01\"", "b", "\"1\"")));
        assertEquals(true, report("notEqual", Map.of("a", "\"bad\"", "b", "0")));
        assertEquals(true, report("equalNegative", Map.of("a", "\"2\"", "b", "-2")));
        assertEquals(false, report("equalNegative", Map.of("a", "\"bad\"", "b", "0")));
        assertEquals(true, report("equalPlusMinus", Map.of("a", "\"2\"", "b", "2")));
        assertEquals(false, report("equalPlusMinus", Map.of("a", "\"bad\"", "b", "\"bad\"")));
        assertEquals(true, report("almostEqual2n", Map.of("a", "-0.5", "b", "0")));
        assertEquals(true, report("almostEqual2n", Map.of("a", "\"Infinity\"", "b", "\"Infinity\"")));
        assertEquals(false, report("almostEqual2n", Map.of("a", "\"bad\"", "b", "\"bad\"")));
        assertEquals(true, report("almostEqual3n", Map.of("a", "1", "b", "2", "c", "1")));
        assertEquals(false, report("almostEqual3n", Map.of("a", "1", "b", "2", "c", "\"bad\"")));
    }

    @Test
    void comparesStringsNumbersAndRanges() throws Exception {
        assertEquals(true, report("equalOrGreater", Map.of("a", "\"2\"", "b", "\"10\"")));
        assertEquals(true, report("equalOrLess", Map.of("a", "\"10\"", "b", "\"2\"")));
        assertEquals(false, report("equalOrLess", Map.of("a", "\"bad\"", "b", "1")));
        assertEquals(true, report("between", Map.of("a", "-1", "b", "\"bad\"", "c", "1")));
        assertEquals(false, report("between", Map.of("a", "0", "b", "\"\"", "c", "1")));
        assertEquals(true, report("betweenEqual", Map.of("a", "0", "b", "\"\"", "c", "0")));
        assertEquals(true, report("vertical", Map.of("a", "0", "b", "90")));
        assertEquals(false, report("vertical", Map.of("a", "\"Infinity\"", "b", "90")));
    }

    @Test
    void preservesScalarTypesAndJavaScriptNumericConversion() throws Exception {
        assertEquals(true, report("equal", Map.of("a", "false", "b", "\"\"")));
        assertEquals(true, report("equal", Map.of("a", "\"0x10\"", "b", "16")));
        assertEquals(true, report("equal", Map.of("a", "\"0b10\"", "b", "2")));
        assertEquals(true, report("equal", Map.of("a", "\"0o10\"", "b", "8")));
        assertEquals(true, report("equal", Map.of("a", "\"\\uFEFF 1 \\u00A0\"", "b", "1")));
        assertEquals(false, report("equal", Map.of("a", "\"0x1p2\"", "b", "4")));
        assertEquals(false, report("equal", Map.of("a", "\"-0x10\"", "b", "-16")));
        assertEquals(false, report("equal", Map.of("a", "\"1f\"", "b", "1")));
        assertEquals(false, report("equalOrGreater", Map.of("a", "\"NaN\"", "b", "0")));
        assertEquals(true, report("equalNegative", Map.of("a", "\"Infinity\"", "b", "\"-Infinity\"")));
        assertEquals(false, report("almostEqual3n", Map.of("a", "\"Infinity\"", "b", "\"Infinity\"", "c", "0")));
        assertEquals(true, report("between", Map.of("a", "\"2\"", "b", "\"10\"", "c", "\"20\"")));
        assertEquals(false, report("between", Map.of("a", "1", "b", "\"Infinity\"", "c", "\"Infinity\"")));
        assertEquals(true, report("betweenEqual", Map.of("a", "1", "b", "\"Infinity\"", "c", "\"Infinity\"")));
    }

    @Test
    void sharedConversionsPreserveNegativeZeroAndShortestDecimalText() {
        assertEquals(Double.doubleToRawLongBits(-0.0),
            Double.doubleToRawLongBits(JavaScriptValue.round(-0.5)));
        assertEquals(Double.doubleToRawLongBits(-0.0),
            Double.doubleToRawLongBits(JavaScriptValue.round(-Double.MIN_VALUE)));
        assertEquals(Double.doubleToRawLongBits(-0.0),
            Double.doubleToRawLongBits(JavaScriptValue.number("-0")));
        assertEquals("0", JavaScriptValue.text(-0.0));
        assertEquals("NaN", JavaScriptValue.text(Double.NaN));
        assertEquals("Infinity", JavaScriptValue.text(Double.POSITIVE_INFINITY));
        assertEquals("-Infinity", JavaScriptValue.text(Double.NEGATIVE_INFINITY));
        assertEquals("1e+23", JavaScriptValue.text(1e23));
        assertEquals("5e-324", JavaScriptValue.text(Double.MIN_VALUE));
        assertEquals("0.000001", JavaScriptValue.text(1e-6));
        assertEquals("1e-7", JavaScriptValue.text(1e-7));
        assertEquals("100000000000000000000", JavaScriptValue.text(1e20));
        assertEquals("1e+21", JavaScriptValue.text(1e21));
    }

    @Test
    void measuresAndComparesSegments() throws Exception {
        assertEquals(5.0, report("segment", Map.of("x1", "0", "y1", "0", "x2", "3", "y2", "4")));
        assertEquals(true, report("segment_one", Map.of("x1", "0", "y1", "0", "x2", "3", "y2", "4", "n", "\"5\"")));
        assertEquals(true, report("segment_two", Map.of("x11", "0", "y11", "0", "x12", "3", "y12", "4", "x21", "0", "y21", "0", "x22", "0", "y22", "5")));
        assertEquals(Double.POSITIVE_INFINITY, report("segment", Map.of("x1", "1e200", "y1", "0", "x2", "0", "y2", "0")));
        assertTrue(Double.isNaN((Double) report("segment", Map.of("x1", "\"Infinity\"", "y1", "\"bad\"", "x2", "0", "y2", "0"))));
        assertEquals(true, report("segment_one", Map.of("x1", "\"Infinity\"", "y1", "0", "x2", "0", "y2", "0", "n", "\"Infinity\"")));
        assertEquals(false, report("segment_one", Map.of("x1", "\"bad\"", "y1", "0", "x2", "0", "y2", "0", "n", "0")));
        assertEquals(true, report("segment_one", Map.of("x1", "0", "y1", "0", "x2", "0", "y2", "0", "n", "false")));
    }
}
