const cash = (n) =>
  "₹" + (n / 100).toLocaleString("en-IN", { minimumFractionDigits: 2, maximumFractionDigits: 2 });
const names = {
  SETTLEMENT_ITEM_MISMATCH: "Payout line mismatch",
  MISSING_BANK_CREDIT: "Missing bank credit",
  BANK_AMOUNT_MISMATCH: "Bank amount mismatch",
  COD_OVERDUE: "COD overdue",
  COD_SHORT_REMITTANCE: "COD shortfall",
  DUPLICATE_PAYMENT: "Duplicate charge",
  ORPHAN_PAYMENT: "No store order",
  PAID_WITHOUT_CAPTURE: "No capture",
  PAYMENT_AMOUNT_MISMATCH: "Capture mismatch",
  REFUND_FAILED: "Failed refund",
  UNSETTLED_PAYMENT: "Unsettled payment",
};
const label = (t) => names[t] || t.replaceAll("_", " ");
const key = (f) => f.order_id || f.payment_id;
const date = (s) =>
  new Date(s + "T00:00:00").toLocaleDateString("en-GB", {
    day: "numeric",
    month: "short",
    year: "numeric",
  });

const formatAmounts = (text) =>
  text.replace(/₹(-?\d+\.\d{2})/g, (_, amount) => cash(Math.round(Number(amount) * 100)));
const stamp = (s) =>
  new Date(s).toLocaleString("en-IN", {
    day: "numeric",
    month: "short",
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
    timeZone: "Asia/Kolkata",
  }) + " IST";
const ticket = (r, f) => [r.month, f.issue_type, f.order_id, f.payment_id, f.amount].join("|");
const priority = (f) =>
  f.amount >= 100000
    ? "High"
    : f.issue_type === "COD_OVERDUE" || f.issue_type === "UNSETTLED_PAYMENT"
      ? "Overdue"
      : f.issue_type === "REFUND_FAILED" || f.issue_type === "DUPLICATE_PAYMENT"
        ? "Customer"
        : "Review";
const lanes = ["All", "Bank", "Courier", "Payments", "Support"];
const states = ["Open", "Investigating", "Resolved"];
const fileNames = [
  "store_orders",
  "razorpay_payments",
  "razorpay_settlements",
  "cashfree_payments",
  "cashfree_settlements",
  "refunds",
  "chargebacks",
  "cod_remittances",
  "bank_statement",
];
async function api(path, options = {}) {
  const r = await fetch("/api/" + path, { cache: "no-store", ...options });
  if (!r.ok)
    throw Error(
      {
        400: "Check the request and refresh the page.",
        403: "Check your import key.",
        409: "The report or case changed. Refresh to review the latest version.",
        422: "Check your file names, headers and values, or provide a reason for the change.",
        413: "The file or request is too large.",
      }[r.status] || "Cannot reach the server. Please try again.",
    );
  return r.headers.get("content-type")?.includes("json") ? r.json() : null;
}
function owner(f) {
  const t = f.issue_type;
  if (t.startsWith("COD_")) return "Courier";
  if (t.includes("BANK")) return "Bank";
  if (["DUPLICATE_PAYMENT", "REFUND_FAILED", "ORPHAN_PAYMENT"].includes(t)) return "Support";
  return "Payments";
}

export {
  cash,
  label,
  key,
  date,
  formatAmounts,
  stamp,
  ticket,
  priority,
  lanes,
  states,
  fileNames,
  api,
  owner,
};
