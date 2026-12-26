package io.github.yafet01.paymentledger.provider;

/** What the fake provider does wrong. The payer's number picks one: 256700000004 is TIMEOUT, any other is NORMAL. */
enum Behaviour {

	NORMAL, DUPLICATE, LATE, NO_CALLBACK, TIMEOUT, OUT_OF_ORDER, WRONG_AMOUNT, DECLINED, FAILED_THEN_PAID, SILENT,
	UNREACHABLE, PHANTOM, EARLY_CALLBACK;

	private static final String TEST_NUMBERS = "2567000000";

	static Behaviour of(String payer) {
		if (payer.length() == 12 && payer.startsWith(TEST_NUMBERS)) {
			int number = Integer.parseInt(payer.substring(TEST_NUMBERS.length()));
			if (number < values().length) {
				return values()[number];
			}
		}
		return NORMAL;
	}

}
