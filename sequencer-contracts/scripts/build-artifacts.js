// Compiles the sequencer contracts with the canonical settings (hardhat.config.js) and writes artifacts/<Contract>.json:
// ABI, creation and runtime bytecode and the compiler settings; for the interfaces only the ABI (bytecode "0x"). These files are committed; the Maven build generates
// the web3j wrappers from them and the npm package ships them, so every channel deploys the same bytecode.
//   npm run build:artifacts            write artifacts/
//   npm run build:artifacts -- --check fail if artifacts/ differs from a fresh compilation (CI)
const fs = require("fs");
const path = require("path");
const hre = require("hardhat");

const CONTRACTS = ["ContractSequencer", "SequencerXmlRenderer", "SequencerRegistry"];
// ABI only: Java wrappers to call any implementation (e.g. ISequencerReference.load(product).sequencer())
const INTERFACES = ["IContractSequencer", "ISequencerXmlRenderer", "ISequencerReference", "ISequencerRegistry"];
const EIP170_MAX_RUNTIME = 24576;
const OUT = path.join(__dirname, "..", "artifacts");

async function main() {
  const check = process.argv.includes("--check");
  await hre.run("compile", { quiet: true });
  const problems = [];
  for (const name of [...CONTRACTS, ...INTERFACES]) {
    const artifact = await hre.artifacts.readArtifact(name);
    const buildInfo = await hre.artifacts.getBuildInfo(`${artifact.sourceName}:${name}`);
    const { optimizer, viaIR, evmVersion } = buildInfo.input.settings;
    const content = JSON.stringify({
      contractName: name,
      sourceName: artifact.sourceName,
      compiler: { version: buildInfo.solcLongVersion, settings: { optimizer, viaIR: !!viaIR, evmVersion } },
      abi: artifact.abi,
      bytecode: artifact.bytecode,
      deployedBytecode: artifact.deployedBytecode
    }, null, 2) + "\n";
    const size = (artifact.deployedBytecode.length - 2) / 2;
    if (size > EIP170_MAX_RUNTIME) problems.push(`${name}: runtime code ${size} bytes exceeds EIP-170 (${EIP170_MAX_RUNTIME})`);
    const file = path.join(OUT, `${name}.json`);
    if (check) {
      const current = fs.existsSync(file) ? fs.readFileSync(file, "utf8") : "";
      if (current !== content) problems.push(`${path.relative(process.cwd(), file)} is not up to date: run npm run build:artifacts`);
    } else {
      fs.mkdirSync(OUT, { recursive: true });
      fs.writeFileSync(file, content);
    }
    if (CONTRACTS.includes(name)) {
      console.log(`${name.padEnd(22)} runtime ${size} bytes (${(size / 1024).toFixed(1)} KiB, EIP-170 headroom ${EIP170_MAX_RUNTIME - size})`);
    }
  }
  if (problems.length) {
    problems.forEach((p) => console.error(`ERROR: ${p}`));
    process.exit(1);
  }
}

main().catch((e) => {
  console.error(e);
  process.exit(1);
});
