package io.github.julius278.sequencer.autoconfigure;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Configuration of the evm-contract-sequencer starter.
 *
 * @param rpcUrl           JSON-RPC endpoint of the chain (used if the application defines no Web3j bean)
 * @param registryAddress  fallback for products without sequencer(): ISequencerRegistry.sequencerOf(product)
 * @param sequencerAddress fallback for products without sequencer(): this ContractSequencer
 * @param factoryAddress   fallback for products without sequencer(): the sequencer() of this factory
 * @param api              REST endpoints of the starter
 */
@ConfigurationProperties("sequencer")
public record SequencerProperties(
		@DefaultValue("http://127.0.0.1:8545") String rpcUrl,
		String registryAddress,
		String sequencerAddress,
		String factoryAddress,
		@DefaultValue Api api) {

	/**
	 * @param enabled         registers the REST endpoints (GET {basePath}/contracts/{product}/steps, ...)
	 * @param basePath        path prefix of the endpoints
	 * @param calldataEnabled registers POST {basePath}/calldata (encodes transactions, reads reference arguments
	 *                        with eth_call on the given contract). Off by default for security reasons:
	 *                        applications implement such an endpoint themselves (TransactionEncoder bean) or
	 *                        switch it on explicitly
	 */
	public record Api(@DefaultValue("true") boolean enabled, @DefaultValue("/api") String basePath,
			@DefaultValue("false") boolean calldataEnabled) {
	}
}
