import org.apache.camel.component.cxf.common.CxfPayload

/**
 * Parses the GetDutyDefermentLimit SOAP response into a plain Map. A pure
 * parser (no Camel Exchange involved) so it's directly unit testable; see
 * test/DdsLimitResponseParserTest.groovy.
 */
class DdsLimitResponseParser {

    static Map parse(CxfPayload payload) {
        def responseEl = payload.getBody()[0]

        def textOf = { String name ->
            def nodes = responseEl.getElementsByTagNameNS('*', name)
            nodes.length > 0 ? nodes.item(0).textContent : null
        }

        return [
            limit: textOf('limit'),
            available: textOf('available'),
            currency: textOf('currency')
        ]
    }
}
