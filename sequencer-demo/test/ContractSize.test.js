// EIP-170: deployed (runtime) code must not exceed 24576 bytes.
// EIP-3860: init code must not exceed 2 * 24576 = 49152 bytes.
// hardhat-contract-sizer (strict) already fails the compilation of the demo contracts; the sequencer contracts come
// as canonical artifacts from the npm package (checked when they are built). This test checks both and the code
// that is actually on chain, including the bonds created by the factory (EIP-1167 clones).
const { expect } = require("chai");
const { ethers, artifacts } = require("hardhat");
const { loadFixture } = require("@nomicfoundation/hardhat-network-helpers");
const { deploySystem, createBond } = require("./helpers/fixture");
const { loadArtifact, ARTIFACT_NAMES } = require("evm-contract-sequencer");

const EIP170_MAX_RUNTIME = 24576;
const EIP3860_MAX_INITCODE = 2 * EIP170_MAX_RUNTIME;
const DEMO_CONTRACTS = ["SmartBond", "SmartBondFactory", "SettlementToken"];

const codeSize = (hex) => (hex.length - 2) / 2;

describe("Contract sizes (EIP-170 / EIP-3860)", function () {
  for (const name of [...ARTIFACT_NAMES, ...DEMO_CONTRACTS]) {
    it(`${name} stays within the runtime and init code limits`, async function () {
      const artifact = ARTIFACT_NAMES.includes(name) ? loadArtifact(name) : await artifacts.readArtifact(name);
      expect(codeSize(artifact.deployedBytecode), "runtime size").to.be.at.most(EIP170_MAX_RUNTIME);
      expect(codeSize(artifact.bytecode), "init code size").to.be.at.most(EIP3860_MAX_INITCODE);
    });
  }

  it("deployed code of all system contracts and of a created bond is within EIP-170", async function () {
    const system = await loadFixture(deploySystem);
    const { bond } = await createBond(system);
    const deployed = {
      ContractSequencer: system.sequencer, SequencerXmlRenderer: system.xmlRenderer, SequencerRegistry: system.registry, SettlementToken: system.token,
      SmartBondImplementation: system.implementation, SmartBondFactory: system.factory, SmartBondClone: bond
    };
    for (const [name, contract] of Object.entries(deployed)) {
      const code = await ethers.provider.getCode(await contract.getAddress());
      expect(codeSize(code), name).to.be.greaterThan(0).and.at.most(EIP170_MAX_RUNTIME);
    }
    // the sequencer contracts on chain are exactly the canonical artifacts
    expect(await ethers.provider.getCode(await system.sequencer.getAddress())).to.equal(loadArtifact("ContractSequencer").deployedBytecode);
    // a bond is a 45 byte EIP-1167 proxy
    expect(codeSize(await ethers.provider.getCode(await bond.getAddress()))).to.equal(45);
  });
});
