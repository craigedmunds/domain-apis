import org.apache.wss4j.common.saml.SAMLCallback
import org.opensaml.core.config.InitializationService
import org.opensaml.core.xml.config.XMLObjectProviderRegistrySupport
import org.opensaml.saml.saml2.core.Assertion
import org.opensaml.security.x509.BasicX509Credential
import org.opensaml.xmlsec.signature.support.SignatureValidator

import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

import javax.security.auth.callback.Callback
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

import static org.junit.jupiter.api.Assertions.*

/**
 * Keys mounted read-only from specs/vaping-duty/mocks/dds/keys, at the same
 * default path (/dds/keys/...) DdsSamlCallbackHandler falls back to when
 * DDS_CLIENT_SIGNING_KEY/CERT aren't set - matches the real runtime config.
 */
class DdsSamlCallbackHandlerTest {

    static final String CERT_PATH = System.getenv().getOrDefault('DDS_TEST_CERT_PATH', '/dds/keys/dds-client-signing.crt')

    @BeforeAll
    static void initOpenSaml() {
        InitializationService.initialize()
    }

    @Test
    void 'handle populates the SAMLCallback with an already-signed assertion'() {
        def handler = new DdsSamlCallbackHandler()
        def callback = new SAMLCallback()

        handler.handle([callback] as Callback[])

        assertNotNull(callback.assertionElement)
        assertFalse(callback.signAssertion, 'WSS4J must not re-sign an assertion OpenSAML already signed')
    }

    @Test
    void 'the assertion handed to WSS4J has a genuinely valid signature'() {
        def handler = new DdsSamlCallbackHandler()
        def callback = new SAMLCallback()
        handler.handle([callback] as Callback[])

        Assertion assertion = XMLObjectProviderRegistrySupport.getUnmarshallerFactory()
                .getUnmarshaller(callback.assertionElement).unmarshall(callback.assertionElement) as Assertion

        X509Certificate trustedCert = new File(CERT_PATH).withInputStream {
            CertificateFactory.getInstance('X.509').generateCertificate(it)
        } as X509Certificate
        SignatureValidator.validate(assertion.signature, new BasicX509Credential(trustedCert))
    }

    @Test
    void 'rejects an unsupported callback type'() {
        def handler = new DdsSamlCallbackHandler()
        def unsupported = new javax.security.auth.callback.NameCallback("unused")

        assertThrows(javax.security.auth.callback.UnsupportedCallbackException.class, {
            handler.handle([unsupported] as Callback[])
        })
    }
}
