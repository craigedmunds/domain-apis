import org.apache.camel.component.cxf.common.CxfPayload
import org.apache.cxf.headers.Header

import org.opensaml.core.config.InitializationService
import org.opensaml.core.xml.config.XMLObjectProviderRegistrySupport
import org.opensaml.saml.saml2.core.Assertion
import org.opensaml.security.x509.BasicX509Credential
import org.opensaml.xmlsec.signature.support.SignatureValidator

import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

import static org.junit.jupiter.api.Assertions.*

class DdsLimitRequestBuilderTest {

    static final String KEY_PATH = System.getenv().getOrDefault('DDS_TEST_KEY_PATH', '/dds/keys/dds-client-signing.key')
    static final String CERT_PATH = System.getenv().getOrDefault('DDS_TEST_CERT_PATH', '/dds/keys/dds-client-signing.crt')
    static final String ISSUER = 'https://domain-api.poc/dds-client'

    @BeforeAll
    static void initOpenSaml() {
        InitializationService.initialize()
    }

    @Test
    void 'build produces a CxfPayload with one wsse Security header and one request body element'() {
        CxfPayload payload = DdsLimitRequestBuilder.build('VPD123456', ISSUER, KEY_PATH, CERT_PATH)

        assertEquals(1, payload.headers.size())
        Header header = payload.headers[0] as Header
        assertEquals('Security', header.name.localPart)

        assertEquals(1, payload.body.size())
        def requestEl = payload.body[0]
        assertEquals('GetDutyDefermentLimitRequest', requestEl.localName)
        assertEquals('http://domain-apis.poc/dds/v1', requestEl.namespaceURI)
    }

    @Test
    void 'build includes the given vpdApprovalNumber in the request body'() {
        CxfPayload payload = DdsLimitRequestBuilder.build('VPD999999', ISSUER, KEY_PATH, CERT_PATH)

        def requestEl = payload.body[0]
        def vpdNodes = requestEl.getElementsByTagNameNS('*', 'vpdApprovalNumber')
        assertEquals(1, vpdNodes.length)
        assertEquals('VPD999999', vpdNodes.item(0).textContent)
    }

    @Test
    void 'build embeds a genuinely signed assertion in the header, surviving serialization like it would on the wire'() {
        CxfPayload payload = DdsLimitRequestBuilder.build('VPD123456', ISSUER, KEY_PATH, CERT_PATH)

        Header header = payload.headers[0] as Header
        def securityEl = header.object as org.w3c.dom.Element

        // DOM importNode (used internally when wrapping in wsse:Security)
        // doesn't preserve attribute "ID-ness", which XML signature
        // reference resolution needs - only matters in-memory. On the real
        // wire this is serialized to bytes and freshly re-parsed by the
        // mock, so the test does the same round trip rather than poking at
        // the still-attached in-memory DOM node.
        def securityXml = elementToString(securityEl)
        def reparsedSecurity = parseXml(securityXml).documentElement
        def assertionEl = reparsedSecurity.childNodes.item(0) as org.w3c.dom.Element

        Assertion assertion = XMLObjectProviderRegistrySupport.getUnmarshallerFactory()
                .getUnmarshaller(assertionEl).unmarshall(assertionEl) as Assertion

        assertEquals(ISSUER, assertion.issuer.value)
        X509Certificate trustedCert = new File(CERT_PATH).withInputStream {
            CertificateFactory.getInstance('X.509').generateCertificate(it)
        } as X509Certificate
        SignatureValidator.validate(assertion.signature, new BasicX509Credential(trustedCert))
    }

    private static String elementToString(org.w3c.dom.Element element) {
        def transformer = javax.xml.transform.TransformerFactory.newInstance().newTransformer()
        def writer = new StringWriter()
        transformer.transform(new javax.xml.transform.dom.DOMSource(element), new javax.xml.transform.stream.StreamResult(writer))
        return writer.toString()
    }

    private static org.w3c.dom.Document parseXml(String xml) {
        def factory = javax.xml.parsers.DocumentBuilderFactory.newInstance()
        factory.namespaceAware = true
        return factory.newDocumentBuilder().parse(new org.xml.sax.InputSource(new StringReader(xml)))
    }
}
