package io.github.janedi.render;

import io.github.janedi.runtime.Sb3Project;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;

/**
 * 对齐 scratch-gui 说话/思考气泡：白色圆角框 + 指向角色的小尾巴，
 * 默认在角色右上，超出舞台右缘时翻到左侧，超出上缘时移到下方。
 */
public final class SpeechLayer {
    private static final Color FILL = new Color(255, 255, 255, 245);
    private static final Color BORDER = new Color(148, 148, 148, 255);
    private static final Color TEXT = new Color(87, 87, 87, 255);
    private static final Font FONT = new Font(Font.SANS_SERIF, Font.PLAIN, 12);
    private static final int MAX_TEXT_WIDTH = 150;

    private final Sb3Project project;
    private BufferedImage image;
    private String signature = "";
    private long revision;

    public SpeechLayer(Sb3Project project) {
        this.project = project;
    }

    public long revision() {
        return revision;
    }

    public synchronized BufferedImage render(int stageWidth, int stageHeight, double scale) {
        StringBuilder nextSignature = new StringBuilder();
        for (Sb3Project.Target target : project.targets) {
            if (target.isStage || !target.visible || target.sayText == null) continue;
            nextSignature.append(target.name).append('|')
                .append(target.sayText).append('|').append(target.sayThink).append('|')
                .append(Math.round(target.x)).append(',').append(Math.round(target.y)).append(';');
        }
        int width = (int) Math.max(1, Math.min(8192, Math.round(stageWidth * scale)));
        int height = (int) Math.max(1, Math.min(8192, Math.round(stageHeight * scale)));
        String signatureText = nextSignature.toString();
        if (!signatureText.equals(signature) || image == null
            || image.getWidth() != width || image.getHeight() != height) {
            image = rebuild(width, height, stageWidth, stageHeight, scale);
            signature = signatureText;
            revision++;
        }
        return image;
    }

    private BufferedImage rebuild(int width, int height, int stageWidth, int stageHeight, double scale) {
        BufferedImage next = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = next.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            graphics.scale(scale, scale);
            graphics.setFont(FONT);
            FontMetrics metrics = graphics.getFontMetrics();
            for (Sb3Project.Target target : project.targets) {
                if (target.isStage || !target.visible || target.sayText == null) continue;
                drawBubble(graphics, metrics, target, stageWidth, stageHeight);
            }
        } finally {
            graphics.dispose();
        }
        return next;
    }

    private void drawBubble(Graphics2D graphics, FontMetrics metrics,
                            Sb3Project.Target target, int stageWidth, int stageHeight) {
        String text = target.sayText;
        double centerX = stageWidth / 2.0 + target.x;
        double centerY = stageHeight / 2.0 - target.y;
        // 文本换行：超宽折行，最多 6 行。
        java.util.List<String> lines = wrap(metrics, text, MAX_TEXT_WIDTH);
        int textWidth = 0;
        for (String line : lines) textWidth = Math.max(textWidth, metrics.stringWidth(line));
        double boxWidth = Math.max(30, textWidth + 14);
        double lineHeight = 16;
        double boxHeight = lines.size() * lineHeight + 8;
        boolean flipX = centerX + 15 + boxWidth > stageWidth;
        boolean flipY = centerY - 15 - boxHeight < 0;
        double boxX = flipX ? centerX - 15 - boxWidth : centerX + 15;
        double boxY = flipY ? centerY + 15 : centerY - 15 - boxHeight;
        boxX = Math.max(2, Math.min(stageWidth - boxWidth - 2, boxX));
        boxY = Math.max(2, Math.min(stageHeight - boxHeight - 2, boxY));

        graphics.setColor(FILL);
        graphics.fill(new RoundRectangle2D.Double(boxX, boxY, boxWidth, boxHeight, 8, 8));
        graphics.setColor(BORDER);
        graphics.setStroke(new BasicStroke(1f));
        graphics.draw(new RoundRectangle2D.Double(boxX + 0.5, boxY + 0.5, boxWidth - 1, boxHeight - 1, 8, 8));

        // 尾巴：从气泡指向角色的小三角。
        double tailBaseX = flipX ? boxX + boxWidth - 10 : boxX + 10;
        double tipX = flipX ? centerX - 8 : centerX + 8;
        double tailBaseY = flipY ? boxY : boxY + boxHeight;
        double tipY = flipY ? centerY + 10 : centerY - 10;
        int[] tailXs = {(int) tailBaseX, (int) tipX, (int) (tailBaseX + (flipX ? -10 : 10))};
        int[] tailYs = {(int) tailBaseY, (int) tipY, (int) tailBaseY};
        graphics.setColor(FILL);
        graphics.fillPolygon(tailXs, tailYs, 3);
        graphics.setColor(BORDER);
        graphics.drawPolyline(tailXs, tailYs, 2);

        graphics.setColor(TEXT);
        double baseline = boxY + 6 + metrics.getAscent();
        for (String line : lines) {
            graphics.drawString(line, (float) (boxX + 7), (float) baseline);
            baseline += lineHeight;
        }
    }

    private static java.util.List<String> wrap(FontMetrics metrics, String text, int maxWidth) {
        java.util.List<String> lines = new java.util.ArrayList<>();
        for (String paragraph : text.split("\n")) {
            StringBuilder current = new StringBuilder();
            for (int index = 0; index < paragraph.length(); index++) {
                String candidate = current + String.valueOf(paragraph.charAt(index));
                if (metrics.stringWidth(candidate) > maxWidth && current.length() > 0) {
                    lines.add(current.toString());
                    current = new StringBuilder();
                }
                current.append(paragraph.charAt(index));
            }
            lines.add(current.toString());
            if (lines.size() >= 6) return lines.subList(0, 6);
        }
        return lines;
    }
}
