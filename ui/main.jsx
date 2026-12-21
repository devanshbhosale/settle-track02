import React,{useState,useEffect,useRef} from 'react'
import {createRoot} from 'react-dom/client'
import './style.css'

const cash=n=>'₹'+(n/100).toLocaleString('en-IN',{minimumFractionDigits:2,maximumFractionDigits:2})
const names={MISSING_BANK_CREDIT:'Missing bank credit',BANK_AMOUNT_MISMATCH:'Bank amount mismatch',COD_OVERDUE:'COD overdue',COD_SHORT_REMITTANCE:'COD shortfall',DUPLICATE_PAYMENT:'Duplicate charge',ORPHAN_PAYMENT:'No store order',PAID_WITHOUT_CAPTURE:'No capture',PAYMENT_AMOUNT_MISMATCH:'Capture mismatch',REFUND_FAILED:'Failed refund',UNSETTLED_PAYMENT:'Unsettled payment'}
const label=t=>names[t]||t.replaceAll('_',' ')
const key=f=>f.order_id||f.payment_id
const date=s=>new Date(s+'T00:00:00').toLocaleDateString('en-GB',{day:'numeric',month:'short',year:'numeric'})
async function api(path,opts){
 const r=await fetch('/api/'+path,opts)
 if(!r.ok)throw Error(({403:'Check your import key.',422:'Check all nine filenames, columns and values.',413:'Choose smaller reports.'})[r.status]||'Connection failed. Try again.')
 return opts?null:r.json()
}
function Import({close}){
 const [msg,set]=useState('')
 async function send(e){
  e.preventDefault()
  const data=new FormData(e.currentTarget), token=data.get('key')
  data.delete('key')
  if(data.getAll('files').length!==9)return set('Select all nine CSV files.')
  set('Checking reports…')
  try{await api('import',{method:'POST',headers:{'X-Import-Key':token},body:data});location.reload()}catch(e){set(e.message)}
 }
 return <form onSubmit={send}><h2>Import a month</h2><p>Replace the active reports with nine CSVs. Signed event history stays in the database.</p>
 <p>Include store orders, both payment and settlement pairs, COD remittances, chargebacks, refunds and the bank statement. Use the original filenames.</p>
 <label>Reports<input required name="files" multiple type="file" accept=".csv"/></label>
 <label>Import key<input name="key" required type="password"/></label>
 <p role="status">{msg}</p><button type="button" onClick={close}>Cancel</button> <button className="primary" disabled={msg.includes('…')}>Replace reports</button></form>
}
function App(){
 const [r,report]=useState(),[events,feed]=useState(),[error,fail]=useState(''),[fx,rate]=useState(),[q,search]=useState(''),[kind,filter]=useState(''),[picked,pick]=useState(),[tab,show]=useState('Review'),[trace,lookup]=useState()
 const modal=useRef(),last=useRef(-1)
 useEffect(()=>{
  let active=true
  async function sync(){
   try{
    const e=await api('events')
    if(!active)return
    feed(e)
    if(last.current!==e.count){
     const next=await api('report')
     if(!active)return
     report(next);last.current=e.count
    }
    fail('')
   }catch(e){if(active)fail(e.message)}
  }
  sync();const timer=setInterval(sync,10000)
  return ()=>{active=false;clearInterval(timer)}
 },[])
 useEffect(()=>{if(r)api('fx').then(rate).catch(()=>rate(null))},[r?.cutoff])
 useEffect(()=>{
  lookup(null)
  if(!q.trim())return
  const controller=new AbortController()
  const t=setTimeout(()=>fetch('/api/orders/'+encodeURIComponent(q.trim().toUpperCase()),{signal:controller.signal}).then(res=>res.json()).then(x=>lookup(Array.isArray(x)?x:[])).catch(()=>{}),250)
  return ()=>{clearTimeout(t);controller.abort()}
 },[q])
 if(!r)return <main role="status">{error||'Matching orders to the bank statement…'}</main>
 const rows=r.issues.filter(f=>(!kind||kind===f.issue_type)&&[f.order_id,f.payment_id,f.explanation,label(f.issue_type)].join(' ').toLowerCase().includes(q.trim().toLowerCase()))
 const f=rows.find(a=>a.payment_id===picked?.payment_id&&a.order_id===picked?.order_id)||rows[0]
 const residual=r.expected-r.received-r.transit-r.gap
 return <>
 <header><div className="bar"><strong><i>≋</i> Settle</strong><nav>{['Review','Events'].map(x=><button key={x} className={tab===x?'on':''} onClick={()=>show(x)}>{x}{x==='Events'&&' · '+events.count}</button>)}</nav>
 <button onClick={()=>modal.current.showModal()}>Import month</button></div></header>
 <main>{error&&<p role="alert">Showing last report. {error}</p>}
 <section className="intro"><div><small>{new Date(r.month+'-01T00:00:00').toLocaleDateString('en-GB',{month:'long',year:'numeric'})} · {r.orders.toLocaleString('en-IN')} orders</small>
 <h1>Payment reconciliation</h1></div><span>Bank through {date(r.cutoff)} · IST</span></section>
 <section className="balance">
 <div><span>Net expected</span><b>{cash(r.expected)}</b></div><em>=</em>
 <div><span>Bank credited</span><b>{cash(r.received)}</b></div><em>+</em>
 <div><span>In transit</span><b>{cash(r.transit)}</b></div><em>+</em>
 <div className="gap"><span>Explained gap</span><b>{cash(r.gap)}</b></div></section>
 <details><summary>{residual?'Unexplained difference '+cash(residual):'Balanced to the paise'} · View calculation</summary>
 <div className="math">{[['Store gross',r.gross],['Extra captures',r.extra],['Fees and GST',-r.fees],['Refunds',-r.refunds],['Disputes',-r.disputes],['Net expected',r.expected]].map(([name,n])=><p key={name}>{name}<b>{cash(n)}</b></p>)}
 <p>Bank gap includes net shortfalls only. Customer refunds and other review items can have zero bank impact.</p>
 {fx?<p>Bank credits ≈ US$ {(r.received/100*fx.rate).toLocaleString('en-US',{maximumFractionDigits:2})} · Frankfurter rate on {date(fx.date)}</p>:<p>USD reference unavailable. INR totals are unaffected.</p>}</div></details>
 {tab==='Events'?<section><h2>Signed deliveries</h2><p>{events.count} unique events · Latest eight · Refreshes every 10 seconds</p>
 {events.latest.length===0&&<p>Waiting for signed requests at /webhooks/payments. Offline files are excluded from this count.</p>}
 {events.latest.map(e=><div className="event" key={e.id}><code>{e.id}</code><strong>{e.type}</strong><span>{e.data.gateway} · {e.data.order_id}</span><b>{cash(Math.round(e.data.amount*100))}</b></div>)}</section>:
 <><div className="tools"><h2>Exceptions <sup>{rows.length}</sup></h2>
 <input type="search" aria-label="Search orders or references" placeholder="Order, UTR or payment" value={q} onChange={e=>search(e.target.value)}/>
 <select aria-label="Exception type" value={kind} onChange={e=>filter(e.target.value)}><option value="">All issues</option>{[...new Set(r.issues.map(f=>f.issue_type))].sort().map(t=><option key={t} value={t}>{label(t)}</option>)}</select>
 <a className="primary" href="/api/exceptions.csv">Export all CSV ↓</a></div>
 <div className="desk"><div className="queue"><div className="row titles"><span>Issue</span><span>Reference</span><span>At stake</span></div>
 {rows.map((x,i)=><button key={i} className={'row '+(f===x?'active':'')} aria-pressed={f===x} onClick={()=>{pick(x);if(innerWidth<850)document.querySelector('aside').scrollIntoView()}}><span>{label(x.issue_type)}</span><code>{key(x)}</code><b>{cash(x.amount)}</b></button>)}
 {!rows.length&&<p>No matching exceptions. {trace?.length?'Order history available.':'Try another reference.'}</p>}</div>
 <aside>{f?<><small>Evidence · {key(f)}</small><h2>{label(f.issue_type)}</h2><p>{f.explanation}</p>
 <div className="impact">Bank gap <b>{cash(f.bankGap)}</b></div>
 <ol>{r.evidence[key(f)]?.map((v,i)=><li key={i}>{v}</li>)}</ol>
 <strong>Next step</strong><p>{f.action}</p></>:trace?.length?<><h2>{q.toUpperCase()}</h2><ol>{trace.map((x,i)=><li key={i}>{x}</li>)}</ol></>:<p>Choose an exception or search a store order.</p>}</aside></div></>}
 </main><dialog ref={modal}><Import close={()=>modal.current.close()}/></dialog></>
}
createRoot(document.getElementById('root')).render(<App/>)