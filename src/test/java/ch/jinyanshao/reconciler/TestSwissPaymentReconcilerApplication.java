package ch.jinyanshao.reconciler;

import org.springframework.boot.SpringApplication;

public class TestSwissPaymentReconcilerApplication {

	public static void main(String[] args) {
		SpringApplication.from(SwissPaymentReconcilerApplication::main).with(TestcontainersConfiguration.class).run(args);
	}

}
