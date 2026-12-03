const { expect } = require("chai");
const { ethers } = require("hardhat");
const { loadFixture, time } = require("@nomicfoundation/hardhat-network-helpers");
const { deploySystem, createBond, subscribe, confirmPending, SECURITY_DATA } = require("./helpers/fixture");

const State = { NotIssued: 0, IssuancePhase: 1, Issued: 2, RedemptionPhase: 3, Matured: 4, Defaulted: 5, Cancelled: 6 };

describe("SmartBond (ISDC product)", function () {
  async function issuedBond() {
    const system = await loadFixture(deploySystem);
    const { bond, terms } = await createBond(system);
    const { issuer, investorA, investorB, token } = system;
    await bond.connect(issuer).initIssuancePhase();
    for (const [investor, notional] of [[investorA, 600n], [investorB, 400n]]) {
      await token.connect(investor).approve(await bond.getAddress(), notional);
      await subscribe(bond, investor, issuer, notional, notional);
      await confirmPending(bond, issuer);
    }
    await bond.connect(issuer).terminateIssuancePhase();
    return { ...system, bond, terms };
  }

  it("is created by the factory as initialized clone with the caller as issuer", async function () {
    const system = await loadFixture(deploySystem);
    const { bond } = await createBond(system);
    expect(await bond.issuer()).to.equal(system.issuer.address);
    expect(await bond.processState()).to.equal(State.NotIssued);
    expect(await system.factory.isBond(await bond.getAddress())).to.equal(true);
    await expect(bond.initialize(system.outsider.address, await system.token.getAddress(), {
      securityId: "", securityData: "", currency: "", issuanceVolume: 1, couponRateBps: 0, couponDates: [], maturityDate: 0, gracePeriod: 0
    })).to.be.revertedWith("Already initialized");
    await expect(system.implementation.initialize(system.outsider.address, await system.token.getAddress(), {
      securityId: "", securityData: "", currency: "", issuanceVolume: 1, couponRateBps: 0, couponDates: [], maturityDate: 0, gracePeriod: 0
    })).to.be.revertedWith("Already initialized");
  });

  it("subscription: inceptTrade by investor, confirmTrade by issuer, payment via settlement token", async function () {
    const system = await loadFixture(deploySystem);
    const { bond } = await createBond(system);
    const { issuer, investorA, token } = system;
    await bond.connect(issuer).initIssuancePhase();
    await token.connect(investorA).approve(await bond.getAddress(), 600n);

    await expect(subscribe(bond, investorA, issuer, 600n, 600n)).to.emit(bond, "TradeIncepted");
    expect(await bond.pendingConfirmationsFor(issuer.address)).to.equal(1n);

    await expect(confirmPending(bond, issuer)).to.emit(bond, "TradeConfirmed").and.to.emit(bond, "TradeSettled");
    expect(await bond.balanceOf(investorA.address)).to.equal(600n);
    expect(await bond.totalSubscribed()).to.equal(600n);
    expect(await token.balanceOf(issuer.address)).to.equal(1_000_600n);
    expect(await bond.pendingTradeCount()).to.equal(0n);
  });

  it("subscription without approved payment is terminated, not allocated", async function () {
    const system = await loadFixture(deploySystem);
    const { bond } = await createBond(system);
    await bond.connect(system.issuer).initIssuancePhase();
    await subscribe(bond, system.investorA, system.issuer, 100n, 100n);
    await expect(confirmPending(bond, system.issuer)).to.emit(bond, "TradeTerminated");
    expect(await bond.balanceOf(system.investorA.address)).to.equal(0n);
    expect(await bond.processState()).to.equal(State.IssuancePhase);
  });

  it("rejects trades that do not match the security data or the phase", async function () {
    const system = await loadFixture(deploySystem);
    const { bond } = await createBond(system);
    const { issuer, investorA, investorB } = system;
    await expect(subscribe(bond, investorA, issuer, 1n, 1n)).to.be.revertedWith("No trading in current state");
    await bond.connect(issuer).initIssuancePhase();
    await expect(bond.connect(investorA).inceptTrade(issuer.address, "other terms", 1, -1, "")).to.be.revertedWith("Trade data does not match security data");
    await expect(bond.connect(investorA).inceptTrade(investorB.address, SECURITY_DATA, 1, -1, "")).to.be.revertedWith("Issuance phase: only subscriptions with the issuer");
    await expect(bond.connect(investorA).inceptTrade(issuer.address, SECURITY_DATA, 1, 1, "")).to.be.revertedWith("Positive position expects negative payment amount and vice versa");
  });

  it("pays coupons and the redemption to all holders and matures", async function () {
    const { bond, terms, issuer, investorA, investorB, token } = await issuedBond();
    await token.connect(issuer).approve(await bond.getAddress(), 2n * 50n + 1000n);

    await expect(bond.connect(issuer).initiateSettlement()).to.be.revertedWith("Payment not yet due");
    for (const couponDate of terms.couponDates) {
      await time.increaseTo(couponDate);
      await expect(bond.connect(issuer).initiateSettlement()).to.emit(bond, "TradeSettled");
    }
    expect(await bond.couponsPaid()).to.equal(2n);
    expect(await token.balanceOf(investorA.address)).to.equal(1_000_000n - 600n + 2n * 30n);

    await bond.connect(issuer).initRedemptionPhase();
    await expect(bond.connect(issuer).initiateSettlement()).to.emit(bond, "TradeSettled");
    expect(await bond.processState()).to.equal(State.Matured);
    expect(await token.balanceOf(investorB.address)).to.equal(1_000_000n + 2n * 20n);
  });

  it("defaults if the issuer cannot pay a coupon", async function () {
    const { bond, terms, issuer } = await issuedBond();
    await time.increaseTo(terms.couponDates[0]);
    await expect(bond.connect(issuer).initiateSettlement()).to.emit(bond, "Defaulted").withArgs("Coupon payment failed");
    expect(await bond.processState()).to.equal(State.Defaulted);
  });

  it("anybody can declare a default once the grace period is exceeded", async function () {
    const { bond, terms, outsider } = await issuedBond();
    await expect(bond.connect(outsider).declareDefault()).to.be.revertedWith("No payment overdue");
    await time.increaseTo(terms.couponDates[0] + Number(terms.gracePeriod) + 1);
    await expect(bond.connect(outsider).declareDefault()).to.emit(bond, "Defaulted").withArgs("Coupon overdue");
  });

  it("secondary market trade between holders via incept/confirm", async function () {
    const { bond, investorA, investorB, token } = await issuedBond();
    // seller incepts (negative position, receives payment), buyer confirms and pays
    await bond.connect(investorA).inceptTrade(investorB.address, SECURITY_DATA, -100, 105, "otc");
    expect(await bond.pendingConfirmationsFor(investorB.address)).to.equal(1n);
    await token.connect(investorB).approve(await bond.getAddress(), 105n);
    await confirmPending(bond, investorB);
    expect(await bond.balanceOf(investorA.address)).to.equal(500n);
    expect(await bond.balanceOf(investorB.address)).to.equal(500n);
  });

  it("does not support ISDC termination and performSettlement", async function () {
    const { bond, issuer } = await issuedBond();
    await expect(bond.connect(issuer).requestTradeTermination("x", 0)).to.be.revertedWith("Not supported: the bond ends by redemption or default");
    await expect(bond.connect(issuer).performSettlement(0, "")).to.be.revertedWith("Not supported: settlement amounts are calculated on chain");
  });

  it("cancels the issuance and terminates pending subscriptions", async function () {
    const system = await loadFixture(deploySystem);
    const { bond } = await createBond(system);
    await bond.connect(system.issuer).initIssuancePhase();
    await subscribe(bond, system.investorA, system.issuer, 100n, 100n);
    await expect(bond.connect(system.issuer).cancelIssuance()).to.emit(bond, "Cancelled");
    expect(await bond.pendingTradeCount()).to.equal(0n);
    expect(await bond.processState()).to.equal(State.Cancelled);
  });

  it("checks the factory's product codehash against the deployed clone code", async function () {
    const system = await loadFixture(deploySystem);
    const { bond } = await createBond(system);
    const code = await ethers.provider.getCode(await bond.getAddress());
    expect(ethers.keccak256(code)).to.equal(await system.factory.productCodehash());
  });
});
