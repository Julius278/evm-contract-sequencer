const { expect } = require("chai");
const { ethers } = require("hardhat");
const { loadFixture } = require("@nomicfoundation/hardhat-network-helpers");
const path = require("path");
const { deploySystem } = require("./helpers/fixture");
const { loadWorkflow, parseWorkflow, publishWorkflow } = require("evm-contract-sequencer");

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

/** What a generic client does: send the next step to its target with the suggested values plus user inputs. */
async function sendNext(sequencer, product, signer, inputs = {}) {
  const r = await sequencer.evaluate(await product.getAddress(), signer.address);
  expect(r.hasNextStep, "next step").to.equal(true);
  const s = r.steps[Number(r.nextStep)];
  const fn = ethers.FunctionFragment.from(s.transact);
  const args = s.params.map((p) => (p.hasValue ? decode(p) : inputs[p.name]));
  await (await signer.sendTransaction({ to: s.target, data: new ethers.Interface([fn]).encodeFunctionData(fn, args) })).wait();
  return s;
}

describe("Step target (evmstate:target): steps on a second contract, e.g. an external payment contract", function () {
  it("sends payment steps to the payment contract read from the product and reads guards there", async function () {
    const { sequencer, issuer, buyer, payment, bond, operator } = await loadFixture(deployDvp);
    const bondAddress = await bond.getAddress();
    const paymentAddress = await payment.getAddress();

    // 1. asset leg on the bond (no evmstate:target: the step target is the product)
    let r = await sequencer.evaluate(bondAddress, buyer.address);
    expect(nextId(r)).to.equal("inceptAssetTransfer");
    expect(r.steps[0].target).to.equal(bondAddress);
    expect(r.steps[0].targetCall).to.equal("");
    let s = await sendNext(sequencer, bond, buyer, { transaction: "0x1234" });
    expect(s.id).to.equal("inceptAssetTransfer");

    // 2. payment leg on the payment contract, incepted by the issuer
    r = await sequencer.evaluate(bondAddress, issuer.address);
    expect(nextId(r)).to.equal("inceptPaymentTransfer");
    const incept = r.steps.find((x) => x.id === "inceptPaymentTransfer");
    expect(incept.target).to.equal(paymentAddress);
    expect(incept.targetCall).to.equal("paymentContract()(address)");
    const id = await bond.currentTransferId();
    // guard on the target with an argument read on the product: paymentStatus(currentTransferId())
    const statusGuard = incept.guards.find((g) => g.call === "paymentStatus(uint256)(uint8)");
    expect(statusGuard.onTarget).to.equal(true);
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
    expect(s.target).to.equal(paymentAddress);
    expect(await payment.isApproved(id)).to.equal(true);
    r = await sequencer.evaluate(bondAddress, buyer.address);
    expect(r.hasNextStep).to.equal(false);

    // 5. operator settles; the product is final
    await payment.connect(operator).settle(id);
    r = await sequencer.evaluate(bondAddress, buyer.address);
    expect(r.stateName).to.equal("Outstanding");
    expect(r.status).to.equal(3n);
  });

  it("renders target, evmstate:target and on=\"target\" in the XML", async function () {
    const { sequencer, issuer, buyer, payment, bond } = await loadFixture(deployDvp);
    await bond.connect(buyer).inceptTransfer(await bond.currentTransferId(), "0x12");
    const lower = (a) => a.toLowerCase();
    const xml = await sequencer["evaluateXml(address,address)"](await bond.getAddress(), issuer.address);
    expect(xml).to.include(`<seq:step id="inceptPaymentTransfer" label="Incept the payment" transact="inceptTransfer(uint256,int256,address,address,bytes,address)" to="Undelivered" enabled="true" next="true" optional="false" target="${lower(await payment.getAddress())}" evmstate:target="paymentContract()(address)">`);
    expect(xml).to.include(`<seq:step id="inceptAssetTransfer" label="Incept the delivery of the bond" transact="inceptTransfer(uint256,bytes)" to="Undelivered" enabled="false" next="false" optional="false" target="${lower(await bond.getAddress())}">`);
    expect(xml).to.include('<seq:guard evmstate:call="paymentStatus(uint256)(uint8)" on="target" op="eq" value="0" actual="0" satisfied="true">');
    expect(xml).to.include(`<seq:param type="address" name="callback" required="true" value="${lower(await bond.getAddress())}"/>`);
  });

  it("does not enable a step whose target cannot be read", async function () {
    const { sequencer, issuer, buyer, bond } = await loadFixture(deployDvp);
    await bond.connect(buyer).inceptTransfer(await bond.currentTransferId(), "0x12");
    await bond.setPaymentContract(ethers.ZeroAddress);
    const r = await sequencer.evaluate(await bond.getAddress(), issuer.address);
    const incept = r.steps.find((x) => x.id === "inceptPaymentTransfer");
    expect(incept.target).to.equal(ethers.ZeroAddress);
    expect(incept.enabled).to.equal(false);
    expect(incept.guards.find((g) => g.onTarget).readable).to.equal(false);
    expect(r.hasNextStep).to.equal(false);
    const xml = await sequencer["evaluateXml(address,address)"](await bond.getAddress(), issuer.address);
    expect(xml).to.include('target="" evmstate:target="paymentContract()(address)"');
  });

  it("validates step targets, on=\"target\" and argument reads", function () {
    const xml = require("fs").readFileSync(WORKFLOW, "utf8");
    expect(() => parseWorkflow(xml)).not.to.throw();
    expect(() => parseWorkflow(xml.replace('transact="approvePayment(uint256)" evmstate:target="paymentContract()(address)"', 'transact="approvePayment(uint256)"')))
      .to.throw(/on="target" needs evmstate:target/);
    expect(() => parseWorkflow(xml.replace('evmstate:target="paymentContract()(address)">', 'evmstate:target="paymentContract()(uint256)">')))
      .to.throw(/must be a view without arguments returning address/);
    expect(() => parseWorkflow(xml.replaceAll('arg="currentTransferId()(uint256)"', 'arg="currentTransferId()(string)"')))
      .to.throw(/one 32-byte value/);
    expect(() => parseWorkflow(xml.replace('type="address" name="callback"', 'type="uint256" name="callback"')))
      .to.throw(/needs type address/);
    expect(() => parseWorkflow(xml.replace('<wf:role name="buyer" evmstate:call', '<wf:role name="buyer" on="target" evmstate:call')))
      .to.throw(/roles are read on the product/);
  });
});
