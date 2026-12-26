package io.github.yafet01.paymentledger.ledger;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.github.yafet01.paymentledger.SelfClient;
import io.github.yafet01.paymentledger.SharedKey;

import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;

/** The only way the ledger learns anything from the provider, apart from callbacks. */
@Component
class ProviderClient {

	record Reply(ProviderStatus status, long amount) {
	}

	record Statement(long balance, List<Line> lines) {

		record Line(UUID txId, UUID reference, long amount, long fee) {
		}

	}

	private static final Reply NO_ANSWER = new Reply(ProviderStatus.NO_ANSWER, 0);

	private final SelfClient client;

	private final SharedKey key;

	ProviderClient(SelfClient client, SharedKey key) {
		this.client = client;
		this.key = key;
	}

	/** Safe to repeat: the provider knows a payment by our reference. */
	Reply collect(Payment p) {
		try {
			return client.http()
				.post()
				.uri(client.url("/provider/collections"))
				.header("X-Signature", key.sign(p.id().toString()))
				.body(Map.of("account", p.sandboxId(), "reference", p.id(), "payer", p.payer(), "amount", p.amount()))
				.retrieve()
				.body(Reply.class);
		}
		catch (RestClientException e) {
			return NO_ANSWER;
		}
	}

	Reply status(Payment p) {
		try {
			return client.http()
				.get()
				.uri(client.url("/provider/collections/" + p.id()))
				.header("X-Signature", key.sign(p.id().toString()))
				.retrieve()
				.body(Reply.class);
		}
		catch (HttpClientErrorException.NotFound e) {
			return new Reply(ProviderStatus.NOT_FOUND, 0);
		}
		catch (RestClientException e) {
			return NO_ANSWER;
		}
	}

	Statement statement(UUID sandbox) {
		return client.http()
			.get()
			.uri(client.url("/provider/accounts/" + sandbox + "/statement"))
			.retrieve()
			.body(Statement.class);
	}

}
