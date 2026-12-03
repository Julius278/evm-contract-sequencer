package com.julius.sequencer.chain;

import org.springframework.stereotype.Service;

import com.julius.sequencer.config.SequencerProperties;

/**
 * Asks the sequencer of a product contract for the product's possible and next steps. The answer is the
 * XML document rendered on chain (ContractSequencer.evaluateXml); it is passed through unchanged.
 */
@Service
public class SequencerClient {

	private static final String ZERO = "0x0000000000000000000000000000000000000000";

	private final ChainCalls calls;
	private final SequencerProperties properties;

	public SequencerClient(ChainCalls calls, SequencerProperties properties) {
		this.calls = calls;
		this.properties = properties;
	}

	/**
	 * The product's own {@code sequencer()}; for products without it (e.g. an existing SDC) the
	 * configured sequencer, or the one referenced by the configured factory.
	 */
	public String sequencerOf(String product) {
		String sequencer = calls.address(product, "sequencer");
		if (sequencer != null && !ZERO.equals(sequencer)) {
			return sequencer;
		}
		if (notBlank(properties.sequencerAddress())) {
			return properties.sequencerAddress();
		}
		if (notBlank(properties.factoryAddress())) {
			String fromFactory = calls.address(properties.factoryAddress(), "sequencer");
			if (fromFactory != null) {
				return fromFactory;
			}
		}
		throw new ChainException(product + " names no sequencer and none is configured (sequencer.sequencer-address)");
	}

	/**
	 * @param caller      account the steps are evaluated for; null = no role check
	 * @param onlyEnabled true: only the steps the caller can execute now (filtered on chain)
	 */
	public String stepsXml(String product, String caller, boolean onlyEnabled) {
		return calls.evaluateXml(sequencerOf(product), product, notBlank(caller) ? caller : ZERO, onlyEnabled);
	}

	private static boolean notBlank(String value) {
		return value != null && !value.isBlank();
	}
}
