// Cohorts use scheduled arrival indices, not completion time: a slow early
// request must remain attributed to the initial burst even if it finishes late.
export class WorkloadWindows {
  constructor(rate,seconds,span=10) {
    this.rate=rate;this.seconds=seconds;this.span=span;
    this.windows=Array.from({length:Math.ceil(seconds/span)},()=>({latencies:[],failed:0,dropped:0}));
  }
  at(index) { return this.windows[Math.floor(index/this.rate/this.span)]; }
  drop(index) { this.at(index).dropped++; }
  complete(index,ms,failed) { const window=this.at(index);window.latencies.push(ms);if(failed)window.failed++; }
  summary() {
    return this.windows.map((w,i)=>{
      const start=i*this.span,end=Math.min(start+this.span,this.seconds);
      const sorted=[...w.latencies].sort((a,b)=>a-b);
      const p=n=>sorted[Math.floor((sorted.length-1)*n)]||0;
      return {scheduledStartSecond:start,scheduledEndSecond:end,planned:(end-start)*this.rate,
        requests:sorted.length,failed:w.failed,dropped:w.dropped,
        latencyMs:{p50:p(.5),p95:p(.95),p99:p(.99),max:sorted.at(-1)||0}};
    });
  }
}
