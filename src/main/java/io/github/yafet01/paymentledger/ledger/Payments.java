package io.github.yafet01.paymentledger.ledger;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class Payments {

	private static final int MAX_PER_SANDBOX = 100;

	record Request(Long amount, String payer) {
	}

	record Created(UUID id, String state) {
	}

	private final JdbcClient db;

	Payments(JdbcClient db) {
		this.db = db;
	}

	/** Repeating a request with the same key returns the first payment. The worker sends it to the provider. */
	@PostMapping("/api/sandboxes/{sandbox}/payments")
	@ResponseStatus(HttpStatus.ACCEPTED)
	@Transactional
	public Created create(@PathVariable UUID sandbox, @RequestHeader("Idempotency-Key") String key,
			@RequestBody Request request) {
		if (key.isBlank() || key.length() > 100) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Idempotency-Key must be 1 to 100 characters.");
		}
		if (request.amount() == null || request.amount() < 500 || request.amount() > 5_000_000) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Amount must be from UGX 500 to UGX 5,000,000.");
		}
		if (request.payer() == null || !request.payer().matches("2567\\d{8}")) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Payer must be a number like 256700000000.");
		}
		// Requests for one sandbox take turns, or several could take its last place. Counting must come after the lock.
		db.sql("select id from sandbox where id = ? and expires_at > now() for no key update")
			.param(sandbox)
			.query(UUID.class)
			.optional()
			.orElseThrow(Sandboxes::notFound);
		int used = db.sql("select count(*) from payment where sandbox_id = ?")
			.param(sandbox)
			.query(Integer.class)
			.single();

		boolean isNew = used < MAX_PER_SANDBOX && db.sql("""
				insert into payment (sandbox_id, idempotency_key, amount, payer) values (?, ?, ?, ?)
				on conflict (sandbox_id, idempotency_key) do nothing""")
			.params(sandbox, key, request.amount(), request.payer())
			.update() == 1;
		Payment payment = db
			.sql("select " + Payment.COLUMNS + " from payment where sandbox_id = ? and idempotency_key = ?")
			.params(sandbox, key)
			.query(Payment.class)
			.optional()
			.orElseThrow(() -> new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
					"A sandbox holds up to " + MAX_PER_SANDBOX + " payments."));
		if (!isNew && (payment.amount() != request.amount() || !payment.payer().equals(request.payer()))) {
			throw new ResponseStatusException(HttpStatus.CONFLICT,
					"This Idempotency-Key was already used for a different payment.");
		}
		return new Created(payment.id(), payment.state().name());
	}

}
