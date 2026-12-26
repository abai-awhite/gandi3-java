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
    static final int MAX_DIMENSION = 4096;
    private static final String SVG_NAMESPACE = "http://www.w3.org/2000/svg";

    public static byte[] png(byte[] source) throws IOException {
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

    @Override
    protected UserAgent createUserAgent() {
        return new SVGAbstractTranscoderUserAgent() {
            @Override
            public void checkLoadScript(String scriptType, ParsedURL scriptUrl, ParsedURL documentUrl) {
                throw new SecurityException("SVG 脚本已禁用");
            }

            @Override
            public void checkLoadExternalResource(ParsedURL resourceUrl, ParsedURL documentUrl) {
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
