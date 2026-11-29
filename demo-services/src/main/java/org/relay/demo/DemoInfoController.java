package org.relay.demo;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class DemoInfoController {
    private final DemoServiceProperties properties;

    public DemoInfoController(DemoServiceProperties properties) {
        this.properties = properties;
    }

    @GetMapping("/api/v1/info")
    public ServiceInfo info() {
        return new ServiceInfo(properties.role().value(), "foundation");
    }

    public record ServiceInfo(String role, String stage) {}
}
