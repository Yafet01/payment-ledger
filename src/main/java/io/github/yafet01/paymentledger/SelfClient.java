package io.github.yafet01.paymentledger;

import java.net.http.HttpClient;
import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** HTTP between the ledger and the fake provider. Both live in this app, so it calls its own port. */
@Component
public class SelfClient {

	private final RestClient http;

	private final Environment env;

	SelfClient(Environment env, @Value("${demo.time-unit}") Duration unit) {
		var requests = new JdkClientHttpRequestFactory(
				HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(unit.multipliedBy(2)).build());
		requests.setReadTimeout(unit.multipliedBy(2));
		this.http = RestClient.builder().requestFactory(requests).build();
		this.env = env;
	}

	public RestClient http() {
		return http;
	}

	/** The port is only known once the server is up. */
	public String url(String path) {
		return "http://localhost:" + env.getRequiredProperty("local.server.port") + path;
	}

}
