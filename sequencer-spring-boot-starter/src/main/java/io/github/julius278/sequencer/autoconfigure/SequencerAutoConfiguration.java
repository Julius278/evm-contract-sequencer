package io.github.julius278.sequencer.autoconfigure;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.http.HttpService;

import io.github.julius278.sequencer.client.ChainCalls;
import io.github.julius278.sequencer.client.SequencerClient;
import io.github.julius278.sequencer.client.TransactionEncoder;
import io.github.julius278.sequencer.web.SequencerApiExceptionHandler;
import io.github.julius278.sequencer.web.SequencerCalldataController;
import io.github.julius278.sequencer.web.SequencerController;

/**
 * Auto-configuration of the evm-contract-sequencer starter: a client that asks a product contract for its
 * sequencer and the sequencer for the XML of the product's possible steps, and the REST endpoints that pass
 * this XML through ({@code sequencer.api.enabled}, {@code sequencer.api.base-path}). The generic calldata endpoint
 * is off by default and only registered with {@code sequencer.api.calldata-enabled=true}.
 * An application-defined {@link Web3j} bean is used if present.
 */
@AutoConfiguration
@EnableConfigurationProperties(SequencerProperties.class)
public class SequencerAutoConfiguration {

	@Bean(destroyMethod = "shutdown")
	@ConditionalOnMissingBean
	public Web3j web3j(SequencerProperties properties) {
		return Web3j.build(new HttpService(properties.rpcUrl()));
	}

	@Bean
	@ConditionalOnMissingBean
	public ChainCalls sequencerChainCalls(Web3j web3j) {
		return new ChainCalls(web3j);
	}

	@Bean
	@ConditionalOnMissingBean
	public SequencerClient sequencerClient(ChainCalls calls, SequencerProperties properties) {
		return new SequencerClient(calls, properties.registryAddress(), properties.sequencerAddress(), properties.factoryAddress());
	}

	@Bean
	@ConditionalOnMissingBean
	public TransactionEncoder sequencerTransactionEncoder(ChainCalls calls) {
		return new TransactionEncoder(calls);
	}

	@Configuration(proxyBeanMethods = false)
	@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
	@ConditionalOnProperty(name = "sequencer.api.enabled", havingValue = "true", matchIfMissing = true)
	@Import({ SequencerController.class, SequencerApiExceptionHandler.class })
	static class SequencerApiConfiguration {

		@Configuration(proxyBeanMethods = false)
		@ConditionalOnProperty(name = "sequencer.api.calldata-enabled", havingValue = "true")
		@Import(SequencerCalldataController.class)
		static class SequencerCalldataConfiguration {
		}
	}
}
