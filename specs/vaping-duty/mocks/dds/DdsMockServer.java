///usr/bin/env jbang "$0" "$@" ; exit $?
//DEPS org.opensaml:opensaml-core:4.3.2
//DEPS org.opensaml:opensaml-saml-api:4.3.2
//DEPS org.opensaml:opensaml-saml-impl:4.3.2
//DEPS org.opensaml:opensaml-security-api:4.3.2
//DEPS org.opensaml:opensaml-security-impl:4.3.2
//DEPS org.opensaml:opensaml-xmlsec-api:4.3.2
//DEPS org.opensaml:opensaml-xmlsec-impl:4.3.2

/**
 * Duty Deferment Service (DDS) - POC SOAP mock.
 *
 * A standalone SOAP 1.1 mock backend, deliberately NOT built with WireMock,
 * because WireMock can only pattern-match the request body/headers - it
 * can't decode or cryptographically verify a WS-Security SAML assertion.
 *
 * This mock does genuine verification using the same OpenSAML APIs the
 * Camel side uses to build the assertion:
 *   - unmarshals the <saml2:Assertion> found inside <wsse:Security>
 *   - verifies its XML signature against the POC's trusted test certificate
 *   - checks the Conditions (NotBefore/NotOnOrAfter) and Issuer
 *
 * It deliberately does NOT use Apache CXF or WSS4J - just plain JDK
 * HttpServer + DOM + OpenSAML - to keep this side of the stack light,
 * and to prove the wire format is correct independent of which Camel-side
 * mechanism produced it (WSS4J's SAML action pipeline, or a hand-built
 * wsse:Security header).
 *
 * Run with: jbang DdsMockServer.java
 * Env vars:
 *   DDS_PORT            (default 8080)
 *   DDS_TRUST_CERT      path to the trusted signing certificate (default /keys/dds-client-signing.crt)
 *   DDS_EXPECTED_ISSUER (default https://domain-api.poc/dds-client)
 */

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import org.opensaml.core.config.InitializationService;
import org.opensaml.core.xml.config.XMLObjectProviderRegistrySupport;
import org.opensaml.saml.saml2.core.Assertion;
import org.opensaml.saml.saml2.core.Conditions;
import org.opensaml.security.x509.BasicX509Credential;
import org.opensaml.xmlsec.signature.support.SignatureValidator;
import org.opensaml.xmlsec.signature.support.SignatureException;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import java.io.ByteArrayInputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Instant;

public class DdsMockServer {

    private static final String SOAP_NS = "http://schemas.xmlsoap.org/soap/envelope/";
    private static final String WSSE_NS = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd";
    private static final String TNS = "http://domain-apis.poc/dds/v1";

    private static X509Certificate trustedCert;
    private static String expectedIssuer;

    public static void main(String[] args) throws Exception {
        InitializationService.initialize();

        int port = Integer.parseInt(System.getenv().getOrDefault("DDS_PORT", "8080"));
        String certPath = System.getenv().getOrDefault("DDS_TRUST_CERT", "/keys/dds-client-signing.crt");
        expectedIssuer = System.getenv().getOrDefault("DDS_EXPECTED_ISSUER", "https://domain-api.poc/dds-client");

        try (FileInputStream fis = new FileInputStream(certPath)) {
            trustedCert = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(fis);
        }
        log("Trusted signing cert loaded: " + trustedCert.getSubjectX500Principal());

        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.createContext("/dds", DdsMockServer::handle);
        server.createContext("/health", ex -> respondPlain(ex, 200, "OK"));
        server.setExecutor(null);
        server.start();
        log("DDS mock listening on :" + port + " (expecting issuer=" + expectedIssuer + ")");
    }

