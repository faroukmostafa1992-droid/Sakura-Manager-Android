import {
  safeImageUrl,
  sanitizeAISelection,
  verifyMetaSignature,
} from "./index.ts";

function assert(condition: unknown, message: string): asserts condition {
  if (!condition) throw new Error(message);
}

Deno.test("Meta signature verification accepts only the correct HMAC", async () => {
  const secret = "unit-test-secret";
  const body = '{"object":"page"}';
  const key = await crypto.subtle.importKey(
    "raw", new TextEncoder().encode(secret), { name: "HMAC", hash: "SHA-256" }, false, ["sign"],
  );
  const digest = new Uint8Array(await crypto.subtle.sign("HMAC", key, new TextEncoder().encode(body)));
  const signature = "sha256=" + [...digest].map((b) => b.toString(16).padStart(2, "0")).join("");
  assert(await verifyMetaSignature(body, signature, secret), "valid signature was rejected");
  assert(!await verifyMetaSignature(body, null, secret), "missing signature was accepted");
  assert(!await verifyMetaSignature(body, signature, "wrong-secret"), "wrong secret was accepted");
});

Deno.test("image URLs must be valid HTTPS URLs", () => {
  assert(safeImageUrl("https://cdn.example.com/item.jpg") === "https://cdn.example.com/item.jpg", "HTTPS URL rejected");
  assert(safeImageUrl("http://cdn.example.com/item.jpg") === null, "HTTP URL accepted");
  assert(safeImageUrl("javascript:alert(1)") === null, "javascript URL accepted");
  assert(safeImageUrl("not a URL") === null, "malformed URL accepted");
  assert(safeImageUrl(null) === null, "non-string URL accepted");
});

Deno.test("AI selections are restricted to known catalog IDs and three products", () => {
  const products = [{ id: "p1", name: "One" }, { id: "p2", name: "Two" }, { id: "p3", name: "Three" }, { id: "p4", name: "Four" }];
  const routines = [{ id: "r1", name: "Routine" }];
  const result = sanitizeAISelection({
    reply: "  أهلاً بيكي 🌸  ",
    product_ids: ["p1", "unknown", "p1", "p2", "p3", "p4"],
    routine_id: "r1",
  }, products, routines);
  assert(result.reply === "أهلاً بيكي 🌸", "reply was not trimmed");
  assert(result.productIds.join(",") === "p1,p2,p3", "unknown, duplicate, or excess product IDs were retained");
  assert(result.routineId === "r1", "valid routine ID was rejected");

  const fallback = sanitizeAISelection({ reply: "", product_ids: ["unknown"], routine_id: "missing" }, products, routines);
  assert(fallback.reply.length > 0, "empty reply did not receive fallback");
  assert(fallback.productIds.length === 0, "unknown product ID was retained");
  assert(fallback.routineId === null, "unknown routine ID was retained");
});
