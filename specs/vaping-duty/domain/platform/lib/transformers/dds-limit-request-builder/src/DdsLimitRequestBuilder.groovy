import org.apache.camel.component.cxf.common.CxfPayload
import org.apache.cxf.headers.Header

import javax.xml.namespace.QName

/**
 * Builds the signed GetDutyDefermentLimit SOAP request - the manual,
 * no-WSS4J style. A pure builder (no Camel Exchange involved) so it's
 * directly unit testable; see test/DdsLimitRequestBuilderTest.groovy.
 *
 * DdsLimitRequestProcessor.groovy is the thin Camel-specific wrapper that
 * actually gets invoked from the route (reads the header, calls this,
 * sets the exchange body) - that glue isn't unit tested, only this is.
 */
class DdsLimitRequestBuilder {

    private static final String WSSE_NS =
            'http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd'
    private static final String DDS_NS = 'http://domain-apis.poc/dds/v1'

    static CxfPayload build(String vpdApprovalNumber, String issuer, String keyPath, String certPath) {
        def security = DdsAssertionBuilder.buildSignedSecurityHeader(issuer, keyPath, certPath)

        def doc = security.ownerDocument
        def request = doc.createElementNS(DDS_NS, 'tns:GetDutyDefermentLimitRequest')
        doc.appendChild(request)
        def vpdEl = doc.createElementNS(DDS_NS, 'tns:vpdApprovalNumber')
        vpdEl.textContent = vpdApprovalNumber
        request.appendChild(vpdEl)

        def header = new Header(new QName(WSSE_NS, 'Security'), security)
        return new CxfPayload([header], [request])
    }
}
