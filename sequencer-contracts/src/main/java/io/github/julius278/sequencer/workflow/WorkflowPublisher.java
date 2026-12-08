package io.github.julius278.sequencer.workflow;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

import org.web3j.abi.FunctionEncoder;
import org.web3j.abi.datatypes.DynamicArray;
import org.web3j.abi.datatypes.Function;
import org.web3j.abi.datatypes.Utf8String;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.core.DefaultBlockParameterName;
import org.web3j.protocol.core.methods.request.Transaction;
import org.web3j.protocol.core.methods.response.EthEstimateGas;
import org.web3j.protocol.core.methods.response.EthSendTransaction;
import org.web3j.protocol.core.methods.response.TransactionReceipt;
import org.web3j.tx.TransactionManager;
import org.web3j.tx.gas.ContractGasProvider;
import org.web3j.tx.response.PollingTransactionReceiptProcessor;
import org.web3j.utils.Numeric;

import io.github.julius278.sequencer.abi.CalldataEncoder;
import io.github.julius278.sequencer.abi.EvmCall;
import io.github.julius278.sequencer.contracts.ContractSequencer;
import io.github.julius278.sequencer.workflow.WorkflowDefinition.Condition;
import io.github.julius278.sequencer.workflow.WorkflowDefinition.Param;
import io.github.julius278.sequencer.workflow.WorkflowDefinition.SourceKind;
import io.github.julius278.sequencer.workflow.WorkflowDefinition.Step;

/**
 * Writes a workflow definition to a ContractSequencer with as few transactions as possible, without running
 * out of gas:
 * <ol>
 * <li>Every transaction is estimated first (eth_estimateGas). A revert, e.g. OwnableUnauthorizedAccount (not the owner), is reported with
 * its reason before anything is sent.</li>
 * <li>As long as the estimate fits into the gas budget, the complete workflow goes into one defineWorkflow
 * transaction. Otherwise each transaction takes as many of the remaining steps as fit (binary search over
 * estimates): defineWorkflow with the first steps, then addSteps. This gives the minimal number of transactions.</li>
 * <li>Each transaction is sent with the estimated gas plus {@value #GAS_MARGIN_PERCENT} % as gas limit; estimate
 * plus margin must fit into the budget. The gas limit of the {@link ContractGasProvider} is not used, only its
 * gas price.</li>
 * </ol>
 * The gas budget per transaction is {@value #MAX_BLOCK_SHARE_PERCENT} % of the current block gas limit, or
 * {@link #withMaxGasPerTransaction(BigInteger)}. Java counterpart of publishWorkflow in js/workflow.js.
 */
public class WorkflowPublisher {

	private static final System.Logger LOG = System.getLogger(WorkflowPublisher.class.getName());

	/** Safety margin on top of eth_estimateGas. */
	public static final int GAS_MARGIN_PERCENT = 20;
	/** Share of the block gas limit one publication transaction may use at most (default budget). */
	public static final int MAX_BLOCK_SHARE_PERCENT = 90;

	/** Selector of OwnableUnauthorizedAccount(address), the error of Ownable2Step's onlyOwner. */
	private static final String OWNABLE_UNAUTHORIZED = "0x118cdaa7";

	private final Web3j web3j;
	private final TransactionManager transactionManager;
	private final ContractGasProvider gasProvider;
	private BigInteger maxGasPerTransaction;
	private int maxStepsPerTransaction = Integer.MAX_VALUE;

	/**
	 * @param transactionManager of the sequencer owner
	 * @param gasProvider        only its gas price is used; gas limits come from eth_estimateGas
	 */
	public WorkflowPublisher(Web3j web3j, TransactionManager transactionManager, ContractGasProvider gasProvider) {
		this.web3j = web3j;
		this.transactionManager = transactionManager;
		this.gasProvider = gasProvider;
	}

	/** Gas budget per transaction instead of {@value #MAX_BLOCK_SHARE_PERCENT} % of the block gas limit. */
	public WorkflowPublisher withMaxGasPerTransaction(BigInteger maxGas) {
		this.maxGasPerTransaction = maxGas;
		return this;
	}

	/** Upper bound of steps per transaction (independent of gas). */
	public WorkflowPublisher withMaxStepsPerTransaction(int maxSteps) {
		this.maxStepsPerTransaction = Math.max(1, maxSteps);
		return this;
	}

	/**
	 * @param receipts           one per transaction (the first is defineWorkflow, the others addSteps)
	 * @param stepsPerTransaction number of steps in each transaction
	 */
	public record Result(String workflowId, List<TransactionReceipt> receipts, List<Integer> stepsPerTransaction) {
	}

