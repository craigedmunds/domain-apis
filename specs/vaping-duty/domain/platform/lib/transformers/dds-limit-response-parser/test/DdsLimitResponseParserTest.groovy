import org.apache.camel.component.cxf.common.CxfPayload
import org.junit.jupiter.api.Test

import javax.xml.parsers.DocumentBuilderFactory

import static org.junit.jupiter.api.Assertions.*

class DdsLimitResponseParserTest {

    private static final String NS = 'http://domain-apis.poc/dds/v1'

    private static CxfPayload responseWith(Map fields) {
        def doc = DocumentBuilderFactory.newInstance().tap { namespaceAware = true }
                .newDocumentBuilder().newDocument()
        def response = doc.createElementNS(NS, 'tns:GetDutyDefermentLimitResponse')
        doc.appendChild(response)
        fields.each { name, value ->
            def el = doc.createElementNS(NS, "tns:${name}")
            el.textContent = value as String
            response.appendChild(el)
        }
        return new CxfPayload([], [response])
    }

    @Test
    void 'parse extracts limit, available and currency'() {
        def payload = responseWith(limit: '50000.00', available: '37654.33', currency: 'GBP')

        def result = DdsLimitResponseParser.parse(payload)

        assertEquals('50000.00', result.limit)
        assertEquals('37654.33', result.available)
        assertEquals('GBP', result.currency)
    }

    @Test
    void 'parse returns null for a missing field rather than throwing'() {
        def payload = responseWith(limit: '0', available: '0')
        // no "currency" element at all

        def result = DdsLimitResponseParser.parse(payload)

        assertEquals('0', result.limit)
        assertNull(result.currency)
    }
}
