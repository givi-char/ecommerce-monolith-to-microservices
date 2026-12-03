import {performance} from 'node:perf_hooks';

// A stalled generator or a large clock discontinuity invalidates timing. Normal
// scheduling lag still counts as generator drops in the workload itself.
export class TimingContinuity {
  constructor({maxGapMs=60000,monotonic=()=>performance.now(),wall=()=>Date.now()}={}) {
    this.maxGapMs=maxGapMs;this.monotonic=monotonic;this.wall=wall;
    this.lastMonotonic=monotonic();this.lastWall=wall();
  }
  checkpoint(context) {
    const currentMonotonic=this.monotonic(),currentWall=this.wall();
    const monotonicGapMs=currentMonotonic-this.lastMonotonic,wallGapMs=currentWall-this.lastWall;
    this.lastMonotonic=currentMonotonic;this.lastWall=currentWall;
    if(monotonicGapMs>this.maxGapMs||Math.abs(wallGapMs)>this.maxGapMs||monotonicGapMs<0) {
      const error=new Error(`Benchmark timing interrupted during ${context}; no further measured requests will be issued`);
      error.code='BENCHMARK_ENVIRONMENT_INTERRUPTED';
      error.details={context,monotonicGapMs,wallGapMs,maxGapMs:this.maxGapMs};
      throw error;
    }
  }
}