	public Result publish(String sequencerAddress, WorkflowDefinition wf) throws Exception {
		List<ContractSequencer.StepInput> steps = new ArrayList<>();
		for (Step step : wf.steps()) {
			steps.add(toContract(wf, step));
		}
		BigInteger maxGas = maxGas();
		List<TransactionReceipt> receipts = new ArrayList<>();
		List<Integer> sizes = new ArrayList<>();
		int index = 0;
		boolean first = true;
		while (first || index < steps.size()) {
			Attempt attempt = largestFitting(sequencerAddress, wf, steps, index, first, maxGas);
			BigInteger gasLimit = withMargin(attempt.estimate());
			TransactionReceipt receipt = send(sequencerAddress, attempt.data(), gasLimit);
			LOG.log(System.Logger.Level.INFO, "Workflow ''{0}'': {1} with {2} of {3} steps, gas used {4} (limit {5})",
					wf.id(), first ? "defineWorkflow" : "addSteps", attempt.count(), steps.size(), receipt.getGasUsed(), gasLimit);
			receipts.add(receipt);
			sizes.add(attempt.count());
			index += attempt.count();
			first = false;
		}
		return new Result(wf.id(), receipts, sizes);
	}

	private record Attempt(int count, String data, BigInteger estimate) {
	}

	/**
	 * The largest number of the remaining steps that fits into the gas budget in one transaction
	 * (binary search over eth_estimateGas; greedy filling gives the minimal number of transactions).
	 */
	private Attempt largestFitting(String sequencer, WorkflowDefinition wf, List<ContractSequencer.StepInput> steps,
			int index, boolean first, BigInteger maxGas) throws Exception {
		int upper = Math.min(maxStepsPerTransaction, steps.size() - index);
		Attempt all = attempt(sequencer, wf, steps, index, upper, first);
		if (fits(all, maxGas)) {
			return all;
		}
		Attempt best = null;
		int low = 1;
		int high = upper - 1;
		while (low <= high) {
			int mid = (low + high) / 2;
			Attempt candidate = attempt(sequencer, wf, steps, index, mid, first);
			if (fits(candidate, maxGas)) {
				best = candidate;
				low = mid + 1;
			} else {
				high = mid - 1;
			}
		}
		if (best == null) {
			String function = first ? "defineWorkflow" : "addSteps";
			throw new IllegalStateException("Workflow '" + wf.id() + "': " + function + " with " + Math.min(1, upper)
					+ " step(s) needs more than the gas budget of " + maxGas + " per transaction");
		}
		return best;
	}

	/** Fits if the estimate including the safety margin stays within the budget. */
	private static boolean fits(Attempt attempt, BigInteger maxGas) {
		return attempt.estimate() != null && withMargin(attempt.estimate()).compareTo(maxGas) <= 0;
	}

	private static BigInteger withMargin(BigInteger estimate) {
		return estimate.multiply(BigInteger.valueOf(100 + GAS_MARGIN_PERCENT)).divide(BigInteger.valueOf(100));
	}

	private Attempt attempt(String sequencer, WorkflowDefinition wf, List<ContractSequencer.StepInput> steps, int index,
			int count, boolean first) throws Exception {
		List<ContractSequencer.StepInput> part = new ArrayList<>(steps.subList(index, index + count));
		Function function = first
				? new Function("defineWorkflow", List.of(toWorkflowInput(wf, part)), List.of())
				: new Function("addSteps", List.of(new Utf8String(wf.id()), new DynamicArray<>(ContractSequencer.StepInput.class, part)), List.of());
		String data = FunctionEncoder.encode(function);
		return new Attempt(count, data, estimate(sequencer, data, function.getName(), wf.id()));
	}

	private BigInteger maxGas() throws Exception {
		if (maxGasPerTransaction != null) {
			return maxGasPerTransaction;
		}
		BigInteger blockGasLimit = web3j.ethGetBlockByNumber(DefaultBlockParameterName.LATEST, false).send().getBlock().getGasLimit();
		return blockGasLimit.multiply(BigInteger.valueOf(MAX_BLOCK_SHARE_PERCENT)).divide(BigInteger.valueOf(100));
	}

	/** @return the estimate, or null if the node cannot estimate it within its limits (too much gas) */
	private BigInteger estimate(String to, String data, String function, String workflowId) throws Exception {
		EthEstimateGas response = web3j.ethEstimateGas(
				Transaction.createEthCallTransaction(transactionManager.getFromAddress(), to, data)).send();
		if (!response.hasError()) {
			return response.getAmountUsed();
		}
		String message = String.valueOf(response.getError().getMessage());
		if (message.toLowerCase().contains("revert")) {
			throw new IllegalStateException("Workflow '" + workflowId + "': " + function + " would revert: " + message
					+ customError(message, response.getError().getData()));
		}
		return null; // e.g. "gas required exceeds allowance", "Transaction ran out of gas"
	}

	/**
	 * Names the Ownable2Step error for nodes that only report the revert data (in the error data or in the
	 * message, e.g. "unrecognized custom error (return data: 0x118cdaa7...)").
	 */
	private static String customError(String message, String data) {
		if (message.contains(OWNABLE_UNAUTHORIZED) || (data != null && data.startsWith(OWNABLE_UNAUTHORIZED))) {
			return " (OwnableUnauthorizedAccount: not the owner)";
		}
		return data != null && data.startsWith("0x") && !message.contains(data) ? " (revert data " + data + ")" : "";
	}

