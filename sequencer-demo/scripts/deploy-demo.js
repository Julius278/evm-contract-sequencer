// Deploys the demo system on a running node (npm run node) and writes target/demo-deployment.json,
// which the Spring Boot demo profile reads (factory address, demo targets).
//   npm run deploy:demo
const fs = require("fs");
const path = require("path");
const { ethers, network } = require("hardhat");
const { deploySystem, createBond } = require("./lib/system");

async function main() {
  const [operator, issuer, investorA, investorB] = await ethers.getSigners();
  const accounts = { operator, issuer, investorA, investorB };
  const system = await deploySystem(operator, { mintTo: [issuer, investorA, investorB] });

  const targets = [];
  for (const securityId of ["DE000SEQ0001", "DE000SEQ0002"]) {
    const { bond, terms } = await createBond(system.factory, issuer, { securityId });
    // demo convenience: every account approves the bond for settlement token payments
    for (const signer of [issuer, investorA, investorB]) {
      await (await system.token.connect(signer).approve(await bond.getAddress(), 10n ** 12n)).wait();
    }
    targets.push({
      name: `Smart Bond ${securityId}`,
      address: await bond.getAddress(),
      couponDates: terms.couponDates.map(Number),
      maturityDate: Number(terms.maturityDate)
    });
  }

  const deployment = {
    network: network.name,
    chainId: Number((await ethers.provider.getNetwork()).chainId),
    sequencer: await system.sequencer.getAddress(),
    xmlRenderer: await system.xmlRenderer.getAddress(),
    sequencerRegistry: await system.registry.getAddress(),
    factory: await system.factory.getAddress(),
    settlementToken: await system.token.getAddress(),
    bondImplementation: await system.implementation.getAddress(),
    workflows: Object.keys(system.workflows),
    accounts: Object.entries(accounts).map(([name, s]) => ({ name, address: s.address })),
    targets
  };
  const file = path.join(__dirname, "..", "target", "demo-deployment.json");
  fs.mkdirSync(path.dirname(file), { recursive: true });
  fs.writeFileSync(file, JSON.stringify(deployment, null, 2));
  console.log(JSON.stringify(deployment, null, 2));
  console.log(`written to ${file}`);
}

main().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
