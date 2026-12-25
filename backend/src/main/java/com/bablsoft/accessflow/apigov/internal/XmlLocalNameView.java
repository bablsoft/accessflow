package com.bablsoft.accessflow.apigov.internal;

import org.w3c.dom.Attr;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathExpressionException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * A copy of an XML document in which every element and attribute carries its local name only, with
 * each copied node mapped back to the node it was copied from.
 *
 * <p>A masking XPath cannot carry a namespace prefix, so {@code //ssn} is how an admin names
 * {@code <ns2:ssn>}. On the document as parsed, the JDK's XPath engine matches a prefixed element by
 * that step in some expressions ({@code /Envelope//ssn}) and not in others ({@code //ssn}). On this
 * copy there are no prefixes, so an unprefixed step always matches by local name.
 */
final class XmlLocalNameView {

    private final Document copy;
    private final Map<Node, Node> originals;

    private XmlLocalNameView(Document copy, Map<Node, Node> originals) {
        this.copy = copy;
        this.originals = originals;
    }

    /**
     * Empty when the document has no prefixed element or attribute: the copy would be the document.
     *
     * @throws UnrepresentableNameException two prefixed attributes of one element share a local
     *                                      name, or a name has nothing after its prefix, so the
     *                                      copy cannot hold the document
     */
    static Optional<XmlLocalNameView> of(Document document) {
        var root = document.getDocumentElement();
        if (root == null) {
            return Optional.empty();
        }
        Document copy;
        try {
            copy = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument();
        } catch (ParserConfigurationException ex) {
            throw new IllegalStateException("No default XML DocumentBuilder available", ex);
        }
        var builder = new Builder(copy);
        var rootCopy = builder.copyOf(root);
        copy.appendChild(rootCopy);
        // An explicit stack: the depth of an upstream response is not ours to bound.
        var pending = new ArrayDeque<Element[]>();
        pending.push(new Element[]{root, rootCopy});
        while (!pending.isEmpty()) {
            var pair = pending.pop();
            for (var child = pair[0].getFirstChild(); child != null; child = child.getNextSibling()) {
                if (child instanceof Element childElement) {
                    var childCopy = builder.copyOf(childElement);
                    pair[1].appendChild(childCopy);
                    pending.push(new Element[]{childElement, childCopy});
                } else if (child.getNodeType() == Node.TEXT_NODE
                        || child.getNodeType() == Node.CDATA_SECTION_NODE) {
                    var text = copy.createTextNode(child.getNodeValue());
                    builder.originals.put(text, child);
                    pair[1].appendChild(text);
                }
            }
        }
        return builder.prefixed ? Optional.of(new XmlLocalNameView(copy, builder.originals)) : Optional.empty();
    }

    /** The nodes of the original document that {@code expression} selects on the copy. */
    List<Node> select(XPath xpath, String expression) throws XPathExpressionException {
        var matched = (NodeList) xpath.evaluate(expression, copy, XPathConstants.NODESET);
        var selected = new ArrayList<Node>(matched.getLength());
        for (var i = 0; i < matched.getLength(); i++) {
            var original = originals.get(matched.item(i));
            if (original != null) {
                selected.add(original);
            }
        }
        return selected;
    }

    private static final class Builder {

        private final Document copy;
        private final Map<Node, Node> originals = new IdentityHashMap<>();
        private boolean prefixed;

        private Builder(Document copy) {
            this.copy = copy;
        }

        /** The element under its local name, with its attributes and without its children. */
        private Element copyOf(Element original) {
            prefixed |= isPrefixed(original.getNodeName());
            var element = copy.createElement(localName(original.getNodeName()));
            originals.put(element, original);
            // Prefixed attributes first. An unprefixed one of the same local name is left out: the
            // document as parsed already matches it by that name.
            copyAttributes(original, element, true);
            copyAttributes(original, element, false);
            return element;
        }

        private void copyAttributes(Element original, Element element, boolean prefixedOnes) {
            var attributes = original.getAttributes();
            for (var i = 0; i < attributes.getLength(); i++) {
                var attribute = (Attr) attributes.item(i);
                if (isNamespaceDeclaration(attribute.getNodeName())
                        || isPrefixed(attribute.getNodeName()) != prefixedOnes) {
                    continue;
                }
                var name = localName(attribute.getNodeName());
                if (element.hasAttribute(name)) {
                    if (prefixedOnes) {
                        throw new UnrepresentableNameException(
                                "two prefixed attributes named '" + name + "' on one element");
                    }
                    continue;
                }
                prefixed |= prefixedOnes;
                element.setAttribute(name, attribute.getValue());
                originals.put(element.getAttributeNode(name), attribute);
            }
        }
    }

    private static boolean isPrefixed(String name) {
        return name.indexOf(':') >= 0;
    }

    private static boolean isNamespaceDeclaration(String attributeName) {
        return attributeName.equals("xmlns") || attributeName.startsWith("xmlns:");
    }

    private static String localName(String name) {
        var local = name.substring(name.indexOf(':') + 1);
        if (local.isEmpty() || local.indexOf(':') >= 0) {
            throw new UnrepresentableNameException("a name that is not a prefix and a local name: '" + name + "'");
        }
        return local;
    }

    static final class UnrepresentableNameException extends RuntimeException {

        UnrepresentableNameException(String reason) {
            super(reason);
        }
    }
}
