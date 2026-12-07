package io.github.julius278.sequencer.client;

/**
 * Finds the sequencer of a product contract and asks it for the product's possible and next steps. The answer
 * is the XML document rendered on chain (IContractSequencer.evaluateXml); it is passed through unchanged.
 *
 * <p>The sequencer is resolved in this order:
 * <ol>
 * <li>the product's own {@code sequencer()} (ISequencerReference.sol),</li>
 * <li>{@code sequencerOf(product)} of the configured registry (ISequencerRegistry.sol),</li>
 * <li>the configured sequencer address,</li>
 * <li>{@code sequencer()} of the configured factory.</li>
 * </ol>
 * An explicitly given registry ({@link #sequencerOf(String, String)}) or sequencer
 * ({@link #stepsXmlFromSequencer(String, String, String, boolean)}) is used instead of this order.
 */
public class SequencerClient {

	private static final String ZERO = "0x0000000000000000000000000000000000000000";

	private final ChainCalls calls;
	private final String fallbackRegistry;
	private final String fallbackSequencer;
	private final String fallbackFactory;

	/**
	 * @param fallbackRegistry  ISequencerRegistry used for products without sequencer() (may be null)
	 * @param fallbackSequencer used for products without sequencer() (may be null)
	 * @param fallbackFactory   its sequencer() is used for products without sequencer() (may be null)
	 */
	public SequencerClient(ChainCalls calls, String fallbackRegistry, String fallbackSequencer, String fallbackFactory) {
		this.calls = calls;
		this.fallbackRegistry = fallbackRegistry;
		this.fallbackSequencer = fallbackSequencer;
		this.fallbackFactory = fallbackFactory;
	}

	/** The sequencer of the product: own sequencer(), else the configured fallbacks (see class comment). */
	public String sequencerOf(String product) {
		String sequencer = calls.address(product, "sequencer");
		if (isSet(sequencer)) {
			return sequencer;
		}
		if (notBlank(fallbackRegistry)) {
			String fromRegistry = calls.address(fallbackRegistry, "sequencerOf", product);
			if (isSet(fromRegistry)) {
				return fromRegistry;
			}
		}
		if (notBlank(fallbackSequencer)) {
			return fallbackSequencer;
		}
		if (notBlank(fallbackFactory)) {
			String fromFactory = calls.address(fallbackFactory, "sequencer");
			if (isSet(fromFactory)) {
				return fromFactory;
			}
		}
		throw new ChainException(product + " names no sequencer and none is configured "
				+ "(sequencer.registry-address, sequencer.sequencer-address or sequencer.factory-address)");
	}

	/** The sequencer the given ISequencerRegistry names for the target. */
	public String sequencerOf(String registry, String target) {
		String sequencer = calls.address(registry, "sequencerOf", target);
		if (sequencer == null) {
			throw new ChainException(registry + " is no ISequencerRegistry (sequencerOf(address) failed)");
		}
		if (!isSet(sequencer)) {
			throw new ChainException("Registry " + registry + " has no sequencer for " + target);
		}
		return sequencer;
	}

	/**
	 * @param caller      account the steps are evaluated for; null = no role check
	 * @param onlyEnabled true: only the steps the caller can execute now (filtered on chain)
	 */
	public String stepsXml(String product, String caller, boolean onlyEnabled) {
		return stepsXml(product, caller, onlyEnabled, null);
	}

	/**
	 * @param workflowId workflow to evaluate the product with (evaluateXmlWith, read-only, the product needs no
	 *                   binding in the sequencer); null or blank = the workflow bound to the product
	 */
	public String stepsXml(String product, String caller, boolean onlyEnabled, String workflowId) {
		return evaluate(sequencerOf(product), workflowId, product, caller, onlyEnabled);
	}

	/** Like {@link #stepsXml(String, String, boolean)}, with the sequencer taken from the given registry. */
	public String stepsXml(String registry, String product, String caller, boolean onlyEnabled) {
		return stepsXml(registry, product, caller, onlyEnabled, null);
	}

	/** Like {@link #stepsXml(String, String, boolean, String)}, with the sequencer taken from the given registry. */
	public String stepsXml(String registry, String product, String caller, boolean onlyEnabled, String workflowId) {
		return evaluate(sequencerOf(registry, product), workflowId, product, caller, onlyEnabled);
	}

	/**
	 * Like {@link #stepsXml(String, String, boolean)}, with an explicitly given sequencer (e.g. obtained before from
	 * a registry via the product's factory). Nothing is read from the product to find the sequencer.
	 */
	public String stepsXmlFromSequencer(String sequencer, String product, String caller, boolean onlyEnabled) {
		return stepsXmlFromSequencer(sequencer, product, caller, onlyEnabled, null);
	}

	/** Like {@link #stepsXml(String, String, boolean, String)}, with an explicitly given sequencer. */
	public String stepsXmlFromSequencer(String sequencer, String product, String caller, boolean onlyEnabled, String workflowId) {
		return evaluate(sequencer, workflowId, product, caller, onlyEnabled);
	}

	private String evaluate(String sequencer, String workflowId, String product, String caller, boolean onlyEnabled) {
		return notBlank(workflowId)
				? calls.evaluateXmlWith(sequencer, workflowId, product, callerOrZero(caller), onlyEnabled)
				: calls.evaluateXml(sequencer, product, callerOrZero(caller), onlyEnabled);
	}

	private static String callerOrZero(String caller) {
		return notBlank(caller) ? caller : ZERO;
	}

	private static boolean isSet(String address) {
		return address != null && !ZERO.equalsIgnoreCase(address);
	}

	private static boolean notBlank(String value) {
		return value != null && !value.isBlank();
	}
}
