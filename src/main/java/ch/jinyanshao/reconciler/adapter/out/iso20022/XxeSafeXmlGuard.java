package ch.jinyanshao.reconciler.adapter.out.iso20022;

import ch.jinyanshao.reconciler.domain.exception.Iso20022ParsingException;
import ch.jinyanshao.reconciler.domain.model.Iso20022MessageType;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

/**
 * Security pre-flight guard for untrusted ISO 20022 XML uploads.
 * Enforces payload size caps, blocks DOCTYPE / XXE / entity expansion attacks,
 * and validates the root ISO 20022 V2019 (SIX SPS 2025/2026) namespace.
 */
@Component
public class XxeSafeXmlGuard {

    public static final String CAMT_054_001_08_NS = "urn:iso:std:iso:20022:tech:xsd:camt.054.001.08";
    public static final String CAMT_053_001_08_NS = "urn:iso:std:iso:20022:tech:xsd:camt.053.001.08";

    private final int maxPayloadBytes;

    public XxeSafeXmlGuard(
            @Value("${reconciler.iso20022.max-payload-bytes:5242880}") int maxPayloadBytes
    ) {
        this.maxPayloadBytes = maxPayloadBytes;
    }

    public VerifiedXmlPayload verifyAndClassify(byte[] rawBytes) {
        if (rawBytes == null || rawBytes.length == 0) {
            throw new Iso20022ParsingException("ISO 20022 XML payload must not be empty");
        }
        if (rawBytes.length > maxPayloadBytes) {
            throw new Iso20022ParsingException(
                    "ISO 20022 XML payload (%d bytes) exceeds maximum allowed limit (%d bytes)"
                            .formatted(rawBytes.length, maxPayloadBytes));
        }

        Document document = parseSecurely(rawBytes);
        Element root = document.getDocumentElement();
        if (root == null || !"Document".equals(root.getLocalName())) {
            throw new Iso20022ParsingException(
                    "Invalid ISO 20022 root element; expected <Document>");
        }

        String namespace = root.getNamespaceURI();
        if (namespace == null || namespace.isBlank()) {
            throw new Iso20022ParsingException("ISO 20022 <Document> element is missing required xmlns namespace");
        }

        Iso20022MessageType messageType = classifyNamespace(namespace);
        java.nio.charset.Charset charset = resolveCharset(document.getXmlEncoding());
        String xmlText = new String(rawBytes, charset);
        return new VerifiedXmlPayload(messageType, xmlText);
    }

    public int maxPayloadBytes() {
        return maxPayloadBytes;
    }

    private java.nio.charset.Charset resolveCharset(String declaredEncoding) {
        if (declaredEncoding == null || declaredEncoding.isBlank()) {
            return StandardCharsets.UTF_8;
        }
        try {
            return java.nio.charset.Charset.forName(declaredEncoding.trim());
        } catch (Exception ex) {
            throw new Iso20022ParsingException(
                    "Unsupported XML character encoding: " + declaredEncoding, ex);
        }
    }

    private Iso20022MessageType classifyNamespace(String namespace) {
        if (CAMT_054_001_08_NS.equals(namespace)) {
            return Iso20022MessageType.CAMT_054_001_08;
        }
        if (CAMT_053_001_08_NS.equals(namespace)) {
            return Iso20022MessageType.CAMT_053_001_08;
        }
        if (namespace.contains("camt.054.001.04") || namespace.contains("camt.053.001.04")) {
            throw new Iso20022ParsingException(
                    "Legacy ISO 20022 2009 schema '%s' is deprecated under SIX Swiss Payment Standards; "
                            + "please submit camt.054.001.08 or camt.053.001.08".formatted(namespace));
        }
        throw new Iso20022ParsingException(
                "Unsupported ISO 20022 namespace '%s'; supported schemas are camt.054.001.08 and camt.053.001.08"
                        .formatted(namespace));
    }

    private Document parseSecurely(byte[] rawBytes) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");

            DocumentBuilder builder = factory.newDocumentBuilder();
            return builder.parse(new ByteArrayInputStream(rawBytes));
        } catch (Exception ex) {
            throw new Iso20022ParsingException(
                    "Rejected malformed or unsafe XML payload: " + ex.getMessage(), ex);
        }
    }

    public record VerifiedXmlPayload(Iso20022MessageType messageType, String xmlContent) {
    }
}
