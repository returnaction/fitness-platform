package io.github.returnaction.fitness.videoproof.upload.storage;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

/** Только полная история точного ключа доказывает отсутствие или единственность версии. */
final class S3VersionHistory {
    private static final int PAGE_BYTES = 1024 * 1024;
    private static final int MAX_PAGES = 100;

    private S3VersionHistory() {
    }

    static String uniqueVersion(S3ReadClient client, String bucket, String key) throws IOException {
        Map<String, String> query = new HashMap<>(Map.of("versions", "", "prefix", key, "max-keys", "100"));
        Set<String> markers = new HashSet<>();
        String version = null;
        for (int page = 0; page < MAX_PAGES; page++) {
            Element root = readPage(client.history(query));
            if (!"ListVersionsResult".equals(root.getTagName()) || !bucket.equals(field(root, "Name"))
                || !key.equals(field(root, "Prefix"))) {
                throw new IOException("Unexpected S3 history");
            }
            for (Node node = root.getFirstChild(); node != null; node = node.getNextSibling()) {
                if (!(node instanceof Element entry)) {
                    continue;
                }
                boolean deleted = "DeleteMarker".equals(entry.getTagName());
                if (!(deleted || "Version".equals(entry.getTagName())) || !key.equals(field(entry, "Key"))) {
                    continue;
                }
                if (deleted || version != null) {
                    throw new IOException("Ambiguous S3 history");
                }
                version = field(entry, "VersionId");
                if ("null".equals(version.strip())) {
                    throw new IOException("Unversioned object");
                }
            }
            String truncated = field(root, "IsTruncated");
            if ("false".equals(truncated)) {
                return version;
            }
            String nextKey = field(root, "NextKeyMarker");
            String nextVersion = field(root, "NextVersionIdMarker");
            if (!"true".equals(truncated) || !markers.add(nextKey + '\n' + nextVersion)) {
                throw new IOException("Incomplete S3 history");
            }
            query.put("key-marker", nextKey);
            query.put("version-id-marker", nextVersion);
        }
        throw new IOException("S3 history limit reached");
    }

    private static String field(Element entry, String name) throws IOException {
        NodeList nodes = entry.getElementsByTagName(name);
        if (nodes.getLength() != 1 || nodes.item(0).getParentNode() != entry
            || nodes.item(0).getTextContent().isBlank()) {
            throw new IOException("Missing S3 history field");
        }
        return nodes.item(0).getTextContent();
    }

    private static Element readPage(HttpURLConnection connection) throws IOException {
        try (InputStream stream = connection.getInputStream()) {
            byte[] xml = stream.readNBytes(PAGE_BYTES + 1);
            if (xml.length > PAGE_BYTES) {
                throw new IOException("Oversized S3 history");
            }
            DocumentBuilderFactory factory = DocumentBuilderFactory.newDefaultInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            DocumentBuilder builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new DefaultHandler());
            return builder.parse(new ByteArrayInputStream(xml)).getDocumentElement();
        } catch (ParserConfigurationException | SAXException error) {
            throw new IOException("Invalid S3 history", error);
        } finally {
            connection.disconnect();
        }
    }
}
