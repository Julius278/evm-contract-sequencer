// Deployment of the sequencer system. Shared by scripts/deploy-demo.js and the Hardhat tests.
// This is the only place (besides the contracts and workflows/*.xml) that knows the product:
// backend and frontend only talk to the ContractSequencer.
const fs = require("fs");
const path = require("path");
const { ethers } = require("hardhat");
// the sequencer contracts are deployed from the canonical artifacts of the npm package (the bytecode Maven also ships)
const { loadWorkflow, publishWorkflow, deployArtifact } = require("evm-contract-sequencer");

const DAY = 24 * 60 * 60;
const WORKFLOW_DIR = path.join(__dirname, "..", "..", "workflows");

/** Settlement token, sequencer with XML renderer and all workflows, sequencer registry, bond implementation, factory, codehash binding. */
async function deploySystem(operator, { mintTo = [], mintAmount = 1_000_000n } = {}) {
  const token = await ethers.deployContract("SettlementToken", ["Settlement EUR", "sEUR"], operator);
  const sequencer = await deployArtifact("ContractSequencer", [], operator);
  const xmlRenderer = await deployArtifact("SequencerXmlRenderer", [], operator);
  await (await sequencer.setXmlRenderer(await xmlRenderer.getAddress())).wait();
  const workflows = {};
  for (const file of fs.readdirSync(WORKFLOW_DIR).filter((f) => f.endsWith(".xml")).sort()) {
    const wf = loadWorkflow(path.join(WORKFLOW_DIR, file));
    await publishWorkflow(sequencer, wf);
    workflows[wf.id] = wf;
  }
  // optional decoupled lookup: registry.sequencerOf(target), independent of products and factories
  const registry = await deployArtifact("SequencerRegistry", [await sequencer.getAddress()], operator);
  const implementation = await ethers.deployContract("SmartBond", [], operator);
  const factory = await ethers.deployContract("SmartBondFactory",
    [await sequencer.getAddress(), await token.getAddress(), await implementation.getAddress()], operator);
  await (await sequencer.bindCodehash(await factory.productCodehash(), "smart-bond")).wait();
  for (const account of mintTo) {
    await (await token.mint(account.address, mintAmount)).wait();
  }
  return { token, sequencer, xmlRenderer, registry, implementation, factory, workflows };
}

/** Bond with 2 yearly coupons of 5 %, volume 1000, grace period 7 days (overridable). */
async function createBond(factory, issuer, overrides = {}) {
  const now = (await ethers.provider.getBlock("latest")).timestamp;
  const securityId = overrides.securityId || "DE000SEQ0001";
  const terms = {
    securityId,
    securityData: `<spf:BondTerms securityId="${securityId}" currency="EUR"/>`,
    currency: "EUR",
    issuanceVolume: 1000n,
    couponRateBps: 500n,
    couponDates: [now + 365 * DAY, now + 730 * DAY],
    maturityDate: now + 730 * DAY,
    gracePeriod: 7 * DAY,
    ...overrides
  };
  const receipt = await (await factory.connect(issuer).createBond(terms)).wait();
  const event = receipt.logs.map((l) => factory.interface.parseLog(l)).find((e) => e && e.name === "BondCreated");
  return { bond: await ethers.getContractAt("SmartBond", event.args.bond), terms };
}

module.exports = { deploySystem, createBond, DAY };
