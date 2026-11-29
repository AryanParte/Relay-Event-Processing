package org.relay.app;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class RelayApplication {
    public static void main(String[] args) {
        // These properties are read when the JDK HTTP implementation initializes.
        // Relay owns retries; one transport exchange must not silently become several.
        System.setProperty("jdk.httpclient.disableRetryConnect", "true");
        System.setProperty("jdk.httpclient.enableAllMethodRetry", "false");
        System.setProperty("jdk.httpclient.redirects.retrylimit", "1");
        SpringApplication.run(RelayApplication.class, args);
    }
}
