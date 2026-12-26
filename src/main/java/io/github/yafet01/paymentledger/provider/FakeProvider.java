package io.github.yafet01.paymentledger.provider;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import io.github.yafet01.paymentledger.SharedKey;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** A mobile-money operator that misbehaves on request, but always keeps honest books of its own. */
@RestController
@RequestMapping("/provider")
class FakeProvider {

	// shortcut: one cap for everybody on money that arrives without a request; add per-address limits if it is abused
	private static final int MAX_DEPOSITS = 5000;

	record CollectionRequest(UUID account, UUID reference, String payer, long amount) {
	}

	record Reply(String status, long amount) {
	}

	record Line(UUID txId, UUID reference, long amount, long fee) {
	}

	record Statement(long balance, List<Line> lines) {
	}

	private final JdbcClient db;

	private final TransactionTemplate tx;

	private final SharedKey key;

	private final JsonMapper json;

	private final long unit;

	private final Set<UUID> turnedAway = ConcurrentHashMap.newKeySet();

	FakeProvider(JdbcClient db, TransactionTemplate tx, SharedKey key, JsonMapper json,
			@Value("${demo.time-unit}") Duration unit) {
		this.db = db;
		this.tx = tx;
		this.key = key;
		this.json = json;
		this.unit = unit.toMillis();
	}

	@PostMapping("/collections")
	Reply collect(@RequestBody CollectionRequest r, @RequestHeader("X-Signature") String signature)
			throws InterruptedException {
		check(r.reference(), signature);
		Behaviour behaviour = Behaviour.of(r.payer());
		if (behaviour == Behaviour.UNREACHABLE && turnedAway.add(r.reference())) {
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
		}
		turnedAway.remove(r.reference());
		boolean isNew = Boolean.TRUE.equals(tx.execute(s -> accept(r, behaviour)));
		if (isNew && behaviour == Behaviour.TIMEOUT) {
			Thread.sleep(unit * 3);
		}
		if (isNew && behaviour == Behaviour.EARLY_CALLBACK) {
			Thread.sleep(unit * 3 / 2);
		}
		return new Reply("PENDING", r.amount());
	}

	private boolean accept(CollectionRequest r, Behaviour behaviour) {
		long paid = behaviour == Behaviour.WRONG_AMOUNT ? r.amount() - r.amount() / 10 : r.amount();
		boolean succeeds = behaviour != Behaviour.DECLINED && behaviour != Behaviour.PHANTOM;
		long settlesAfter = behaviour == Behaviour.EARLY_CALLBACK ? 0 : 1;
		int added = db.sql("""
				insert into provider.collection (account, reference, behaviour, amount, fee, result, settles_at)
				values (?, ?, ?, ?, ?, ?, now() + ? * interval '1 ms') on conflict (reference) do nothing""")
			.params(r.account(), r.reference(), behaviour.name(), paid, paid / 100, succeeds ? "SUCCESSFUL" : "FAILED",
					settlesAfter * unit)
			.update();
		if (added == 0) {
			return false;
		}
		switch (behaviour) {
			case NORMAL, WRONG_AMOUNT, UNREACHABLE, PHANTOM -> callBack(r, "SUCCESSFUL", paid, 1);
			case EARLY_CALLBACK -> callBack(r, "SUCCESSFUL", paid, 0);
			case DECLINED -> callBack(r, "FAILED", paid, 1);
			case LATE -> callBack(r, "SUCCESSFUL", paid, 15);
			case DUPLICATE -> {
				callBack(r, "SUCCESSFUL", paid, 1);
				callBack(r, "SUCCESSFUL", paid, 1);
				callBack(r, "SUCCESSFUL", paid, 3);
			}
			case OUT_OF_ORDER -> {
				callBack(r, "SUCCESSFUL", paid, 1);
				callBack(r, "PENDING", paid, 3);
			}
			case FAILED_THEN_PAID -> {
				callBack(r, "FAILED", paid, 1);
				callBack(r, "SUCCESSFUL", paid, 4);
			}
			case NO_CALLBACK, TIMEOUT, SILENT -> {
			}
		}
		return true;
	}

	private void callBack(CollectionRequest r, String status, long amount, long after) {
		var body = new LinkedHashMap<String, Object>();
		body.put("account", r.account());
		body.put("reference", r.reference());
		body.put("status", status);
		body.put("amount", amount);
		body.put("currency", "UGX");
		db.sql("insert into provider.callback (body, send_at) values (?, now() + ? * interval '1 ms')")
			.params(json.writeValueAsString(body), after * unit)
			.update();
	}

	@GetMapping("/collections/{reference}")
	Reply status(@PathVariable UUID reference, @RequestHeader("X-Signature") String signature) {
		check(reference, signature);
		record Row(String behaviour, long amount, String status) {
		}
		Row row = db.sql("""
				select behaviour, amount, case when settles_at <= now() then result else 'PENDING' end status
				from provider.collection where reference = ?""")
			.param(reference)
			.query(Row.class)
			.optional()
			.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
		if (row.behaviour().equals(Behaviour.SILENT.name())) {
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
		}
		return new Reply(row.status(), row.amount());
	}

	/** The provider's own record of the truth. */
	@GetMapping("/accounts/{account}/statement")
	Statement statement(@PathVariable UUID account) {
		List<Line> lines = db.sql("""
				select tx_id, reference, amount, fee from provider.collection
				where account = ? and result = 'SUCCESSFUL' and settles_at <= now() order by created_at""")
			.param(account)
			.query(Line.class)
			.list();
		return new Statement(lines.stream().mapToLong(l -> l.amount() - l.fee()).sum(), lines);
	}

	/** Somebody pays the merchant directly, so the ledger never asked for this money. */
	@PostMapping("/accounts/{account}/deposits")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void deposit(@PathVariable UUID account) {
		int added = db.sql("""
				insert into provider.collection (account, behaviour, amount, fee, result, settles_at)
				select ?, 'DEPOSIT', 3000, 30, 'SUCCESSFUL', now()
				where (select count(*) from provider.collection where reference is null) < ?""")
			.params(account, MAX_DEPOSITS)
			.update();
		if (added == 0) {
			throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "The demo is full. Please try again later.");
		}
	}

	private void check(UUID reference, String signature) {
		if (!key.matches(String.valueOf(reference), signature)) {
			throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
		}
	}

}
