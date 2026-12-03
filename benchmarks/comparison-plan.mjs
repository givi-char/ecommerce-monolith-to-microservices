export function validatePlan(plan) {
  for (const key of ['seed','hotSet','requestDeadlineMs','arrivalLatenessMs','maxInflight','p95LimitMs'])
    if (!Number.isInteger(plan[key]) || plan[key] <= 0) throw new Error(`Invalid ${key}`);
  if (!Array.isArray(plan.profiles) || !plan.profiles.length) throw new Error('Empty profile plan');
  const names = new Set();
  for (const profile of plan.profiles) {
    if (!profile.name || names.has(profile.name) || !profile.stages?.length) throw new Error('Invalid profile');
    names.add(profile.name);
    for (const stage of profile.stages)
      if (!stage.name || !Number.isInteger(stage.rps) || stage.rps < 1 || stage.rps > 2000 ||
          !Number.isInteger(stage.seconds) || stage.seconds < 1 || stage.seconds > 1800 ||
          !Number.isInteger(stage.pageSize) || stage.pageSize < 1 || stage.pageSize > 100 ||
          !['catalog','pages','fresh-details'].includes(stage.workload) || stage.pageSize > plan.hotSet)
        throw new Error('Invalid workload stage');
  }
  return plan;
}
export function buildSchedule(profile) {
  let time = 0, count = 0;
  return profile.stages.map(stage => {
    const planned = stage.rps * stage.seconds;
    const entry = {...stage, startMs: time, endMs: time + stage.seconds * 1000, firstIndex: count, planned};
    time = entry.endMs; count += planned;
    return entry;
  });
}
export function arrivalAt(stage, localIndex) {
  return stage.startMs + localIndex * 1000 / stage.rps;
}
export function requestShape(plan, stage, index) {
  if (stage.workload === 'fresh-details') {
    const id = 1 + (index * 7919 + plan.seed) % plan.hotSet;
    return {route: `/api/v1/products/${id}?fresh=true`, expectedId: id};
  }
  if (stage.workload === 'catalog' && index % 5 !== 0) {
    const id = 1 + (index * 7919 + plan.seed) % plan.hotSet;
    return {route: `/api/v1/products/${id}`, expectedId: id};
  }
  const pages = Math.floor(plan.hotSet / stage.pageSize);
  const page = (stage.workload === 'pages' ? index : Math.floor(index / 5)) % pages;
  return {route: `/api/v1/products/paged?page=${page}&size=${stage.pageSize}&sort=id,asc`, pageSize: stage.pageSize};
}
export function validPayload(body, shape) {
  const parsed = JSON.parse(body), data = parsed.data === undefined ? parsed : parsed.data;
  return shape.expectedId ? data?.id === shape.expectedId : Array.isArray(data?.content) &&
    data.content.length === shape.pageSize && data.content.every(item => Number.isInteger(item.id) && item.id > 0);
}
