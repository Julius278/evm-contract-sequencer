// Canonical artifacts of the npm package "evm-contract-sequencer" (artifacts/*.json, solc 0.8.28, viaIR, EVM paris):
//   loadArtifact(name)                    { contractName, compiler, abi, bytecode, deployedBytecode }; for the
//                                         interfaces (INTERFACE_NAMES) only the ABI is relevant (bytecode "0x")
//   deployArtifact(name, args, signer)    deploys exactly this bytecode (ethers v6), e.g.
//                                         await deployArtifact("ContractSequencer", [], owner)
// Deploy from these files instead of compiling the sources yourself: every channel (npm, Maven wrappers, demo)
// then uses the same, tested bytecode.
const fs = require("fs");
const path = require("path");
const { ethers } = require("ethers");

const NAMES = ["ContractSequencer", "SequencerXmlRenderer", "SequencerRegistry"];
const INTERFACE_NAMES = ["IContractSequencer", "ISequencerXmlRenderer", "ISequencerReference", "ISequencerRegistry"];

function loadArtifact(name) {
  if (!NAMES.includes(name) && !INTERFACE_NAMES.includes(name)) {
    throw new Error(`No canonical artifact ${name}; available: ${[...NAMES, ...INTERFACE_NAMES].join(", ")}`);
  }
  return JSON.parse(fs.readFileSync(path.join(__dirname, "..", "artifacts", `${name}.json`), "utf8"));
}

async function deployArtifact(name, args, signer) {
  if (!NAMES.includes(name)) throw new Error(`${name} cannot be deployed; deployable: ${NAMES.join(", ")}`);
  const artifact = loadArtifact(name);
  const contract = await new ethers.ContractFactory(artifact.abi, artifact.bytecode, signer).deploy(...(args || []));
  await contract.waitForDeployment();
  return contract;
}

module.exports = { loadArtifact, deployArtifact, ARTIFACT_NAMES: NAMES, INTERFACE_NAMES };
