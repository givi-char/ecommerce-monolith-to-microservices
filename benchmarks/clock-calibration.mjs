export function verifyClockDrift(before,after,maxDriftSeconds=2) {
  if(!Number.isFinite(before?.offsetSeconds)||!Number.isFinite(after?.offsetSeconds)||
     !Number.isFinite(after?.roundTripSeconds)||after.roundTripSeconds>2||
     Math.abs(after.offsetSeconds-before.offsetSeconds)>maxDriftSeconds){
    const error=new Error('Node/host clock correlation changed or is too uncertain');
    error.code='BENCHMARK_ENVIRONMENT_INTERRUPTED';
    error.details={context:'node clock correlation',before,after,maxDriftSeconds};
    throw error;
  }
}
