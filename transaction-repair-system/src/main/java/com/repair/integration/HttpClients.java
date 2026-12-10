package com.repair.integration;

import com.repair.config.IntegrationProperties;
import org.springframework.core.env.Environment;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * Builds RestClients with explicit timeouts. When no external URL is configured the
 * clients point at the mock systems served by this application, whose port is only
 * known once the web server has started, so the base URL is resolved lazily.
 */
@Component
public class HttpClients {

    private final IntegrationProperties props;
    private final Environment environment;

    public HttpClients(IntegrationProperties props, Environment environment) {
        this.props = props;
        this.environment = environment;
    }

    public RestClient codeService() {
        return build(props.codeServiceBaseUrl());
    }

    public RestClient downstream() {
        return build(props.downstreamBaseUrl());
    }

    private RestClient build(String configuredUrl) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(props.connectTimeoutMs());
        factory.setReadTimeout(props.readTimeoutMs());
        return RestClient.builder()
                .baseUrl(resolve(configuredUrl))
                .requestFactory(factory)
                .build();
    }

    private String resolve(String configuredUrl) {
        if (configuredUrl != null && !configuredUrl.isBlank()) {
            return configuredUrl;
        }
        String port = environment.getProperty("local.server.port", environment.getProperty("server.port", "8080"));
        return "http://localhost:" + port;
    }
}
