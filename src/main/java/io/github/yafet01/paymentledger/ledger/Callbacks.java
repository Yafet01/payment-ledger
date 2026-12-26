package io.github.yafet01.paymentledger.ledger;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

import io.github.yafet01.paymentledger.SharedKey;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class Callbacks {

	record Callback(UUID account, UUID reference, ProviderStatus status, long amount, String currency) {
	}

	private final JdbcClient db;

	private final SharedKey key;

	private final JsonMapper json;

	private final PaymentRules rules;

	private final Books books;

	Callbacks(JdbcClient db, SharedKey key, JsonMapper json, PaymentRules rules, Books books) {
		this.db = db;
		this.key = key;
		this.json = json;
		this.rules = rules;
		this.books = books;
	}

	/** Storing the message and acting on it is one transaction, so a crash loses neither or both. */
	@PostMapping("/api/provider-callbacks")
	@Transactional
	public void receive(@RequestBody String body, @RequestHeader(name = "X-Signature", required = false) String signature) {
		if (!key.matches(body, signature)) {
			throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
		}
		Callback c = parse(body);
		// A sandbox that has expired has no books to update.
		if (db.sql("select 1 from sandbox where id = ?").param(c.account()).query(Integer.class).optional().isEmpty()) {
			return;
		}
		record Stored(long id, int timesReceived) {
		}
		Stored event = db.sql("""
				insert into provider_event (sandbox_id, source, status, amount, outcome, body, body_hash)
				values (?, 'callback', ?, ?, 'received', ?, ?)
				on conflict (sandbox_id, body_hash) do update set times_received = provider_event.times_received + 1
				returning id, times_received""")
			.params(c.account(), c.status().name(), c.amount(), body, hash(body))
			.query(Stored.class)
			.single();
		if (event.timesReceived() > 1) {
			return;
		}
		Payment payment = c.reference() == null ? null : rules.lock(c.account(), c.reference()).orElse(null);
		String outcome;
		if (payment == null) {
			outcome = "unknown_payment";
			books.review(c.account(), null, c.reference(), "unknown_payment", "Kept the message; nothing recorded", true);
		}
		else if (!"UGX".equals(c.currency()) || c.amount() <= 0) {
			outcome = "refused";
			books.review(c.account(), null, c.reference(), "bad_message", "Kept the message; nothing recorded", true);
		}
		else {
			outcome = rules.apply(payment, c.status(), c.amount());
		}
		db.sql("update provider_event set outcome = ?, payment_id = ? where id = ?")
			.params(outcome, payment == null ? null : payment.id(), event.id())
			.update();
	}

	private Callback parse(String body) {
		try {
			Callback c = json.readValue(body, Callback.class);
			if (c.account() != null && c.reference() != null && c.status() != null) {
				return c;
			}
		}
		catch (JacksonException e) {
			// answered below, like any other message we cannot use
		}
		throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Not a callback we understand.");
	}

	private static String hash(String body) {
		try {
			return HexFormat.of()
				.formatHex(MessageDigest.getInstance("SHA-256").digest(body.getBytes(StandardCharsets.UTF_8)));
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

}
