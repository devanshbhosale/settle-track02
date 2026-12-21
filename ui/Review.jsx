import React, { useState, useRef, useEffect } from "react";
import { cash, label, key, ticket, priority, lanes, states, api, owner } from "./common";
import Evidence from "./Evidence";
function exportRows(rows) {
  const fields = ["issue_type", "order_id", "payment_id", "amount", "explanation"];
  const lines = rows.map((row) =>
    fields
      .map(
        (field) =>
          '"' +
          (field === "amount" ? (row.amount / 100).toFixed(2) : row[field]).replaceAll('"', '""') +
          '"',
      )
      .join(","),
  );
  const a = document.createElement("a");
  a.href = URL.createObjectURL(
    new Blob([[fields.join(","), ...lines].join("\r\n") + "\r\n"], {
      type: "text/csv;charset=utf-8",
    }),
  );
  a.download = "filtered-exceptions.csv";
  a.click();
  setTimeout(() => URL.revokeObjectURL(a.href), 1000);
}
const defaults = {
  team: "All",
  state: "All",
  issue: "",
  gateway: "",
  priority: "",
  min: "",
  max: "",
  query: "",
};
export default function Review({ desk, status, history, save }) {
  const r = desk.report;
  const [filters, set] = useState(defaults),
    [picked, pick] = useState(""),
    [order, sort] = useState({ field: "amount", dir: -1 }),
    [extra, expand] = useState(false),
    [trail, receive] = useState(null),
    [exact, lookup] = useState(null),
    [marks, mark] = useState([]),
    [brief, briefing] = useState("");
  const search = useRef(),
    queue = useRef(),
    detail = useRef();
  const { team, state, issue, gateway, priority: level, min, max, query } = filters;
  const id = (f) => ticket(r, f);
  const entries = (f) => history.filter((e) => e.ticket === id(f));
  const stateOf = (f) => entries(f).at(-1)?.state || "Open";
  const route = (f) => desk.routes[key(f)] || "Other";
  const patch = (change) => {
    set({ ...filters, ...change });
    pick("");
    mark([]);
    if (queue.current) queue.current.scrollTop = 0;
  };
  const reset = () => patch(defaults);
  const term = query.trim().toLowerCase();
  const number = term.replace(/[₹,\s]/g, "");
  useEffect(() => {
    lookup(null);
    if (!term) return;
    const controller = new AbortController();
    const timer = setTimeout(
      () =>
        api("trail?query=" + encodeURIComponent(term), { signal: controller.signal })
          .then((data) => {
            if (!controller.signal.aborted) lookup(data);
          })
          .catch(() => {}),
      220,
    );
    return () => {
      clearTimeout(timer);
      controller.abort();
    };
  }, [term, desk.snapshot]);
  const group = r.issues.filter((f) => team === "All" || owner(f) === team);
  const rows = group.filter((f) => {
    if (
      (state !== "All" && stateOf(f) !== state) ||
      (issue && issue !== f.issue_type) ||
      (gateway && gateway !== route(f)) ||
      (level && priority(f) !== level)
    )
      return false;
    if (
      (min && f.amount < Math.round(Number(min) * 100)) ||
      (max && f.amount > Math.round(Number(max) * 100))
    )
      return false;
    const content = [
      f.order_id,
      f.payment_id,
      label(f.issue_type),
      f.explanation,
      ...(r.evidence[key(f)] || []),
    ]
      .join(" ")
      .toLowerCase();
    if (term.startsWith("₹"))
      return /^\d+(\.\d{1,2})?$/.test(number) && Math.round(Number(number) * 100) === f.amount;
    return (
      !term ||
      content.includes(term) ||
      exact?.key === key(f) ||
      (/^\d+(\.\d{1,2})?$/.test(number) && Math.round(Number(number) * 100) === f.amount)
    );
  });
  const sortValue = (f) =>
    ({ amount: f.amount, issue: label(f.issue_type), ref: key(f), state: stateOf(f) })[order.field];
  rows.sort(
    (a, b) =>
      order.dir *
      (order.field === "amount" ? a.amount - b.amount : sortValue(a).localeCompare(sortValue(b))),
  );
  const index = Math.max(
    0,
    rows.findIndex((x) => id(x) === picked),
  );
  const f = rows[index];
  const ref = f && key(f);
  useEffect(() => {
    receive(null);
    if (!ref) return;
    let active = true;
    api("trail?query=" + encodeURIComponent(ref))
      .then((data) => {
        if (active) receive(data);
      })
      .catch((err) => {
        if (active) receive({ error: err.message });
      });
    return () => {
      active = false;
    };
  }, [ref, desk.snapshot]);
  function select(i, mobile = false) {
    if (!rows[i]) return;
    pick(id(rows[i]));
    requestAnimationFrame(() => {
      const row = queue.current?.querySelectorAll(".caseRow")[i];
      if (mobile && innerWidth <= 850) detail.current?.scrollIntoView({ block: "start" });
      else if (row) {
        row.focus({ preventScroll: true });
        if (row.offsetTop < queue.current.scrollTop + 46)
          queue.current.scrollTop = row.offsetTop - 46;
        else if (
          row.offsetTop + row.offsetHeight >
          queue.current.scrollTop + queue.current.clientHeight
        )
          queue.current.scrollTop = row.offsetTop + row.offsetHeight - queue.current.clientHeight;
      }
    });
  }
  useEffect(() => {
    function handle(e) {
      if (
        queue.current?.closest("[hidden]") ||
        e.altKey ||
        e.ctrlKey ||
        e.metaKey ||
        document.querySelector("dialog[open]")
      )
        return;
      if (e.key === "Escape" && e.target === search.current) {
        patch({ query: "" });
        search.current.blur();
        return;
      }
      if (e.target.closest("input,textarea,select,summary,button:not(.caseRow)")) return;
      if (e.key === "/") {
        e.preventDefault();
        search.current.focus();
        search.current.select();
      }
      if (["ArrowUp", "ArrowDown"].includes(e.key)) {
        e.preventDefault();
        select(index + (e.key === "ArrowUp" ? -1 : 1));
      }
    }
    window.addEventListener("keydown", handle);
    return () => window.removeEventListener("keydown", handle);
  });
  const selected = rows.filter((x) => marks.includes(id(x)));
  const subset = selected.length ? selected : rows;
  const gap = subset.reduce((n, x) => n + x.bankGap, 0);
  const briefText = [
    r.month + " · " + subset.length + " cases · Bank impact " + cash(gap),
    ...lanes.slice(1).map((l) => {
      const cases = subset.filter((x) => owner(x) === l);
      return (
        l + " · " + cases.length + " cases · " + cash(cases.reduce((n, x) => n + x.bankGap, 0))
      );
    }),
    ...subset
      .slice(0, 5)
      .map(
        (x) =>
          key(x) +
          " · " +
          label(x.issue_type) +
          " · " +
          cash(x.amount) +
          " · " +
          stateOf(x) +
          " · " +
          x.action,
      ),
  ].join("\n");
  const groupTotals = lanes
    .slice(1)
    .map((name) => ({
      name,
      amount: r.issues.filter((x) => owner(x) === name).reduce((a, x) => a + x.bankGap, 0),
    }));
  const showShares = r.gap > 0 && groupTotals.every((x) => x.amount >= 0);
  const countFilters = [level, gateway, issue, min, max].filter(Boolean).length;
  const sortBy = (k, name) => (
    <button onClick={() => sort({ field: k, dir: order.field === k ? -order.dir : 1 })}>
      {name}
      {order.field === k ? (order.dir < 0 ? " ↓" : " ↑") : ""}
    </button>
  );
  return (
    <>
      {showShares && (
        <div className="gapStrip" aria-label="Share of the bank gap by team">
          {groupTotals
            .filter((x) => x.amount > 0)
            .map(({ name, amount }) => (
              <button
                key={name}
                className={name}
                style={{ flexGrow: amount }}
                onClick={() => patch({ ...defaults, team: name })}
                title={name + " · " + cash(amount)}
                aria-label={"Filter " + name + " · " + ((100 * amount) / r.gap).toFixed(1) + "%"}
              />
            ))}
        </div>
      )}
      <div className="teams">
        {lanes.map((name) => {
          const items = r.issues.filter((x) => name === "All" || owner(x) === name);
          const total = items.reduce((sum, x) => sum + x.bankGap, 0);
          return (
            <button
              key={name}
              aria-pressed={team === name}
              onClick={() => patch({ ...defaults, team: name })}
            >
              <span>
                {name} <small>{items.length}</small>
                {showShares && total > 0 && name !== "All" && (
                  <em className={"share " + name}>{((100 * total) / r.gap).toFixed(1)}%</em>
                )}
              </span>
              <b>{total ? cash(total) : "No bank gap"}</b>
            </button>
          );
        })}
      </div>
      <div className="tools">
        <h2>
          Exceptions <sup>{rows.length}</sup>
        </h2>
        <input
          ref={search}
          type="search"
          value={query}
          placeholder="Order, payment, UTR, AWB or ₹"
          aria-label="Search orders or references"
          onChange={(e) => patch({ query: e.target.value })}
        />
        <button
          className="urgent"
          aria-pressed={level === "High"}
          onClick={() => patch({ priority: level === "High" ? "" : "High" })}
        >
          ₹1,000+
        </button>
        <button aria-expanded={extra} onClick={() => expand(!extra)}>
          Filters {countFilters || ""} {extra ? "−" : "+"}
        </button>
        <a className="primary" href="/api/exceptions.csv">
          Export all CSV ↓
        </a>
      </div>
      {extra && (
        <div className="advanced">
          {[
            ["issue", "Issue", Array.from(new Set(r.issues.map((x) => x.issue_type)))],
            ["gateway", "Channel", Array.from(new Set(Object.values(desk.routes)))],
            ["priority", "Priority", ["High", "Overdue", "Customer", "Review"]],
          ].map(([k, title, list]) => (
            <label key={k}>
              {title}
              <select value={filters[k]} onChange={(e) => patch({ [k]: e.target.value })}>
                <option value="">All</option>
                {list.map((x) => (
                  <option key={x} value={x}>
                    {label(x)}
                  </option>
                ))}
              </select>
            </label>
          ))}
          {["min", "max"].map((x) => (
            <label key={x}>
              {x === "min" ? "Min ₹" : "Max ₹"}
              <input
                type="number"
                min="0"
                step=".01"
                value={filters[x]}
                onChange={(e) => patch({ [x]: e.target.value })}
              />
            </label>
          ))}
          <button onClick={reset}>Reset</button>
          <p>
            High starts at ₹1,000. Overdue marks smaller late settlements and COD payments. Customer
            marks other duplicate charges and failed refunds.
          </p>
        </div>
      )}
      <div className="desk">
        <div className="listSide">
          <div className="switch">
            {["All", ...states].map((s) => (
              <button key={s} aria-pressed={s === state} onClick={() => patch({ state: s })}>
                {s} <b>{group.filter((x) => s === "All" || stateOf(x) === s).length}</b>
              </button>
            ))}
          </div>
          {selected.length > 0 && (
            <div className="scenario">
              <b>
                {selected.length} selected · {cash(gap)} bank impact
              </b>
              <span>
                {gap > 0
                  ? "If recovered, the gap would be " + cash(r.gap - gap)
                  : "No net shortfall in this selection."}
              </span>
              <button onClick={() => mark([])}>Clear selection</button>
            </div>
          )}
          <div className="queue" ref={queue}>
            <div className="gridRow titles">
              <input
                type="checkbox"
                aria-label="Select all visible cases"
                checked={rows.length > 0 && selected.length === rows.length}
                disabled={!rows.length}
                onChange={(e) => mark(e.target.checked ? rows.map(id) : [])}
              />
              {sortBy("issue", "Issue")}
              {sortBy("ref", "Reference")}
              {sortBy("state", "Status")}
              {sortBy("amount", "At stake")}
            </div>
            {rows.map((x, i) => (
              <div className={"gridRow " + (f === x ? "active" : "")} key={id(x)}>
                <input
                  type="checkbox"
                  aria-label={"Select " + key(x)}
                  checked={marks.includes(id(x))}
                  onChange={(e) =>
                    mark(e.target.checked ? [...marks, id(x)] : marks.filter((y) => y !== id(x)))
                  }
                />
                <button className="caseRow" aria-pressed={f === x} onClick={() => select(i, true)}>
                  <span>
                    {label(x.issue_type)}
                    <small className={priority(x)}>
                      {priority(x)} · {route(x)}
                    </small>
                  </span>
                  <code>{key(x)}</code>
                  <span className={"state " + stateOf(x)}>{stateOf(x)}</span>
                  <b>{cash(x.amount)}</b>
                </button>
              </div>
            ))}
            {!rows.length && (
              <p>
                No matching exceptions.{" "}
                {exact?.steps?.length || exact?.notes?.length
                  ? "Order history available."
                  : "Check the reference or change filters."}{" "}
                <button onClick={reset}>Reset filters</button>
              </p>
            )}
          </div>
          <div className="bulk">
            <span>
              {subset.length} {selected.length ? "selected" : "shown"} · Bank impact{" "}
              <b>{cash(gap)}</b>
            </span>
            <button disabled={!subset.length} onClick={() => exportRows(subset)}>
              Export {selected.length ? "selection" : "filtered"}
            </button>
            <button
              disabled={!subset.length}
              onClick={async () => {
                try {
                  await navigator.clipboard.writeText(briefText);
                  briefing("Copied");
                  setTimeout(() => briefing(""), 2000);
                } catch {
                  briefing("manual");
                }
              }}
            >
              {brief === "Copied" ? "Copied" : "Copy handover"}
            </button>
          </div>
          {brief === "manual" && <textarea readOnly aria-label="Handover" value={briefText} />}
          <small className="hint">
            / Search · ↑ ↓ Navigate · Esc Clear search · Handover includes the first five cases
          </small>
        </div>
        <div ref={detail} className="detail">
          <Evidence
            key={f ? id(f) : term}
            f={f}
            r={r}
            trail={f ? trail : exact}
            entries={f ? entries(f) : []}
            status={status}
            save={save}
            close={() => queue.current.scrollIntoView()}
          />
        </div>
      </div>
    </>
  );
}
