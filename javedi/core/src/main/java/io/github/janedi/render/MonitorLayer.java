package io.github.janedi.render;

import io.github.janedi.runtime.Sb3Project;
import io.github.janedi.runtime.Sb3Project.Monitor;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;

/**
 * 将 SB3 中的变量监视器渲染成舞台上层图像，并支持拖动滑块改值。
 * 逻辑坐标以舞台左上角为原点，实际输出可按显示倍率放大。
 */
public final class MonitorLayer {
    public static final int SLIDER_WIDTH = 145;
    public static final int SLIDER_HEIGHT = 38;
    public static final int DEFAULT_HEIGHT = 26;
    private static final double TRACK_PADDING = 10;
    private static final Color BACKGROUND = new Color(46, 54, 61, 245);
    private static final Color BORDER = new Color(30, 37, 43, 255);
    private static final Color LABEL = Color.WHITE;
    private static final Color VALUE_BACKGROUND = new Color(255, 140, 26);
    private static final Color VALUE_TEXT = new Color(43, 43, 43);
    private static final Color TRACK = new Color(235, 235, 235);
    private static final Color TRACK_ACTIVE = new Color(78, 168, 200);
    private static final Color KNOB_FILL = new Color(43, 52, 58);
    private static final Font FONT = new Font(Font.SANS_SERIF, Font.PLAIN, 12);

    private final Sb3Project project;
    private BufferedImage image;
    private String signature = "";
    private double renderedScale;
    private long revision;
    private int activeMonitor = -1;

    public MonitorLayer(Sb3Project project) {
        this.project = project;
    }

    public synchronized BufferedImage render(double scale) {
        double desired = Double.isFinite(scale) ? Math.max(0.25, Math.min(8.0, scale)) : 1.0;
        int width = (int) Math.max(1, Math.min(8192, Math.round(project.stageWidth * desired)));
        int height = (int) Math.max(1, Math.min(8192, Math.round(project.stageHeight * desired)));
        String nextSignature = signature(desired);
        if (image == null || image.getWidth() != width || image.getHeight() != height
            || renderedScale != desired || !nextSignature.equals(signature)) {
            image = rebuild(width, height, desired);
            renderedScale = desired;
            signature = nextSignature;
            revision++;
        }
        return image;
    }

    public long revision() {
        return revision;
    }

    /** 返回是否有滑块开始被拖动，坐标使用舞台中心原点的逻辑坐标。 */
    public synchronized boolean beginDrag(double stageX, double stageY) {
        double lx = stageX + project.stageWidth / 2.0;
        double ly = project.stageHeight / 2.0 - stageY;
        if (!Double.isFinite(lx) || !Double.isFinite(ly)) return false;
        for (int index = project.monitors.size() - 1; index >= 0; index--) {
            Monitor monitor = project.monitors.get(index);
            if (!isSlider(monitor)) continue;
            if (lx >= monitor.x && lx < monitor.x + SLIDER_WIDTH
                && ly >= monitor.y && ly < monitor.y + SLIDER_HEIGHT) {
                activeMonitor = index;
                applyDrag(index, lx);
                return true;
            }
        }
        activeMonitor = -1;
        return false;
    }

    public synchronized void drag(double stageX, double stageY) {
        if (activeMonitor < 0 || activeMonitor >= project.monitors.size()) return;
        double lx = stageX + project.stageWidth / 2.0;
        if (!Double.isFinite(lx)) return;
        applyDrag(activeMonitor, lx);
    }

    public synchronized boolean endDrag(double stageX, double stageY) {
        if (activeMonitor < 0) return false;
        double lx = stageX + project.stageWidth / 2.0;
        if (Double.isFinite(lx) && activeMonitor < project.monitors.size()) {
            applyDrag(activeMonitor, lx);
        }
        activeMonitor = -1;
        return true;
    }

    /** 取消正在进行的滑块拖动，不改数值。 */
    public synchronized void cancelDrag() {
        activeMonitor = -1;
    }

    private void applyDrag(int index, double logicalX) {
        Monitor monitor = project.monitors.get(index);
        if (!isSlider(monitor)) return;
        double start = monitor.x + TRACK_PADDING;
        double end = monitor.x + SLIDER_WIDTH - TRACK_PADDING;
        double fraction = end <= start ? 0 : (logicalX - start) / (end - start);
        fraction = Math.max(0, Math.min(1, fraction));
        double value;
        if (monitor.sliderMax > monitor.sliderMin) {
            value = monitor.sliderMin + fraction * (monitor.sliderMax - monitor.sliderMin);
        } else {
            value = monitor.sliderMin;
        }
        if (monitor.isDiscrete) value = Math.round(value);
        if (Double.isFinite(value)) monitor.variable.value = value;
    }

    private static boolean isSlider(Monitor monitor) {
        return monitor.visible && "slider".equals(monitor.mode) && monitor.variable != null
            && "data_variable".equals(monitor.opcode);
    }

