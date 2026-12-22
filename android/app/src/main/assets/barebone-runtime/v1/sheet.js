/** sheet: dialog.bb-sheet[data-detents="medium large"] drag from .bb-grab or by swiping anywhere on it (up grows it first, then content scrolls; down once content is at its top), velocity-aware snap, dismiss on fast fling. Started by motion.js. [data-sheet-close] and a scrim tap close any sheet. */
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
  /** The sheet's detents, lowest first. One whose content does not fit gets `large` too, so it always grows before it scrolls. */
  const names=d=>{const n=d.dataset.detents.split(' ').sort((a,b)=>detentPx(a,innerHeight)-detentPx(b,innerHeight));if(!n.includes('large')&&d.scrollHeight>detentPx(n.at(-1),innerHeight))n.push('large');return n},setH=(d,h)=>d.style.setProperty('--bb-sheet-h',h+'px');
  const grab=d=>{if(!d.querySelector(':scope>.bb-grab'))d.prepend(Object.assign(D.createElement('div'),{className:'bb-grab','aria-hidden':'true'}))};
  const all='dialog.bb-sheet',sel=all+'[data-detents]';let drag=null,pend=null,raf=0,snap=null;
  /** A drag sizes the sheet once, to its tallest detent, and then only slides it: a new height each frame would lay out and repaint all of it. */
  const put=(d,y)=>{d.style.transform=`translateY(${y}px)`};
  const halt=d=>{if(snap?.effect.target==d){snap.cancel();snap=null}},clear=d=>{halt(d);d.style.transform=d.style.willChange=d.style.transition=''};
  /** Swaps the slide for a real height h; the style is flushed so the CSS transition does not animate the swap. */
  const settle=(d,h)=>{halt(d);setH(d,h);d.style.transform=d.style.willChange='';d.style.transition='none';getComputedStyle(d).transform;d.style.transition=''};
  const open=d=>{grab(d);d.dataset.detent=names(d)[0];setH(d,detentPx(d.dataset.detent,innerHeight))};
  D.querySelectorAll(all).forEach(grab);
  new MutationObserver(ms=>ms.forEach(m=>{if(m.type=='attributes'){const d=m.target;if(d.matches(sel))d.open?open(d):clear(d)}else m.addedNodes.forEach(n=>{if(n.nodeType!=1)return;if(n.matches?.(all))grab(n);n.querySelectorAll?.(all).forEach(grab)})})).observe(D,{subtree:true,childList:true,attributes:true,attributeFilter:['open']});
  const start=(d,e,r)=>{const H=detentPx(names(d).at(-1),innerHeight),h=Math.min(H,innerHeight-r.top);halt(d);drag={d,id:e.pointerId,y:e.clientY,H,h0:h,h,s:[[e.timeStamp,e.clientY]]};d.style.transition='none';d.style.willChange='transform';setH(d,H);put(d,H-h);d.setPointerCapture(e.pointerId)};
  /** True when a swipe on el may move sheet d. The title row always may. Elsewhere not from a field in use or a page part with touch handling of its own, not across something that pans sideways, and down only when every scroller up to d is at its top. */
  const free=(el,d,up)=>{if(el.closest('.bb-sheet-head'))return true;if(el.closest('textarea,select,[contenteditable],[type=range],input:focus'))return false;for(;el;el=el.parentElement){const c=getComputedStyle(el);if(c.touchAction=='none'||!up&&/auto|scroll/.test(c.overflowY)&&el.scrollTop>0)return false;if(el==d)break;if(/auto|scroll/.test(c.overflowX)&&el.scrollWidth>el.clientWidth)return false}return true};
  /** Whether the pending swipe, now at x,y, is one that moves the sheet: up only grows it, so at full height the content scrolls. */
  const goes=(x,y)=>{const dy=y-pend.y;return Math.abs(dy)>Math.abs(x-pend.x)&&(dy>0?pend.down:pend.up)};
  D.addEventListener('pointerdown',e=>{drag||(pend=null);const g=e.target.closest?.('.bb-grab'),d=e.target.closest?.(sel);if(!d?.open)return;const r=d.getBoundingClientRect();if(g){if(e.clientY-r.top<=40)start(d,e,r);return}if(e.pointerType!='mouse')pend={d,id:e.pointerId,x:e.clientX,y:e.clientY,down:free(e.target,d),up:innerHeight-r.top<detentPx(names(d).at(-1),innerHeight)-1&&free(e.target,d,1)}},{passive:true});
  D.addEventListener('touchmove',e=>{const t=e.touches[0];if(drag||pend&&goes(t.clientX,t.clientY))e.cancelable&&e.preventDefault()},{passive:false});
  D.addEventListener('pointermove',e=>{if(pend&&e.pointerId==pend.id){const dy=e.clientY-pend.y,dx=e.clientX-pend.x;if(Math.abs(dy)>8||Math.abs(dx)>8){const p=pend,ok=goes(e.clientX,e.clientY);pend=null;if(ok)start(p.d,e,p.d.getBoundingClientRect())}}if(!drag||e.pointerId!=drag.id)return;drag.h=Math.min(drag.H,Math.max(0,drag.h0+drag.y-e.clientY));drag.s.push([e.timeStamp,e.clientY]);if(!raf)raf=requestAnimationFrame(()=>{raf=0;drag&&put(drag.d,drag.H-drag.h)})});
  const end=e=>{if(pend&&e.pointerId==pend.id)pend=null;if(!drag||e.pointerId!=drag.id)return;if(raf){cancelAnimationFrame(raf);raf=0}const{d,h,H,s}=drag,nm=names(d),hs=nm.map(n=>detentPx(n,innerHeight));drag=null;const i=snapDetent(hs,h,velocity(s));if(i<0){d.style.transition='';d.close()}else{const done=()=>settle(d,hs[i]);d.dataset.detent=nm[i];haptic('selection');if(matchMedia('(prefers-reduced-motion: reduce)').matches)return done();put(d,H-hs[i]);snap=d.animate([{transform:`translateY(${H-h}px)`},{transform:`translateY(${H-hs[i]}px)`}],{duration:parseFloat(tok('--bb-spring-smooth-duration','560ms'))||560,easing:tok('--bb-spring-smooth','ease-out')});snap.onfinish=done}};
  /** [data-sheet-close] closes its sheet; a tap on the scrim (the dialog element outside its box) closes it too. */
  D.addEventListener('click',e=>{const d=e.target.closest?.(all);if(!d?.open)return;if(e.target.closest('[data-sheet-close]'))return d.close();if(e.target!==d)return;const r=d.getBoundingClientRect();if(e.clientY<r.top||e.clientY>r.bottom||e.clientX<r.left||e.clientX>r.right)d.close()});
  D.addEventListener('pointerup',end);D.addEventListener('pointercancel',end);
}
