// Canonical compilation of the sequencer contracts. The bytecode in artifacts/ (npm package, Maven wrappers,
// demo) is built only with these settings: `npm run build:artifacts`. CI fails if artifacts/ is not up to date.
//   viaIR: about a third smaller (and cheaper) than the legacy code generator, keeps ContractSequencer far
//          below the EIP-170 limit without splitting it
//   paris: no PUSH0 / MCOPY, so the contracts also run on chains without the Shanghai / Cancun upgrades
module.exports = {
  solidity: {
    version: "0.8.28",
    settings: {
      optimizer: { enabled: true, runs: 200 },
      viaIR: true,
      evmVersion: "paris"
    }
  },
  paths: {
    sources: "./contracts",
    cache: "./target/hardhat/cache",
    artifacts: "./target/hardhat/artifacts"
  }
};
