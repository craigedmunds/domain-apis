import org.apache.camel.BindToRegistry
import org.apache.camel.Exchange
import org.apache.camel.Processor

/**
 * Thin Camel wrapper around DdsLimitRequestBuilder - reads the
 * vpdApprovalNumber header (bridged in from the kamelet's own {{ }}
 * property by a declarative setHeader step) and env-configured issuer/key
 * paths, and sets the resulting CxfPayload as the exchange body.
 *
 * Registers itself in Camel's registry (@BindToRegistry) so
 * dds-getDutyDefermentLimit.kamelet.yaml can reference it declaratively via
 * "process: { ref: ddsLimitRequestBuilder }" - no inline Groovy in the route.
 */
@BindToRegistry("ddsLimitRequestBuilder")
class DdsLimitRequestProcessor implements Processor {

    @Override
    void process(Exchange exchange) throws Exception {
        String vpdApprovalNumber = exchange.message.getHeader('vpdApprovalNumber', String)
        String issuer = System.getenv().getOrDefault('DDS_ISSUER', 'https://domain-api.poc/dds-client')
        String keyPath = System.getenv().getOrDefault('DDS_CLIENT_SIGNING_KEY', '/dds/keys/dds-client-signing.key')
        String certPath = System.getenv().getOrDefault('DDS_CLIENT_SIGNING_CERT', '/dds/keys/dds-client-signing.crt')

        exchange.message.body = DdsLimitRequestBuilder.build(vpdApprovalNumber, issuer, keyPath, certPath)
    }
}
