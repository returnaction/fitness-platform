package io.github.returnaction.fitness.videoproof.processing.storage;

import static io.github.returnaction.fitness.videoproof.processing.service.ProcessingError.INTEGRITY_FAILED;
import static io.github.returnaction.fitness.videoproof.processing.service.ProcessingError.S3_UNAVAILABLE;

import io.github.returnaction.fitness.videoproof.processing.service.ProcessingFailure;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Set;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.jspecify.annotations.Nullable;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

/** Разбирает ограниченные XML-ответы S3 без разрешения внешних ссылок и без вывода диагностики. */
final class PlaybackHistory {
    private static final Set<String> SPACE_ERRORS = Set.of("XMinioStorageFull", "XMinioAdminBucketQuotaExceeded",
        "QuotaExceeded", "InsufficientStorage");

    private PlaybackHistory() {
    }

    /** Только полный пустой ответ для точного префикса означает отсутствие объекта. */
    static @Nullable String version(byte[] xml, String bucket, String key) {
        Element root = parse(xml);
        if (!"ListVersionsResult".equals(root.getTagName()) || !bucket.equals(field(root, "Name"))
            || !key.equals(field(root, "Prefix")) || !"false".equals(field(root, "IsTruncated"))) {
            throw new ProcessingFailure(S3_UNAVAILABLE);
        }
        NodeList versions = root.getElementsByTagName("Version");
        if (versions.getLength() > 1 || root.getElementsByTagName("DeleteMarker").getLength() > 0) {
            throw new ProcessingFailure(INTEGRITY_FAILED);
        }
        if (versions.getLength() == 0) {
            return null;
        }
        Element entry = (Element) versions.item(0);
        String version = field(entry, "VersionId");
        if (entry.getParentNode() != root || !key.equals(field(entry, "Key")) || "null".equals(version.strip())) {
            throw new ProcessingFailure(INTEGRITY_FAILED);
        }
        return version;
    }

    /** Неизвестный ответ не доказывает нехватку места. */
    static boolean noSpace(byte[] xml) {
        try {
            Element root = parse(xml);
            return "Error".equals(root.getTagName()) && SPACE_ERRORS.contains(field(root, "Code"));
        } catch (ProcessingFailure malformed) {
            return false;
        }
    }

    /** Проверяет однозначность требуемого поля ответа S3. */
    private static String field(Element entry, String name) {
        NodeList nodes = entry.getElementsByTagName(name);
        if (nodes.getLength() != 1 || nodes.item(0).getParentNode() != entry
            || nodes.item(0).getTextContent().isBlank()) {
            throw new ProcessingFailure(S3_UNAVAILABLE);
        }
        return nodes.item(0).getTextContent();
    }

    /** При повреждении ответа исход операции остаётся неизвестным. */
    private static Element parse(byte[] xml) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newDefaultInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            DocumentBuilder builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new DefaultHandler());
            return builder.parse(new ByteArrayInputStream(xml)).getDocumentElement();
        } catch (IOException | SAXException | ParserConfigurationException malformed) {
            throw new ProcessingFailure(S3_UNAVAILABLE);
        }
    }
}
