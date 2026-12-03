package com.julius.sequencer.config;

import java.math.BigInteger;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param rpcUrl           JSON-RPC endpoint of the chain
 * @param chainId          chain id used to sign transactions
 * @param factoryAddress   fallback for products without sequencer(): the factory's sequencer()
 * @param sequencerAddress fallback for products without sequencer(): this sequencer
 * @param gasPrice         gas price for transactions (wei)
 * @param gasLimit         gas limit for transactions
 * @param demo             demo mode with local development accounts (Hardhat)
 */
@ConfigurationProperties("sequencer")
public record SequencerProperties(
		@DefaultValue("http://127.0.0.1:8545") String rpcUrl,
		@DefaultValue("31337") long chainId,
		String factoryAddress,
		String sequencerAddress,
		@DefaultValue("10000000000") BigInteger gasPrice,
		@DefaultValue("12000000") BigInteger gasLimit,
		@DefaultValue Demo demo) {

	/**
	 * @param enabled        enables /api/demo (execute steps with dev keys, advance chain time)
	 * @param accounts       named development accounts
	 * @param deploymentFile written by npm run deploy:demo; provides the factory address and demo targets
	 */
	public record Demo(@DefaultValue("false") boolean enabled, List<Account> accounts,
			@DefaultValue("target/demo-deployment.json") String deploymentFile) {
		public List<Account> accounts() {
			return accounts == null ? List.of() : accounts;
		}
	}

	public record Account(String name, String privateKey) {
	}
}
