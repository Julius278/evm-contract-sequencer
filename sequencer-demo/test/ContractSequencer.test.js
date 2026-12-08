const { expect } = require("chai");
const { ethers } = require("hardhat");
const { loadFixture, time } = require("@nomicfoundation/hardhat-network-helpers");
const { deploySystem, createBond, subscribe, confirmPending, SECURITY_DATA } = require("./helpers/fixture");
const path = require("path");
const { loadWorkflow, parseWorkflow, publishWorkflow, updateStepApi } = require("evm-contract-sequencer");

/** Helpers to read the sequencer result */
const ids = (result) => result.steps.map((s) => s.id);
const step = (result, id) => result.steps.find((s) => s.id === id);
const next = (result) => (result.hasNextStep ? result.steps[Number(result.nextStep)].id : null);
const Status = { ActionAvailable: 0n, WaitingForOtherParty: 1n, WaitingForCondition: 2n, Final: 3n };
/** Suggested argument values as the backend decodes them: generically by ABI type. */
const suggested = (s) => s.params.map((p) => (p.hasValue ? ethers.AbiCoder.defaultAbiCoder().decode([p.paramType], p.value)[0] : undefined));
/** Like a client: suggested values plus references (evmstate:call without argument) resolved on the target. */
async function resolved(s, target) {
  const values = suggested(s);
  for (let i = 0; i < s.params.length; i++) {
    const p = s.params[i];
    if (!p.byReference) continue;
    const name = p.source.slice(0, p.source.indexOf("("));
    const data = ethers.id(`${name}()`).slice(0, 10);
    const ret = await ethers.provider.call({ to: target, data });
    values[i] = ethers.AbiCoder.defaultAbiCoder().decode([p.paramType], ret)[0];
  }
  return values;
}

async function evaluate(sequencer, bond, caller) {
  return sequencer.evaluate(await bond.getAddress(), caller ? caller.address : ethers.ZeroAddress);
}

