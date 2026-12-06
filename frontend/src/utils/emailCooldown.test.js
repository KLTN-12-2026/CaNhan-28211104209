import assert from "node:assert/strict";
import test from "node:test";
import { COOLDOWN_SECONDS, resendSecondsLeft } from "./emailCooldown.js";

const sent = "2026-11-27T01:00:00Z", at = seconds => Date.parse(sent) + seconds * 1000;

test("the wait counts from when the server sent the code, not from opening the page", () => {
  assert.equal(COOLDOWN_SECONDS, 60);
  assert.equal(resendSecondsLeft(sent, at(0)), 60);
  assert.equal(resendSecondsLeft(sent, at(15)), 45);
  assert.equal(resendSecondsLeft(sent, at(59.2)), 1);
  assert.equal(resendSecondsLeft(sent, at(60)), 0);
  assert.equal(resendSecondsLeft(sent, at(600)), 0, "reopened long after: resend is available at once");
});

test("no or unreadable send time leaves the button to the server, and a clock ahead never waits more than the cooldown", () => {
  for (const value of [null, undefined, "", "not a date"]) assert.equal(resendSecondsLeft(value, at(0)), 0);
  assert.equal(resendSecondsLeft(sent, at(-120)), 60);
});
