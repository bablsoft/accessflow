package com.bablsoft.accessflow.apigov.internal;

import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Node;

import javax.xml.xpath.XPathExpressionException;
import javax.xml.xpath.XPathFactory;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class XmlLocalNameViewTest {

    private static Document parse(String xml) throws SecureXmlParsers.XmlParseException {
        return SecureXmlParsers.parse(xml);
    }

    private static List<Node> select(Document document, String expression) throws XPathExpressionException {
        return XmlLocalNameView.of(document).orElseThrow()
                .select(XPathFactory.newInstance().newXPath(), expression);
    }

    @Test
    void aDocumentWithoutPrefixesNeedsNoView() throws Exception {
        assertThat(XmlLocalNameView.of(parse("<user xmlns=\"urn:hr\" id=\"7\"><ssn>1</ssn></user>"))).isEmpty();
    }

    @Test
    void anUnprefixedStepSelectsThePrefixedElementOfTheOriginal() throws Exception {
        var document = parse("<s:Envelope xmlns:s=\"urn:soap\" xmlns:n=\"urn:hr\"><s:Body><n:ssn>123</n:ssn>"
                + "<n:name>Ada</n:name></s:Body></s:Envelope>");

        var selected = select(document, "//ssn");

        assertThat(selected).hasSize(1);
        assertThat(selected.getFirst().getNodeName()).isEqualTo("n:ssn");
        assertThat(selected.getFirst().getOwnerDocument()).isSameAs(document);
        assertThat(select(document, "/Envelope/Body/name")).extracting(Node::getTextContent).containsExactly("Ada");
    }

    @Test
    void aPrefixedAttributeAndATextNodeMapBackToTheOriginal() throws Exception {
        var document = parse("<a:user xmlns:a=\"urn:hr\" a:card=\"4111\" id=\"7\"><a:note><![CDATA[secret]]></a:note>"
                + "</a:user>");

        assertThat(select(document, "//user/@card")).extracting(Node::getNodeName).containsExactly("a:card");
        assertThat(select(document, "//@id")).extracting(Node::getNodeValue).containsExactly("7");
        var text = select(document, "//note/text()");
        assertThat(text).hasSize(1);
        assertThat(text.getFirst().getNodeType()).isEqualTo(Node.CDATA_SECTION_NODE);
    }

    @Test
    void namespaceDeclarationsAreNotAttributes() throws Exception {
        var document = parse("<a:user xmlns:a=\"urn:hr\" xmlns=\"urn:d\"><a:name>Ada</a:name></a:user>");

        assertThat(select(document, "//@*")).isEmpty();
    }

    @Test
    void anOnlyPrefixedAttributeIsEnoughToNeedTheView() throws Exception {
        assertThat(XmlLocalNameView.of(parse("<user x:card=\"4111\" xmlns:x=\"urn:x\"/>"))).isPresent();
    }

    @Test
    void twoPrefixedAttributesOfOneLocalNameCannotBeCopied() throws Exception {
        var document = parse("<user xmlns:a=\"urn:a\" xmlns:b=\"urn:b\" a:id=\"1\" b:id=\"2\"/>");

        assertThatThrownBy(() -> XmlLocalNameView.of(document))
                .isInstanceOf(XmlLocalNameView.UnrepresentableNameException.class);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"<a:><x>1</x></a:>", "<r><a:b:c>1</a:b:c></r>",
            "<r a:=\"1\"/>"})
    void aNameThatIsNotAPrefixAndALocalNameCannotBeCopied(String xml) throws Exception {
        var document = parse(xml);

        assertThatThrownBy(() -> XmlLocalNameView.of(document))
                .isInstanceOf(XmlLocalNameView.UnrepresentableNameException.class);
    }

    @Test
    void besideAnUnprefixedAttributeOfTheSameNameThePrefixedOneIsCopied() throws Exception {
        var document = parse("<user xmlns:a=\"urn:a\" id=\"2\" a:id=\"1\"/>");

        assertThat(select(document, "//@id")).extracting(Node::getNodeName).containsExactly("a:id");
    }

    @Test
    void aDeeplyNestedDocumentIsCopiedWithoutRecursion() throws Exception {
        var document = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument();
        var element = document.createElement("n:root");
        document.appendChild(element);
        for (var i = 0; i < 20_000; i++) {
            var child = document.createElement("n:level");
            element.appendChild(child);
            element = child;
        }
        element.setTextContent("deep");

        var view = XmlLocalNameView.of(document).orElseThrow();

        assertThat(view.select(XPathFactory.newInstance().newXPath(), "/root")).hasSize(1);
    }

    @Test
    void aDocumentWithoutARootHasNoView() throws Exception {
        var empty = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument();

        assertThat(XmlLocalNameView.of(empty)).isEmpty();
    }
}
