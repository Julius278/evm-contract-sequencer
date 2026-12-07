package io.github.julius278.sequencer.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Field;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.web3j.tx.Contract;

import io.github.julius278.sequencer.contracts.ContractSequencer;
import io.github.julius278.sequencer.contracts.SequencerRegistry;
import io.github.julius278.sequencer.contracts.SequencerXmlRenderer;

/**
 * EIP-170 for the sequencer contracts compiled by Maven: the init code in the web3j wrappers contains the
 * runtime code, so staying below 24576 bytes here guarantees the deployed code does too.
 */
class ContractSizeTest {

	static final int EIP170_MAX_RUNTIME = 24576;

	@Test
	void sequencerContractsAreWithinEip170() throws Exception {
		for (Class<? extends Contract> type : List.of(ContractSequencer.class, SequencerXmlRenderer.class, SequencerRegistry.class)) {
			Field binary = type.getDeclaredField("BINARY");
			binary.setAccessible(true);
			String hex = (String) binary.get(null);
			int size = (hex.startsWith("0x") ? hex.length() - 2 : hex.length()) / 2;
			assertThat(size).as(type.getSimpleName()).isPositive().isLessThanOrEqualTo(EIP170_MAX_RUNTIME);
		}
	}
}
