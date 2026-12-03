package com.julius.sequencer.workflow;

import java.math.BigInteger;
import java.util.List;

import org.web3j.abi.FunctionEncoder;
import org.web3j.utils.Numeric;

import com.julius.sequencer.abi.CalldataEncoder;
import com.julius.sequencer.abi.EvmCall;
import com.julius.sequencer.contracts.ContractSequencer;
import com.julius.sequencer.workflow.WorkflowDefinition.Condition;
import com.julius.sequencer.workflow.WorkflowDefinition.Param;
import com.julius.sequencer.workflow.WorkflowDefinition.SourceKind;
import com.julius.sequencer.workflow.WorkflowDefinition.Step;

/**
 * Writes a workflow definition to a ContractSequencer (defineWorkflow, addRole, addStep, addParam, addGuard).
 * Java counterpart of publishWorkflow in js/workflow.js.
 */
public final class WorkflowPublisher {

	private WorkflowPublisher() {
	}

	/** @param sequencer wrapper loaded with the transaction manager of the sequencer owner */
	public static void publish(ContractSequencer sequencer, WorkflowDefinition wf) throws Exception {
		sequencer.defineWorkflow(wf.id(), wf.name(), EvmCall.parse(wf.stateCall()).selector(), wf.stateCall(),
				wf.states().stream().map(WorkflowDefinition.State::name).toList(), wf.finalStateMask()).send();
		for (WorkflowDefinition.Role role : wf.roles()) {
			sequencer.addRole(wf.id(), role.name(), toContract(role.condition())).send();
		}
		for (int i = 0; i < wf.steps().size(); i++) {
			Step step = wf.steps().get(i);
			BigInteger index = BigInteger.valueOf(i);
			sequencer.addStep(wf.id(), step.id(), step.label(), step.transact(), wf.fromStateMask(step),
					BigInteger.valueOf(wf.stateIndex(step.to())), wf.roleMask(step), step.optional()).send();
			for (Param param : step.params()) {
				sequencer.addParam(wf.id(), index, toContract(param)).send();
			}
			for (Condition guard : step.guards()) {
				sequencer.addGuard(wf.id(), index, toContract(guard)).send();
			}
		}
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
