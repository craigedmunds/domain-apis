import org.apache.camel.component.cxf.jaxws.CxfConfigurer;
import org.apache.cxf.endpoint.Client;
import org.apache.cxf.endpoint.Server;
import org.apache.cxf.frontend.AbstractWSDLBasedEndpointFactory;
import org.apache.cxf.ws.security.wss4j.WSS4JOutInterceptor;
import org.apache.wss4j.common.ConfigurationConstants;

import java.util.HashMap;
import java.util.Map;

/**
 * Attaches a WSS4JOutInterceptor to the DDS CXF client. This is Camel's extension
 * point (cxfConfigurer=#class:DdsCxfConfigurer on the cxf: endpoint) for wiring in
 * CXF interceptors that aren't exposed as plain endpoint URI properties.
 *
 * The interceptor's SAML content is supplied by DdsSamlCallbackHandler, which
 * builds and signs the assertion itself via OpenSAML - action is SAMLTokenUnsigned
 * because the assertion WSS4J receives is already signed, so WSS4J's only job is
 * to place it into the wsse:Security header.
 */
public class DdsCxfConfigurer implements CxfConfigurer {

    @Override
    public void configure(AbstractWSDLBasedEndpointFactory factory) {
        // no-op: the interceptor is attached per-client in configureClient()
    }

    @Override
    public void configureClient(Client client) {
        Map<String, Object> props = new HashMap<>();
        props.put(ConfigurationConstants.ACTION, ConfigurationConstants.SAML_TOKEN_UNSIGNED);
        props.put(ConfigurationConstants.SAML_CALLBACK_REF, new DdsSamlCallbackHandler());
        client.getOutInterceptors().add(new WSS4JOutInterceptor(props));
    }

    @Override
    public void configureServer(Server server) {
        // no-op: this endpoint is used as a producer (client) only
    }
}
