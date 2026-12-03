'use strict';
const element=id=>document.getElementById(id);
const parse=(storage,key,fallback)=>{try{return JSON.parse(storage.getItem(key))??fallback;}catch{return fallback;}};
let auth=parse(sessionStorage,'micro-auth',null);
let cart=parse(localStorage,'micro-cart',[]);
cart=Array.isArray(cart)?cart.filter(p=>Number.isInteger(p.id)&&p.id>0&&Number.isInteger(p.quantity)&&p.quantity>0&&p.quantity<=2147483647).slice(0,50):[];
let pending=parse(sessionStorage,'micro-checkout',null);
let page=0,totalPages=0,query='',refreshing,checkoutBusy=false,authEpoch=0;
const money=price=>{if(!price||price.amount==null)return 'Price unavailable';try{return new Intl.NumberFormat(undefined,{style:'currency',currency:price.currency}).format(price.amount);}catch{return `${price.amount} ${price.currency}`;}};
function message(text,error=false){element('message').textContent=text;element('message').classList.toggle('error',error);}
function saveAuth(value){auth=value;authEpoch++;if(value)sessionStorage.setItem('micro-auth',JSON.stringify(value));else sessionStorage.removeItem('micro-auth');renderAuth();}
async function api(path,{method='GET',body,headers={},retry=true}={}){
  const response=await fetch(path,{method,headers:{...headers,...(body?{'Content-Type':'application/json'}:{}),...(auth?.token?{Authorization:`Bearer ${auth.token}`}:{})},body:body?JSON.stringify(body):undefined,signal:AbortSignal.timeout(15000)});
  if(response.status===401&&retry&&auth?.refreshToken){
    const epoch=authEpoch;
    refreshing ||= fetch('/api/v1/auth/refresh',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({refreshToken:auth.refreshToken}),signal:AbortSignal.timeout(10000)})
      .then(async r=>{if(epoch!==authEpoch)throw new Error('Account changed; please retry.');if(!r.ok){saveAuth(null);throw new Error('Please sign in again.');}const renewed=await r.json();if(epoch!==authEpoch)throw new Error('Account changed; please retry.');saveAuth(renewed);}).finally(()=>{refreshing=null;});
    await refreshing;return api(path,{method,body,headers,retry:false});
  }
  let data;try{data=await response.json();}catch{}
  if(!response.ok){const error=new Error(data?.validationErrors?Object.values(data.validationErrors).join('; '):data?.message||data?.detail||`Request failed (${response.status}).`);error.status=response.status;error.state=data?.state;throw error;}
  return data;
}
function renderAuth(){element('auth-panel').hidden=!!auth;element('signed-in-panel').hidden=!auth;element('account').textContent=auth?.email||'Guest';element('identity').textContent=auth?.email||'';}
function saveCart(){localStorage.setItem('micro-cart',JSON.stringify(cart));renderCart();}
function renderCart(){
  const list=element('cart');list.replaceChildren();
  for(const item of cart){
    const li=document.createElement('li');const title=document.createElement('div');title.textContent=item.name;li.append(title);
    const quantity=document.createElement('input');quantity.type='number';quantity.min='1';quantity.max='2147483647';quantity.value=item.quantity;quantity.disabled=!!pending||checkoutBusy;quantity.setAttribute('aria-label',`Quantity for ${item.name}`);
    quantity.addEventListener('change',()=>{const value=Number(quantity.value);if(!Number.isInteger(value)||value<1||value>2147483647){quantity.value=item.quantity;return;}item.quantity=value;saveCart();});
    const remove=document.createElement('button');remove.textContent='Remove';remove.className='secondary';remove.disabled=!!pending||checkoutBusy;remove.addEventListener('click',()=>{cart=cart.filter(p=>p.id!==item.id);saveCart();});li.append(quantity,remove);list.append(li);
  }
  if(!cart.length){const li=document.createElement('li');li.textContent='Your cart is empty.';list.append(li);}
  const totals=new Map();for(const item of cart)if(item.price)totals.set(item.price.currency,(totals.get(item.price.currency)||0)+Number(item.price.amount)*item.quantity);
  element('cart-total').textContent=cart.length?(totals.size?'Estimated total: '+[...totals].map(([currency,amount])=>money({currency,amount})).join(' + '):'Prices will be reviewed before placing the order.'):'';
  element('checkout').disabled=!cart.length||!!pending;element('retry-checkout').hidden=!pending;
}
async function catalog(){
  try{
    const data=await api(`/api/v1/products/paged?page=${page}&size=12&sort=id,asc&q=${encodeURIComponent(query)}`);
    const grid=element('products');grid.replaceChildren();
    for(const product of data.content){
      const fragment=element('product-template').content.cloneNode(true);fragment.querySelector('h3').textContent=product.name;
      fragment.querySelector('.product-category').textContent=product.categoryName||'Catalog';fragment.querySelector('.product-description').textContent=(product.description||'').slice(0,140);
      fragment.querySelector('.price').textContent=money(product.price);
      const button=fragment.querySelector('button');button.disabled=product.status!=='ACTIVE'||!product.price;button.addEventListener('click',()=>{
        if(pending||checkoutBusy){message('Resolve the pending checkout before changing your cart.',true);return;}
        const existing=cart.find(p=>p.id===product.id);if(existing)existing.quantity++;else if(cart.length<50)cart.push({id:product.id,name:product.name,quantity:1,price:product.price});else{message('A checkout supports up to 50 product lines.',true);return;}
        saveCart();message(`${product.name} added to cart.`);
      });grid.append(fragment);
    }
    totalPages=data.totalPages;element('previous').disabled=page===0;element('next').disabled=page+1>=totalPages;element('page-label').textContent=totalPages?`Page ${page+1} of ${totalPages}`:'No products';
    message(query?`Search results for “${query}”.`:'Catalog ready. Sign in to place an order.');
  }catch(error){message(error.message,true);}
}
async function checkout(){
  if(checkoutBusy)return;
  if(!auth){message('Please sign in before placing an order.',true);return;}
  if(pending&&pending.userId!==auth.userId){message('Sign in to the original account to resolve this pending checkout.',true);return;}
  checkoutBusy=true;
  renderCart();
  element('checkout').disabled=true;element('retry-checkout').disabled=true;
  try{
    if(!pending){
      const items=[];let changed=false;for(const line of cart){const product=await api(`/api/v1/products/${line.id}?fresh=true`);if(!line.price||Number(line.price.amount)!==Number(product.price.amount)||line.price.currency!==product.price.currency)changed=true;line.price=product.price;items.push({productId:line.id,quantity:line.quantity,priceAmount:product.price.amount,currency:product.price.currency});}
      saveCart();if(changed)throw new Error('Prices were updated. Review the cart total, then place the order again.');
      const key=crypto.randomUUID?crypto.randomUUID():Array.from(crypto.getRandomValues(new Uint8Array(24)),b=>b.toString(16).padStart(2,'0')).join('');
      pending={key,userId:auth.userId,body:{items}};sessionStorage.setItem('micro-checkout',JSON.stringify(pending));renderCart();
    }
    const result=await api('/api/v1/orders',{method:'POST',body:pending.body,headers:{'Idempotency-Key':pending.key}});
    pending=null;sessionStorage.removeItem('micro-checkout');cart=[];saveCart();message(`Order #${result.id} created. Total: ${money(result.totalAmount)}.`);
  }catch(error){
    if(error.status===400||['FAILED','KEY_REUSED','PRICE_CHANGED'].includes(error.state)){pending=null;sessionStorage.removeItem('micro-checkout');}
    message(pending?`${error.message} The retry key is preserved; use “Check pending checkout”.`:error.message,true);
  }finally{checkoutBusy=false;renderCart();element('retry-checkout').disabled=false;}
}
element('search-form').addEventListener('submit',e=>{e.preventDefault();query=element('search').value.trim();page=0;catalog();});
element('previous').addEventListener('click',()=>{if(page>0){page--;catalog();}});element('next').addEventListener('click',()=>{if(page+1<totalPages){page++;catalog();}});
element('login-form').addEventListener('submit',async e=>{e.preventDefault();try{saveAuth(await api('/api/v1/auth/login',{method:'POST',body:Object.fromEntries(new FormData(e.target)),retry:false}));e.target.reset();message('Signed in.');}catch(error){message(error.message,true);}});
element('register-form').addEventListener('submit',async e=>{e.preventDefault();try{await api('/api/v1/auth/register',{method:'POST',body:Object.fromEntries(new FormData(e.target)),retry:false});e.target.reset();message('Account created. You can now sign in.');}catch(error){message(error.message,true);}});
element('logout').addEventListener('click',async()=>{const token=auth?.refreshToken;saveAuth(null);try{if(token)await api('/api/v1/auth/logout',{method:'POST',body:{refreshToken:token},retry:false});}catch{}element('order-panel').hidden=true;message(pending?'Signed out. The pending checkout is preserved for its original account.':'Signed out.');});
element('orders').addEventListener('click',async()=>{try{const data=await api(`/api/v1/orders/user/${auth.userId}/paged?page=0&size=20`);const list=element('order-list');list.replaceChildren();for(const order of data.content){const li=document.createElement('li');li.textContent=`#${order.id} · ${order.status} · ${money(order.totalAmount)}`;list.append(li);}element('order-panel').hidden=false;message('Showing your latest order page.');}catch(error){message(error.message,true);}});
element('checkout').addEventListener('click',checkout);element('retry-checkout').addEventListener('click',checkout);
renderAuth();renderCart();catalog();
