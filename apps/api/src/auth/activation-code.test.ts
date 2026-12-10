import test from "node:test";
import assert from "node:assert/strict";
import { hashActivationCode, isActivationCode, isPhoneE164, safeHashEqual, isAdminRole, canManageTargetRole } from "./activation-code.js";
const secret = "ci-only-test-secret-with-at-least-32-bytes";

test("validates E.164 phone numbers", () => {
  assert.equal(isPhoneE164("+4915112345678"), true);
  assert.equal(isPhoneE164("+989121234567"), true);
  assert.equal(isPhoneE164("09121234567"), false);
  assert.equal(isPhoneE164("+0123456789"), false);
  assert.equal(isPhoneE164("+123"), false);
});
test("validates exactly eight ASCII activation digits", () => {
  assert.equal(isActivationCode("01234567"), true);
  assert.equal(isActivationCode("1234567"), false);
  assert.equal(isActivationCode("123456789"), false);
  assert.equal(isActivationCode("1234abcd"), false);
  assert.equal(isActivationCode("۱۲۳۴۵۶۷۸"), false);
});
test("uses a keyed HMAC instead of storing the raw code", () => {
  const digest = hashActivationCode("01234567", secret);
  assert.match(digest, /^[a-f0-9]{64}$/);
  assert.notEqual(digest, "01234567");
  assert.equal(hashActivationCode("01234567", secret), digest);
  assert.notEqual(digest, hashActivationCode("01234567", secret + "-different"));
});
test("compares only valid fixed-length hashes in constant time", () => {
  const digest = hashActivationCode("12345678", secret);
  assert.equal(safeHashEqual(digest, digest), true);
  assert.equal(safeHashEqual(digest, hashActivationCode("87654321", secret)), false);
  assert.equal(safeHashEqual(digest, "not-a-hash"), false);
  assert.equal(safeHashEqual("ab", "ab"), false);
});
test("rejects malformed codes and weak secrets", () => {
  assert.throws(() => hashActivationCode("1234567", secret));
  assert.throws(() => hashActivationCode("12345678", "short"));
});

test("only administrator and owner roles can use management-panel password login", () => {
  assert.equal(isAdminRole("admin"), true);
  assert.equal(isAdminRole("owner"), true);
  assert.equal(isAdminRole("user"), false);
  assert.equal(isAdminRole("pending_activation"), false);
});

test("ordinary admins can manage users but only owners can manage privileged accounts", () => {
  assert.equal(canManageTargetRole("admin", "user"), true);
  assert.equal(canManageTargetRole("admin", "admin"), false);
  assert.equal(canManageTargetRole("admin", "owner"), false);
  assert.equal(canManageTargetRole("owner", "user"), true);
  assert.equal(canManageTargetRole("owner", "admin"), true);
  assert.equal(canManageTargetRole("owner", "owner"), true);
});
