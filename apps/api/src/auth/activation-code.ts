import { createHmac, timingSafeEqual } from "node:crypto";

export const PHONE_E164_PATTERN = String.raw`^\+[1-9][0-9]{7,14}$`;

export function isPhoneE164(value: string): boolean {
  return new RegExp(PHONE_E164_PATTERN).test(value);
}
export function isActivationCode(value: string): boolean {
  return /^[0-9]{8}$/.test(value);
}
export function hashActivationCode(code: string, secret: string): string {
  if (!isActivationCode(code)) throw new Error("Activation code must contain exactly eight digits");
  if (Buffer.byteLength(secret) < 32) throw new Error("Activation-code secret must be at least 32 bytes");
  return createHmac("sha256", secret).update(code, "utf8").digest("hex");
}
export function safeHashEqual(left: string, right: string): boolean {
  if (!/^[a-f0-9]{64}$/i.test(left) || !/^[a-f0-9]{64}$/i.test(right)) return false;
  return timingSafeEqual(Buffer.from(left, "hex"), Buffer.from(right, "hex"));
}

export function isAdminRole(role: string): boolean {
  return role === "admin" || role === "owner";
}

export function canManageTargetRole(actorRole: string, targetRole: string): boolean {
  return actorRole === "owner" || targetRole === "user";
}
