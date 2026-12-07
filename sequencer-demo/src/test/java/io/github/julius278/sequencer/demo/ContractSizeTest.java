package io.github.julius278.sequencer.demo;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Field;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.web3j.tx.Contract;

import io.github.julius278.sequencer.demo.contracts.SettlementToken;
import io.github.julius278.sequencer.demo.contracts.SmartBond;
import io.github.julius278.sequencer.demo.contracts.SmartBondFactory;

/**
 * Size limits of the Maven-compiled product contracts (init code in the web3j wrappers). The runtime code
 * is part of the init code, so staying below the EIP-170 runtime limit here is a sufficient check.
 * Deployed code is checked by hardhat-contract-sizer (strict), test/ContractSize.test.js and the integration test.
 */
class ContractSizeTest {

	static final int EIP170_MAX_RUNTIME = 24576;

	@Test
	void productContractsAreWithinEip170() throws Exception {
		for (Class<? extends Contract> type : List.of(SmartBond.class, SmartBondFactory.class, SettlementToken.class)) {
			Field binary = type.getDeclaredField("BINARY");
			binary.setAccessible(true);
			String hex = (String) binary.get(null);
			int size = (hex.startsWith("0x") ? hex.length() - 2 : hex.length()) / 2;
			assertThat(size).as(type.getSimpleName()).isPositive().isLessThanOrEqualTo(EIP170_MAX_RUNTIME);
		}
	}
}
