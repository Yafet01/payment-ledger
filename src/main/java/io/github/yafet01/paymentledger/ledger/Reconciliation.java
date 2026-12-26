package io.github.yafet01.paymentledger.ledger;

import java.time.OffsetDateTime;
import java.util.UUID;

import io.github.yafet01.paymentledger.ledger.ProviderClient.Statement;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

/**
 * Compares our books with the provider's statement, which is the authority on what money moved. Every difference is
 * booked and listed, so afterwards the two balances agree. Running it again changes nothing.
 */
@RestController
class Reconciliation {

	/** A statement line whose money or fee is not fully in our books. "booked" leaves the fee out. */
	record Gap(long id, UUID providerTxId, long amount, long fee, UUID paymentId, long booked, boolean feeBooked) {
	}

	record Phantom(UUID id, long booked) {
	}

	private final JdbcClient db;

	private final TransactionTemplate tx;

	private final ProviderClient provider;

	private final PaymentRules rules;

	private final Books books;

	Reconciliation(JdbcClient db, TransactionTemplate tx, ProviderClient provider, PaymentRules rules, Books books) {
		this.db = db;
		this.tx = tx;
		this.provider = provider;
		this.rules = rules;
		this.books = books;
	}

	@PostMapping("/api/sandboxes/{sandbox}/reconciliations")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void run(@PathVariable UUID sandbox) {
		OffsetDateTime started = db.sql("select now() from sandbox where id = ? and expires_at > now()")
			.param(sandbox)
			.query(OffsetDateTime.class)
			.optional()
			.orElseThrow(Sandboxes::notFound);
		Statement statement;
		try {
			statement = provider.statement(sandbox);
		}
		catch (RestClientException e) {
			throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The provider did not send its statement.", e);
		}
		tx.executeWithoutResult(s -> reconcile(sandbox, started, statement));
	}

	private void reconcile(UUID sandbox, OffsetDateTime started, Statement statement) {
		// One run at a time. "no key" still lets callbacks for this sandbox in.
		db.sql("select id from sandbox where id = ? for no key update").param(sandbox).query(UUID.class).optional();
		long run = db.sql("""
				insert into recon_run (sandbox_id, started_at, statement_lines, provider_balance)
				values (?, ?, ?, ?) returning id""")
			.params(sandbox, started, statement.lines().size(), statement.balance())
			.query(Long.class)
			.single();
		for (var line : statement.lines()) {
			db.sql("""
					insert into statement_line (sandbox_id, provider_tx_id, reference, amount, fee)
					values (?, ?, ?, ?, ?) on conflict do nothing""")
				.params(sandbox, line.txId(), line.reference(), line.amount(), line.fee())
				.update();
		}
		db.sql("""
				select * from (
				  select l.id, l.provider_tx_id, l.amount, l.fee, p.id payment_id,
				    coalesce((select sum(o.amount) from journal_entry j
				        join posting o on o.entry_id = j.id join account a on a.id = o.account_id
				        where a.code = 'provider_float' and j.kind <> 'fee'
				        and (j.payment_id = p.id or j.statement_line_id = l.id)), 0) booked,
				    l.fee = 0 or exists (select from journal_entry j
				        where j.statement_line_id = l.id and j.kind = 'fee') fee_booked
				  from statement_line l left join payment p on p.id = l.reference and p.sandbox_id = l.sandbox_id
				  where l.sandbox_id = ?) line
				where booked <> amount or not fee_booked order by id""")
			.param(sandbox)
			.query(Gap.class)
			.list()
			.forEach(gap -> close(sandbox, run, gap));

		// Money we hold that the provider says it never collected. Newer entries may simply not be on this statement yet.
		db.sql("""
				select p.id, sum(o.amount) booked from payment p
				join journal_entry j on j.payment_id = p.id join posting o on o.entry_id = j.id
				join account a on a.id = o.account_id and a.code = 'provider_float'
				where p.sandbox_id = ? and not exists (
				    select from statement_line l where l.reference = p.id and l.sandbox_id = p.sandbox_id)
				group by p.id having sum(o.amount) <> 0 and max(j.created_at) < ?""")
			.params(sandbox, started)
			.query(Phantom.class)
			.list()
			.forEach(p -> {
				books.post(sandbox, "correction", p.id(), null, -p.booked(), "suspense");
				books.review(sandbox, run, p.id(), "not_on_statement", "Moved the amount to suspense", true);
			});

		db.sql("""
				update recon_run set ledger_balance = (select coalesce(sum(o.amount), 0) from posting o
				    join account a on a.id = o.account_id where a.sandbox_id = ? and a.code = 'provider_float')
				where id = ?""").params(sandbox, run).update();
	}

	private void close(UUID sandbox, long run, Gap gap) {
		if (gap.paymentId() == null) {
			if (gap.booked() == 0) {
				books.post(sandbox, "suspense", null, gap.id(), gap.amount(), "suspense");
				books.review(sandbox, run, gap.providerTxId(), "unexplained_money", "Held the money in suspense", true);
			}
		}
		else {
			closePayment(sandbox, run, gap);
		}
		if (!gap.feeBooked()) {
			books.post(sandbox, "fee", null, gap.id(), -gap.fee(), "fees");
		}
	}

	private void closePayment(UUID sandbox, long run, Gap gap) {
		Payment payment = rules.lock(sandbox, gap.paymentId()).orElseThrow();
		// A callback may have settled it since the query above, so look again now that we hold the row.
		long booked = db.sql("""
				select coalesce(sum(o.amount), 0) from journal_entry j join posting o on o.entry_id = j.id
				join account a on a.id = o.account_id
				where j.payment_id = ? and a.code = 'provider_float' and j.kind <> 'fee'""")
			.param(payment.id())
			.query(Long.class)
			.single();
		if (booked == gap.amount()) {
			return;
		}
		if (payment.state().isOpen() || payment.state() == Payment.State.FAILED) {
			String outcome = rules.apply(payment, ProviderStatus.SUCCESSFUL, gap.amount());
			db.sql("""
					insert into provider_event (sandbox_id, payment_id, source, status, amount, outcome)
					values (?, ?, 'statement', 'SUCCESSFUL', ?, ?)""")
				.params(sandbox, payment.id(), gap.amount(), outcome)
				.update();
			books.review(sandbox, run, payment.id(), "missed_payment", "Recorded it from the statement", false);
			return;
		}
		books.post(sandbox, "correction", payment.id(), null, gap.amount() - booked, "suspense");
		books.review(sandbox, run, payment.id(), "amount_differs", "Moved the difference to suspense", true);
	}

}
