package org.relay.demo;

import java.util.Locale;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("relay.demo")
public record DemoServiceProperties(Role role, boolean controlsEnabled) {
    public DemoServiceProperties {
        Objects.requireNonNull(role, "relay.demo.role must identify inventory or notifications");
    }

    public enum Role {
        INVENTORY,
        NOTIFICATIONS;

        public String value() {
            return name().toLowerCase(Locale.ROOT);
        }
    }
}
