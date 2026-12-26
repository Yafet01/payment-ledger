package io.github.yafet01.paymentledger.ledger;

import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Writes journal entries. Every entry moves money between the provider float and one other account. */
@Component
class Books {

	private final JdbcClient db;

	Books(JdbcClient db) {
		this.db = db;
	}

	/** Call inside a transaction: the database refuses an entry whose postings arrive later. */
	void post(UUID sandbox, String kind, UUID payment, Long statementLine, long floatAmount, String otherAccount) {
		long entry = db.sql("""
				insert into journal_entry (sandbox_id, kind, payment_id, statement_line_id)
				values (:sandbox, :kind, :payment, :line) returning id""")
			.param("sandbox", sandbox)
			.param("kind", kind)
			.param("payment", payment)
			.param("line", statementLine)
			.query(Long.class)
			.single();
		db.sql("""
				insert into posting (sandbox_id, entry_id, account_id, amount)
				select sandbox_id, :entry, id, case code when 'provider_float' then :amount else -:amount end
				from account where sandbox_id = :sandbox and code in ('provider_float', :other)""")
			.param("entry", entry)
			.param("amount", floatAmount)
			.param("sandbox", sandbox)
			.param("other", otherAccount)
			.update();
	}

	void review(UUID sandbox, Long run, Object subject, String reason, String action, boolean needsPerson) {
		db.sql("""
				insert into review_item (sandbox_id, run_id, subject, reason, action, needs_person)
				values (?, ?, ?, ?, ?, ?) on conflict do nothing""")
			.params(sandbox, run, subject.toString(), reason, action, needsPerson)
			.update();
	}

}
