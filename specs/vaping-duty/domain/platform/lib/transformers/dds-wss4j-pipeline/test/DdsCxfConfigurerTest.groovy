import org.apache.cxf.endpoint.Client
import org.apache.cxf.endpoint.Server
import org.apache.cxf.frontend.AbstractWSDLBasedEndpointFactory
import org.apache.cxf.interceptor.Interceptor
import org.apache.cxf.message.Message
import org.apache.cxf.ws.security.wss4j.WSS4JOutInterceptor

import org.junit.jupiter.api.Test

import static org.junit.jupiter.api.Assertions.*
import static org.mockito.Mockito.*

class DdsCxfConfigurerTest {

    @Test
    void 'configureClient adds exactly one WSS4JOutInterceptor to the client'() {
        def configurer = new DdsCxfConfigurer()
        def client = mock(Client.class)
        List<Interceptor<? extends Message>> outInterceptors = new ArrayList<>()
        when(client.getOutInterceptors()).thenReturn(outInterceptors)

        configurer.configureClient(client)

        assertEquals(1, outInterceptors.size())
        assertTrue(outInterceptors[0] instanceof WSS4JOutInterceptor)
    }

    @Test
    void 'configure and configureServer are no-ops'() {
        def configurer = new DdsCxfConfigurer()

        // Explicit cast - Groovy can't otherwise pick between
        // assertDoesNotThrow(Executable) and assertDoesNotThrow(ThrowingSupplier).
        assertDoesNotThrow({ configurer.configure(mock(AbstractWSDLBasedEndpointFactory.class)) } as org.junit.jupiter.api.function.Executable)
        assertDoesNotThrow({ configurer.configureServer(mock(Server.class)) } as org.junit.jupiter.api.function.Executable)
    }
}
