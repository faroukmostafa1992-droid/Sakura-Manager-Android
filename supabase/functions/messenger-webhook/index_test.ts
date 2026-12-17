import {
  getActiveRoutines,
  getAvailableProducts,
  getAvailableRoutines,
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
  const products = [
    { id: "p1", name: "One", stock: 2 },
    { id: "p2", name: "Two", stock: 1 },
    { id: "p3", name: "Three", stock: 4 },
    { id: "p4", name: "Four", stock: 2 },
    { id: "out", name: "Out of stock", stock: 0 },
    { id: "inactive", name: "Inactive", stock: 5, active: false },
  ];
  const available = getAvailableProducts(products);
  const routines = [{ id: "r1", name: "Routine", active: true }, { id: "off", name: "Inactive routine", active: false }];
  const activeRoutines = getActiveRoutines(routines);
  const result = sanitizeAISelection({
    reply: "  أهلاً بيكي 🌸  ",
    product_ids: ["p1", "unknown", "p1", "p2", "p3", "p4"],
    routine_id: "r1",
  }, available, activeRoutines);
  assert(result.reply === "أهلاً بيكي 🌸", "reply was not trimmed");
  const longReply = sanitizeAISelection({ reply: "ا".repeat(2200) }, available, activeRoutines);
  assert(Array.from(longReply.reply).length === 1800, "reply was not capped to a safe Messenger length");
  assert(result.productIds.join(",") === "p1,p2,p3", "unknown, duplicate, or excess product IDs were retained");
  assert(result.routineId === "r1", "valid routine ID was rejected");

  const fallback = sanitizeAISelection({ reply: "", product_ids: ["unknown", "out", "inactive"], routine_id: "off" }, available, activeRoutines);
  assert(fallback.reply.length > 0, "empty reply did not receive fallback");
  assert(fallback.productIds.length === 0, "unknown product ID was retained");
  assert(fallback.routineId === null, "unknown routine ID was retained");
});

Deno.test("only active products with positive stock and active routines enter the AI catalog", () => {
  const products = [
    { id: "ready", name: "Ready", stock: 2 },
    { id: "empty", name: "Empty", stock: 0 },
    { id: "paused", name: "Paused", stock: 3, active: false },
    { id: "unknown", name: "Unknown stock" },
  ];
  assert(getAvailableProducts(products).map((p) => p.id).join(",") === "ready", "unavailable products entered the AI catalog");
  const routines = [{ id: "live", name: "Live" }, { id: "hidden", name: "Hidden", active: false }];
  assert(getActiveRoutines(routines).map((r) => r.id).join(",") === "live", "inactive routine entered the AI catalog");
});

Deno.test("routines linked to unavailable products are not recommended", () => {
  const available = [{ id: "in-stock", name: "Available", stock: 1 }];
  const routines = [
    { id: "valid", name: "Valid routine", productIds: ["in-stock"] },
    { id: "missing", name: "Missing product routine", productIds: ["out-of-stock"] },
    { id: "mixed", name: "Mixed routine", productIds: ["in-stock", "out-of-stock"] },
    { id: "inactive", name: "Inactive routine", productIds: ["in-stock"], active: false },
  ];
  const result = getAvailableRoutines(routines, available);
  assert(result.map((routine) => routine.id).join(",") === "valid", "routine with unavailable product was retained");
});


Deno.test("malformed AI output cannot select products or routines", () => {
  const products = [{ id: "p1", name: "Available", stock: 2 }];
  const routines = [{ id: "r1", name: "Routine", active: true }];
  const cases: unknown[] = [
    null,
    undefined,
    "not-json-object",
    [],
    { reply: 42, product_ids: ["unknown"], routine_id: 7 },
    { reply: "   ", product_ids: [null, 7, {}, "unknown"], routine_id: "unknown" },
  ];

  for (const candidate of cases) {
    const result = sanitizeAISelection(candidate, products, routines);
    assert(typeof result.reply === "string" && result.reply.length > 0, "malformed reply did not receive a safe fallback");
    assert(result.productIds.length === 0, "malformed AI output selected a product");
    assert(result.routineId === null, "malformed AI output selected a routine");
  }
});

Deno.test("AI selection keeps only unique string IDs from the currently available catalog", () => {
  const products = [
    { id: "available", name: "Available", stock: 1 },
    { id: "empty", name: "Empty", stock: 0 },
  ];
  const routines = [{ id: "routine-live", name: "Live", active: true }];
  const result = sanitizeAISelection({
    reply: "اختيار مناسب 🌸",
    product_ids: ["available", 123, null, "empty", "available", "unknown"],
    routine_id: "routine-live",
  }, getAvailableProducts(products), getActiveRoutines(routines));

  assert(result.productIds.join(",") === "available", "non-string, unavailable, or duplicate IDs were retained");
  assert(result.routineId === "routine-live", "valid active routine was rejected");
});


Deno.test("malformed stock and routine links are treated as unavailable", () => {
  const malformedProducts = [
    { id: "boolean-stock", name: "Boolean", stock: true },
    { id: "string-stock", name: "String", stock: "5" },
    { id: "nan-stock", name: "NaN", stock: Number.NaN },
    { id: "infinite-stock", name: "Infinite", stock: Number.POSITIVE_INFINITY },
    { id: "valid-stock", name: "Valid", stock: 2 },
  ] as unknown as Parameters<typeof getAvailableProducts>[0];
  const available = getAvailableProducts(malformedProducts);
  assert(available.map((product) => product.id).join(",") === "valid-stock", "malformed stock was treated as available");

  const routines = [
    { id: "no-links", name: "No links" },
    { id: "valid-link", name: "Valid link", productIds: ["valid-stock"] },
    { id: "string-links", name: "String links", productIds: "valid-stock" as unknown as string[] },
    { id: "invalid-id", name: "Invalid ID", productIds: [7] as unknown as string[] },
  ];
  const safeRoutines = getAvailableRoutines(
    routines as unknown as Parameters<typeof getAvailableRoutines>[0],
    available,
  );
  assert(safeRoutines.map((routine) => routine.id).join(",") === "no-links,valid-link", "malformed routine links were accepted");
});
