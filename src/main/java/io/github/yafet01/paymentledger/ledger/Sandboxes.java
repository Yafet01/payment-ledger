package io.github.yafet01.paymentledger.ledger;

import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** One visitor's private set of books. Its random id is the only key to it. */
@RestController
@RequestMapping("/api/sandboxes")
class Sandboxes {

	// shortcut: one cap for everybody, so a determined visitor can use it up for a day; add per-address limits if that happens
	private static final int MAX_SANDBOXES = 1000;

	private final JdbcClient db;

	Sandboxes(JdbcClient db) {
		this.db = db;
	}

	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	@Transactional
	public Map<String, UUID> open() {
		if (db.sql("select count(*) from sandbox").query(Integer.class).single() >= MAX_SANDBOXES) {
			throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "The demo is full. Please try again later.");
		}
		UUID id = db.sql("insert into sandbox default values returning id").query(UUID.class).single();
		db.sql("""
				insert into account (sandbox_id, code)
				select ?, unnest(array['provider_float', 'merchant_payable', 'fees', 'suspense'])""").param(id).update();
		return Map.of("id", id);
	}

	/** Everything the page shows, built by the database in one round trip. */
	@GetMapping(path = "/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
	String show(@PathVariable UUID id) {
		return db.sql("""
				select jsonb_build_object(
				  'expiresAt', s.expires_at,
				  'balances', (select jsonb_object_agg(code, total) from (
				      select a.code, coalesce(sum(p.amount), 0) total from account a left join posting p on p.account_id = a.id
				      where a.sandbox_id = s.id group by a.code) b),
				  'payments', coalesce((select jsonb_agg(jsonb_build_object(
				      'id', p.id, 'amount', p.amount, 'payer', p.payer, 'state', p.state, 'createdAt', p.created_at,
				      'checking', p.next_check_at is not null,
				      'events', coalesce((select jsonb_agg(jsonb_build_object('id', e.id, 'source', e.source, 'status', e.status,
				          'amount', e.amount, 'outcome', e.outcome, 'times', e.times_received, 'at', e.received_at) order by e.id)
				          from provider_event e where e.payment_id = p.id), '[]')) order by p.created_at desc)
				      from payment p where p.sandbox_id = s.id), '[]'),
				  'entries', coalesce((select jsonb_agg(jsonb_build_object('id', j.id, 'kind', j.kind, 'at', j.created_at,
				      'subject', coalesce(j.payment_id, l.provider_tx_id),
				      'postings', (select jsonb_agg(jsonb_build_object('account', a.code, 'amount', p.amount) order by p.id)
				          from posting p join account a on a.id = p.account_id where p.entry_id = j.id)) order by j.id desc)
				      from journal_entry j left join statement_line l on l.id = j.statement_line_id
				      where j.sandbox_id = s.id), '[]'),
				  'reviews', coalesce((select jsonb_agg(jsonb_build_object('id', r.id, 'subject', r.subject, 'reason', r.reason,
				      'action', r.action, 'needsPerson', r.needs_person, 'runId', r.run_id) order by r.id desc)
				      from review_item r where r.sandbox_id = s.id), '[]'),
				  'lastRun', (select jsonb_build_object('id', r.id, 'at', r.started_at, 'lines', r.statement_lines,
				      'ledgerBalance', r.ledger_balance, 'providerBalance', r.provider_balance)
				      from recon_run r where r.sandbox_id = s.id order by r.id desc limit 1))
				from sandbox s where s.id = ? and s.expires_at > now()""")
			.param(id)
			.query(String.class)
			.optional()
			.orElseThrow(Sandboxes::notFound);
	}

	@Scheduled(fixedDelayString = "PT10M")
	void removeExpired() {
		db.sql("delete from sandbox where expires_at <= now()").update();
	}

	static ResponseStatusException notFound() {
		return new ResponseStatusException(HttpStatus.NOT_FOUND, "This sandbox does not exist or has expired.");
	}

}
