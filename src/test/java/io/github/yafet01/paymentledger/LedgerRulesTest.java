package io.github.yafet01.paymentledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/** Every rule is tested with plain SQL, because the database has to hold without any help from Java. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class LedgerRulesTest {

	@Autowired
	JdbcTemplate db;

	@Autowired
	TransactionTemplate tx;

	UUID sandbox;

	@BeforeEach
	void openSandbox() {
		sandbox = newSandbox("24 hours");
	}

	@Test
	void balancedEntryIsKept() {
		post("provider_float", 5000, "merchant_payable", -5000);

		assertThat(balance("provider_float")).isEqualTo(5000);
		assertThat(balance("merchant_payable")).isEqualTo(-5000);
	}

	@Test
	void unbalancedEntryIsRefusedAndLeavesNothing() {
		assertThatThrownBy(() -> post("provider_float", 5000, "merchant_payable", -4999))
			.hasMessageContaining("does not balance");

		assertThat(count("journal_entry")).isZero();
		assertThat(count("posting")).isZero();
	}

	@Test
	void entryWithoutPostingsIsRefused() {
		assertThatThrownBy(() -> tx.executeWithoutResult(s -> newEntry())).hasMessageContaining("does not balance");
	}

	@Test
	void balancedPairCannotBeAddedToAClosedEntry() {
		long entry = post("provider_float", 5000, "merchant_payable", -5000);

		assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
			newPosting(entry, "provider_float", 100);
			newPosting(entry, "merchant_payable", -100);
		})).hasMessageContaining("is closed");
	}

	@Test
	void postingCannotUseAnotherSandboxesAccount() {
		UUID other = newSandbox("24 hours");

		assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
			long entry = newEntry();
			newPosting(entry, "provider_float", 5000);
			db.update("""
					insert into posting (sandbox_id, entry_id, account_id, amount)
					select ?, ?, id, -5000 from account where sandbox_id = ? and code = 'merchant_payable'""", sandbox,
					entry, other);
		})).hasMessageContaining("foreign key");
	}

	@ParameterizedTest
	@ValueSource(strings = { "update posting set amount = amount * 2", "update journal_entry set kind = 'fee'",
			"update account set code = 'fees'", "update sandbox set expires_at = now()", "delete from posting",
			"delete from journal_entry", "delete from account", "delete from sandbox where expires_at > now()",
			"truncate posting", "truncate sandbox cascade" })
	void historyCannotBeChanged(String sql) {
		post("provider_float", 5000, "merchant_payable", -5000);

		assertThatThrownBy(() -> db.update(sql)).hasMessageMatching("(?s).*(cannot be|has not expired).*");

		assertThat(balance("provider_float")).isEqualTo(5000);
	}

	@Test
	void expiredSandboxIsRemovedWholeAndOthersStay() {
		UUID live = sandbox;
		post("provider_float", 700, "merchant_payable", -700);
		sandbox = newSandbox("-1 hour");
		post("provider_float", 5000, "merchant_payable", -5000);

		db.update("delete from sandbox where expires_at <= now()");

		assertThat(count("account") + count("journal_entry") + count("posting")).isZero();
		sandbox = live;
		assertThat(balance("provider_float")).isEqualTo(700);
	}

	private UUID newSandbox(String lifetime) {
		UUID id = db.queryForObject("insert into sandbox (expires_at) values (now() + ?::interval) returning id",
				UUID.class, lifetime);
		db.update("""
				insert into account (sandbox_id, code)
				select ?, unnest(array['provider_float', 'merchant_payable', 'fees', 'suspense'])""", id);
		return id;
	}

	private long post(String account, long amount, String otherAccount, long otherAmount) {
		return tx.execute(s -> {
			long entry = newEntry();
			newPosting(entry, account, amount);
			newPosting(entry, otherAccount, otherAmount);
			return entry;
		});
	}

	private long newEntry() {
		return db.queryForObject("insert into journal_entry (sandbox_id, kind) values (?, 'settlement') returning id",
				Long.class, sandbox);
	}

	private void newPosting(long entry, String account, long amount) {
		db.update("""
				insert into posting (sandbox_id, entry_id, account_id, amount)
				select sandbox_id, ?, id, ? from account where sandbox_id = ? and code = ?""", entry, amount, sandbox,
				account);
	}

	private long balance(String account) {
		return db.queryForObject("""
				select coalesce(sum(amount), 0) from posting join account on account.id = account_id
				where account.sandbox_id = ? and code = ?""", Long.class, sandbox, account);
	}

	private long count(String table) {
		return db.queryForObject("select count(*) from " + table + " where sandbox_id = ?", Long.class, sandbox);
	}

}
