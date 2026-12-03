package com.julius.sequencer.chain;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Field;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.web3j.tx.Contract;

import com.julius.sequencer.contracts.ContractSequencer;
import com.julius.sequencer.contracts.SequencerXmlRenderer;
import com.julius.sequencer.contracts.SettlementToken;
import com.julius.sequencer.contracts.SmartBond;
import com.julius.sequencer.contracts.SmartBondFactory;

/**
 * EIP-3860 limit for the init code of the Maven-compiled contracts (the bytecode in the web3j wrappers,
 * i.e. what the application deploys). The EIP-170 runtime limit is checked by hardhat-contract-sizer
 * (strict) and by the deployed code checks in test/ContractSize.test.js and SmartBondLifecycleIT.
 * Init code above the runtime limit is reported as well, since the runtime code is part of it.
 */
class ContractSizeTest {

	static final int EIP170_MAX_RUNTIME = 24576;
	static final int EIP3860_MAX_INITCODE = 2 * EIP170_MAX_RUNTIME;

	@Test
	void initCodeOfAllDeployedContractsIsWithinLimits() throws Exception {
		for (Class<? extends Contract> type : List.of(ContractSequencer.class, SequencerXmlRenderer.class, SmartBond.class, SmartBondFactory.class, SettlementToken.class)) {
			Field binary = type.getDeclaredField("BINARY");
			binary.setAccessible(true);
			String hex = (String) binary.get(null);
			int size = (hex.startsWith("0x") ? hex.length() - 2 : hex.length()) / 2;
			assertThat(size).as(type.getSimpleName() + " init code").isPositive().isLessThanOrEqualTo(EIP3860_MAX_INITCODE);
			// runtime code is contained in the init code: staying below EIP-170 here is a sufficient check
			assertThat(size).as(type.getSimpleName() + " init code (contains runtime code)").isLessThanOrEqualTo(EIP170_MAX_RUNTIME);
		}
	}
}