    private static void handle(HttpExchange exchange) throws IOException {
        try {
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                respondFault(exchange, "Client", "Only POST is supported");
                return;
            }

            byte[] requestBytes = exchange.getRequestBody().readAllBytes();
            String soapAction = firstHeader(exchange, "SOAPAction");
            log("Received request, SOAPAction=" + soapAction + ", bytes=" + requestBytes.length);

            Document doc = parseXml(requestBytes);

            Element assertionEl = findAssertionElement(doc);
            if (assertionEl == null) {
                respondFault(exchange, "Client", "Missing WS-Security SAML assertion in SOAP header");
                return;
            }

            Assertion assertion;
            try {
                assertion = (Assertion) XMLObjectProviderRegistrySupport.getUnmarshallerFactory()
                        .getUnmarshaller(assertionEl).unmarshall(assertionEl);
            } catch (Exception e) {
                respondFault(exchange, "Client", "Could not parse SAML assertion: " + e.getMessage());
                return;
            }

            String validationError = validateAssertion(assertion);
            if (validationError != null) {
                log("Assertion validation FAILED: " + validationError);
                respondFault(exchange, "Client", validationError);
                return;
            }
            log("Assertion validation PASSED (issuer=" + assertion.getIssuer().getValue() + ")");

            Element requestBodyEl = findOperationElement(doc);
            if (requestBodyEl == null) {
                respondFault(exchange, "Client", "Unrecognised or missing SOAP body");
                return;
            }

            String operation = requestBodyEl.getLocalName();
            String responseXml = switch (operation) {
                case "CheckDutyDefermentAccountRequest" -> handleCheckDutyDefermentAccount(requestBodyEl);
                case "GetDutyDefermentLimitRequest" -> handleGetDutyDefermentLimit(requestBodyEl);
                default -> null;
            };

            if (responseXml == null) {
                respondFault(exchange, "Client", "Unsupported operation: " + operation);
                return;
            }

            respondXml(exchange, 200, responseXml);
        } catch (Exception e) {
            log("Unhandled error: " + e);
            respondFault(exchange, "Server", "Internal mock error: " + e.getMessage());
        }
    }

    // =========================================================================
    // WS-Security / SAML verification
    // =========================================================================

    /** Returns null if valid, otherwise a human-readable reason it was rejected. */
    private static String validateAssertion(Assertion assertion) {
        if (assertion.getSignature() == null) {
            return "Assertion is not signed";
        }
        try {
            SignatureValidator.validate(assertion.getSignature(), new BasicX509Credential(trustedCert));
        } catch (SignatureException e) {
            return "Signature verification failed: " + e.getMessage();
        }

        Conditions conditions = assertion.getConditions();
        if (conditions == null) {
            return "Assertion has no Conditions";
        }
        Instant now = Instant.now();
        Instant skewTolerance = now.plusSeconds(30);
        Instant skewToleranceBack = now.minusSeconds(30);
        if (conditions.getNotBefore() != null && conditions.getNotBefore().isAfter(skewTolerance)) {
            return "Assertion not yet valid (NotBefore=" + conditions.getNotBefore() + ")";
        }
        if (conditions.getNotOnOrAfter() != null && conditions.getNotOnOrAfter().isBefore(skewToleranceBack)) {
            return "Assertion has expired (NotOnOrAfter=" + conditions.getNotOnOrAfter() + ")";
        }

        if (assertion.getIssuer() == null || !expectedIssuer.equals(assertion.getIssuer().getValue())) {
            return "Unexpected issuer: " + (assertion.getIssuer() == null ? "null" : assertion.getIssuer().getValue());
        }

        return null;
    }

    private static Element findAssertionElement(Document doc) {
        NodeList securityNodes = doc.getElementsByTagNameNS(WSSE_NS, "Security");
        if (securityNodes.getLength() == 0) {
            return null;
        }
        Element security = (Element) securityNodes.item(0);
        NodeList children = security.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element el && "Assertion".equals(el.getLocalName())) {
                return el;
            }
        }
        return null;
    }

    private static Element findOperationElement(Document doc) {
        NodeList bodyNodes = doc.getElementsByTagNameNS(SOAP_NS, "Body");
        if (bodyNodes.getLength() == 0) {
            return null;
        }
        Element body = (Element) bodyNodes.item(0);
        NodeList children = body.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element el) {
                return el;
            }
        }
        return null;
    }

    // =========================================================================
    // Business logic (canned POC data, keyed on vpdApprovalNumber)
    // =========================================================================

    private static String textOf(Element parent, String localName) {
        NodeList nodes = parent.getElementsByTagNameNS(TNS, localName);
        return nodes.getLength() > 0 ? nodes.item(0).getTextContent() : null;
    }

    // Any syntactically valid VPD approval number (matches the project's own
    // documented VPD[0-9]{6} pattern) is a "known" account - not just one
    // hardcoded fixture. This lets tests exercise many distinct accounts and
    // verify the exact value that reaches this mock for each one, rather
    // than only being able to distinguish "the one magic ID" from "anything
    // else", which can't catch a request carrying the wrong ID if that ID
    // also happens to be "known".
    private static boolean isKnownApproval(String vpdApprovalNumber) {
        return vpdApprovalNumber != null && vpdApprovalNumber.matches("VPD\\d{6}");
    }

    // Deterministic per-account limit derived from the approval number's own
    // numeric suffix, in the range 10,000.00 - 99,999.00.
    private static BigDecimal limitFor(String vpdApprovalNumber) {
        long suffix = Long.parseLong(vpdApprovalNumber.substring(3));
        long pounds = 10_000 + (suffix % 90_000);
        return new BigDecimal(pounds).setScale(2);
    }

    // Deterministic "amount already drawn down" (0.00 - 19,999.00), so
    // available = limit - drawn, floored at zero.
    private static BigDecimal availableFor(BigDecimal limit, String vpdApprovalNumber) {
        long suffix = Long.parseLong(vpdApprovalNumber.substring(3));
        BigDecimal drawn = new BigDecimal(suffix % 20_000).setScale(2);
        BigDecimal available = limit.subtract(drawn);
        return available.max(BigDecimal.ZERO).setScale(2);
    }

    private static String handleCheckDutyDefermentAccount(Element request) {
        String vpdApprovalNumber = textOf(request, "vpdApprovalNumber");
        String dutyAmountStr = textOf(request, "dutyAmount");
        BigDecimal dutyAmount = dutyAmountStr != null ? new BigDecimal(dutyAmountStr) : BigDecimal.ZERO;

        boolean known = isKnownApproval(vpdApprovalNumber);
        BigDecimal limit = known ? limitFor(vpdApprovalNumber) : BigDecimal.ZERO;
        boolean eligible = known && dutyAmount.compareTo(limit) <= 0;

        return soapEnvelope("""
            <tns:CheckDutyDefermentAccountResponse xmlns:tns="%s">
              <tns:eligible>%s</tns:eligible>
              <tns:accountStatus>%s</tns:accountStatus>
              <tns:limit>%s</tns:limit>
              <tns:currency>GBP</tns:currency>
              %s
            </tns:CheckDutyDefermentAccountResponse>
            """.formatted(
                TNS,
                eligible,
                known ? "ACTIVE" : "UNKNOWN",
                limit,
                known ? "" : "<tns:reason>Duty deferment account not found</tns:reason>"
        ));
    }

    private static String handleGetDutyDefermentLimit(Element request) {
        String vpdApprovalNumber = textOf(request, "vpdApprovalNumber");
        boolean known = isKnownApproval(vpdApprovalNumber);
        BigDecimal limit = known ? limitFor(vpdApprovalNumber) : BigDecimal.ZERO;
        BigDecimal available = known ? availableFor(limit, vpdApprovalNumber) : BigDecimal.ZERO;

        return soapEnvelope("""
            <tns:GetDutyDefermentLimitResponse xmlns:tns="%s">
              <tns:limit>%s</tns:limit>
              <tns:available>%s</tns:available>
              <tns:currency>GBP</tns:currency>
            </tns:GetDutyDefermentLimitResponse>
            """.formatted(TNS, limit, available));
    }

    // =========================================================================
    // HTTP / XML plumbing
    // =========================================================================

    private static Document parseXml(byte[] bytes) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        // Mitigate XXE - this mock has no need to resolve external entities.
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        DocumentBuilder builder = factory.newDocumentBuilder();
        return builder.parse(new InputSource(new ByteArrayInputStream(bytes)));
    }

    private static String soapEnvelope(String bodyContent) {
        return """
            <?xml version="1.0" encoding="UTF-8"?>
            <soap:Envelope xmlns:soap="%s">
              <soap:Body>
            %s
              </soap:Body>
            </soap:Envelope>
            """.formatted(SOAP_NS, bodyContent.indent(4));
    }

    private static String soapFault(String faultcode, String faultstring) {
        return """
            <?xml version="1.0" encoding="UTF-8"?>
            <soap:Envelope xmlns:soap="%s">
              <soap:Body>
                <soap:Fault>
                  <faultcode>%s</faultcode>
                  <faultstring>%s</faultstring>
                </soap:Fault>
              </soap:Body>
            </soap:Envelope>
            """.formatted(SOAP_NS, faultcode, escapeXml(faultstring));
    }

    private static String escapeXml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static String firstHeader(HttpExchange exchange, String name) {
        var values = exchange.getRequestHeaders().get(name);
        return values == null || values.isEmpty() ? null : values.get(0);
    }

    private static void respondXml(HttpExchange exchange, int status, String xml) throws IOException {
        byte[] bytes = xml.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "text/xml; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static void respondFault(HttpExchange exchange, String faultcode, String faultstring) throws IOException {
        respondXml(exchange, 500, soapFault(faultcode, faultstring));
    }

    private static void respondPlain(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static void log(String message) {
        System.out.println("[dds-mock] " + message);
    }
}
