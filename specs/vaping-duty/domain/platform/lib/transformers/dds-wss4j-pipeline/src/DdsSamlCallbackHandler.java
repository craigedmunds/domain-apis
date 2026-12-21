import org.apache.wss4j.common.saml.SAMLCallback;
import org.opensaml.core.config.InitializationService;
import org.opensaml.core.xml.XMLObjectBuilderFactory;
import org.opensaml.core.xml.config.XMLObjectProviderRegistrySupport;
import org.opensaml.core.xml.util.XMLObjectSupport;
import org.opensaml.saml.common.SAMLVersion;
import org.opensaml.saml.saml2.core.Assertion;
import org.opensaml.saml.saml2.core.Conditions;
import org.opensaml.saml.saml2.core.Issuer;
import org.opensaml.saml.saml2.core.NameID;
import org.opensaml.saml.saml2.core.Subject;
import org.opensaml.security.x509.BasicX509Credential;
import org.opensaml.xmlsec.keyinfo.impl.X509KeyInfoGeneratorFactory;
import org.opensaml.xmlsec.signature.KeyInfo;
import org.opensaml.xmlsec.signature.Signature;
import org.opensaml.xmlsec.signature.support.SignatureConstants;
import org.opensaml.xmlsec.signature.support.Signer;

import javax.security.auth.callback.Callback;
import javax.security.auth.callback.CallbackHandler;
import javax.security.auth.callback.UnsupportedCallbackException;
import javax.xml.namespace.QName;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

/**
 * WS-Security SAML callback handler for the Duty Deferment Service (DDS) integration.
 *
 * This is where OpenSAML actually does the work: it builds and signs the SAML 2.0
 * Assertion directly via OpenSAML's own builder factories and signing support -
 * WSS4J's own SAML content-building is NOT used. The resulting already-signed DOM
 * Element is handed to WSS4J via SAMLCallback.setAssertionElement() with
 * setSignAssertion(false), so WSS4J's WSS4JOutInterceptor (configured with
 * action=SAMLTokenUnsigned in DdsCxfConfigurer) is responsible only for slotting
 * this pre-built assertion into the outgoing <wsse:Security> SOAP header - the
 * WS-Security envelope mechanics are WSS4J's job, the SAML semantics and signature
 * are OpenSAML's.
 *
 * Contrast with dds-getDutyDefermentLimit.kamelet.yaml, which builds the equivalent
 * signed assertion + wsse:Security header entirely inline in Groovy, without WSS4J.
 */
public class DdsSamlCallbackHandler implements CallbackHandler {

    private static final String ISSUER =
            System.getenv().getOrDefault("DDS_ISSUER", "https://domain-api.poc/dds-client");
    private static final String SIGNING_KEY_PATH =
            System.getenv().getOrDefault("DDS_CLIENT_SIGNING_KEY", "/dds/keys/dds-client-signing.key");
    private static final String SIGNING_CERT_PATH =
            System.getenv().getOrDefault("DDS_CLIENT_SIGNING_CERT", "/dds/keys/dds-client-signing.crt");

    private static volatile boolean openSamlInitialized = false;

    private static synchronized void ensureOpenSamlInitialized() throws Exception {
        if (!openSamlInitialized) {
            InitializationService.initialize();
            openSamlInitialized = true;
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T build(QName qname) {
        XMLObjectBuilderFactory factory = XMLObjectProviderRegistrySupport.getBuilderFactory();
        return (T) factory.getBuilder(qname).buildObject(qname);
    }

    @Override
    public void handle(Callback[] callbacks) throws IOException, UnsupportedCallbackException {
        for (Callback callback : callbacks) {
            if (callback instanceof SAMLCallback) {
                populate((SAMLCallback) callback);
            } else {
                throw new UnsupportedCallbackException(callback, "Unsupported callback type: " + callback);
            }
        }
    }

    private void populate(SAMLCallback callback) {
        try {
            ensureOpenSamlInitialized();

            PrivateKey privateKey = loadPrivateKey(SIGNING_KEY_PATH);
            X509Certificate certificate = loadCertificate(SIGNING_CERT_PATH);
            BasicX509Credential credential = new BasicX509Credential(certificate, privateKey);

            Assertion assertion = build(Assertion.DEFAULT_ELEMENT_NAME);
            assertion.setID("_" + UUID.randomUUID());
            assertion.setIssueInstant(Instant.now());
            assertion.setVersion(SAMLVersion.VERSION_20);

            Issuer issuer = build(Issuer.DEFAULT_ELEMENT_NAME);
            issuer.setValue(ISSUER);
            assertion.setIssuer(issuer);

            NameID nameId = build(NameID.DEFAULT_ELEMENT_NAME);
            nameId.setValue(ISSUER);
            Subject subject = build(Subject.DEFAULT_ELEMENT_NAME);
            subject.setNameID(nameId);
            assertion.setSubject(subject);

            Conditions conditions = build(Conditions.DEFAULT_ELEMENT_NAME);
            conditions.setNotBefore(Instant.now().minusSeconds(5));
            conditions.setNotOnOrAfter(Instant.now().plusSeconds(300));
            assertion.setConditions(conditions);

            Signature signature = build(Signature.DEFAULT_ELEMENT_NAME);
            signature.setSigningCredential(credential);
            signature.setSignatureAlgorithm(SignatureConstants.ALGO_ID_SIGNATURE_RSA_SHA256);
            signature.setCanonicalizationAlgorithm(SignatureConstants.ALGO_ID_C14N_EXCL_OMIT_COMMENTS);
            X509KeyInfoGeneratorFactory keyInfoFactory = new X509KeyInfoGeneratorFactory();
            keyInfoFactory.setEmitEntityCertificate(true);
            KeyInfo keyInfo = keyInfoFactory.newInstance().generate(credential);
            signature.setKeyInfo(keyInfo);
            assertion.setSignature(signature);

            XMLObjectSupport.marshall(assertion);
            Signer.signObject(assertion.getSignature());

            callback.setAssertionElement(assertion.getDOM());
            callback.setSignAssertion(false); // already signed above, by OpenSAML
        } catch (Exception e) {
            throw new RuntimeException("Failed to build signed SAML assertion via OpenSAML", e);
        }
    }

    private static PrivateKey loadPrivateKey(String path) throws Exception {
        String pem = Files.readString(Path.of(path))
                .replaceAll("-----\\w+ PRIVATE KEY-----", "")
                .replaceAll("\\s", "");
        PKCS8EncodedKeySpec spec = new PKCS8EncodedKeySpec(Base64.getDecoder().decode(pem));
        return KeyFactory.getInstance("RSA").generatePrivate(spec);
    }

    private static X509Certificate loadCertificate(String path) throws Exception {
        try (FileInputStream fis = new FileInputStream(path)) {
            return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(fis);
        }
    }
}