	private TransactionReceipt send(String to, String data, BigInteger gasLimit) throws Exception {
		EthSendTransaction sent = transactionManager.sendTransaction(gasProvider.getGasPrice(), gasLimit, to, data, BigInteger.ZERO);
		if (sent.hasError()) {
			throw new IllegalStateException("Transaction rejected: " + sent.getError().getMessage());
		}
		TransactionReceipt receipt = new PollingTransactionReceiptProcessor(web3j, 1000, 600)
				.waitForTransactionReceipt(sent.getTransactionHash());
		if (!receipt.isStatusOK()) {
			throw new IllegalStateException("Transaction " + receipt.getTransactionHash() + " failed, gas used "
					+ receipt.getGasUsed() + " of " + gasLimit);
		}
		return receipt;
	}

	/** The workflow as IContractSequencer.WorkflowInput with the given steps. */
	static ContractSequencer.WorkflowInput toWorkflowInput(WorkflowDefinition wf, List<ContractSequencer.StepInput> steps) {
		List<ContractSequencer.RoleInput> roles = wf.roles().stream()
				.map(r -> new ContractSequencer.RoleInput(r.name(), toContract(r.condition()))).toList();
		return new ContractSequencer.WorkflowInput(wf.id(), wf.name(), EvmCall.parse(wf.stateCall()).selector(), wf.stateCall(),
				wf.states().stream().map(WorkflowDefinition.State::name).toList(), wf.finalStateMask(), roles, new ArrayList<>(steps));
	}

	static ContractSequencer.StepInput toContract(WorkflowDefinition wf, Step step) {
		ContractSequencer.ApiInput apiInput = toContract(step.api());
		return new ContractSequencer.StepInput(step.id(), step.label(), step.transact(), wf.fromStateMask(step),
				BigInteger.valueOf(wf.stateIndex(step.to())), wf.roleMask(step), step.optional(),
				step.params().stream().map(WorkflowPublisher::toContract).toList(),
				step.guards().stream().map(WorkflowPublisher::toContract).toList(), apiInput,
				step.calleeCall() != null ? EvmCall.parse(step.calleeCall()).selector() : new byte[4],
				step.calleeCall() != null ? step.calleeCall() : "");
	}

	/** null = no API endpoint (empty method). */
	static ContractSequencer.ApiInput toContract(WorkflowDefinition.Api api) {
		return api == null
				? new ContractSequencer.ApiInput("", "", "", List.of())
				: new ContractSequencer.ApiInput(api.method(), api.url(), api.description(),
						api.params().stream().map(WorkflowPublisher::toContract).toList());
	}

	/**
	 * Replaces the API endpoint of one step (setStepApi), e.g. after the backend endpoint got an additional
	 * required parameter. null removes the API endpoint. Estimated first, sent with estimate + margin as gas limit.
	 */
	public TransactionReceipt updateStepApi(String sequencerAddress, String workflowId, String stepId, WorkflowDefinition.Api api)
			throws Exception {
		Function function = new Function("setStepApi",
				List.of(new Utf8String(workflowId), new Utf8String(stepId), toContract(api)), List.of());
		String data = FunctionEncoder.encode(function);
		BigInteger estimate = estimate(sequencerAddress, data, "setStepApi(" + stepId + ")", workflowId);
		if (estimate == null) {
			throw new IllegalStateException("Workflow '" + workflowId + "': setStepApi(" + stepId + ") cannot be estimated");
		}
		TransactionReceipt receipt = send(sequencerAddress, data, withMargin(estimate));
		LOG.log(System.Logger.Level.INFO, "Workflow ''{0}'': API endpoint of step ''{1}'' replaced, gas used {2}",
				workflowId, stepId, receipt.getGasUsed());
		return receipt;
	}

	static ContractSequencer.Condition toContract(Condition c) {
		return new ContractSequencer.Condition(EvmCall.parse(c.call()).selector(),
				BigInteger.valueOf(c.argKind().ordinal()), c.arg(), BigInteger.valueOf(c.op().ordinal()),
				BigInteger.valueOf(c.operandKind().ordinal()), c.operand(), c.call(), c.description(), c.onCallee());
	}

	static ContractSequencer.Param toContract(Param p) {
		SourceKind kind = p.call() != null ? SourceKind.READ : Param.SELF.equals(p.constant()) ? SourceKind.SELF
				: p.constant() != null ? SourceKind.CONSTANT : SourceKind.NONE;
		byte[] selector = p.call() != null ? EvmCall.parse(p.call()).selector() : new byte[4];
		byte[] constant = kind == SourceKind.CONSTANT
				? Numeric.hexStringToByteArray(FunctionEncoder.encodeConstructor(List.of(CalldataEncoder.toType(p.type(), p.constant()))))
				: new byte[0];
		return new ContractSequencer.Param(p.type(), p.name(), p.description(), BigInteger.valueOf(kind.ordinal()), selector,
				BigInteger.valueOf(p.argKind().ordinal()), p.arg(), p.call() != null ? p.call() : "", constant, p.byReference(),
				p.required(), p.onCallee(), p.readOnly());
	}
}
