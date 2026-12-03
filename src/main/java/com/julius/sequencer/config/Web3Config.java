package com.julius.sequencer.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.http.HttpService;
import org.web3j.tx.gas.ContractGasProvider;
import org.web3j.tx.gas.StaticGasProvider;

@Configuration
public class Web3Config {

	@Bean
	public HttpService web3jService(SequencerProperties properties) {
		return new HttpService(properties.rpcUrl());
	}

	@Bean(destroyMethod = "shutdown")
	public Web3j web3j(HttpService web3jService) {
		return Web3j.build(web3jService);
	}

	@Bean
	public ContractGasProvider gasProvider(SequencerProperties properties) {
		return new StaticGasProvider(properties.gasPrice(), properties.gasLimit());
	}
}
