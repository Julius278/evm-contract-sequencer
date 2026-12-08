const { expect } = require("chai");
const { ethers } = require("hardhat");
const { loadFixture } = require("@nomicfoundation/hardhat-network-helpers");
const path = require("path");
const { deploySystem } = require("./helpers/fixture");
const { execFileSync } = require("child_process");
const { artifacts } = require("hardhat");
const { loadWorkflow, parseWorkflow, publishWorkflow, updateStepApi, toWorkflowInput, ArgKind } = require("evm-contract-sequencer");

const WORKFLOW = path.join(__dirname, "workflows", "dvp-bond-workflow.xml");
const Payment = { Unknown: 0n, Pending: 1n, Ready: 2n, Paid: 3n };

/** A bond whose payment leg runs on an external payment contract, with the dvp-bond workflow bound to it. */
async function deployDvp() {
  const system = await deploySystem();
  const { operator, issuer, investorA: buyer, sequencer } = system;
  const payment = await ethers.deployContract("DvpPaymentMock", [], operator);
  const bond = await ethers.deployContract("DvpBondMock", [issuer.address, buyer.address, await payment.getAddress(), 1000n], operator);
  await publishWorkflow(sequencer, loadWorkflow(WORKFLOW));
  await sequencer.bindContract(await bond.getAddress(), "dvp-bond");
  return { ...system, buyer, payment, bond };
}

const decode = (p) => ethers.AbiCoder.defaultAbiCoder().decode([p.paramType], p.value)[0];
const nextId = (r) => (r.hasNextStep ? r.steps[Number(r.nextStep)].id : null);

/** What a generic client does: send the next step to its callee with the suggested values plus user inputs. */
async function sendNext(sequencer, product, signer, inputs = {}) {
  const r = await sequencer.evaluate(await product.getAddress(), signer.address);
  expect(r.hasNextStep, "next step").to.equal(true);
  const s = r.steps[Number(r.nextStep)];
  const fn = ethers.FunctionFragment.from(s.transact);
  const args = s.params.map((p) => (p.hasValue ? decode(p) : inputs[p.name]));
  await (await signer.sendTransaction({ to: s.callee, data: new ethers.Interface([fn]).encodeFunctionData(fn, args) })).wait();
  return s;
}