describe("ContractSequencer", function () {
  describe("definition and binding", function () {
    it("stores the workflow from the XML definition and resolves bonds via the factory codehash", async function () {
      const system = await loadFixture(deploySystem);
      const { bond } = await createBond(system);
      expect(await system.sequencer.workflowCount()).to.equal(2n);
      expect(await system.sequencer.workflowIdAt(1)).to.equal("smart-bond");
      expect(await system.sequencer.workflowOf(await bond.getAddress())).to.equal("smart-bond");
      expect(await system.sequencer.hasWorkflow(await system.token.getAddress())).to.equal(false);
    });

    it("can be used through IContractSequencer and ISequencerReference only", async function () {
      const system = await loadFixture(deploySystem);
      const { bond } = await createBond(system);
      const product = await ethers.getContractAt("ISequencerReference", await bond.getAddress());
      const sequencer = await ethers.getContractAt("IContractSequencer", await product.sequencer());
      expect(await sequencer.getAddress()).to.equal(await system.sequencer.getAddress());
      const result = await sequencer.evaluate(await bond.getAddress(), system.issuer.address);
      expect(result.stateName).to.equal("NotIssued");
      expect(await sequencer["evaluateXml(address,address)"](await bond.getAddress(), system.issuer.address)).to.include("<seq:sequencerResult");
      expect(await sequencer.xmlRenderer()).to.equal(await system.xmlRenderer.getAddress());
      // the factory names the sequencer as well
      const factory = await ethers.getContractAt("ISequencerReference", await system.factory.getAddress());
      expect(await factory.sequencer()).to.equal(await sequencer.getAddress());
    });

    it("can be found through an ISequencerRegistry, decoupled from products and factories", async function () {
      const system = await loadFixture(deploySystem);
      const { bond } = await createBond(system);
      const registry = await ethers.getContractAt("ISequencerRegistry", await system.registry.getAddress());
      const target = await bond.getAddress();
      expect(await registry.sequencerOf(target)).to.equal(await system.sequencer.getAddress()); // default
      const sequencer = await ethers.getContractAt("IContractSequencer", await registry.sequencerOf(target));
      expect((await sequencer.evaluate(target, system.issuer.address)).stateName).to.equal("NotIssued");

      // per-target assignment, batch assignment, reset to the default
      const v2 = await ethers.deployContract("ContractSequencer", [], system.operator);
      await system.registry.setSequencer(target, await v2.getAddress());
      expect(await registry.sequencerOf(target)).to.equal(await v2.getAddress());
      expect(await registry.sequencerOf(system.outsider.address)).to.equal(await system.sequencer.getAddress());
      await system.registry.setSequencers([target, system.outsider.address], await v2.getAddress());
      expect(await registry.sequencerOf(system.outsider.address)).to.equal(await v2.getAddress());
      await system.registry.setSequencer(target, ethers.ZeroAddress);
      expect(await registry.sequencerOf(target)).to.equal(await system.sequencer.getAddress());
      await system.registry.setDefaultSequencer(await v2.getAddress());
      expect(await registry.sequencerOf(target)).to.equal(await v2.getAddress());

      const stranger = system.registry.connect(system.outsider);
      await expect(stranger.setSequencer(target, system.outsider.address)).to.be.revertedWithCustomError(system.registry, "OwnableUnauthorizedAccount");
      await expect(stranger.setDefaultSequencer(system.outsider.address)).to.be.revertedWithCustomError(system.registry, "OwnableUnauthorizedAccount");
      await expect(stranger.setSequencers([target], system.outsider.address)).to.be.revertedWithCustomError(system.registry, "OwnableUnauthorizedAccount");
    });

    it("reverts for contracts without a workflow", async function () {
      const system = await loadFixture(deploySystem);
      await expect(system.sequencer.evaluate(await system.token.getAddress(), ethers.ZeroAddress))
        .to.be.revertedWith("No workflow bound to target");
    });

    it("evaluates unbound targets read-only with an explicitly chosen workflow", async function () {
      const system = await loadFixture(deploySystem);
      const { bond } = await createBond(system);
      const target = await bond.getAddress();
      const caller = system.issuer.address;
      // published, but neither the bond nor its codehash is bound (e.g. products whose code differs per instance)
      const v2 = await ethers.deployContract("ContractSequencer", [], system.operator);
      await v2.setXmlRenderer(await system.xmlRenderer.getAddress());
      await publishWorkflow(v2, system.workflow);
      expect(await v2.hasWorkflow(target)).to.equal(false);
      await expect(v2["evaluateXml(address,address,bool)"](target, caller, false)).to.be.revertedWith("No workflow bound to target");

      const strip = (xml) => xml.replace(/sequencer="0x[0-9a-f]{40}"/, "").replace(/timestamp="[^"]*"/, "");
      for (const onlyEnabled of [false, true]) {
        expect(strip(await v2.evaluateXmlWith("smart-bond", target, caller, onlyEnabled)))
          .to.equal(strip(await system.sequencer["evaluateXml(address,address,bool)"](target, caller, onlyEnabled)));
      }
      const [found, step] = await v2.nextStepWith("smart-bond", target, caller);
      const [boundFound, boundStep] = await system.sequencer.nextStep(target, caller);
      expect(found).to.equal(boundFound);
      expect(step.id).to.equal(boundStep.id);
      expect(await v2.hasWorkflow(target)).to.equal(false); // nothing was written

      await expect(v2.evaluateXmlWith("unknown", target, caller, false)).to.be.revertedWith("Unknown workflow");
      await expect(v2.nextStepWith("unknown", target, caller)).to.be.revertedWith("Unknown workflow");
      const noRenderer = await ethers.deployContract("ContractSequencer", [], system.operator);
      await publishWorkflow(noRenderer, system.workflow);
      await expect(noRenderer.evaluateXmlWith("smart-bond", target, caller, false)).to.be.revertedWith("No XML renderer set");
    });

    it("falls back to the default workflow for targets without a binding", async function () {
      const system = await loadFixture(deploySystem);
      const { bond } = await createBond(system);
      const target = await bond.getAddress();
      const caller = system.issuer.address;
      const v2 = await ethers.deployContract("ContractSequencer", [], system.operator);
      await v2.setXmlRenderer(await system.xmlRenderer.getAddress());
      await publishWorkflow(v2, system.workflow);
      expect(await v2.defaultWorkflowId()).to.equal("");
      await expect(v2.setDefaultWorkflow("unknown")).to.be.revertedWith("Unknown workflow");

      await expect(v2.setDefaultWorkflow("smart-bond")).to.emit(v2, "DefaultWorkflowSet").withArgs("smart-bond");
      expect(await v2.defaultWorkflowId()).to.equal("smart-bond");
      expect(await v2.hasWorkflow(target)).to.equal(true);
      expect(await v2.workflowOf(target)).to.equal("smart-bond");
      const strip = (xml) => xml.replace(/sequencer="0x[0-9a-f]{40}"/, "").replace(/timestamp="[^"]*"/, "");
      expect(strip(await v2["evaluateXml(address,address,bool)"](target, caller, false)))
        .to.equal(strip(await system.sequencer["evaluateXml(address,address,bool)"](target, caller, false)));
      expect((await v2.nextStep(target, caller))[1].id).to.equal((await system.sequencer.nextStep(target, caller))[1].id);

      // contract and codehash bindings take precedence over the default
      const other = { id: "other", name: "Other", stateSelector: ethers.id("state()").slice(0, 10), stateCall: "state()(uint8)",
        stateNames: ["A"], finalStateMask: 0, roles: [], steps: [] };
      await v2.defineWorkflow(other);
      await v2.bindContract(target, "other");
      expect(await v2.workflowOf(target)).to.equal("other");
      // codehash binding: a second bond (same clone code, no contract binding) follows it, not the default
      const { bond: bond2 } = await createBond(system);
      expect(await v2.workflowOf(await bond2.getAddress())).to.equal("smart-bond");
      await v2.bindCodehash(ethers.keccak256(await ethers.provider.getCode(target)), "other");
      expect(await v2.workflowOf(await bond2.getAddress())).to.equal("other");
      // anything else still gets the default
      expect(await v2.workflowOf(system.outsider.address)).to.equal("smart-bond");
      // an address without the state view fails on the state read instead of "No workflow bound to target"
      await expect(v2.evaluate(system.outsider.address, caller)).to.be.revertedWith("State read failed");

      await expect(v2.setDefaultWorkflow("")).to.emit(v2, "DefaultWorkflowSet").withArgs("");
      expect(await v2.defaultWorkflowId()).to.equal("");
      expect(await v2.hasWorkflow(system.outsider.address)).to.equal(false);
      await expect(v2.connect(system.outsider).setDefaultWorkflow("smart-bond"))
        .to.be.revertedWithCustomError(v2, "OwnableUnauthorizedAccount");
    });

    it("only the owner can change definitions and bindings", async function () {
      const system = await loadFixture(deploySystem);
      const s = system.sequencer.connect(system.outsider);
      await expect(s.defineWorkflow({ id: "x", name: "x", stateSelector: "0x12345678", stateCall: "x()(uint8)",
        stateNames: ["A"], finalStateMask: 0, roles: [], steps: [] })).to.be.revertedWithCustomError(system.sequencer, "OwnableUnauthorizedAccount");
      await expect(s.addSteps("smart-bond", [])).to.be.revertedWithCustomError(system.sequencer, "OwnableUnauthorizedAccount");
      await expect(s.bindContract(system.outsider.address, "smart-bond")).to.be.revertedWithCustomError(system.sequencer, "OwnableUnauthorizedAccount");
    });

    it("transfers ownership of sequencer, registry and factory in two steps (Ownable2Step)", async function () {
      const system = await loadFixture(deploySystem);
      for (const contract of [system.sequencer, system.registry, system.factory]) {
        const previousOwner = await contract.owner();
        await contract.transferOwnership(system.outsider.address);
        // the old owner stays in charge until the new owner accepts
        expect(await contract.owner()).to.equal(previousOwner);
        expect(await contract.pendingOwner()).to.equal(system.outsider.address);
        await expect(contract.connect(system.issuer).acceptOwnership())
          .to.be.revertedWithCustomError(contract, "OwnableUnauthorizedAccount");
        await contract.connect(system.outsider).acceptOwnership();
        expect(await contract.owner()).to.equal(system.outsider.address);
        expect(await contract.pendingOwner()).to.equal(ethers.ZeroAddress);
      }
    });

    it("cannot renounce the ownership of sequencer, registry and factory", async function () {
      const system = await loadFixture(deploySystem);
      for (const contract of [system.sequencer, system.registry, system.factory]) {
        const owner = await contract.owner();
        await expect(contract.renounceOwnership()).to.be.revertedWith("Renouncing disabled");
        await expect(contract.connect(system.outsider).renounceOwnership()).to.be.revertedWithCustomError(contract, "OwnableUnauthorizedAccount");
        expect(await contract.owner()).to.equal(owner);
      }
    });

    it("exposes owner and pendingOwner through IContractSequencer", async function () {
      const system = await loadFixture(deploySystem);
      const sequencer = await ethers.getContractAt("IContractSequencer", await system.sequencer.getAddress());
      expect(await sequencer.owner()).to.equal(system.operator.address);
      expect(await sequencer.pendingOwner()).to.equal(ethers.ZeroAddress);
    });

    it("publishes a complete workflow in a single transaction", async function () {
      const system = await loadFixture(deploySystem);
      const { bond } = await createBond(system);
      const v2 = await ethers.deployContract("ContractSequencer", [], system.operator);
      await v2.setXmlRenderer(await system.xmlRenderer.getAddress());
      const before = await ethers.provider.getTransactionCount(system.operator.address);
      const receipts = await publishWorkflow(v2, system.workflow);
      expect(receipts.length).to.equal(1);
      expect(await ethers.provider.getTransactionCount(system.operator.address)).to.equal(before + 1);
      console.log(`      gas for the smart-bond workflow (4 roles, 11 steps): ${receipts[0].gasUsed}`);

      await v2.bindCodehash(await system.factory.productCodehash(), "smart-bond");
      const caller = system.issuer.address;
      const strip = (xml) => xml.replace(/sequencer="0x[0-9a-f]{40}"/, "");
      expect(strip(await v2["evaluateXml(address,address)"](await bond.getAddress(), caller)))
        .to.equal(strip(await system.sequencer["evaluateXml(address,address)"](await bond.getAddress(), caller)));
    });

    it("can split large workflows into defineWorkflow + addSteps with the same result", async function () {
      const system = await loadFixture(deploySystem);
      const { bond } = await createBond(system);
      const v2 = await ethers.deployContract("ContractSequencer", [], system.operator);
      await v2.setXmlRenderer(await system.xmlRenderer.getAddress());
      const receipts = await publishWorkflow(v2, system.workflow, { maxStepsPerTransaction: 4 });
      expect(receipts.length).to.equal(3); // 11 steps: 4 + 4 + 3
      await v2.bindCodehash(await system.factory.productCodehash(), "smart-bond");
      const d = await v2.describe(await bond.getAddress());
      expect(d.stepIds).to.deep.equal(system.workflow.steps.map((s) => s.id));
      const strip = (xml) => xml.replace(/sequencer="0x[0-9a-f]{40}"/, "");
      expect(strip(await v2["evaluateXml(address,address)"](await bond.getAddress(), system.issuer.address)))
        .to.equal(strip(await system.sequencer["evaluateXml(address,address)"](await bond.getAddress(), system.issuer.address)));
      await expect(v2.addSteps("unknown", [])).to.be.revertedWith("Unknown workflow");
    });

    it("splits automatically when a workflow does not fit into one block (no options needed)", async function () {
      const system = await loadFixture(deploySystem);
      const v2 = await ethers.deployContract("ContractSequencer", [], system.operator);
      // 44 steps: the smart-bond steps four times with unique ids, about 4 x 8 M gas in one transaction
      const big = { ...system.workflow, id: "big", steps: [0, 1, 2, 3].flatMap((n) => system.workflow.steps.map((s) => ({ ...s, id: `${s.id}-${n}` }))) };
      const blockGasLimit = (await ethers.provider.getBlock("latest")).gasLimit;
      const receipts = await publishWorkflow(v2, big);
      expect(receipts.length).to.be.greaterThan(1);
      for (const r of receipts) expect(r.gasUsed).to.be.at.most((blockGasLimit * 90n) / 100n);
      expect((await v2.workflowCount())).to.equal(1n);
      await v2.bindContract(system.outsider.address, "big");
      const d = await v2.describe(system.outsider.address);
      expect(d.stepIds).to.deep.equal(big.steps.map((s) => s.id));
      console.log(`      44 steps published in ${receipts.length} transactions (block gas limit ${blockGasLimit})`);
    });

    it("respects a gas budget per transaction and fails clearly if one step does not fit", async function () {
      const system = await loadFixture(deploySystem);
      const { bond } = await createBond(system);
      const v2 = await ethers.deployContract("ContractSequencer", [], system.operator);
      await v2.setXmlRenderer(await system.xmlRenderer.getAddress());
      const receipts = await publishWorkflow(v2, system.workflow, { maxGasPerTransaction: 3_000_000 });
      expect(receipts.length).to.be.greaterThan(2);
      for (const r of receipts) expect(r.gasUsed).to.be.at.most(3_000_000n);
      await v2.bindCodehash(await system.factory.productCodehash(), "smart-bond");
      const strip = (xml) => xml.replace(/sequencer="0x[0-9a-f]{40}"/, "");
      expect(strip(await v2["evaluateXml(address,address)"](await bond.getAddress(), system.issuer.address)))
        .to.equal(strip(await system.sequencer["evaluateXml(address,address)"](await bond.getAddress(), system.issuer.address)));

      const v3 = await ethers.deployContract("ContractSequencer", [], system.operator);
      await expect(publishWorkflow(v3, system.workflow, { maxGasPerTransaction: 300_000 }))
        .to.be.rejectedWith(/needs more than the gas budget of 300000/);
    });

    it("reports a revert before sending anything (e.g. not the owner)", async function () {
      const system = await loadFixture(deploySystem);
      const before = await ethers.provider.getTransactionCount(system.outsider.address);
      await expect(publishWorkflow(system.sequencer.connect(system.outsider), system.workflow))
        .to.be.rejectedWith(/defineWorkflow would revert: OwnableUnauthorizedAccount\(/);
      expect(await ethers.provider.getTransactionCount(system.outsider.address)).to.equal(before);
    });

    it("describes the bound workflow (states for a lifecycle view) without product knowledge", async function () {
      const system = await loadFixture(deploySystem);
      const { bond } = await createBond(system);
      const d = await system.sequencer.describe(await bond.getAddress());
      expect(d.id).to.equal("smart-bond");
      expect(d.stateCall).to.equal("processState()(uint8)");
      expect(d.stateNames).to.deep.equal(["NotIssued", "IssuancePhase", "Issued", "RedemptionPhase", "Matured", "Defaulted", "Cancelled"]);
      expect(d.finalStateMask).to.equal(0b1110000n);
      expect(d.roleNames).to.deep.equal(["issuer", "investor", "holder", "confirmer"]);
    });

    it("loads the SDC workflow (existing ERC-6123 contract, no product changes needed)", async function () {
      const system = await loadFixture(deploySystem);
      const sdc = loadWorkflow(path.join(__dirname, "..", "workflows", "sdc-workflow.xml"));
      expect(await system.sequencer.workflowIdAt(0)).to.equal("sdc");
      expect(sdc.stateCall).to.equal("getTradeState()(uint8)");
      expect(sdc.steps.map((s) => s.id)).to.include.members(["inceptTrade", "confirmTrade", "initiateSettlement", "performSettlement"]);
    });

    it("can be replaced in the factory without touching existing bonds", async function () {
      const system = await loadFixture(deploySystem);
      const { bond } = await createBond(system);
      const v2 = await ethers.deployContract("ContractSequencer", [], system.operator);
      await publishWorkflow(v2, system.workflow);
      await v2.bindCodehash(await system.factory.productCodehash(), "smart-bond");

      await expect(system.factory.connect(system.outsider).setSequencer(await v2.getAddress())).to.be.revertedWithCustomError(system.factory, "OwnableUnauthorizedAccount");
      await system.factory.setSequencer(await v2.getAddress());
      expect(await system.factory.sequencer()).to.equal(await v2.getAddress());
      const result = await v2.evaluate(await bond.getAddress(), system.issuer.address);
      expect(result.stateName).to.equal("NotIssued");
      expect(next(result)).to.equal("initIssuancePhase");
    });
  });

  describe("evaluation along the SmartBond lifecycle", function () {
    it("NotIssued: issuer opens the issuance, cancel is listed as optional", async function () {
      const system = await loadFixture(deploySystem);
      const { bond } = await createBond(system);

      const forIssuer = await evaluate(system.sequencer, bond, system.issuer);
      expect(forIssuer.state).to.equal(0n);
      expect(forIssuer.stateName).to.equal("NotIssued");
      expect(forIssuer.finalState).to.equal(false);
      expect(ids(forIssuer)).to.deep.equal(["initIssuancePhase", "cancelIssuance"]);
      expect(next(forIssuer)).to.equal("initIssuancePhase");
      expect(step(forIssuer, "cancelIssuance").optional).to.equal(true);
      expect(step(forIssuer, "initIssuancePhase").transact).to.equal("initIssuancePhase()");

      const forInvestor = await evaluate(system.sequencer, bond, system.investorA);
      expect(forInvestor.hasNextStep).to.equal(false);
      const s = step(forInvestor, "initIssuancePhase");
      expect(s.roleChecked).to.equal(true);
      expect(s.roleSatisfied).to.equal(false);
      expect(s.allowedRoles).to.deep.equal(["issuer"]);

      // without caller the roles are not checked, the step is shown as possible
      const anonymous = await evaluate(system.sequencer, bond, null);
      expect(step(anonymous, "initIssuancePhase").roleChecked).to.equal(false);
      expect(next(anonymous)).to.equal("initIssuancePhase");
    });

    it("IssuancePhase: investor subscribes, issuer confirms, then closes the issuance", async function () {
      const system = await loadFixture(deploySystem);
      const { bond } = await createBond(system);
      const { sequencer, issuer, investorA, token } = system;
      await bond.connect(issuer).initIssuancePhase();

      let r = await evaluate(sequencer, bond, investorA);
      expect(r.stateName).to.equal("IssuancePhase");
      expect(next(r)).to.equal("subscribe");
      expect(r.status).to.equal(Status.ActionAvailable);
      const sub = step(r, "subscribe");
      expect(sub.transact).to.equal("inceptTrade(address,string,int256,int256,string)");
      expect(sub.params.map((p) => `${p.paramType} ${p.name}`)).to.deep.equal([
        "address withParty", "string tradeData", "int256 position", "int256 paymentAmount", "string initialSettlementData"
      ]);
      // suggested values come from the product (issuer(), securityData()) or the definition (constant)
      expect(sub.params.map((p) => p.source)).to.deep.equal(["issuer()(address)", "securityData()(string)", "", "", "constant"]);
      // the product terms are only referenced, never returned as text
      expect(suggested(sub)).to.deep.equal([issuer.address, undefined, undefined, undefined, "subscription"]);
      expect(sub.params[1].byReference).to.equal(true);
      expect(sub.params[1].hasValue).to.equal(false);
      expect(sub.params[1].value).to.equal("0x");
      expect(sub.params[3].description).to.equal("Price to pay in settlement tokens, negative (= you pay)");

      r = await evaluate(sequencer, bond, issuer);
      expect(r.hasNextStep).to.equal(false); // nothing to confirm, nothing subscribed yet
      expect(r.status).to.equal(Status.WaitingForOtherParty); // investors have to subscribe
      const close = step(r, "terminateIssuancePhase");
      expect(close.guardsSatisfied).to.equal(false);
      expect(close.guards[0].description).to.equal("At least one subscription settled");
      expect(close.guards[0].actual).to.equal(0n);

      await token.connect(investorA).approve(await bond.getAddress(), 600n);
      await subscribe(bond, investorA, issuer, 600n, 600n);
      r = await evaluate(sequencer, bond, issuer);
      expect(next(r)).to.equal("confirmSubscription");
      expect(step(r, "confirmSubscription").allowedRoles).to.deep.equal(["confirmer"]);
      // the investor is not asked to confirm their own subscription
      expect(step(await evaluate(sequencer, bond, investorA), "confirmSubscription").enabled).to.equal(false);

      // the confirmation arguments are suggested by the sequencer from the product's views
      const confirm = step(r, "confirmSubscription");
      expect(suggested(confirm)).to.deep.equal([investorA.address, undefined, -600n, 600n, "subscription"]);
      const confirmArgs = await resolved(confirm, await bond.getAddress());
      expect(confirmArgs[1]).to.equal(SECURITY_DATA); // resolved by the client from securityData()(string)
      await bond.connect(issuer).confirmTrade(...confirmArgs);
      expect(await bond.balanceOf(investorA.address)).to.equal(600n);

      r = await evaluate(sequencer, bond, issuer);
      expect(next(r)).to.equal("terminateIssuancePhase");
      expect(step(r, "terminateIssuancePhase").guards[0].actual).to.equal(600n);
    });

    it("Issued: waits for the coupon date and the issuer funding, then proposes the coupon payment", async function () {
      const system = await loadFixture(deploySystem);
      const { bond, terms } = await createBond(system);
      const { sequencer, issuer, investorA, token } = system;
      await bond.connect(issuer).initIssuancePhase();
      await token.connect(investorA).approve(await bond.getAddress(), 1000n);
      await subscribe(bond, investorA, issuer, 1000n, 1000n);
      await confirmPending(bond, issuer);
      await bond.connect(issuer).terminateIssuancePhase();

      let r = await evaluate(sequencer, bond, issuer);
      expect(r.stateName).to.equal("Issued");
      expect(r.status).to.equal(Status.WaitingForCondition);
      expect(ids(r)).to.deep.equal(["payCoupon", "initRedemptionPhase", "confirmSecondaryTrade", "inceptSecondaryTrade", "declareDefault"]);
      expect(r.hasNextStep).to.equal(false);
      let pay = step(r, "payCoupon");
      expect(pay.guards.map((g) => g.satisfied)).to.deep.equal([true, false, true, false]);
      expect(pay.guards[1].actual).to.equal(BigInt(terms.couponDates[0])); // waiting for this date
      expect(pay.guards[1].operandKind).to.equal(2n); // $now

      // optional actions are offered to holders but never become the next step
      const forHolder = await evaluate(sequencer, bond, investorA);
      expect(step(forHolder, "inceptSecondaryTrade").enabled).to.equal(true);
      expect(forHolder.hasNextStep).to.equal(false);

      await time.increaseTo(terms.couponDates[0]);
      r = await evaluate(sequencer, bond, issuer);
      expect(step(r, "payCoupon").guards[3].description).to.equal("Issuer holds and approved the coupon amount");
      expect(step(r, "payCoupon").enabled).to.equal(false);

      await token.connect(issuer).approve(await bond.getAddress(), 10_000n);
      r = await evaluate(sequencer, bond, issuer);
      expect(next(r)).to.equal("payCoupon");
      expect(r.timestamp).to.be.at.least(BigInt(terms.couponDates[0]));
    });

    it("follows the next step until the bond is matured - generically, like a frontend", async function () {
      const system = await loadFixture(deploySystem);
      const { bond, terms } = await createBond(system);
      const { sequencer, issuer, investorA, investorB, token } = system;
      for (const signer of [issuer, investorA, investorB]) {
        await token.connect(signer).approve(await bond.getAddress(), 10_000n);
      }

      // Only the sequencer result is used: next step, its transact signature and suggested values.
      // The plan contains nothing but who acts and the values a user would type in.
      async function executeNext(who, expected, userInput = {}) {
        const r = await evaluate(sequencer, bond, who);
        expect(next(r), `next step in ${r.stateName}`).to.equal(expected);
        const s = r.steps[Number(r.nextStep)];
        const values = await resolved(s, await bond.getAddress());
        const args = s.params.map((p, i) => (p.name in userInput ? userInput[p.name] : values[i]));
        expect(args.every((a) => a !== undefined), `all arguments of ${s.id} known`).to.equal(true);
        const iface = new ethers.Interface([`function ${s.transact}`]);
        const data = iface.encodeFunctionData(s.transact.split("(")[0], args);
        await (await who.sendTransaction({ to: await bond.getAddress(), data })).wait();
        return `${r.stateName}:${s.id}`;
      }

      const visited = [];
      visited.push(await executeNext(issuer, "initIssuancePhase"));
      visited.push(await executeNext(investorA, "subscribe", { position: 500n, paymentAmount: -500n }));
      visited.push(await executeNext(issuer, "confirmSubscription"));
      visited.push(await executeNext(investorB, "subscribe", { position: 500n, paymentAmount: -500n }));
      visited.push(await executeNext(issuer, "confirmSubscription"));
      visited.push(await executeNext(issuer, "terminateIssuancePhase"));
      await time.increaseTo(terms.couponDates[0]);
      visited.push(await executeNext(issuer, "payCoupon"));
      await time.increaseTo(terms.couponDates[1]);
      visited.push(await executeNext(issuer, "payCoupon"));
      visited.push(await executeNext(issuer, "initRedemptionPhase"));
      visited.push(await executeNext(issuer, "redeem"));

      const end = await evaluate(sequencer, bond, issuer);
      expect(end.stateName).to.equal("Matured");
      expect(end.finalState).to.equal(true);
      expect(end.status).to.equal(Status.Final);
      expect(end.steps.length).to.equal(0);
      expect(visited[0]).to.equal("NotIssued:initIssuancePhase");
      expect(visited.at(-1)).to.equal("RedemptionPhase:redeem");
      expect(await bond.balanceOf(investorA.address)).to.equal(500n);
    });

    it("proposes declareDefault to anybody once a payment is overdue", async function () {
      const system = await loadFixture(deploySystem);
      const { bond, terms } = await createBond(system);
      const { sequencer, issuer, investorA, outsider, token } = system;
      await bond.connect(issuer).initIssuancePhase();
      await token.connect(investorA).approve(await bond.getAddress(), 100n);
      await subscribe(bond, investorA, issuer, 100n, 100n);
      await confirmPending(bond, issuer);
      await bond.connect(issuer).terminateIssuancePhase();

      await time.increaseTo(terms.couponDates[0] + Number(terms.gracePeriod) + 1);
      const r = await evaluate(sequencer, bond, outsider);
      expect(next(r)).to.equal("declareDefault");
      expect(step(r, "payCoupon").enabled).to.equal(false);
      await bond.connect(outsider).declareDefault();

      const end = await evaluate(sequencer, bond, outsider);
      expect(end.stateName).to.equal("Defaulted");
      expect(end.finalState).to.equal(true);
    });

    it("nextStep() returns the same step as evaluate()", async function () {
      const system = await loadFixture(deploySystem);
      const { bond } = await createBond(system);
      const [found, s] = await system.sequencer.nextStep(await bond.getAddress(), system.issuer.address);
      expect(found).to.equal(true);
      expect(s.id).to.equal("initIssuancePhase");
      const [none] = await system.sequencer.nextStep(await bond.getAddress(), system.investorA.address);
      expect(none).to.equal(false);
    });
  });

  describe("XML rendering on chain (evaluateXml)", function () {
    it("renders state, status, next step, params with suggested values and guards", async function () {
      const system = await loadFixture(deploySystem);
      const { bond } = await createBond(system);
      const { sequencer, issuer, investorA, token } = system;
      await bond.connect(issuer).initIssuancePhase();
      await token.connect(investorA).approve(await bond.getAddress(), 600n);
      await subscribe(bond, investorA, issuer, 600n, 600n);
      const target = await bond.getAddress();

      const xml = await sequencer["evaluateXml(address,address)"](target, issuer.address);
      const lower = (a) => a.toLowerCase();
      expect(xml).to.match(/^<\?xml version="1.0" encoding="UTF-8"\?>/);
      expect(xml).to.include(`target="${lower(target)}" caller="${lower(issuer.address)}"`);
      expect(xml).to.include('<seq:state evmstate:call="processState()(uint8)" value="1" name="IssuancePhase" final="false"/>');
      expect(xml).to.include("<seq:status>ACTION_AVAILABLE</seq:status>");
      expect(xml).to.include('<seq:nextStep ref="confirmSubscription" transact="confirmTrade(address,string,int256,int256,string)"/>');
      // suggested values read from the product, decoded by type and XML-escaped
      expect(xml).to.include(`<seq:param type="address" name="withParty" evmstate:call="confirmationWithParty(address)(address)" required="true" readonly="true" value="${lower(investorA.address)}">`);
      // product terms only as reference: no value, no text anywhere in the XML
      expect(xml).to.include('<seq:param type="string" name="tradeData" evmstate:call="securityData()(string)" reference="true" required="true">Product terms of the bond</seq:param>');
      expect(xml).not.to.include("BondTerms");
      expect(xml).to.include('name="paymentAmount" evmstate:call="confirmationPaymentAmount(address)(int256)" required="true" readonly="true" value="600"');
      expect(xml).to.include('name="position" evmstate:call="confirmationPosition(address)(int256)" required="true" readonly="true" value="-600"');
      expect(xml).to.include('<seq:guard evmstate:call="totalSubscribed()(uint256)" op="gt" value="0" actual="0" satisfied="false">At least one subscription settled</seq:guard>');
      expect(xml).to.include('<seq:roles checked="true" satisfied="false">');
      expect(xml).to.match(/timestamp="\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z"/);
      // the whole lifecycle for a timeline view
      expect(xml).to.include('<seq:stateDef value="1" name="IssuancePhase" final="false" current="true"/>');
      expect(xml).to.include('<seq:stateDef value="4" name="Matured" final="true" current="false"/>');
    });

    it("renders bytes as the bytes themselves and bytesN with N bytes (not the ABI encoding)", async function () {
      const system = await loadFixture(deploySystem);
      const { bond } = await createBond(system);
      const target = await bond.getAddress();
      const long = "0x" + "ab".repeat(40); // longer than one 32-byte word
      const xml = `<wf:workflow xmlns:wf="urn:evm-contract-sequencer:workflow:1.0" xmlns:evmstate="urn:evm:state:1.0" id="bytes-test" name="Bytes">
        <wf:state evmstate:call="processState()(uint8)">${[0, 1, 2, 3, 4, 5, 6].map((i) => `<wf:value index="${i}" name="S${i}"/>`).join("")}</wf:state>
        <wf:steps>
          <wf:step id="s" from="S0" to="S0" transact="x(bytes,bytes,bytes4,bytes32,bytes1)">
            <wf:param type="bytes" name="short" value="0x1234"/>
            <wf:param type="bytes" name="long" value="${long}"/>
            <wf:param type="bytes4" name="selector" value="0x12345678"/>
            <wf:param type="bytes32" name="hash" value="0x${"0f".repeat(32)}"/>
            <wf:param type="bytes1" name="flag" value="0xff"/>
          </wf:step>
        </wf:steps>
      </wf:workflow>`;
      await publishWorkflow(system.sequencer, parseWorkflow(xml));
      await system.sequencer.bindContract(target, "bytes-test");
      const out = await system.sequencer["evaluateXml(address,address)"](target, ethers.ZeroAddress);
      expect(out).to.include('<seq:param type="bytes" name="short" required="true" value="0x1234"/>');
      expect(out).to.include(`<seq:param type="bytes" name="long" required="true" value="${long}"/>`);
      expect(out).to.include('<seq:param type="bytes4" name="selector" required="true" value="0x12345678"/>');
      expect(out).to.include(`<seq:param type="bytes32" name="hash" required="true" value="0x${"0f".repeat(32)}"/>`);
      expect(out).to.include('<seq:param type="bytes1" name="flag" required="true" value="0xff"/>');
    });

    it("escapes & < > \" ' at any position, also across 32-byte word boundaries", async function () {
      const system = await loadFixture(deploySystem);
      const { bond } = await createBond(system);
      const target = await bond.getAddress();
      const esc = (t) => t.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;").replace(/'/g, "&apos;");
      const texts = [
        "",
        "plain text without special characters, longer than one 32-byte word",
        "&starts", "ends'", "<>\"'&", "a".repeat(31) + "&", "a".repeat(32) + "<", "a".repeat(33) + ">",
        "x".repeat(63) + "\"" + "y".repeat(40) + "'" + "z".repeat(5),
        "A&B & C < D > E \" F ' G ".repeat(4),
      ];
      const steps = texts.map((label, i) => ({
        id: `s${i}`, label, transact: "x()", fromStateMask: ethers.MaxUint256, toState: 0, roleMask: 0, optional: true,
        params: [], guards: [], api: { method: "", url: "", description: "", params: [] }, calleeSelector: "0x00000000", calleeCall: "",
      }));
      const selector = bond.interface.getFunction("processState").selector;
      await system.sequencer.defineWorkflow({ id: "escape-test", name: "Escape <&> test", stateSelector: selector,
        stateCall: "processState()(uint8)", stateNames: ["S0 & 'zero'", "S1", "S2", "S3", "S4", "S5"], finalStateMask: 0, roles: [], steps });
      await system.sequencer.bindContract(target, "escape-test");

      const xml = await system.sequencer["evaluateXml(address,address)"](target, ethers.ZeroAddress);
      expect(xml).to.include('workflowName="Escape &lt;&amp;&gt; test"');
      expect(xml).to.include('name="S0 &amp; &apos;zero&apos;"');
      texts.forEach((label, i) => expect(xml).to.include(`<seq:step id="s${i}" label="${esc(label)}" transact="x()"`));
    });

    it("the product names its sequencer (forwarded from the factory, follows setSequencer)", async function () {
      const system = await loadFixture(deploySystem);
      const { bond } = await createBond(system);
      expect(await bond.sequencer()).to.equal(await system.sequencer.getAddress());
      await system.factory.setSequencer(system.outsider.address);
      expect(await bond.sequencer()).to.equal(system.outsider.address);
    });

    it("renders time guards as ISO-8601 and works without caller", async function () {
      const system = await loadFixture(deploySystem);
      const { bond, terms } = await createBond(system, { couponDates: [1798761600], maturityDate: 1830297600 });
      const { issuer, investorA, token } = system;
      await bond.connect(issuer).initIssuancePhase();
      await token.connect(investorA).approve(await bond.getAddress(), 100n);
      await subscribe(bond, investorA, issuer, 100n, 100n);
      await confirmPending(bond, issuer);
      await bond.connect(issuer).terminateIssuancePhase();

      const xml = await system.sequencer["evaluateXml(address,address)"](await bond.getAddress(), ethers.ZeroAddress);
      expect(xml).not.to.include("caller=");
      expect(xml).to.include('<seq:roles checked="false">');
      // 1798761600 = 2027-01-01T00:00:00Z
      expect(xml).to.match(/evmstate:call="nextPaymentDate\(\)\(uint256\)" op="lte" value="\$now" actual="2027-01-01T00:00:00Z" expected="\d{4}-/);
      expect(terms.couponDates[0]).to.equal(1798761600);
    });

    it("marks values the user must not change with readonly=\"true\" (transaction and API parameters)", async function () {
      const system = await loadFixture(deploySystem);
      const { bond } = await createBond(system);
      await bond.connect(system.issuer).initIssuancePhase();
      const xml = await system.sequencer["evaluateXml(address,address)"](await bond.getAddress(), system.investorA.address);
      const lower = (a) => a.toLowerCase();
      // transaction parameter read on the product, constant, API parameter; user inputs stay editable
      expect(xml).to.include(`<seq:param type="address" name="withParty" evmstate:call="issuer()(address)" required="true" readonly="true" value="${lower(system.issuer.address)}">`);
      expect(xml).to.include('<seq:param type="string" name="initialSettlementData" required="true" readonly="true" value="subscription">');
      expect(xml).to.include('<seq:param type="string" name="securityId" evmstate:call="securityId()(string)" readonly="true" value="DE000SEQ0001">');
      expect(xml).to.include('<seq:param type="int256" name="position" required="true">');
      // the flag is part of the definition, also as returned by getStepApi
      const api = await system.sequencer.getStepApi("smart-bond", "subscribe");
      expect(api.params.map((p) => [p.name, p.readOnly])).to.deep.equal([["notional", false], ["email", false], ["securityId", true]]);
      // readonly needs a suggested value: not for user input or references
      const wf = require("fs").readFileSync(path.join(__dirname, "..", "workflows", "smart-bond-workflow.xml"), "utf8");
      expect(() => parseWorkflow(wf.replace('name="position" description="Notional to subscribe (positive = buy)"/>',
        'name="position" description="Notional to subscribe (positive = buy)" readonly="true"/>'))).to.throw(/readonly="true" needs a suggested value/);
      expect(() => parseWorkflow(wf.replace('evmstate:call="securityData()(string)" reference="true"/>',
        'evmstate:call="securityData()(string)" reference="true" readonly="true"/>'))).to.throw(/readonly="true" needs a suggested value/);
    });

    it("renders the optional API endpoint of a step with its own parameters", async function () {
      const system = await loadFixture(deploySystem);
      const { bond } = await createBond(system);
      await bond.connect(system.issuer).initIssuancePhase();
      const target = await bond.getAddress();

      const r = await evaluate(system.sequencer, bond, system.investorA);
      const sub = step(r, "subscribe");
      expect(sub.api.method).to.equal("POST");
      expect(sub.api.url).to.equal("/api/demo/onboarding/{target}/investors/{caller}/subscription-requests");
      expect(sub.api.params.map((p) => p.name)).to.deep.equal(["notional", "email", "securityId"]);
      expect(sub.params.length).to.equal(5); // the transaction has other parameters
      expect(ethers.AbiCoder.defaultAbiCoder().decode(["string"], sub.api.params[2].value)[0]).to.equal("DE000SEQ0001");
      expect(step(r, "terminateIssuancePhase").api.method).to.equal(""); // no API endpoint

      const xml = await system.sequencer["evaluateXml(address,address)"](target, system.investorA.address);
      expect(xml).to.include('<seq:api method="POST" url="/api/demo/onboarding/{target}/investors/{caller}/subscription-requests" description="Request the subscription via the issuer&apos;s onboarding (KYC) instead of signing it yourself">');
      expect(xml).to.include('                <seq:param type="uint256" name="notional" required="true">Notional to subscribe</seq:param>');
      expect(xml).to.include('<seq:param type="string" name="securityId" evmstate:call="securityId()(string)" readonly="true" value="DE000SEQ0001">');
      expect(xml).to.include("            </seq:api>");
    });

    it("onlyEnabled renders only the steps the caller can execute; default renders all", async function () {
      const system = await loadFixture(deploySystem);
      const { bond } = await createBond(system);
      const { sequencer, issuer, investorA, token } = system;
      await bond.connect(issuer).initIssuancePhase();
      await token.connect(investorA).approve(await bond.getAddress(), 600n);
      await subscribe(bond, investorA, issuer, 600n, 600n);
      const target = await bond.getAddress();
      const stepIds = (xml) => [...xml.matchAll(/<seq:step id="([^"]+)"/g)].map((m) => m[1]);

      const all = await sequencer["evaluateXml(address,address)"](target, issuer.address);
      const allExplicit = await sequencer["evaluateXml(address,address,bool)"](target, issuer.address, false);
      const filtered = await sequencer["evaluateXml(address,address,bool)"](target, issuer.address, true);

      expect(allExplicit).to.equal(all); // default = current behaviour
      expect(stepIds(all)).to.deep.equal(["confirmSubscription", "subscribe", "terminateIssuancePhase", "cancelIssuance"]);
      expect(all).not.to.include("onlyEnabled=");
      // blocked steps (wrong role, unmet guard) are left out, enabled optional ones stay
      expect(stepIds(filtered)).to.deep.equal(["confirmSubscription", "cancelIssuance"]);
      expect(filtered).to.include('onlyEnabled="true"');
      expect(filtered).not.to.include('enabled="false"');
      // lifecycle, state, status and next step are unchanged
      for (const part of ["<seq:lifecycle>", '<seq:status>ACTION_AVAILABLE</seq:status>',
        '<seq:nextStep ref="confirmSubscription"', 'name="IssuancePhase" final="false"/>']) {
        expect(filtered).to.include(part);
      }
      // less XML and less gas
      const gas = async (fn, args) => ethers.provider.estimateGas({
        to: await sequencer.getAddress(), data: sequencer.interface.encodeFunctionData(fn, args) });
      const gasAll = await gas("evaluateXml(address,address)", [target, issuer.address]);
      const gasFiltered = await gas("evaluateXml(address,address,bool)", [target, issuer.address, true]);
      expect(filtered.length).to.be.lessThan(all.length);
      expect(gasFiltered).to.be.lessThan(gasAll);
    });

    it("onlyEnabled for a caller without any possible step renders an empty step list", async function () {
      const system = await loadFixture(deploySystem);
      const { bond } = await createBond(system);
      const xml = await system.sequencer["evaluateXml(address,address,bool)"](await bond.getAddress(), system.investorA.address, true);
      expect(xml).to.include("<seq:status>WAITING_FOR_OTHER_PARTY</seq:status>");
      expect(xml).to.include("<seq:steps>\n    </seq:steps>");
      expect(xml).not.to.include("<seq:nextStep");
    });

    it("XML renderer is replaceable and required", async function () {
      const system = await loadFixture(deploySystem);
      const { bond } = await createBond(system);
      await expect(system.sequencer.connect(system.outsider).setXmlRenderer(ethers.ZeroAddress)).to.be.revertedWithCustomError(system.sequencer, "OwnableUnauthorizedAccount");
      await system.sequencer.setXmlRenderer(ethers.ZeroAddress);
      await expect(system.sequencer["evaluateXml(address,address)"](await bond.getAddress(), ethers.ZeroAddress)).to.be.revertedWith("No XML renderer set");
    });
  });

  describe("changing the API endpoint of a step", function () {
    const newApi = (api) => ({
      ...api,
      params: [...api.params, { ...api.params[1], name: "taxId", description: "Tax identification number", required: true }]
    });

    it("setStepApi replaces the API endpoint of one step, e.g. with an additional required parameter", async function () {
      const system = await loadFixture(deploySystem);
      const { bond } = await createBond(system);
      await bond.connect(system.issuer).initIssuancePhase();
      const subscribe = system.workflow.steps.find((s) => s.id === "subscribe");

      const receipt = await updateStepApi(system.sequencer, "smart-bond", "subscribe", newApi(subscribe.api));
      const events = receipt.logs.map((l) => system.sequencer.interface.parseLog(l)).map((e) => e.name);
      expect(events).to.deep.equal(["StepApiUpdated"]);
      console.log(`      gas for setStepApi: ${receipt.gasUsed}`);

      const r = await evaluate(system.sequencer, bond, system.investorA);
      const api = step(r, "subscribe").api;
      expect(api.params.map((p) => p.name)).to.deep.equal(["notional", "email", "securityId", "taxId"]);
      expect(api.params.map((p) => p.required)).to.deep.equal([true, true, false, true]);
      const xml = await system.sequencer["evaluateXml(address,address)"](await bond.getAddress(), system.investorA.address);
      expect(xml).to.include('<seq:param type="string" name="taxId" required="true">Tax identification number</seq:param>');
      expect(xml).to.include('<seq:param type="int256" name="position" required="true">'); // transaction parameters

      // remove the API endpoint, other steps and the transaction parameters stay unchanged
      await updateStepApi(system.sequencer, "smart-bond", "subscribe", null);
      const after = step(await evaluate(system.sequencer, bond, system.investorA), "subscribe");
      expect(after.api.method).to.equal("");
      expect(after.params.length).to.equal(5);
    });

    it("setStepApi is owner-only and needs an existing step", async function () {
      const system = await loadFixture(deploySystem);
      const api = system.workflow.steps.find((s) => s.id === "subscribe").api;
      await expect(system.sequencer.connect(system.outsider).setStepApi("smart-bond", "subscribe", api)).to.be.revertedWithCustomError(system.sequencer, "OwnableUnauthorizedAccount");
      await expect(system.sequencer.setStepApi("smart-bond", "unknown", api)).to.be.revertedWith("Unknown step");
      await expect(system.sequencer.setStepApi("unknown", "subscribe", api)).to.be.revertedWith("Unknown workflow");
    });

    it("reads the complete API endpoint of a step (getStepApi), the workflow and its version with views only", async function () {
      const system = await loadFixture(deploySystem);
      const subscribe = system.workflow.steps.find((s) => s.id === "subscribe");
      const api = await system.sequencer.getStepApi("smart-bond", "subscribe");
      expect(api.method).to.equal("POST");
      expect(api.url).to.equal(subscribe.api.url);
      expect(api.params.map((p) => p.name)).to.deep.equal(["notional", "email", "securityId"]);
      expect(api.params.map((p) => p.required)).to.deep.equal([true, true, false]);
      expect(api.params[2].call).to.equal("securityId()(string)");
      expect(api.params[2].sourceKind).to.equal(2n); // read
      expect((await system.sequencer.getStepApi("smart-bond", "redeem")).method).to.equal("");
      await expect(system.sequencer.getStepApi("smart-bond", "unknown")).to.be.revertedWith("Unknown step");

      const d = await system.sequencer.describeWorkflow("smart-bond");
      expect(d.stepIds).to.include("subscribe");
      expect(d.stateNames[1]).to.equal("IssuancePhase");

      const [v1, block1] = await system.sequencer.workflowVersion("smart-bond");
      expect(v1).to.equal(1n);
      // load, edit (additional required parameter), write back: the version counts up
      const edited = { method: api.method, url: api.url, description: api.description,
        params: [...api.params.map((p) => p.toObject()), { ...api.params[1].toObject(), name: "taxId", required: true }] };
      await updateStepApi(system.sequencer, "smart-bond", "subscribe", edited);
      const [v2, block2] = await system.sequencer.workflowVersion("smart-bond");
      expect(v2).to.equal(2n);
      expect(block2).to.be.greaterThan(block1);
      expect((await system.sequencer.getStepApi("smart-bond", "subscribe")).params.map((p) => p.name)).to.include("taxId");
    });
  });
});
