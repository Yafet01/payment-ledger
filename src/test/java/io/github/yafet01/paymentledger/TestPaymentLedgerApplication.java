package io.github.yafet01.paymentledger;

import org.springframework.boot.SpringApplication;

public class TestPaymentLedgerApplication {

	public static void main(String[] args) {
		SpringApplication.from(PaymentLedgerApplication::main).with(TestcontainersConfiguration.class).run(args);
	}

}
