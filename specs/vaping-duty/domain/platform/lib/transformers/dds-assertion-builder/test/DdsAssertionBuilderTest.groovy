import org.junit.jupiter.api.Test
import org.junit.jupiter.api.BeforeAll

import org.opensaml.core.config.InitializationService
import org.opensaml.core.xml.config.XMLObjectProviderRegistrySupport
import org.opensaml.saml.saml2.core.Assertion
import org.opensaml.security.credential.BasicCredential
import org.opensaml.security.x509.BasicX509Credential
import org.opensaml.xmlsec.signature.support.SignatureValidator
import org.opensaml.xmlsec.signature.support.SignatureException

import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.time.Instant

import static org.junit.jupiter.api.Assertions.*

/**
 * Keys mounted read-only from specs/vaping-duty/mocks/dds/keys - the same
 * POC test keypair the real DDS mock trusts, so these tests exercise the
 * exact signing path used at runtime.
 */
class DdsAssertionBuilderTest {

    static final String KEY_PATH = System.getenv().getOrDefault('DDS_TEST_KEY_PATH', '/dds/keys/dds-client-signing.key')
    static final String CERT_PATH = System.getenv().getOrDefault('DDS_TEST_CERT_PATH', '/dds/keys/dds-client-signing.crt')
    static final String ISSUER = 'https://domain-api.poc/dds-client'

    @BeforeAll
    static void initOpenSaml() {
        InitializationService.initialize()
    }

    private static X509Certificate loadTrustedCert() {
        new File(CERT_PATH).withInputStream {
            CertificateFactory.getInstance('X.509').generateCertificate(it)
        } as X509Certificate
    }

    private static Assertion reparse(org.w3c.dom.Element element) {
        XMLObjectProviderRegistrySupport.getUnmarshallerFactory()
                .getUnmarshaller(element).unmarshall(element) as Assertion
    }

    @Test
    void 'buildSignedAssertion produces an assertion with a valid signature'() {
        def element = DdsAssertionBuilder.buildSignedAssertion(ISSUER, KEY_PATH, CERT_PATH)
        def assertion = reparse(element)

        assertNotNull(assertion.signature)
        // Does not throw if the signature genuinely verifies against the trusted cert.
        SignatureValidator.validate(assertion.signature, new BasicX509Credential(loadTrustedCert()))
    }

    @Test
    void 'buildSignedAssertion sets the given issuer'() {
        def element = DdsAssertionBuilder.buildSignedAssertion(ISSUER, KEY_PATH, CERT_PATH)
        def assertion = reparse(element)

        assertEquals(ISSUER, assertion.issuer.value)
    }

    @Test
    void 'buildSignedAssertion sets a conditions window bracketing now'() {
        def element = DdsAssertionBuilder.buildSignedAssertion(ISSUER, KEY_PATH, CERT_PATH)
        def assertion = reparse(element)

        def now = Instant.now()
        assertTrue(assertion.conditions.notBefore.isBefore(now) || assertion.conditions.notBefore == now)
        assertTrue(assertion.conditions.notOnOrAfter.isAfter(now))
    }

    @Test
    void 'buildSignedAssertion honours a custom validity window'() {
        def element = DdsAssertionBuilder.buildSignedAssertion(ISSUER, KEY_PATH, CERT_PATH, 30)
        def assertion = reparse(element)

        def maxExpected = Instant.now().plusSeconds(35)
        assertTrue(assertion.conditions.notOnOrAfter.isBefore(maxExpected))
    }

    @Test
    void 'signature does not verify against an unrelated public key'() {
        def element = DdsAssertionBuilder.buildSignedAssertion(ISSUER, KEY_PATH, CERT_PATH)
        def assertion = reparse(element)

        // A freshly generated, unrelated keypair - proves this is a real
        // cryptographic check, not just "is a ds:Signature element present".
        def keyGen = java.security.KeyPairGenerator.getInstance('RSA')
        keyGen.initialize(2048)
        def unrelatedPublicKey = keyGen.generateKeyPair().public

        assertThrows(SignatureException.class, {
            SignatureValidator.validate(assertion.signature, new BasicCredential(unrelatedPublicKey))
        })
    }

    @Test
    void 'wrapInWsseSecurity produces a wsse:Security element wrapping the assertion'() {
        def assertionEl = DdsAssertionBuilder.buildSignedAssertion(ISSUER, KEY_PATH, CERT_PATH)
        def security = DdsAssertionBuilder.wrapInWsseSecurity(assertionEl)

        assertEquals('Security', security.localName)
        assertEquals('http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd', security.namespaceURI)
        assertEquals(1, security.childNodes.length)
        assertEquals('Assertion', security.childNodes.item(0).localName)
    }

    @Test
    void 'buildSignedSecurityHeader builds and wraps in one call, surviving serialization like it would on the wire'() {
        def security = DdsAssertionBuilder.buildSignedSecurityHeader(ISSUER, KEY_PATH, CERT_PATH)
        assertEquals('Security', security.localName)

        // wrapInWsseSecurity uses DOM importNode, which (per the DOM spec)
        // does not preserve an attribute's "ID-ness" - only relevant here,
        // in-memory. On the real wire this element is serialized to bytes
        // and freshly re-parsed by the mock, which is what actually matters
        // and what this test should verify: round-tripping through bytes,
        // not poking at the still-attached in-memory DOM node.
        def securityXml = elementToString(security)
        def reparsedSecurity = parseXml(securityXml).documentElement
        def assertionEl = reparsedSecurity.childNodes.item(0) as org.w3c.dom.Element

        def assertion = reparse(assertionEl)
        assertEquals(ISSUER, assertion.issuer.value)
        SignatureValidator.validate(assertion.signature, new BasicX509Credential(loadTrustedCert()))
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
