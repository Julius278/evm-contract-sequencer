package io.github.julius278.sequencer.abi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

class CalldataEncoderTest {

	@Test
	void encodesStaticArguments() {
		String data = CalldataEncoder.encode("transfer(address,uint256)",
				List.of("0x70997970C51812dc3A010C7d01b50e0d17dc79C8", "100"));
		assertThat(data).isEqualTo("0xa9059cbb"
				+ "00000000000000000000000070997970c51812dc3a010c7d01b50e0d17dc79c8"
				+ "0000000000000000000000000000000000000000000000000000000000000064");
	}

	@Test
	void encodesIsdcInceptTradeWithNegativePayment() {
		String data = CalldataEncoder.encode("inceptTrade(address,string,int256,int256,string)",
				List.of("0x70997970C51812dc3A010C7d01b50e0d17dc79C8", "terms", 500, "-500", "subscription"));
		assertThat(data).startsWith("0x");
		// int256 -500 in two's complement
		assertThat(data).contains("fffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffe0c");
	}

	@Test
	void checksArgumentCount() {
		assertThatThrownBy(() -> CalldataEncoder.encode("initIssuancePhase()", List.of("1")))
				.hasMessageContaining("expects 0 arguments");
	}
}