describe("Step callee (evmstate:callee): steps on a second contract, e.g. an external payment contract", function () {
  it("sends payment steps to the payment contract read from the product and reads guards there", async function () {
    const { sequencer, issuer, buyer, payment, bond, operator } = await loadFixture(deployDvp);
    const bondAddress = await bond.getAddress();
    const paymentAddress = await payment.getAddress();

    // 1. asset leg on the bond (no evmstate:callee: the step callee is the product)
    let r = await sequencer.evaluate(bondAddress, buyer.address);
    expect(nextId(r)).to.equal("inceptAssetTransfer");
    expect(r.steps[0].callee).to.equal(bondAddress);
    expect(r.steps[0].calleeCall).to.equal("");
    let s = await sendNext(sequencer, bond, buyer, { transaction: "0x1234" });
    expect(s.id).to.equal("inceptAssetTransfer");

    // 2. payment leg on the payment contract, incepted by the issuer
    r = await sequencer.evaluate(bondAddress, issuer.address);
    expect(nextId(r)).to.equal("inceptPaymentTransfer");
    const incept = r.steps.find((x) => x.id === "inceptPaymentTransfer");
    expect(incept.callee).to.equal(paymentAddress);
    expect(incept.calleeCall).to.equal("paymentContract()(address)");
    const id = await bond.currentTransferId();
    // guard on the callee with an argument read on the product: paymentStatus(currentTransferId())
    const statusGuard = incept.guards.find((g) => g.call === "paymentStatus(uint256)(uint8)");
    expect(statusGuard.onCallee).to.equal(true);
    expect(statusGuard.readable).to.equal(true);
    expect(statusGuard.actual).to.equal(Payment.Unknown);
    // suggested values: reads on the product and the product address ($self)
    const values = Object.fromEntries(incept.params.filter((p) => p.hasValue).map((p) => [p.name, decode(p)]));
    expect(values).to.deep.equal({ id, amount: 1000n, from: buyer.address, to: issuer.address, callback: bondAddress });
    expect(incept.params.find((p) => p.name === "callback").source).to.equal("$self");
    await sendNext(sequencer, bond, issuer, { transaction: "0x1234" });
    expect(await payment.paymentStatus(id)).to.equal(Payment.Pending);

    // 3. operator completes the inception: nobody has a step (waiting for a condition)
    r = await sequencer.evaluate(bondAddress, ethers.ZeroAddress);
    expect(r.hasNextStep).to.equal(false);
    expect(r.status).to.equal(2n); // WaitingForCondition
    await payment.connect(operator).completeInception(id);

    // 4. buyer approves on the payment contract
    r = await sequencer.evaluate(bondAddress, issuer.address);
    expect(r.hasNextStep).to.equal(false);
    expect(r.status).to.equal(1n); // WaitingForOtherParty: the buyer has to approve
    s = await sendNext(sequencer, bond, buyer);
    expect(s.id).to.equal("approvePayment");
    expect(s.callee).to.equal(paymentAddress);
    expect(await payment.isApproved(id)).to.equal(true);
    r = await sequencer.evaluate(bondAddress, buyer.address);
    expect(r.hasNextStep).to.equal(false);

    // 5. operator settles; the product is final
    await payment.connect(operator).settle(id);
    r = await sequencer.evaluate(bondAddress, buyer.address);
    expect(r.stateName).to.equal("Outstanding");
    expect(r.status).to.equal(3n);
  });

  it("renders callee, evmstate:callee and on=\"callee\" in the XML", async function () {
    const { sequencer, issuer, buyer, payment, bond } = await loadFixture(deployDvp);
    await bond.connect(buyer).inceptTransfer(await bond.currentTransferId(), "0x12");
    const lower = (a) => a.toLowerCase();
    const xml = await sequencer["evaluateXml(address,address)"](await bond.getAddress(), issuer.address);
    expect(xml).to.include(`<seq:step id="inceptPaymentTransfer" label="Incept the payment" transact="inceptTransfer(uint256,int256,address,address,bytes,address)" to="Undelivered" enabled="true" next="true" optional="false" callee="${lower(await payment.getAddress())}" evmstate:callee="paymentContract()(address)">`);
    expect(xml).to.include(`<seq:step id="inceptAssetTransfer" label="Incept the delivery of the bond" transact="inceptTransfer(uint256,bytes)" to="Undelivered" enabled="false" next="false" optional="false" callee="${lower(await bond.getAddress())}">`);
    expect(xml).to.include('<seq:guard evmstate:call="paymentStatus(uint256)(uint8)" on="callee" op="eq" value="0" actual="0" satisfied="true">');
    expect(xml).to.include(`<seq:param type="address" name="callback" required="true" readonly="true" value="${lower(await bond.getAddress())}"/>`);
  });

  it("does not enable a step whose callee cannot be read", async function () {
    const { sequencer, issuer, buyer, bond } = await loadFixture(deployDvp);
    await bond.connect(buyer).inceptTransfer(await bond.currentTransferId(), "0x12");
    await bond.setPaymentContract(ethers.ZeroAddress);
    const r = await sequencer.evaluate(await bond.getAddress(), issuer.address);
    const incept = r.steps.find((x) => x.id === "inceptPaymentTransfer");
    expect(incept.callee).to.equal(ethers.ZeroAddress);
    expect(incept.enabled).to.equal(false);
    expect(incept.guards.find((g) => g.onCallee).readable).to.equal(false);
    expect(r.hasNextStep).to.equal(false);
    const xml = await sequencer["evaluateXml(address,address)"](await bond.getAddress(), issuer.address);
    expect(xml).to.include('callee="" evmstate:callee="paymentContract()(address)"');
  });

  it("treats a callee without code like an unreadable callee", async function () {
    const { sequencer, issuer, buyer, outsider, bond } = await loadFixture(deployDvp);
    await bond.connect(buyer).inceptTransfer(await bond.currentTransferId(), "0x12");
    // an externally owned account would accept the transaction as a no-op and the step would be proposed forever
    await bond.setPaymentContract(outsider.address);
    const r = await sequencer.evaluate(await bond.getAddress(), issuer.address);
    const incept = r.steps.find((x) => x.id === "inceptPaymentTransfer");
    expect(incept.callee).to.equal(ethers.ZeroAddress);
    expect(incept.enabled).to.equal(false);
    expect(r.hasNextStep).to.equal(false);
  });

  it("does not wait for the other party on a step without readable callee", async function () {
    const { sequencer, issuer, buyer, bond } = await loadFixture(deployDvp);
    // approvePayment without guards: only the role decides, the buyer could approve at once
    const xml = require("fs").readFileSync(WORKFLOW, "utf8").replace(/<wf:guard on="callee" [^>]*\n[^>]*description="(Payment ready|Not approved yet)"\/>/g, "");
    const wf = parseWorkflow(xml);
    expect(wf.steps.find((s) => s.id === "approvePayment").guards).to.have.length(0);
    await publishWorkflow(sequencer, wf);
    await bond.connect(buyer).inceptTransfer(await bond.currentTransferId(), "0x12");
    await bond.connect(issuer).setPaymentContract(await (await ethers.deployContract("DvpPaymentMock")).getAddress());
    let r = await sequencer.evaluate(await bond.getAddress(), issuer.address);
    expect(nextId(r)).to.equal("inceptPaymentTransfer");

    await bond.setPaymentContract(ethers.ZeroAddress);
    r = await sequencer.evaluate(await bond.getAddress(), issuer.address);
    expect(r.hasNextStep).to.equal(false);
    expect(r.status).to.equal(2n); // WaitingForCondition: the buyer cannot approve either
  });

  it("rejects on=\"callee\" for steps without callee on chain (defineWorkflow, addSteps, setStepApi)", async function () {
    const { sequencer } = await loadFixture(deployDvp);
    const wf = loadWorkflow(WORKFLOW);
    const [asset, payment] = wf.steps;
    const onCallee = { ...payment.guards[1] };
    expect(onCallee.onCallee).to.equal(true);
    const calleeParam = { ...asset.params[0], onCallee: true };
    const api = { method: "POST", url: "/x", description: "", params: [calleeParam] };

    // the parsers check complete workflows; an api edited on its own is only checked by the contract
    await expect(updateStepApi(sequencer, "dvp-bond", "inceptAssetTransfer", api)).to.be.rejectedWith(/would revert: onCallee without step callee/);
    await expect(updateStepApi(sequencer, "dvp-bond", "approvePayment", api)).not.to.be.rejected;
    expect((await sequencer.getStepApi("dvp-bond", "approvePayment")).params[0].onCallee).to.equal(true);

    const input = (step) => toWorkflowInput(wf, [step]);
    await expect(sequencer.defineWorkflow(input({ ...asset, guards: [onCallee] }))).to.be.revertedWith("onCallee without step callee");
    await expect(sequencer.defineWorkflow(input({ ...asset, params: [calleeParam, asset.params[1]] }))).to.be.revertedWith("onCallee without step callee");
    await expect(sequencer.addSteps("dvp-bond", input({ ...asset, api }).steps)).to.be.revertedWith("onCallee without step callee");
  });

  it("reports an estimate that fails without a revert as such (updateStepApi)", async function () {
    const unreachable = { interface: null, setStepApi: { estimateGas: async () => { throw new Error("connect ECONNREFUSED 127.0.0.1:8545"); } } };
    await expect(updateStepApi(unreachable, "dvp-bond", "approvePayment", null))
      .to.be.rejectedWith(/setStepApi\(approvePayment\) could not be estimated: connect ECONNREFUSED/);
  });

  it("validates workflows against the ABIs of the product and of each step callee (CLI)", async function () {
    const fs = require("fs");
    const dir = fs.mkdtempSync(path.join(require("os").tmpdir(), "validate-workflow-"));
    const abiFile = async (name) => {
      const file = path.join(dir, `${name}.json`);
      fs.writeFileSync(file, JSON.stringify(await artifacts.readArtifact(name)));
      return file;
    };
    const bond = await abiFile("DvpBondMock");
    const payment = await abiFile("DvpPaymentMock");
    const cli = require.resolve("evm-contract-sequencer/bin/validate-workflow.js");
    const run = (...args) => {
      try {
        return { code: 0, out: execFileSync(process.execPath, [cli, ...args], { encoding: "utf8", stdio: ["ignore", "pipe", "pipe"] }) };
      } catch (e) {
        return { code: e.status, out: `${e.stdout}${e.stderr}` };
      }
    };
    try {
      expect(run(WORKFLOW, "--abi", bond, "--callee-abi", payment)).to.include({ code: 0 });
      expect(run(WORKFLOW, "--abi", bond, "--callee-abi", `paymentContract()(address)=${payment}`)).to.include({ code: 0 });
      // without --callee-abi the steps on the payment contract are skipped, with a note
      const skipped = run(WORKFLOW, "--abi", bond);
      expect(skipped.code).to.equal(0);
      expect(skipped.out).to.include("steps with evmstate:callee paymentContract()(address) not checked");
      // --callee-abi alone checks the callee steps (here against the wrong ABI)
      const wrong = run(WORKFLOW, "--callee-abi", bond);
      expect(wrong.code).to.equal(1);
      expect(wrong.out).to.include("reads and steps on the product not checked (no --abi)");
      expect(wrong.out).to.include("step approvePayment: transact approvePayment(uint256) not in the callee paymentContract()(address) ABI");
      expect(wrong.out.match(/read paymentStatus\(uint256\)\(uint8\): function not in the callee/g)).to.have.length(1);
      // an ABI for a callee that no step uses is a mistake
      const unused = run(WORKFLOW, "--abi", bond, "--callee-abi", payment, "--callee-abi", `custodian()(address)=${payment}`);
      expect(unused.code).to.equal(1);
      expect(unused.out).to.include("--callee-abi custodian()(address): no step has this evmstate:callee");
      expect(run(WORKFLOW, "--abi").code).to.equal(2);
    } finally {
      fs.rmSync(dir, { recursive: true });
    }
  });

  it("validates step callees, on=\"callee\" and argument reads", function () {
    const xml = require("fs").readFileSync(WORKFLOW, "utf8");
    expect(() => parseWorkflow(xml)).not.to.throw();
    expect(() => parseWorkflow(xml.replace('transact="approvePayment(uint256)" evmstate:callee="paymentContract()(address)"', 'transact="approvePayment(uint256)"')))
      .to.throw(/on="callee" needs evmstate:callee/);
    expect(() => parseWorkflow(xml.replace('evmstate:callee="paymentContract()(address)">', 'evmstate:callee="paymentContract()(uint256)">')))
      .to.throw(/must be a view without arguments returning address/);
    expect(() => parseWorkflow(xml.replaceAll('arg="currentTransferId()(uint256)"', 'arg="currentTransferId()(string)"')))
      .to.throw(/one 32-byte value/);
    expect(() => parseWorkflow(xml.replace('type="address" name="callback"', 'type="uint256" name="callback"')))
      .to.throw(/needs type address/);
    expect(() => parseWorkflow(xml.replace('<wf:role name="buyer" evmstate:call', '<wf:role name="buyer" on="callee" evmstate:call')))
      .to.throw(/roles are read on the product/);
    // argument read of a definition read back from the chain (Java WorkflowXmlWriter): only the selector is known
    const selector = ethers.id("currentTransferId()").slice(0, 10);
    const readBack = parseWorkflow(xml.replaceAll('arg="currentTransferId()(uint256)"', `arg="selector:${selector}"`));
    expect(readBack.steps[1].guards[1]).to.include({ argKind: ArgKind.ProductRead, arg: BigInt(selector) });
    expect(readBack.steps[1].guards[1].arg).to.equal(parseWorkflow(xml).steps[1].guards[1].arg);
  });
});
