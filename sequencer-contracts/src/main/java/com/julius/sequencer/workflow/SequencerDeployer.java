package com.julius.sequencer.workflow;

import java.nio.file.Path;

import org.web3j.protocol.Web3j;
import org.web3j.tx.TransactionManager;
import org.web3j.tx.gas.ContractGasProvider;

import com.julius.sequencer.contracts.ContractSequencer;
import com.julius.sequencer.contracts.SequencerXmlRenderer;

/**
 * Deploys a ContractSequencer with its SequencerXmlRenderer and publishes workflow definitions.
 * The transaction manager's account becomes the owner of the sequencer.
 */
public class SequencerDeployer {

	private final Web3j web3j;
	private final TransactionManager transactionManager;
	private final ContractGasProvider gasProvider;

	public SequencerDeployer(Web3j web3j, TransactionManager transactionManager, ContractGasProvider gasProvider) {
		this.web3j = web3j;
		this.transactionManager = transactionManager;
		this.gasProvider = gasProvider;
	}

	/** Deploys sequencer and XML renderer and connects them (setXmlRenderer). */
	public ContractSequencer deploy() throws Exception {
		ContractSequencer sequencer = ContractSequencer.deploy(web3j, transactionManager, gasProvider).send();
		SequencerXmlRenderer renderer = SequencerXmlRenderer.deploy(web3j, transactionManager, gasProvider).send();
		sequencer.setXmlRenderer(renderer.getContractAddress()).send();
		return sequencer;
	}

	/** Loads an existing sequencer, e.g. to publish further workflows. */
	public ContractSequencer load(String sequencerAddress) {
		return ContractSequencer.load(sequencerAddress, web3j, transactionManager, gasProvider);
	}

	/** Publishes the workflow XML in a single transaction (defineWorkflow). */
	public WorkflowDefinition publish(ContractSequencer sequencer, Path workflowXml) throws Exception {
		WorkflowDefinition wf = WorkflowXmlParser.parse(workflowXml);
		WorkflowPublisher.publish(sequencer, wf);
		return wf;
	}

	/** Publishes the workflow XML with at most maxStepsPerTransaction steps per transaction (defineWorkflow + addSteps). */
	public WorkflowDefinition publish(ContractSequencer sequencer, Path workflowXml, int maxStepsPerTransaction) throws Exception {
		WorkflowDefinition wf = WorkflowXmlParser.parse(workflowXml);
		WorkflowPublisher.publish(sequencer, wf, maxStepsPerTransaction);
		return wf;
	}

	/** All contracts with this runtime codehash (e.g. EIP-1167 clones of one implementation) follow the workflow. */
	public void bindCodehash(ContractSequencer sequencer, byte[] codehash, String workflowId) throws Exception {
		sequencer.bindCodehash(codehash, workflowId).send();
	}

	/** Binds a single existing contract to the workflow (takes precedence over the codehash binding). */
	public void bindContract(ContractSequencer sequencer, String contract, String workflowId) throws Exception {
		sequencer.bindContract(contract, workflowId).send();
	}
}
