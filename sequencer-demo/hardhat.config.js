require("@nomicfoundation/hardhat-ethers");
require("@nomicfoundation/hardhat-chai-matchers");
require("hardhat-contract-sizer");

// Product contracts (./contracts) are compiled by Maven (web3j-maven-plugin -> Java wrappers) and by
// Hardhat (tests, local dev chain). The sequencer contracts are deployed from the canonical artifacts of the
// npm package evm-contract-sequencer (../sequencer-contracts/artifacts), see scripts/lib/system.js.
module.exports = {
  solidity: {
    version: "0.8.28",
    settings: {
      optimizer: { enabled: true, runs: 200 }
    }
  },
  paths: {
    sources: "./contracts",
    tests: "./test",
    cache: "./target/hardhat/cache",
    artifacts: "./target/hardhat/artifacts"
  },
  networks: {
    hardhat: {
      chainId: 31337
    }
  },
  // EIP-170: fail the compilation if a deployed contract exceeds 24576 bytes
  contractSizer: {
    runOnCompile: true,
    strict: true,
    // the sequencer contracts are not compiled here (canonical artifacts of evm-contract-sequencer)
    only: ["SmartBond", "SmartBondFactory", "SettlementToken"]
  }
};
