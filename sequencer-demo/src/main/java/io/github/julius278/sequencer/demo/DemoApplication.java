package io.github.julius278.sequencer.demo;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Example application. The sequencer endpoints (/api/contracts/...) come from the
 * evm-contract-sequencer-spring-boot-starter dependency; this module only adds the demo wallet
 * (/api/demo/...) and the frontend.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class DemoApplication {

	public static void main(String[] args) {
		SpringApplication.run(DemoApplication.class, args);
	}
}
