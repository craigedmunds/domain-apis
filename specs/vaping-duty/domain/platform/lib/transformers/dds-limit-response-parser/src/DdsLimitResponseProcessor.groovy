import org.apache.camel.BindToRegistry
import org.apache.camel.Exchange
import org.apache.camel.Processor
import org.apache.camel.component.cxf.common.CxfPayload
import groovy.json.JsonOutput

/**
 * Thin Camel wrapper around DdsLimitResponseParser - reads the CxfPayload
 * response, parses it, stores the result as an exchange property, and sets
 * the JSON-serialized result as the body.
 *
 * Registers itself in Camel's registry (@BindToRegistry) so
 * dds-getDutyDefermentLimit.kamelet.yaml can reference it declaratively via
 * "process: { ref: ddsLimitResponseParser } " - no inline Groovy in the route.
 */
@BindToRegistry("ddsLimitResponseParser")
class DdsLimitResponseProcessor implements Processor {

    @Override
    void process(Exchange exchange) throws Exception {
        def payload = exchange.message.body as CxfPayload
        def result = DdsLimitResponseParser.parse(payload)
        exchange.setProperty('ddsLimitResponse', result)
        exchange.message.body = JsonOutput.toJson(result)
    }
}
