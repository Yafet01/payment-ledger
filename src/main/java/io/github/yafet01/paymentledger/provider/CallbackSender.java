package io.github.yafet01.paymentledger.provider;

import io.github.yafet01.paymentledger.SelfClient;
import io.github.yafet01.paymentledger.SharedKey;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;

/** Sends each callback once and never retries, so a lost one stays lost and the ledger has to cope. */
@Component
class CallbackSender {

	private static final Logger log = LoggerFactory.getLogger(CallbackSender.class);

	private final JdbcClient db;

	private final SelfClient client;

	private final SharedKey key;

	CallbackSender(JdbcClient db, SelfClient client, SharedKey key) {
		this.db = db;
		this.client = client;
		this.key = key;
	}

	@Scheduled(fixedDelayString = "${demo.time-unit}")
	void sendDue() {
		db.sql("""
				delete from provider.callback where id in (
				    select id from provider.callback where send_at <= now() order by send_at limit 50 for update skip locked)
				returning body""").query(String.class).list().forEach(body -> {
			try {
				client.http()
					.post()
					.uri(client.url("/api/provider-callbacks"))
					.contentType(MediaType.APPLICATION_JSON)
					.header("X-Signature", key.sign(body))
					.body(body)
					.retrieve()
					.toBodilessEntity();
			}
			catch (RestClientException e) {
				log.info("Callback lost: {}", e.getMessage());
			}
		});
	}

	/** An hour longer than a sandbox lives. */
	@Scheduled(fixedDelayString = "PT10M")
	void removeOld() {
		db.sql("delete from provider.collection where created_at < now() - interval '25 hours'").update();
	}

}
