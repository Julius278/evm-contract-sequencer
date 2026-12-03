package com.julius.sequencer.workflow;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

import org.web3j.abi.FunctionEncoder;
import org.web3j.protocol.core.methods.response.TransactionReceipt;
import org.web3j.utils.Numeric;

import com.julius.sequencer.abi.CalldataEncoder;
import com.julius.sequencer.abi.EvmCall;
import com.julius.sequencer.contracts.ContractSequencer;
import com.julius.sequencer.workflow.WorkflowDefinition.Condition;
import com.julius.sequencer.workflow.WorkflowDefinition.Param;
import com.julius.sequencer.workflow.WorkflowDefinition.SourceKind;
import com.julius.sequencer.workflow.WorkflowDefinition.Step;

/**
 * Writes a workflow definition to a ContractSequencer: one defineWorkflow transaction with all states, roles,
 * steps, parameters and guards. Definitions too large for one block can be split: the first transaction
 * carries the first steps, the rest is appended with addSteps. Java counterpart of publishWorkflow in js/workflow.js.
 */
public final class WorkflowPublisher {

	private WorkflowPublisher() {
	}

	/**
	 * Publishes the workflow in a single transaction.
	 *
	 * @param sequencer wrapper loaded with the transaction manager of the sequencer owner
	 */
	public static List<TransactionReceipt> publish(ContractSequencer sequencer, WorkflowDefinition wf) throws Exception {
		return publish(sequencer, wf, Integer.MAX_VALUE);
	}

	/**
	 * @param maxStepsPerTransaction upper bound of steps per transaction (1 + ceil(steps / max - 1) transactions)
	 */
	public static List<TransactionReceipt> publish(ContractSequencer sequencer, WorkflowDefinition wf, int maxStepsPerTransaction)
			throws Exception {
		List<ContractSequencer.StepInput> steps = new ArrayList<>();
		for (Step step : wf.steps()) {
			steps.add(toContract(wf, step));
		}
		int chunk = Math.max(1, Math.min(maxStepsPerTransaction, Math.max(1, steps.size())));
		List<TransactionReceipt> receipts = new ArrayList<>();
		receipts.add(sequencer.defineWorkflow(toWorkflowInput(wf, steps.subList(0, Math.min(chunk, steps.size())))).send());
		for (int i = chunk; i < steps.size(); i += chunk) {
			receipts.add(sequencer.addSteps(wf.id(), new ArrayList<>(steps.subList(i, Math.min(i + chunk, steps.size())))).send());
		}
		return receipts;
	}

	/** The workflow as IContractSequencer.WorkflowInput with the given steps. */
	static ContractSequencer.WorkflowInput toWorkflowInput(WorkflowDefinition wf, List<ContractSequencer.StepInput> steps) {
		List<ContractSequencer.RoleInput> roles = wf.roles().stream()
				.map(r -> new ContractSequencer.RoleInput(r.name(), toContract(r.condition()))).toList();
		return new ContractSequencer.WorkflowInput(wf.id(), wf.name(), EvmCall.parse(wf.stateCall()).selector(), wf.stateCall(),
				wf.states().stream().map(WorkflowDefinition.State::name).toList(), wf.finalStateMask(), roles, new ArrayList<>(steps));
	}

	static ContractSequencer.StepInput toContract(WorkflowDefinition wf, Step step) {
		return new ContractSequencer.StepInput(step.id(), step.label(), step.transact(), wf.fromStateMask(step),
				BigInteger.valueOf(wf.stateIndex(step.to())), wf.roleMask(step), step.optional(),
				step.params().stream().map(WorkflowPublisher::toContract).toList(),
				step.guards().stream().map(WorkflowPublisher::toContract).toList());
	}

	static ContractSequencer.Condition toContract(Condition c) {
		return new ContractSequencer.Condition(EvmCall.parse(c.call()).selector(),
				BigInteger.valueOf(c.argKind().ordinal()), c.arg(), BigInteger.valueOf(c.op().ordinal()),
				BigInteger.valueOf(c.operandKind().ordinal()), c.operand(), c.call(), c.description());
	}

	static ContractSequencer.Param toContract(Param p) {
		SourceKind kind = p.call() != null ? SourceKind.READ : p.constant() != null ? SourceKind.CONSTANT : SourceKind.NONE;
		byte[] selector = p.call() != null ? EvmCall.parse(p.call()).selector() : new byte[4];
		byte[] constant = p.constant() != null
				? Numeric.hexStringToByteArray(FunctionEncoder.encodeConstructor(List.of(CalldataEncoder.toType(p.type(), p.constant()))))
				: new byte[0];
		return new ContractSequencer.Param(p.type(), p.name(), p.description(), BigInteger.valueOf(kind.ordinal()), selector,
				BigInteger.valueOf(p.argKind().ordinal()), p.arg(), p.call() != null ? p.call() : "", constant, p.byReference());
	}
}