    /** 对齐 scratch-gui 列表监视器：标题行 + 「序号 内容」行；空列表显示 (empty)。 */
    private void drawListMonitor(Graphics2D graphics, Monitor monitor) {
        Sb3Project.ScratchList list = monitor.list;
        String label = list.name == null ? "" : list.name;
        FontMetrics metrics = graphics.getFontMetrics();
        double x = monitor.x;
        double y = monitor.y;
        double width = 124;
        double rowHeight = 23;
        double headerHeight = 22;
        int rows = list.value.size();
        double bodyHeight = (rows == 0 ? 1 : Math.min(rows, 256)) * rowHeight;
        double height = headerHeight + bodyHeight + 6;

        graphics.setColor(BACKGROUND);
        graphics.fill(new RoundRectangle2D.Double(x, y, width, height, 8, 8));
        graphics.setColor(BORDER);
        graphics.setStroke(new BasicStroke(1f));
        graphics.draw(new RoundRectangle2D.Double(x + 0.5, y + 0.5, width - 1, height - 1, 8, 8));

        double baseline = y + (headerHeight - (metrics.getAscent() + metrics.getDescent())) / 2.0
            + metrics.getAscent();
        graphics.setColor(LABEL);
        graphics.drawString(fitText(metrics, "(" + label + ")", (int) (width - 16)),
            (float) (x + (width - metrics.stringWidth("(" + label + ")")) / 2.0), (float) baseline);

        double textX = x + 8;
        double indexWidth = metrics.stringWidth("888");
        if (rows == 0) {
            graphics.setColor(LABEL);
            graphics.drawString("(empty)", (float) textX, (float) (y + headerHeight + rowHeight / 2.0 + 4));
            return;
        }
        double clipBottom = y + height - 3;
        for (int index = 0; index < Math.min(rows, 256); index++) {
            double rowTop = y + headerHeight + index * rowHeight;
            if (rowTop + rowHeight > clipBottom) break;
            double rowBaseline = rowTop + (rowHeight - (metrics.getAscent() + metrics.getDescent())) / 2.0
                + metrics.getAscent();
            graphics.setColor(TRACK);
            graphics.drawString(String.valueOf(index + 1), (float) textX, (float) rowBaseline);
            String content = valueText(list.value.get(index));
            double contentX = textX + indexWidth + 8;
            double available = x + width - 8 - contentX;
            String fitted = fitText(metrics, content, (int) Math.max(0, available));
            graphics.setColor(LABEL);
            graphics.drawString(fitted, (float) contentX, (float) rowBaseline);
        }
    }

    private static boolean isDrawable(Monitor monitor) {
        return monitor.visible && monitor.variable != null && "data_variable".equals(monitor.opcode)
            && !"list".equals(monitor.mode);
    }

    private static boolean isListMonitor(Monitor monitor) {
        return monitor.visible && monitor.list != null
            && ("data_listcontents".equals(monitor.opcode) || "list".equals(monitor.mode));
    }

    private String signature(double scale) {
        StringBuilder builder = new StringBuilder();
        builder.append(project.stageWidth).append('x').append(project.stageHeight)
            .append('@').append(scale);
        for (int index = 0; index < project.monitors.size(); index++) {
            Monitor monitor = project.monitors.get(index);
            if (isListMonitor(monitor)) {
                builder.append('|').append(index).append(",list,")
                    .append(monitor.x).append(',').append(monitor.y)
                    .append(',').append(monitor.list.revision).append(',').append(monitor.list.value.size());
                continue;
            }
            if (!isDrawable(monitor)) continue;
            builder.append('|').append(index).append(',').append(monitor.mode)
                .append(',').append(monitor.x).append(',').append(monitor.y)
                .append(',').append(monitor.sliderMin).append(',').append(monitor.sliderMax)
                .append(',').append(monitor.isDiscrete).append(',')
                .append(valueText(monitor.variable.value));
        }
        return builder.toString();
    }

