import React, { useState, useEffect, useRef } from "react";
import { createRoot } from "react-dom/client";
import "./style.css";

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
async function api(path, opts) {
  const r = await fetch("/api/" + path, opts);
  if (!r.ok)
    throw Error(
      {
        403: "Check your import key.",
        422: "Check all nine filenames, columns and values.",
        413: "Choose smaller reports.",
      }[r.status] || "Connection failed. Try again.",
    );
  return opts ? null : r.json();
}
function Import({ close }) {
  const [msg, set] = useState("");
  async function send(e) {
    e.preventDefault();
    const data = new FormData(e.currentTarget),
      token = data.get("key");
    data.delete("key");
    if (data.getAll("files").length !== 9) return set("Select all nine CSV files.");
    set("Checking reports…");
    try {
      await api("import", { method: "POST", headers: { "X-Import-Key": token }, body: data });
      location.reload();
    } catch (e) {
      set(e.message);
    }
  }
  return (
    <form onSubmit={send}>
      <h2>Import a month</h2>
      <p>Replace the active reports with nine CSVs. Signed event history stays in the database.</p>
      <p>
        Include store orders, both payment and settlement pairs, COD remittances, chargebacks,
        refunds and the bank statement. Use the original filenames.
      </p>
      <label>
        Reports
        <input required name="files" multiple type="file" accept=".csv" />
      </label>
      <label>
        Import key
        <input name="key" required type="password" />
      </label>
      <p role="status">{msg}</p>
      <button type="button" onClick={close}>
        Cancel
      </button>{" "}
      <button className="primary" disabled={msg.includes("…")}>
        Replace reports
      </button>
    </form>
  );
}
function owner(f) {
  const t = f.issue_type;
  if (t.startsWith("COD_")) return "Courier";
  if (t.includes("BANK")) return "Bank";
  if (["DUPLICATE_PAYMENT", "REFUND_FAILED", "ORPHAN_PAYMENT"].includes(t)) return "Support";
  return "Payments";
}
function Balance({ r }) {
  const residual = r.expected - r.received - r.transit - r.gap;
  return (
    <section className="summary">
      <div className="balance">
        <div className="gap">
          <span>Explained bank gap</span>
          <b>{cash(r.gap)}</b>
        </div>
        <div className="equation">
          <div>
            <span>Net expected</span>
            <b>{cash(r.expected)}</b>
          </div>
          <em>−</em>
          <div>
            <span>Bank credited</span>
            <b>{cash(r.received)}</b>
          </div>
          <em>−</em>
          <div>
            <span>In transit</span>
            <b>{cash(r.transit)}</b>
          </div>
        </div>
      </div>
      <details>
        <summary>
          {residual ? "Unexplained difference " + cash(residual) : "Balanced to the paise"} · View
          calculation
        </summary>
        <div className="math">
          {[
            ["Store gross", r.gross],
            ["Extra captures", r.extra],
            ["Fees and GST", -r.fees],
            ["Refunds", -r.refunds],
            ["Disputes", -r.disputes],
            ["Net expected", r.expected],
          ].map(([name, n]) => (
            <p key={name}>
              {name}
              <b>{cash(n)}</b>
            </p>
          ))}
          <p>
            Net expected less bank credits and money in transit leaves the bank gap. A customer may
            still need a refund even if the bank received the full settlement.
          </p>
        </div>
      </details>
    </section>
  );
}
function History({ status, month }) {
  const days = Object.entries(status?.services || {}).flatMap(([name, records]) =>
    Object.entries(records)
      .filter(([d, state]) => d.startsWith(month) && state !== "Status OK")
      .map(([d, state]) => [name, d, state]),
  );
  return (
    <section className="history">
      <h2>Cashfree service history</h2>
      <p>
        Provider reports for the selected month. An incident on the same date does not prove why a
        payment failed.
      </p>
      {status ? (
        <>
          {Object.entries(status.services).map(([service, records]) => {
            const list = Object.entries(records)
              .filter(([d]) => d.startsWith(month))
              .sort();
            return (
              <div className="calendar" key={service}>
                <b>{service}</b>
                <div>
                  {list.map(([d, state]) => (
                    <span
                      key={d}
                      title={date(d) + " · " + state}
                      className={state === "Status OK" ? "ok" : "incident"}
                    >
                      {d.slice(-2)}
                    </span>
                  ))}
                </div>
                {!list.length && <p>No dates available for this month.</p>}
              </div>
            );
          })}
          {days.map(([name, d, state]) => (
            <p key={name + d}>
              {date(d)} · {name} · {state}
            </p>
          ))}
          <small>
            {status.stale ? "Last available snapshot" : "Checked"} ·{" "}
            {new Date(status.fetchedAt).toLocaleString("en-IN", { timeZone: "Asia/Kolkata" })} IST
          </small>
        </>
      ) : (
        <p>
          {status === null
            ? "Service history unavailable. The ledger is independent of this feed."
            : "Loading service history…"}
        </p>
      )}
      <a href="https://statuspage.cashfree.com/" target="_blank" rel="noreferrer">
        Open Cashfree status page ↗
      </a>
    </section>
  );
}
function Evidence({ f, r, status, trace, q }) {
  const [copied, setCopied] = useState("");
  if (!f)
    return (
      <aside>
        {trace?.length ? (
          <>
            <h2>{q.toUpperCase()}</h2>
            <ol>
              {trace.map((x, i) => (
                <li key={i}>{x}</li>
              ))}
            </ol>
          </>
        ) : (
          <p>Choose an exception or search a store order.</p>
        )}
      </aside>
    );
  const lines = r.evidence[key(f)] || [];
  const day = r.cashfreeDays[f.payment_id];
  const summary = [
    owner(f) + " review · " + label(f.issue_type),
    [f.order_id, f.payment_id].filter(Boolean).join(" / "),
    f.explanation,
    "At stake " + cash(f.amount) + " · Bank gap " + cash(f.bankGap),
    ...lines,
    f.action,
  ].join("\n");
  async function copy() {
    try {
      await navigator.clipboard.writeText(summary);
      setCopied("Copied");
    } catch {
      setCopied("Select and copy the text below");
    }
  }
  return (
    <aside aria-label="Case evidence">
      <div className="pair">
        <small>{owner(f)} review</small>
        <code>{key(f)}</code>
      </div>
      <h2>{label(f.issue_type)}</h2>
      <p>{f.explanation}</p>
      <div className="impact">
        <span>
          At stake <b>{cash(f.amount)}</b>
        </span>
        <span>
          Bank impact <b>{cash(f.bankGap)}</b>
        </span>
      </div>
      <ol>
        {lines.map((v, i) => (
          <li key={i}>{v}</li>
        ))}
      </ol>
      {day && (
        <div className="context">
          Cashfree gateway · {date(day)}
          <br />
          {status?.services?.["Payment Gateway"]?.[day] || "History unavailable"}{" "}
          {status?.stale ? "(cached)" : ""} · Context only
        </div>
      )}
      <strong>Next step</strong>
      <p>{f.action}</p>
      <button onClick={copy}>{copied || "Copy case summary"}</button>
      {copied && copied !== "Copied" && (
        <textarea aria-label="Case summary" readOnly value={summary} />
      )}
    </aside>
  );
}
function Deliveries({ events }) {
  return (
    <section className="deliveries">
      <h2>Signed deliveries</h2>
      <p>
        {events.count.toLocaleString("en-IN")} unique events · Latest eight · Refreshes every 10
        seconds
      </p>
      {!events.latest.length && (
        <p>
          Waiting for signed requests at /webhooks/payments. The offline archive is excluded from
          this count.
        </p>
      )}
      {events.latest.map((e) => (
        <div className="event" key={e.id}>
          <code>{e.id}</code>
          <strong>{e.type}</strong>
          <span>
            {e.data.gateway} · {e.data.order_id}
          </span>
          <b>{cash(Math.round(e.data.amount * 100))}</b>
        </div>
      ))}
    </section>
  );
}
function App() {
  const [r, report] = useState(),
    [events, feed] = useState(),
    [error, fail] = useState(""),
    [status, updateStatus] = useState(),
    [team, selectTeam] = useState("All"),
    [q, search] = useState(""),
    [kind, filter] = useState(""),
    [picked, pick] = useState(),
    [tab, show] = useState("Review"),
    [trace, lookup] = useState();
  const modal = useRef(),
    last = useRef(-1),
    version = useRef();
  useEffect(() => {
    let active = true,
      busy = false;
    async function sync() {
      if (busy) return;
      busy = true;
      try {
        const e = await api("events");
        if (!active) return;
        feed(e);
        if (last.current !== e.count || e.version !== version.current) {
          const next = await api("report");
          if (!active) return;
          report(next);
          last.current = e.count;
          version.current = e.version;
        }
        fail("");
      } catch (e) {
        if (active) fail(e.message);
      } finally {
        busy = false;
      }
    }
    sync();
    const timer = setInterval(sync, 10000);
    return () => {
      active = false;
      clearInterval(timer);
    };
  }, []);
  useEffect(() => {
    function refresh() {
      api("cashfree-status")
        .then(updateStatus)
        .catch(() => updateStatus(null));
    }
    refresh();
    const timer = setInterval(refresh, 900000);
    return () => clearInterval(timer);
  }, []);
  useEffect(() => {
    lookup(null);
    if (!q.trim()) return;
    const controller = new AbortController();
    const t = setTimeout(
      () =>
        fetch("/api/orders/" + encodeURIComponent(q.trim().toUpperCase()), {
          signal: controller.signal,
        })
          .then((res) => res.json())
          .then((x) => lookup(Array.isArray(x) ? x : []))
          .catch(() => {}),
      250,
    );
    return () => {
      clearTimeout(t);
      controller.abort();
    };
  }, [q]);
  if (!r) return <main role="status">{error || "Matching orders to the bank statement…"}</main>;
  const rows = r.issues.filter(
    (f) =>
      (team === "All" || owner(f) === team) &&
      (!kind || kind === f.issue_type) &&
      [f.order_id, f.payment_id, f.explanation, label(f.issue_type)]
        .join(" ")
        .toLowerCase()
        .includes(q.trim().toLowerCase()),
  );
  const f =
    rows.find(
      (a) =>
        a.payment_id === picked?.payment_id &&
        a.order_id === picked?.order_id &&
        a.issue_type === picked?.issue_type,
    ) || rows[0];
  function chooseTeam(name) {
    selectTeam(name);
    search("");
    filter("");
    pick(null);
  }
  return (
    <>
      <header>
        <div className="bar">
          <strong>
            <i aria-hidden="true">≋</i> Settle
          </strong>
          <nav>
            {["Review", "Events", "Cashfree"].map((x) => (
              <button
                key={x}
                aria-pressed={tab === x}
                className={tab === x ? "on" : ""}
                onClick={() => show(x)}
              >
                {x}
                {x === "Events" && " · " + events.count}
              </button>
            ))}
          </nav>
          <button onClick={() => modal.current.showModal()}>Import month</button>
        </div>
      </header>
      <main>
        {error && <p role="alert">Showing last report. {error}</p>}
        <section className="intro">
          <h1>Payment reconciliation</h1>
          <span>
            {new Date(r.month + "-01T00:00:00").toLocaleDateString("en-GB", {
              month: "long",
              year: "numeric",
            })}{" "}
            · {r.orders.toLocaleString("en-IN")} orders · Bank through {date(r.cutoff)} IST
          </span>
        </section>
        <Balance r={r} />
        {tab === "Events" ? (
          <Deliveries events={events} />
        ) : tab === "Cashfree" ? (
          <History status={status} month={r.month} />
        ) : (
          <>
            <div className="teams" aria-label="Filter by responsible team">
              {["All", "Bank", "Courier", "Payments", "Support"].map((name) => {
                const items = r.issues.filter((x) => name === "All" || owner(x) === name);
                const gap = items.reduce((sum, x) => sum + x.bankGap, 0);
                return (
                  <button key={name} aria-pressed={team === name} onClick={() => chooseTeam(name)}>
                    <span>
                      {name} <small>{items.length}</small>
                    </span>
                    <b>{gap ? cash(gap) : "No bank gap"}</b>
                  </button>
                );
              })}
            </div>
            <div className="tools">
              <h2>
                Exceptions <sup>{rows.length}</sup>
              </h2>
              <input
                type="search"
                aria-label="Search orders or references"
                placeholder="Order, UTR or payment"
                value={q}
                onChange={(e) => search(e.target.value)}
              />
              <select
                aria-label="Exception type"
                value={kind}
                onChange={(e) => filter(e.target.value)}
              >
                <option value="">All issues</option>
                {[
                  ...new Set(
                    r.issues
                      .filter((x) => team === "All" || owner(x) === team)
                      .map((f) => f.issue_type),
                  ),
                ]
                  .sort()
                  .map((t) => (
                    <option key={t} value={t}>
                      {label(t)}
                    </option>
                  ))}
              </select>
              <a className="primary" href="/api/exceptions.csv">
                Export all CSV ↓
              </a>
            </div>
            <div className="desk">
              <div className="queue">
                <div className="row titles">
                  <span>Issue</span>
                  <span>Reference</span>
                  <span>At stake ↓</span>
                </div>
                {rows.map((x, i) => (
                  <button
                    key={i}
                    className={"row " + (f === x ? "active" : "")}
                    aria-pressed={f === x}
                    onClick={() => {
                      pick(x);
                      if (innerWidth < 850) document.querySelector("aside").scrollIntoView();
                    }}
                  >
                    <span>{label(x.issue_type)}</span>
                    <code>{key(x)}</code>
                    <b>{cash(x.amount)}</b>
                  </button>
                ))}
                {!rows.length && (
                  <p>
                    No matching exceptions.{" "}
                    {trace?.length ? "Order history available." : "Try another reference."}{" "}
                    <button onClick={() => chooseTeam("All")}>Reset filters</button>
                  </p>
                )}
              </div>
              <Evidence key={JSON.stringify(f)} f={f} r={r} status={status} trace={trace} q={q} />
            </div>
          </>
        )}
      </main>
      <dialog ref={modal}>
        <Import close={() => modal.current.close()} />
      </dialog>
    </>
  );
}
createRoot(document.getElementById("root")).render(<App />);
