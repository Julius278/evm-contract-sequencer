const { ethers } = require("hardhat");
const lib = require("../../scripts/lib/system");

const SECURITY_DATA = "<spf:BondTerms securityId=\"DE000SEQ0001\" currency=\"EUR\"/>";

/** The setup a real deployment does once (see scripts/lib/system.js). */
async function deploySystem() {
  const [operator, issuer, investorA, investorB, outsider] = await ethers.getSigners();
  const system = await lib.deploySystem(operator, { mintTo: [issuer, investorA, investorB] });
  return { operator, issuer, investorA, investorB, outsider, ...system, workflow: system.workflows["smart-bond"] };
}

async function createBond(system, overrides = {}) {
  return lib.createBond(system.factory, system.issuer, overrides);
}

/** Investor subscribes `notional` units for `price` settlement tokens (ISDC inceptTrade with the issuer). */
async function subscribe(bond, investor, issuer, notional, price) {
  return bond.connect(investor).inceptTrade(issuer.address, SECURITY_DATA, notional, -price, "subscription");
}

/** The party asked to confirm uses the arguments the bond exposes for the pending trade. */
async function confirmPending(bond, signer, index = 0) {
  const p = await bond.pendingTradeAt(index);
  return bond.connect(signer).confirmTrade(p.withParty, p.tradeData, p.position, p.paymentAmount, p.initialSettlementData);
}

module.exports = { deploySystem, createBond, subscribe, confirmPending, DAY: lib.DAY, SECURITY_DATA };