    private BufferedImage rebuild(int width, int height, double scale) {
        BufferedImage next = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = next.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            graphics.scale(width / (double) project.stageWidth, height / (double) project.stageHeight);
            graphics.setFont(FONT);
            for (Monitor monitor : project.monitors) {
                if (isListMonitor(monitor)) {
                    drawListMonitor(graphics, monitor);
                    continue;
                }
                if (!isDrawable(monitor)) continue;
                drawMonitor(graphics, monitor);
            }
        } finally {
            graphics.dispose();
        }
        return next;
    }

    private void drawMonitor(Graphics2D graphics, Monitor monitor) {
        String label = monitor.variable.name == null ? "" : monitor.variable.name;
        String value = valueText(monitor.variable.value);
        FontMetrics metrics = graphics.getFontMetrics();
        boolean slider = "slider".equals(monitor.mode);
        int labelWidth = metrics.stringWidth(label);
        int valueWidth = metrics.stringWidth(value);
        double boxWidth = slider ? SLIDER_WIDTH
            : Math.max(100, 10 + labelWidth + 8 + valueWidth + 12 + 10);
        double boxHeight = slider ? SLIDER_HEIGHT
            : ("large".equals(monitor.mode) ? 30 : DEFAULT_HEIGHT);
        double x = monitor.x;
        double y = monitor.y;

        graphics.setColor(BACKGROUND);
        graphics.fill(new RoundRectangle2D.Double(x, y, boxWidth, boxHeight, 8, 8));
        graphics.setColor(BORDER);
        graphics.setStroke(new BasicStroke(1f));
        graphics.draw(new RoundRectangle2D.Double(x + 0.5, y + 0.5, boxWidth - 1, boxHeight - 1, 8, 8));

        double pillX = x + 10 + labelWidth + 8;
        double pillY = y + 4;
        double pillHeight = 18;
        double availablePill = Math.max(18, x + boxWidth - 8 - pillX);
        if (valueWidth + 12 > availablePill) {
            value = fitText(metrics, value, (int) Math.max(0, availablePill - 12));
            valueWidth = metrics.stringWidth(value);
        }
        double pillWidth = Math.min(availablePill, valueWidth + 12);
        graphics.setColor(VALUE_BACKGROUND);
        graphics.fill(new RoundRectangle2D.Double(pillX, pillY, pillWidth, pillHeight, 9, 9));

        double baseline = pillY + (pillHeight - (metrics.getAscent() + metrics.getDescent())) / 2.0
            + metrics.getAscent();
        graphics.setColor(LABEL);
        graphics.drawString(label, (float) (x + 10), (float) baseline);
        graphics.setColor(VALUE_TEXT);
        graphics.drawString(value, (float) (pillX + (pillWidth - valueWidth) / 2.0), (float) baseline);

        if (slider) {
            double start = x + TRACK_PADDING;
            double end = x + boxWidth - TRACK_PADDING;
            double trackY = y + boxHeight - 11;
            double number = monitor.variable.value instanceof Number n ? n.doubleValue() : 0;
            double fraction = monitor.sliderMax > monitor.sliderMin
                ? (number - monitor.sliderMin) / (monitor.sliderMax - monitor.sliderMin) : 0;
            fraction = Math.max(0, Math.min(1, Double.isFinite(fraction) ? fraction : 0));
            double knobX = start + fraction * (end - start);

            graphics.setStroke(new BasicStroke(3.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            graphics.setColor(TRACK);
            graphics.draw(new java.awt.geom.Line2D.Double(start, trackY, end, trackY));
            if (knobX > start) {
                graphics.setColor(TRACK_ACTIVE);
                graphics.draw(new java.awt.geom.Line2D.Double(start, trackY, knobX, trackY));
            }
            double radius = 7.5;
            graphics.setColor(KNOB_FILL);
            graphics.fill(new java.awt.geom.Ellipse2D.Double(knobX - radius, trackY - radius,
                radius * 2, radius * 2));
            graphics.setColor(Color.WHITE);
            graphics.setStroke(new BasicStroke(2.4f));
            graphics.draw(new java.awt.geom.Ellipse2D.Double(knobX - radius, trackY - radius,
                radius * 2, radius * 2));
        }
    }

    private static String fitText(FontMetrics metrics, String text, int maxWidth) {
        if (maxWidth <= 0) return "";
        if (metrics.stringWidth(text) <= maxWidth) return text;
        String ellipsis = "…";
        int width = metrics.stringWidth(ellipsis);
        if (width > maxWidth) return "";
        StringBuilder builder = new StringBuilder();
        for (int index = 0; index < text.length(); index++) {
            String candidate = builder.toString() + text.charAt(index) + ellipsis;
            if (metrics.stringWidth(candidate) > maxWidth) break;
            builder.append(text.charAt(index));
        }
        return builder + ellipsis;
    }

    private static String valueText(Object value) {
        if (value == null) return "";
        if (value instanceof Number number) {
            double numeric = number.doubleValue();
            if (Double.isNaN(numeric)) return "NaN";
            if (numeric == Double.POSITIVE_INFINITY) return "Infinity";
            if (numeric == Double.NEGATIVE_INFINITY) return "-Infinity";
            if (numeric == 0) return "0";
            if (numeric == Math.rint(numeric) && Math.abs(numeric) < 1e15) {
                return Long.toString((long) numeric);
            }
            if (Math.abs(numeric) < 1e15) {
                // Gandi 监视器最多显示 6 位小数。
                return java.math.BigDecimal.valueOf(Math.round(numeric * 1e6), 6)
                    .stripTrailingZeros().toPlainString();
            }
            return String.valueOf(numeric);
        }
        return String.valueOf(value);
    }
}
