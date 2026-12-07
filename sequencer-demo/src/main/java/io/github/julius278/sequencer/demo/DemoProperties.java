package io.github.julius278.sequencer.demo;

import java.math.BigInteger;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param enabled        enables /api/demo (sign transactions with development keys, advance chain time)
 * @param chainId        chain id used to sign transactions
 * @param gasPrice       gas price for transactions (wei)
 * @param gasLimit       gas limit for transactions
 * @param accounts       named development accounts
 * @param deploymentFile written by npm run deploy:demo (contract addresses and demo products)
 */
@ConfigurationProperties("sequencer.demo")
public record DemoProperties(
		@DefaultValue("false") boolean enabled,
		@DefaultValue("31337") long chainId,
		@DefaultValue("10000000000") BigInteger gasPrice,
		@DefaultValue("12000000") BigInteger gasLimit,
		List<Account> accounts,
		@DefaultValue("target/demo-deployment.json") String deploymentFile) {

	public List<Account> accounts() {
		return accounts == null ? List.of() : accounts;
	}

	public record Account(String name, String privateKey) {
	}
}
