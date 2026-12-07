package io.github.julius278.sequencer.abi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

class EvmCallTest {

	@Test
	void parsesEvmstateNotation() {
		EvmCall call = EvmCall.parse("balanceOf(address)(uint256)");
		assertThat(call.name()).isEqualTo("balanceOf");
		assertThat(call.inputs()).containsExactly("address");
		assertThat(call.outputs()).containsExactly("uint256");
		assertThat(call.signature()).isEqualTo("balanceOf(address)");
		assertThat(call.selectorHex()).isEqualTo("0x70a08231");
		assertThat(call).hasToString("balanceOf(address)(uint256)");
	}

	@Test
	void parsesTransactionSignatureWithoutOutputs() {
		EvmCall call = EvmCall.parse("inceptTrade(address,string,int256,int256,string)");
		assertThat(call.inputs()).isEqualTo(List.of("address", "string", "int256", "int256", "string"));
		assertThat(call.outputs()).isEmpty();
	}

	@Test
	void rejectsInvalidNotation() {
		assertThatThrownBy(() -> EvmCall.parse("balanceOf")).isInstanceOf(IllegalArgumentException.class);
	}
}
