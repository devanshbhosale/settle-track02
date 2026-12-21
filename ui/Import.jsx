import React, { useState, useRef, useEffect } from "react";
import { api, cash, fileNames } from "./common";
export default function Import({ close, desk }) {
  const [files, setFiles] = useState({}),
    [preview, setPreview] = useState(null),
    [msg, set] = useState(""),
    [busy, wait] = useState(false);
  const input = useRef();
  function choose(list) {
    const next = { ...files },
      bad = [];
    for (const f of list) {
      const name = f.name.replace(/\.csv$/, "");
      if (
        !f.name.endsWith(".csv") ||
        !fileNames.includes(name) ||
        !f.size ||
        f.size > 6 * 1024 * 1024
      )
        bad.push(f.name);
      else next[name] = f;
    }
    setFiles(next);
    setPreview(null);
    set(bad.length ? "Check file type, name or size for " + bad.join(", ") : "");
  }
  async function submit(e) {
    e.preventDefault();
    wait(true);
    set("");
    const data = new FormData();
    for (const f of Object.values(files)) data.append("files", f);
    const opts = { method: "POST", headers: { "X-Import-Key": input.current.value }, body: data };
    try {
      if (preview) {
        opts.headers["If-Match"] = preview.snapshot;
        await api("import", opts);
        location.reload();
      } else {
        const result = await api("import/preview", opts);
        setPreview({ ...result, snapshot: desk.snapshot });
      }
    } catch (err) {
      set(err.message);
      setPreview(null);
    } finally {
      wait(false);
    }
  }
  const count = Object.keys(files).length;
  return (
    <form onSubmit={submit}>
      <div className="line">
        <h2>Import a month</h2>
        <button type="button" disabled={busy} onClick={close}>
          Cancel
        </button>
      </div>
      <p>Use fictional data only. Applying a report replaces the active month for everyone.</p>
      <label
        className="drop"
        onDragOver={(e) => e.preventDefault()}
        onDrop={(e) => {
          e.preventDefault();
          if (!busy) choose(e.dataTransfer.files);
        }}
      >
        Drop CSV files here or browse · {count} of 9
        <input
          type="file"
          multiple
          accept=".csv"
          disabled={busy}
          onChange={(e) => {
            choose(e.target.files);
            e.target.value = "";
          }}
        />
      </label>
      <div className="manifest">
        {fileNames.map((n) => (
          <div className="line" key={n}>
            <code>{n}.csv</code>
            <span>
              {preview ? preview.sizes[n] + " rows" : files[n] ? "✓ Selected" : "Missing"}
            </span>
          </div>
        ))}
      </div>
      <label>
        Import key
        <input ref={input} required type="password" autoComplete="off" disabled={busy} />
      </label>
      {preview && (
        <section className="context">
          <b>
            {preview.month} · {preview.orders} orders · {preview.issues} exceptions
          </b>
          <p>
            {preview.added} new · {preview.removed} no longer present
          </p>
          {["expected", "received", "transit", "gap"].map((x) => (
            <div className="line" key={x}>
              <span>{x}</span>
              <span>
                {cash(desk.report[x])} → <b>{cash(preview[x])}</b>
              </span>
            </div>
          ))}
          <p>Preview only. No changes saved yet.</p>
        </section>
      )}
      <p role="status">{msg}</p>
      <button disabled={busy || count !== 9} className="primary">
        {busy ? "Checking…" : preview ? "Replace active reports" : "Preview reconciliation"}
      </button>
    </form>
  );
}
