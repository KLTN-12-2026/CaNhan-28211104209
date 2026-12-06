import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";
import { URL } from "node:url";

const root = new URL("..", import.meta.url);
const source = path => readFile(new URL(path, root), "utf8");

test("API session preserves email verification and has authenticated verification endpoints", async () => {
  const [auth, context, client] = await Promise.all([
    source("api/auth.js"), source("context/AuthContext.jsx"), source("api/client.js"),
  ]);
  assert.match(auth, /post\("\/auth\/email\/verify", \{ code \}\)/);
  assert.match(auth, /post\("\/auth\/email\/resend"\)/);
  assert.match(context, /emailVerified: nextUser\.emailVerified === true/);
  assert.doesNotMatch(client, /AUTH_SKIP_PATHS = \[[^\]]*email\/verify/);
});

test("verification page exposes six-digit entry and resend cooldown", async () => {
  const page = await source("pages/user/VerifyEmailPage.jsx");
  assert.match(page, /pattern="\[0-9\]\{6\}"/);
  // R3: the wait resumes from the server send time on every visit, instead of restarting at 60 s.
  assert.match(page, /resendSecondsLeft\(profile\?\.emailCodeSentAt\)/);
  assert.match(page, /useState\(null\)/);
  assert.doesNotMatch(page, /useState\(COOLDOWN_SECONDS\)/);
  assert.match(page, /verifyEmail\(code\)/);
  assert.match(page, /resendEmail\(\)/);
});
