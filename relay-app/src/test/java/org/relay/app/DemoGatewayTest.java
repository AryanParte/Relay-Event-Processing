package org.relay.app;

import static org.assertj.core.api.Assertions.*;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.relay.app.operations.DemoController;
import org.relay.app.transport.DeadlineHttpClient;
import tools.jackson.databind.json.JsonMapper;

class DemoGatewayTest {
    @Test void proxyAllowlistModesAndUnreachableState() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var mode=new AtomicReference<>("HEALTHY");
        server.createContext("/api/v1/demo/mode",exchange->{
            if(exchange.getRequestMethod().equals("PUT")) mode.set(exchange.getRequestURI().getQuery().substring(6));
            var bytes=("{\"destinationId\":\"inventory\",\"mode\":\""+mode.get()+"\",\"receivedRequests\":2,\"rejectedRequests\":1,\"effectCount\":1}").getBytes();
            exchange.sendResponseHeaders(200,bytes.length);exchange.getResponseBody().write(bytes);exchange.close();
        });server.start();
        try(var http=new DeadlineHttpClient(Duration.ofMillis(100),65536)) {
            var uri=URI.create("http://127.0.0.1:"+server.getAddress().getPort());
            var gateway=new DemoController(true,uri,uri,http,new JsonMapper());
            assertThatThrownBy(()->gateway.set("other",DemoController.Mode.UNAVAILABLE)).hasMessage("Unknown local receiver");
            assertThat(gateway.set("inventory",DemoController.Mode.UNAVAILABLE).getBody().toString()).contains("UNAVAILABLE","reachable=true");
            assertThat(gateway.status().getBody().toString()).contains("mode=UNAVAILABLE","reachable=false"); // notification identity mismatch
            server.stop(0);
            assertThat(gateway.status().getBody().toString()).contains("mode unknown").doesNotContain("mode=HEALTHY");
            assertThatThrownBy(()->gateway.set("inventory",DemoController.Mode.HEALTHY)).hasMessageContaining("may already have changed");
        } finally {server.stop(0);}
    }
}
