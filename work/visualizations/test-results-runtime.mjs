
  const root = document.getElementById('thesis-test-results');
  const meta = JSON.parse(root.querySelector('[data-viz-meta]').textContent);
  const configs = new Map([...root.querySelectorAll('[data-viz-chart]')].map(node => [node.dataset.view, JSON.parse(node.textContent)]));
  const select = root.querySelector('#thesis-test-scenario');
  const saved = window.openai?.widgetState;
  let selected = saved?.privateContent?.view;
  if (!configs.has(selected)) selected = meta.defaultView;
  let chart = null;
  const number = new Intl.NumberFormat('ka-GE', {maximumFractionDigits:2});
  select.replaceChildren(...meta.views.map(view => {
    const option = document.createElement('option'); option.value=view.id; option.textContent=view.label; return option;
  }));
  function apply(view, persist=false) {
    if (!configs.has(view)) return;
    selected=view; select.value=view;
    const data=meta.views.find(v=>v.id===view);
    data.stats.forEach((stat,i)=>{
      root.querySelector(`[data-stat-label="${i}"]`).textContent=stat.label;
      const element=root.querySelector(`[data-stat="${i}"]`);
      element.textContent=number.format(stat.value);
      element.classList.toggle('text-destructive',!!stat.error && stat.value>0);
    });
    root.querySelector('[data-caption]').textContent=data.caption;
    root.querySelector('[data-detail]').textContent=data.detail;
    root.querySelector('[data-source]').textContent='წყარო: '+data.source;
    const load=root.querySelector('[data-load]');
    load.hidden=!data.load;
    if (data.load) {
      const total=data.load.reduce((sum,stage)=>sum+stage.seconds,0);
      root.querySelector('[data-load-duration]').textContent='0–'+total+' წამი';
      const bars=root.querySelector('[data-load-bars]');
      bars.setAttribute('aria-label',data.load.map(s=>s.rps+' მოთხოვნა წამში, '+s.seconds+' წამი').join('; '));
      bars.replaceChildren(...data.load.map(stage=>{
        const mark=document.createElement('div'); mark.className='load-segment';
        mark.style.flexGrow=stage.seconds; mark.style.height=(stage.rps/600*100)+'%';
        mark.setAttribute('data-tooltip',stage.rps+' მოთხოვნა/წმ · '+stage.seconds+' წამი');
        const label=document.createElement('span');label.className='load-value text-small tabular-nums';label.textContent=stage.rps;
        mark.append(label);return mark;
      }));
    }
    if (chart) chart.config=configs.get(view);
    if (persist) window.openai?.setWidgetState?.({modelContent:{selectedTest:data.label},privateContent:{view}})?.catch(()=>{});
  }
  apply(selected);
  select.addEventListener('change',()=>apply(select.value,true));
  window.addEventListener('openai:set_globals',event=>{
    const view=event.detail?.globals?.widgetState?.privateContent?.view;
    if (configs.has(view) && view!==selected) apply(view);
  });
  try {
    const {mountChart}=await import('https://persistent.oaistatic.com/plugins/visualize/charts/1.2.3/element.js');
    chart=mountChart(root.querySelector('[data-viz-container]'),configs.get(selected));
    select.disabled=false;
  } catch {
    const message=document.createElement('div'); message.setAttribute('role','alert');
    message.textContent='დიაგრამის ჩატვირთვა ვერ დასრულდა.';
    root.querySelector('[data-viz-container]').replaceChildren(message);
  }
