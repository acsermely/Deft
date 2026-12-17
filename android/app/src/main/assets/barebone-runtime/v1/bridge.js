/** ready, call, on, has, supports, capabilities, inLauncher */
function miss(){const e=Error('Open in Barebone');e.code='bridge_not_ready';e.name='UnavailableError';try{const b=document.body;if(b&&!b.querySelector('#bb-host')){const p=document.createElement('p');p.id='bb-host';p.className='bb-empty';p.textContent=e.message;b.append(p)}}catch(x){}return Promise.reject(e)}
const B=()=>self.barebone;
export const ready=()=>B()?B().ready:miss(),call=(m,a)=>B()?B().invoke(m,a||{}):miss(),on=(e,fn)=>B()?B().subscribe(e,fn):()=>{};
export const inLauncher=()=>!!B();
export const supports=id=>!!B()&&B().supports(id),capabilities=()=>B()?B().capabilities():miss();
export function has(cap){try{for(const m of B().allowed)if(m==cap||String(m).startsWith(cap+'.'))return!0}catch(e){}return!1}
