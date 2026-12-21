/** sheet: dialog.bb-sheet[data-detents="medium large"] drag from .bb-grab or by swiping down anywhere on content at scroll top, velocity-aware snap, dismiss on fast fling. Started by motion.js. [data-sheet-close] and a scrim tap close any sheet. */
const FR={medium:.5,large:.92};
const tok=(n,f)=>getComputedStyle(document.documentElement).getPropertyValue(n).trim()||f;
/** Growth velocity in px/ms from [[time,clientY]] samples; positive when the finger moves up. */
export const velocity=s=>{if(s.length<2)return 0;const a=s[Math.max(0,s.length-3)],b=s[s.length-1],dt=b[0]-a[0];return dt>0?(a[1]-b[1])/dt:0};
/** Detent snap over ascending heights hs. Returns an index, or -1 to dismiss on a fast downward fling. */
export const snapDetent=(hs,h,v,fling=.5)=>{if(v>=fling){const i=hs.findIndex(x=>x>h+1);return i<0?hs.length-1:i}if(v<=-fling){let j=-1;hs.forEach((x,i)=>{if(x<h-1)j=i});return j}let k=0;hs.forEach((x,i)=>{if(Math.abs(x-h)<Math.abs(hs[k]-h))k=i});return k};
/** Pixel height of a detent name for the current viewport. */
export const detentPx=(name,vh)=>Math.round(vh*(FR[name]||.5));
/** Starts the sheets. haptic is called with 'selection' when a detent changes. */
export function initSheets(D,haptic){
  const names=d=>d.dataset.detents.split(' ').sort((a,b)=>detentPx(a,innerHeight)-detentPx(b,innerHeight)),setH=(d,h)=>d.style.setProperty('--bb-sheet-h',h+'px');
  const grab=d=>{if(!d.querySelector(':scope>.bb-grab'))d.prepend(Object.assign(D.createElement('div'),{className:'bb-grab','aria-hidden':'true'}))};
  const all='dialog.bb-sheet',sel=all+'[data-detents]';let drag=null,pend=null,raf=0;
  const open=d=>{grab(d);d.dataset.detent=names(d)[0];setH(d,detentPx(d.dataset.detent,innerHeight))};
  D.querySelectorAll(all).forEach(grab);
  new MutationObserver(ms=>ms.forEach(m=>{if(m.type=='attributes'){const d=m.target;if(d.open&&d.matches(sel))open(d)}else m.addedNodes.forEach(n=>{if(n.nodeType!=1)return;if(n.matches?.(all))grab(n);n.querySelectorAll?.(all).forEach(grab)})})).observe(D,{subtree:true,childList:true,attributes:true,attributeFilter:['open']});
  const start=(d,e,r)=>{drag={d,id:e.pointerId,y:e.clientY,h0:r.height,h:r.height,s:[[e.timeStamp,e.clientY]]};d.setPointerCapture(e.pointerId)};
  /** True when a swipe-down on el may move sheet d: not on a field, and every scroller between el and d is at its top and does not pan sideways. */
  const free=(el,d)=>{if(el.closest('input,textarea,select,[contenteditable]'))return false;for(;el&&el!=d;el=el.parentElement){const c=getComputedStyle(el);if(/auto|scroll/.test(c.overflowY)&&el.scrollHeight>el.clientHeight&&el.scrollTop>0)return false;if(/auto|scroll/.test(c.overflowX)&&el.scrollWidth>el.clientWidth)return false}return true};
  D.addEventListener('pointerdown',e=>{drag||(pend=null);const g=e.target.closest?.('.bb-grab'),d=e.target.closest?.(sel);if(!d?.open)return;const r=d.getBoundingClientRect();if(g){if(e.clientY-r.top<=40)start(d,e,r);return}if(e.pointerType!='mouse'&&free(e.target,d))pend={d,id:e.pointerId,x:e.clientX,y:e.clientY,e}},{passive:true});
  D.addEventListener('touchmove',e=>{if(drag||pend&&e.touches[0].clientY-pend.y>0)e.cancelable&&e.preventDefault()},{passive:false});
  D.addEventListener('pointermove',e=>{if(pend&&e.pointerId==pend.id){const dy=e.clientY-pend.y,dx=e.clientX-pend.x;if(Math.abs(dy)>8||Math.abs(dx)>8){const p=pend;pend=null;if(dy>0&&dy>Math.abs(dx))start(p.d,{pointerId:p.id,clientY:p.y,timeStamp:p.e.timeStamp},p.d.getBoundingClientRect())}}if(!drag||e.pointerId!=drag.id)return;drag.h=Math.min(innerHeight,Math.max(0,drag.h0+drag.y-e.clientY));drag.s.push([e.timeStamp,e.clientY]);if(!raf)raf=requestAnimationFrame(()=>{raf=0;drag&&setH(drag.d,drag.h)})});
  const end=e=>{if(pend&&e.pointerId==pend.id)pend=null;if(!drag||e.pointerId!=drag.id)return;if(raf){cancelAnimationFrame(raf);raf=0}const{d,h,s}=drag,nm=names(d),hs=nm.map(n=>detentPx(n,innerHeight));drag=null;const i=snapDetent(hs,h,velocity(s));if(i<0)d.close();else{const from=d.getBoundingClientRect().height;d.dataset.detent=nm[i];setH(d,hs[i]);haptic('selection');if(!matchMedia('(prefers-reduced-motion: reduce)').matches)d.animate([{blockSize:from+'px'},{blockSize:hs[i]+'px'}],{duration:parseFloat(tok('--bb-spring-smooth-duration','560ms'))||560,easing:tok('--bb-spring-smooth','ease-out')})}};
  /** [data-sheet-close] closes its sheet; a tap on the scrim (the dialog element outside its box) closes it too. */
  D.addEventListener('click',e=>{const d=e.target.closest?.(all);if(!d?.open)return;if(e.target.closest('[data-sheet-close]'))return d.close();if(e.target!==d)return;const r=d.getBoundingClientRect();if(e.clientY<r.top||e.clientY>r.bottom||e.clientX<r.left||e.clientX>r.right)d.close()});
  D.addEventListener('pointerup',end);D.addEventListener('pointercancel',end);
}
