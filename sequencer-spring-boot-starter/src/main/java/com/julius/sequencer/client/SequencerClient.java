package com.julius.sequencer.client;

/**
 * Asks a product contract for its sequencer ({@code sequencer()}, see ISequencerReference.sol) and the
 * sequencer for the product's possible and next steps. The answer is the XML document rendered on chain
 * (IContractSequencer.evaluateXml); it is passed through unchanged.
 */
public class SequencerClient {

	private static final String ZERO = "0x0000000000000000000000000000000000000000";

	private final ChainCalls calls;
	private final String fallbackSequencer;
	private final String fallbackFactory;

	/**
	 * @param fallbackSequencer used for products without sequencer() (may be null)
	 * @param fallbackFactory   its sequencer() is used for products without sequencer() (may be null)
	 */
	public SequencerClient(ChainCalls calls, String fallbackSequencer, String fallbackFactory) {
		this.calls = calls;
		this.fallbackSequencer = fallbackSequencer;
		this.fallbackFactory = fallbackFactory;
	}

	/** The product's own sequencer(); for products without it the configured fallback. */
	public String sequencerOf(String product) {
		String sequencer = calls.address(product, "sequencer");
		if (sequencer != null && !ZERO.equals(sequencer)) {
			return sequencer;
		}
		if (notBlank(fallbackSequencer)) {
			return fallbackSequencer;
		}
		if (notBlank(fallbackFactory)) {
			String fromFactory = calls.address(fallbackFactory, "sequencer");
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
