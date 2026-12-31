package io.github.janedi.render;

import io.github.janedi.runtime.Sb3Project;
import io.github.janedi.runtime.Vm;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;

/**
 * 对齐 scratch-gui 提问层：舞台底部显示问题与输入框；用户输入由桌面层转发给 Vm，
 * 回车提交。提问未激活时返回空图像。
 */
public final class QuestionLayer {
    private static final Color SPEECH_FILL = new Color(255, 255, 255, 240);
    private static final Color SPEECH_BORDER = new Color(148, 148, 148, 255);
    private static final Color QUESTION_TEXT = new Color(87, 87, 87, 255);
    private static final Color INPUT_FILL = new Color(255, 255, 255, 255);
    private static final Color INPUT_BORDER = new Color(187, 187, 187, 255);
    private static final Color INPUT_TEXT = new Color(87, 87, 87, 255);
    private static final Font FONT = new Font(Font.SANS_SERIF, Font.PLAIN, 12);

    private final Vm vm;
    private BufferedImage image;
    private String signature = "";
    private long revision;

    public QuestionLayer(Vm vm) {
        this.vm = vm;
    }

    public synchronized BufferedImage render(int stageWidth, int stageHeight, double scale) {
        String nextSignature = vm.questionActive()
            ? vm.questionText() + "|" + vm.questionInput() + "|"
                + (vm.questionAsker() == null ? "" : vm.questionAsker().name)
            : "";
        int width = (int) Math.max(1, Math.min(8192, Math.round(stageWidth * scale)));
        int height = (int) Math.max(1, Math.min(8192, Math.round(stageHeight * scale)));
        if (!nextSignature.equals(signature) || image == null
            || image.getWidth() != width || image.getHeight() != height) {
            image = rebuild(width, height, stageWidth, stageHeight, scale);
            signature = nextSignature;
            revision++;
        }
        return image;
    }

    public long revision() {
        return revision;
    }

    private BufferedImage rebuild(int width, int height, int stageWidth, int stageHeight, double scale) {
        BufferedImage next = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        if (!vm.questionActive()) return next;
        Graphics2D graphics = next.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            graphics.scale(scale, scale);
            graphics.setFont(FONT);
            FontMetrics metrics = graphics.getFontMetrics();
            String askerName = vm.questionAsker() == null || vm.questionAsker().isStage
                ? "" : vm.questionAsker().name;
            String question = vm.questionText();
            double padding = 8;
            double lineHeight = 16;
            double boxWidth = Math.max(140, Math.min(stageWidth - 16,
                12 + metrics.stringWidth(askerName + question) + 24));
            double questionHeight = lineHeight + padding;
            double inputHeight = 24;
            double x = 8;
            double questionY = stageHeight - inputHeight - questionHeight - 4;
            double inputY = stageHeight - inputHeight - 4;

            // 问题气泡（角色提问时带名字前缀，与 scratch-gui 一致）。
            graphics.setColor(SPEECH_FILL);
            graphics.fill(new RoundRectangle2D.Double(x, questionY, boxWidth, questionHeight, 8, 8));
            graphics.setColor(SPEECH_BORDER);
            graphics.setStroke(new BasicStroke(1f));
            graphics.draw(new RoundRectangle2D.Double(x + 0.5, questionY + 0.5, boxWidth - 1, questionHeight - 1, 8, 8));
            graphics.setColor(QUESTION_TEXT);
            String prefix = askerName.isEmpty() ? "" : askerName + "：";
            double baseline = questionY + (questionHeight - (metrics.getAscent() + metrics.getDescent())) / 2.0
                + metrics.getAscent();
            graphics.drawString(fit(metrics, prefix + question, (int) (boxWidth - 24)),
                (float) (x + padding), (float) baseline);

            // 输入框：输入文本 + 闪烁光标 + 右侧提交对钩。
            graphics.setColor(INPUT_FILL);
            graphics.fill(new RoundRectangle2D.Double(x, inputY, boxWidth, inputHeight, 8, 8));
            graphics.setColor(INPUT_BORDER);
            graphics.draw(new RoundRectangle2D.Double(x + 0.5, inputY + 0.5, boxWidth - 1, inputHeight - 1, 8, 8));
            graphics.setColor(INPUT_TEXT);
            String input = vm.questionInput();
            String shown = fit(metrics, input, (int) (boxWidth - 40));
            double inputBaseline = inputY + (inputHeight - (metrics.getAscent() + metrics.getDescent())) / 2.0
                + metrics.getAscent();
            graphics.drawString(shown, (float) (x + padding), (float) inputBaseline);
            double cursorX = x + padding + metrics.stringWidth(shown) + 1;
            graphics.drawLine((int) Math.round(cursorX), (int) Math.round(inputY + 5),
                (int) Math.round(cursorX), (int) Math.round(inputY + inputHeight - 5));
            graphics.setColor(SPEECH_BORDER);
            int checkX = (int) Math.round(x + boxWidth - 16);
            int checkY = (int) Math.round(inputY + inputHeight / 2.0);
            graphics.setStroke(new BasicStroke(2f));
            graphics.drawLine(checkX - 5, checkY, checkX - 2, checkY + 4);
            graphics.drawLine(checkX - 2, checkY + 4, checkX + 4, checkY - 5);
        } finally {
            graphics.dispose();
        }
        return next;
    }

    private static String fit(FontMetrics metrics, String text, int maxWidth) {
        if (maxWidth <= 0) return "";
        if (metrics.stringWidth(text) <= maxWidth) return text;
        String ellipsis = "…";
        StringBuilder builder = new StringBuilder();
        for (int index = 0; index < text.length(); index++) {
            String candidate = builder.toString() + text.charAt(index) + ellipsis;
            if (metrics.stringWidth(candidate) > maxWidth) break;
            builder.append(text.charAt(index));
        }
        return builder + ellipsis;
    }
}
