require("@nomicfoundation/hardhat-ethers");
require("@nomicfoundation/hardhat-chai-matchers");
require("hardhat-contract-sizer");

// The Solidity sources live in the Maven project (src/main/resources/contracts) and are compiled
// by both Maven (web3j-maven-plugin -> Java wrappers) and Hardhat (tests, local dev chain).
module.exports = {
  solidity: {
    version: "0.8.28",
    settings: {
      optimizer: { enabled: true, runs: 200 }
    }
  },
  paths: {
    sources: "./src/main/resources/contracts",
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
    only: ["ContractSequencer", "SequencerXmlRenderer", "SmartBond", "SmartBondFactory", "SettlementToken"]
  }
};
