import React, { useState, useEffect, useRef } from "react";
import { createRoot } from "react-dom/client";
import "./style.css";

import { api, cash, date, stamp } from "./common";
import Review from "./Review";
import Import from "./Import";
function Balance({ r, totals }) {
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
        <div className="breakdown">
          <div className="math">
            <strong>Net expected</strong>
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
          </div>
          <div className="math">
            <strong>Bank credits by channel</strong>
            {Object.entries(totals).map(([k, v]) => (
              <p key={k}>
                {k}
                <b>{cash(v)}</b>
              </p>
            ))}
            <p>
              Total credited<b>{cash(r.received)}</b>
            </p>
          </div>
          <div className="math">
            <strong>Remaining balance</strong>
            <p>
              In transit<b>{cash(r.transit)}</b>
            </p>
            <p>
              Explained gap<b>{cash(r.gap)}</b>
            </p>
            <p>
              Unexplained<b>{cash(residual)}</b>
            </p>
            <p>
              Net expected less bank credits and money in transit leaves the bank gap. A customer
              may still need a refund even if the bank received the full settlement.
            </p>
          </div>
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

function Deliveries({ events, last, error }) {
  const [mode, select] = useState("All");
  const dup = events.counts.Duplicate || 0;
  const rejected = Object.values(events.counts).reduce((a, b) => a + b, 0) - dup;
  const rows = events.log.filter(
    (e) =>
      mode === "All" ||
      (mode === "Rejected" ? !["Duplicate", "Accepted"].includes(e.outcome) : mode === e.outcome),
  );
  return (
    <section className="deliveries">
      <div className="line">
        <h2>Webhook activity</h2>
        <span>{error ? "Offline" : "Checked " + stamp(last)}</span>
      </div>
      <p>
        Signed endpoint · Polls every 10 seconds. Offline archive excluded. Rejected and duplicate
        counts start with monitoring.
      </p>
      <div className="teams">
        {Object.entries({
          All: events.count + dup + rejected,
          Accepted: events.count,
          Duplicate: dup,
          Rejected: rejected,
        }).map(([k, n]) => (
          <button key={k} onClick={() => select(k)} aria-pressed={k === mode}>
            {k === "Accepted" ? "Unique" : k === "All" ? "Received" : k}
            <b>{n.toLocaleString("en-IN")}</b>
          </button>
        ))}
      </div>
      <p>Latest 30 deliveries · {mode}</p>
      {!rows.length && <p>No matching deliveries. Waiting at /webhooks/payments.</p>}
      {rows.map((e, i) => {
        const d = events.latest.find((x) => x.id === e.id);
        return (
          <div key={i} className="event">
            <span>{stamp(e.time)}</span>
            <b
              className={
                e.outcome === "Accepted" ? "good" : e.outcome === "Duplicate" ? "pending" : "bad"
              }
            >
              {e.outcome}
            </b>
            <code>{e.id || "Payload discarded"}</code>
            {d && (
              <span>
                {d.type} · {d.data.order_id}
              </span>
            )}
          </div>
        );
      })}
    </section>
  );
}
function App() {
  const [desk, setDesk] = useState(),
    [events, feed] = useState(),
    [history, update] = useState([]),
    [status, setStatus] = useState(),
    [tab, show] = useState("Review"),
    [error, fail] = useState(""),
    [last, checked] = useState(),
    [open, toggle] = useState(false);
  const modal = useRef();
  useEffect(() => {
    let active = true,
      busy = false,
      version = "";
    async function sync() {
      if (busy) return;
      busy = true;
      try {
        const e = await api("events");
        if (!active) return;
        const current = e.version + "-" + e.count;
        if (current !== version) {
          const [d, h] = await Promise.all([api("desk"), api("cases")]);
          if (!active) return;
          setDesk(d);
          update(h);
          version = current;
        }
        feed(e);
        checked(Date.now());
        fail("");
      } catch (err) {
        if (active) fail(err.message);
      } finally {
        busy = false;
      }
    }
    function refresh() {
      api("cashfree-status")
        .then(setStatus)
        .catch(() => setStatus(null));
    }
    sync();
    refresh();
    const timer = setInterval(sync, 10000),
      provider = setInterval(refresh, 900000);
    return () => {
      active = false;
      clearInterval(timer);
      clearInterval(provider);
    };
  }, []);
  if (!desk || !events)
    return (
      <main className="loading" role="status">
        <h1>Settle</h1>
        <p>{error || "Matching orders to the bank statement…"}</p>
        {error ? (
          <button onClick={() => location.reload()}>Retry</button>
        ) : (
          <>
            <div />
            <div />
            <div />
          </>
        )}
      </main>
    );
  const r = desk.report;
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
          <span className="checked">Reconciled {stamp(desk.at)}</span>
          <button
            onClick={() => {
              toggle(true);
              modal.current.showModal();
            }}
          >
            Import month
          </button>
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
        <Balance r={r} totals={desk.totals} />
        <div hidden={tab !== "Review"}>
          <Review
            desk={desk}
            status={status}
            history={history}
            save={(entry) => update((prev) => [...prev, entry])}
          />
        </div>
        {tab === "Events" && <Deliveries events={events} last={last} error={error} />}
        {tab === "Cashfree" && <History status={status} month={r.month} />}
      </main>
      <dialog ref={modal} onClose={() => toggle(false)}>
        {open && <Import desk={desk} close={() => modal.current.close()} />}
      </dialog>
    </>
  );
}
createRoot(document.getElementById("root")).render(<App />);
