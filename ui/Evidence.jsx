import React, { useState, useRef, useEffect } from "react";
import { cash, label, key, date, formatAmounts, stamp, ticket, api, owner } from "./common";
function Stage({ s }) {
  return (
    <details className={"stage " + s.tone}>
      <summary>
        <span>{s.title}</span>
        <b>{cash(s.amount)}</b>
      </summary>
      <code>{s.source}</code>
      {Object.entries(s.fields).map(([name, val]) => (
        <div className="field" key={name}>
          <span>{name}</span>
          <code>{val || "—"}</code>
        </div>
      ))}
    </details>
  );
}
function Trail({ data }) {
  if (!data) return <p role="status">Looking up records…</p>;
  if (data.error) return <p role="alert">{data.error}</p>;
  const primary = data.steps.filter(
    (s) => s.title !== "Net settlement item" || data.steps.length <= 12,
  );
  const rest = data.steps.filter((s) => !primary.includes(s));
  return (
    <div className="trail">
      <div className="line">
        <h3>Money trail</h3>
        <small>Expand for source</small>
      </div>
      {primary.map((s, i) => (
        <Stage s={s} key={i} />
      ))}
      {rest.length > 0 && (
        <details>
          <summary>Show {rest.length} settlement lines</summary>
          {rest.map((s, i) => (
            <Stage key={i} s={s} />
          ))}
        </details>
      )}
      {data.notes.length > 0 && (
        <details>
          <summary>Reconciliation notes</summary>
          {data.notes.map((s, i) => (
            <p key={i}>{formatAmounts(s)}</p>
          ))}
        </details>
      )}
    </div>
  );
}
function Journal({ id, entries, onSave }) {
  const [note, write] = useState(() => sessionStorage.getItem("draft:" + id) || ""),
    [busy, wait] = useState(false),
    [msg, notify] = useState("");
  const last = entries.at(-1),
    current = last?.state || "Open";
  async function save(state) {
    if (!note.trim() && (state === current || current === "Resolved" || state === "Resolved"))
      return notify("Enter a reason or note first.");
    wait(true);
    try {
      const entry = await api("cases", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ ticket: id, revision: last?.revision || 0, state, note }),
      });
      sessionStorage.removeItem("draft:" + id);
      onSave(entry);
      write("");
      notify("Saved · " + stamp(entry.time));
    } catch (err) {
      notify(err.message);
    } finally {
      wait(false);
    }
  }
  return (
    <div className="journal">
      <div className="line">
        <h3>Investigation</h3>
        <b>{current}</b>
      </div>
      <p>
        Private to this browser for up to 30 days. Use test notes only. Status never changes the
        ledger.
      </p>
      <textarea
        maxLength={1500}
        placeholder="Add a note or give a reason to resolve or reopen"
        aria-label="Investigation note"
        value={note}
        onChange={(e) => {
          write(e.target.value);
          sessionStorage.setItem("draft:" + id, e.target.value);
        }}
      />
      <div className="actions">
        <button disabled={busy || !note.trim()} onClick={() => save(current)}>
          Save note
        </button>
        {current === "Open" && (
          <button disabled={busy} onClick={() => save("Investigating")}>
            Start investigation
          </button>
        )}
        <button
          disabled={busy}
          className="primary"
          onClick={() => save(current === "Resolved" ? "Open" : "Resolved")}
        >
          {current === "Resolved" ? "Reopen" : "Resolve"}
        </button>
      </div>
      <p role="status">{msg}</p>
      {entries
        .slice()
        .reverse()
        .map((e) => (
          <div className="entry" key={e.revision}>
            <b>{e.state}</b> · {stamp(e.time)}
            <p>{e.note}</p>
          </div>
        ))}
    </div>
  );
}
export default function Evidence({ f, r, status, trail, entries, save, close }) {
  const [copy, setCopy] = useState(""),
    [section, show] = useState("Evidence");
  if (!f)
    return (
      <aside>
        {trail?.steps?.length || trail?.notes?.length ? (
          <>
            <h2>{trail.key}</h2>
            <Trail data={trail} />
          </>
        ) : (
          <p>Choose a case or search by reference.</p>
        )}
      </aside>
    );
  const day = r.cashfreeDays[f.payment_id];
  const summary = [
    owner(f) + " review · " + label(f.issue_type),
    [f.order_id, f.payment_id].filter(Boolean).join(" / "),
    f.explanation,
    "At stake " + cash(f.amount) + " · Bank gap " + cash(f.bankGap),
    ...(r.evidence[key(f)] || []),
    f.action,
  ].join("\n");
  return (
    <aside aria-label="Case evidence">
      <div className="line">
        <small>
          {owner(f)} review · {entries.at(-1)?.state || "Open"}
        </small>
        <code>{key(f)}</code>
      </div>
      <h2>{label(f.issue_type)}</h2>
      <p>{formatAmounts(f.explanation)}</p>
      <div className="impact">
        <span>
          At stake<b>{cash(f.amount)}</b>
        </span>
        <span>
          Bank impact<b>{cash(f.bankGap)}</b>
        </span>
      </div>
      <div className="switch">
        {["Evidence", "Investigation"].map((x) => (
          <button key={x} onClick={() => show(x)} aria-pressed={section === x}>
            {x}
            {x === "Investigation" && entries.length ? " · " + entries.length : ""}
          </button>
        ))}
      </div>
      <div hidden={section !== "Investigation"}>
        <Journal id={ticket(r, f)} entries={entries} onSave={save} />
      </div>
      {section === "Evidence" && (
        <>
          <Trail data={trail} />
          {day && (
            <div className="context">
              Cashfree gateway · {date(day)} ·{" "}
              {status?.services?.["Payment Gateway"]?.[day] || "History unavailable"}{" "}
              {status?.stale ? "(cached)" : ""} · Context only
            </div>
          )}
          <strong>Next step</strong>
          <p>{f.action}</p>
          <div className="actions">
            <button
              onClick={async () => {
                try {
                  await navigator.clipboard.writeText(summary);
                  setCopy("Copied");
                } catch {
                  setCopy("Manual copy");
                }
              }}
            >
              {copy || "Copy case summary"}
            </button>
            <button className="primary" onClick={() => show("Investigation")}>
              Review case
            </button>
          </div>
          {copy === "Manual copy" && (
            <textarea aria-label="Case summary" readOnly value={summary} />
          )}
        </>
      )}
      <button className="backQueue" onClick={close}>
        Back to list ↑
      </button>
    </aside>
  );
}
