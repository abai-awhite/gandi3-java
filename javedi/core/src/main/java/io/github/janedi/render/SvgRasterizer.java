package io.github.janedi.render;

import org.apache.batik.bridge.UserAgent;
import org.apache.batik.transcoder.TranscoderException;
import org.apache.batik.transcoder.TranscoderInput;
import org.apache.batik.transcoder.TranscoderOutput;
import org.apache.batik.transcoder.image.PNGTranscoder;
import org.apache.batik.util.ParsedURL;
import org.w3c.dom.Element;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

public final class SvgRasterizer extends PNGTranscoder {
    public static final int MAX_DIMENSION = 4096;
    private static final String SVG_NAMESPACE = "http://www.w3.org/2000/svg";

    public static byte[] png(byte[] source) throws IOException {
        return png(source, 1f);
    }

    /**
     * 按指定倍率栅格化 SVG。矢量造型在高倍率显示时需要更高像素密度的纹理，
     * 否则纹理被线性放大后会发糊；倍率同时受最大尺寸限制约束。
     */
    public static byte[] png(byte[] source, float scale) throws IOException {
        if (!Float.isFinite(scale) || scale <= 0) {
            throw new IOException("SVG 栅格化倍率无效: " + scale);
        }
        try {
            var factory = DocumentBuilderFactory.newDefaultNSInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setXIncludeAware(false);
            var parser = factory.newDocumentBuilder();
            parser.setErrorHandler(new DefaultHandler());
            var document = parser.parse(new ByteArrayInputStream(source));
            Element svg = document.getDocumentElement();
            if (!SVG_NAMESPACE.equals(svg.getNamespaceURI()) || !"svg".equals(svg.getLocalName())) {
                throw new IOException("造型资源缺少 SVG 根元素");
            }
            useViewBoxDimensions(svg);
            scaleCanvas(svg, scale);
            normalizePaintAttributes(svg);

            var output = new ByteArrayOutputStream();
            var transcoder = new SvgRasterizer();
            transcoder.addTranscodingHint(KEY_ALLOW_EXTERNAL_RESOURCES, Boolean.FALSE);
            transcoder.addTranscodingHint(KEY_EXECUTE_ONLOAD, Boolean.FALSE);
            transcoder.transcode(new TranscoderInput(document), new TranscoderOutput(output));
            return output.toByteArray();
        } catch (ParserConfigurationException | SAXException | TranscoderException e) {
            throw new IOException("无法栅格化 SVG: " + e.getMessage(), e);
        }
    }

    private static void useViewBoxDimensions(Element svg) {
        String[] viewBox = svg.getAttribute("viewBox").trim().split("[\\s,]+");
        if (viewBox.length != 4) return;
        if (!svg.hasAttribute("width")) svg.setAttribute("width", viewBox[2]);
        if (!svg.hasAttribute("height")) svg.setAttribute("height", viewBox[3]);
    }

    private static void scaleCanvas(Element svg, float scale) {
        if (scale == 1f) return;
        float[] base = intrinsicSize(svg);
        if (base == null) return;
        double width = base[0] * (double) scale;
        double height = base[1] * (double) scale;
        double longest = Math.max(width, height);
        if (longest > MAX_DIMENSION) {
            double fit = MAX_DIMENSION / longest;
            width *= fit;
            height *= fit;
        }
        svg.setAttribute("width", Double.toString(Math.max(1.0, Math.min(MAX_DIMENSION, width))));
        svg.setAttribute("height", Double.toString(Math.max(1.0, Math.min(MAX_DIMENSION, height))));
    }

    private static float[] intrinsicSize(Element svg) {
        String[] viewBox = svg.getAttribute("viewBox").trim().split("[\\s,]+");
        if (viewBox.length == 4) {
            float width = length(viewBox[2]);
            float height = length(viewBox[3]);
            if (width > 0 && height > 0) return new float[]{width, height};
        }
        float width = length(svg.getAttribute("width"));
        float height = length(svg.getAttribute("height"));
        return width > 0 && height > 0 ? new float[]{width, height} : null;
    }

    private static float length(String raw) {
        if (raw == null) return -1;
        String value = raw.trim();
        if (value.endsWith("px") || value.endsWith("PX")) value = value.substring(0, value.length() - 2).trim();
        try {
            float number = Float.parseFloat(value);
            return Float.isFinite(number) && number > 0 ? number : -1;
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    private static void normalizePaintAttributes(Element element) {
        if (element.hasAttribute("stroke-dasharray") && element.getAttribute("stroke-dasharray").isBlank()) {
            element.removeAttribute("stroke-dasharray");
        }
        if (element.hasAttribute("stroke-width") && "NaN".equalsIgnoreCase(element.getAttribute("stroke-width").trim())) {
            element.removeAttribute("stroke-width");
        }
        for (var child = element.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element childElement) normalizePaintAttributes(childElement);
        }
    }

    @Override
    protected UserAgent createUserAgent() {
        return new SVGAbstractTranscoderUserAgent() {
            @Override
            public void checkLoadScript(String scriptType, ParsedURL scriptUrl, ParsedURL documentUrl) {
                throw new SecurityException("SVG 脚本已禁用");
            }

            @Override
            public void checkLoadExternalResource(ParsedURL resourceUrl, ParsedURL documentUrl) {
                if (resourceUrl != null && "data".equalsIgnoreCase(resourceUrl.getProtocol())
                    && resourceUrl.toString().regionMatches(true, 0, "data:image/png;base64,", 0, 22)) {
                    return;
                }
                throw new SecurityException("SVG 外部资源已禁用");
            }
        };
    }

    @Override
    protected void setImageSize(float width, float height) {
        if (!Float.isFinite(width) || !Float.isFinite(height)
            || width < 0.5f || height < 0.5f || width > MAX_DIMENSION || height > MAX_DIMENSION) {
            throw new IllegalArgumentException("SVG 造型尺寸必须介于 1 和 " + MAX_DIMENSION + " 像素之间");
        }
        super.setImageSize(width, height);
    }
}
