import org.opensaml.core.config.InitializationService
import org.opensaml.core.xml.config.XMLObjectProviderRegistrySupport
import org.opensaml.core.xml.util.XMLObjectSupport
import org.opensaml.saml.common.SAMLVersion
import org.opensaml.saml.saml2.core.Assertion
import org.opensaml.saml.saml2.core.Conditions
import org.opensaml.saml.saml2.core.Issuer
import org.opensaml.saml.saml2.core.NameID
import org.opensaml.saml.saml2.core.Subject
import org.opensaml.security.x509.BasicX509Credential
import org.opensaml.xmlsec.keyinfo.impl.X509KeyInfoGeneratorFactory
import org.opensaml.xmlsec.signature.Signature
import org.opensaml.xmlsec.signature.support.SignatureConstants
import org.opensaml.xmlsec.signature.support.Signer

import javax.xml.parsers.DocumentBuilderFactory
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Instant

/**
 * Builds a signed SAML 2.0 assertion with OpenSAML and wraps it in a plain
 * wsse:Security element - the manual, no-WSS4J style used by
 * dds-getDutyDefermentLimit.kamelet.yaml (via DdsLimitRequestBuilder).
 *
 * This file IS the production code Camel JBang loads at runtime (mounted
 * directly from this module's src/ into domain-api-internal) - not a
 * separate copy kept in sync by hand. See test/DdsAssertionBuilderTest.groovy
 * for its unit tests.
 */
class DdsAssertionBuilder {

    private static final String WSSE_NS =
            'http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd'

    private static volatile boolean openSamlInitialized = false

    private static synchronized void ensureOpenSamlInitialized() {
        if (!openSamlInitialized) {
            InitializationService.initialize()
            openSamlInitialized = true
        }
    }

    private static <T> T build(javax.xml.namespace.QName qname) {
        XMLObjectProviderRegistrySupport.builderFactory.getBuilder(qname).buildObject(qname) as T
    }

    /**
     * Builds and signs a SAML 2.0 assertion identifying `issuer`, valid from
     * now for `validitySeconds`, signed with the RSA private key / X.509
     * certificate at the given PEM file paths. Returns the signed assertion
     * as a DOM Element.
     */
    static org.w3c.dom.Element buildSignedAssertion(String issuer, String keyPath, String certPath,
                                                      int validitySeconds = 300) {
        ensureOpenSamlInitialized()

        def credential = loadCredential(keyPath, certPath)

        Assertion assertion = build(Assertion.DEFAULT_ELEMENT_NAME)
        assertion.ID = '_' + UUID.randomUUID()
        assertion.issueInstant = Instant.now()
        assertion.version = SAMLVersion.VERSION_20

        Issuer issuerEl = build(Issuer.DEFAULT_ELEMENT_NAME)
        issuerEl.value = issuer
        assertion.issuer = issuerEl

        NameID nameId = build(NameID.DEFAULT_ELEMENT_NAME)
        nameId.value = issuer
        Subject subject = build(Subject.DEFAULT_ELEMENT_NAME)
        subject.nameID = nameId
        assertion.subject = subject

        Conditions conditions = build(Conditions.DEFAULT_ELEMENT_NAME)
        conditions.notBefore = Instant.now().minusSeconds(5)
        conditions.notOnOrAfter = Instant.now().plusSeconds(validitySeconds)
        assertion.conditions = conditions

        Signature signature = build(Signature.DEFAULT_ELEMENT_NAME)
        signature.signingCredential = credential
        signature.signatureAlgorithm = SignatureConstants.ALGO_ID_SIGNATURE_RSA_SHA256
        signature.canonicalizationAlgorithm = SignatureConstants.ALGO_ID_C14N_EXCL_OMIT_COMMENTS
        def keyInfoFactory = new X509KeyInfoGeneratorFactory()
        keyInfoFactory.emitEntityCertificate = true
        signature.keyInfo = keyInfoFactory.newInstance().generate(credential)
        assertion.signature = signature

        XMLObjectSupport.marshall(assertion)
        Signer.signObject(assertion.signature)

        return assertion.DOM
    }

    /** Wraps an (already signed) assertion Element in a plain wsse:Security element. */
    static org.w3c.dom.Element wrapInWsseSecurity(org.w3c.dom.Element assertionElement) {
        def doc = DocumentBuilderFactory.newInstance().tap { namespaceAware = true }
                .newDocumentBuilder().newDocument()
        def security = doc.createElementNS(WSSE_NS, 'wsse:Security')
        security.appendChild(doc.importNode(assertionElement, true))
        return security
    }

    /** Convenience: build, sign, and wrap in one call - what the kamelet actually needs. */
    static org.w3c.dom.Element buildSignedSecurityHeader(String issuer, String keyPath, String certPath,
                                                           int validitySeconds = 300) {
        return wrapInWsseSecurity(buildSignedAssertion(issuer, keyPath, certPath, validitySeconds))
    }

    private static BasicX509Credential loadCredential(String keyPath, String certPath) {
        String keyPem = new File(keyPath).text
                .replaceAll('-----\\w+ PRIVATE KEY-----', '')
                .replaceAll('\\s', '')
        PrivateKey privateKey = KeyFactory.getInstance('RSA')
                .generatePrivate(new PKCS8EncodedKeySpec(Base64.decoder.decode(keyPem)))
        X509Certificate certificate = new File(certPath).withInputStream {
            CertificateFactory.getInstance('X.509').generateCertificate(it)
        } as X509Certificate
        return new BasicX509Credential(certificate, privateKey)
    }
}
