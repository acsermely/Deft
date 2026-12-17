/** elements: <bb-number value>, <bb-icon name> (sprite /_barebone/v1/icons.svg). Imported by motion.js. Budget 3.5 KB. */
const HE=typeof HTMLElement=="function"?HTMLElement:class{};
const NS='http://www.w3.org/2000/svg';
const RM=()=>matchMedia('(prefers-reduced-motion: reduce)').matches;
const tok=(n,f)=>getComputedStyle(document.documentElement).getPropertyValue(n).trim()||f;
class BareboneNumber extends HE{
  static get observedAttributes(){return['value']}
  connectedCallback(){if(!this.children.length)this.set(this.getAttribute('value'))}
  attributeChangedCallback(_,o,v){o===null||!this.children.length?this.set(v):this.flip(v)}
  set(v){v=String(v??'');this.replaceChildren(...[...v].map(c=>Object.assign(document.createElement('span'),{className:'bb-d',textContent:c})));this.setAttribute('aria-label',v)}
  flip(v){v=String(v??'');const cs=[...v];if(cs.length!==this.children.length)return this.set(v);const rm=RM();cs.forEach((c,i)=>{const s=this.children[i];if(s.textContent===c)return;s.textContent=c;s.animate(rm?[{opacity:0},{opacity:1}]:[{transform:'translateY(60%)',opacity:0},{transform:'none',opacity:1}],{duration:rm?160:320,easing:rm?'linear':tok('--bb-step-dot','steps(8, jump-end)')})});this.setAttribute('aria-label',v)}
}
class BareboneIcon extends HE{
  static get observedAttributes(){return['name']}
  connectedCallback(){this.draw()}
  attributeChangedCallback(){this.draw()}
  draw(){const n=this.getAttribute('name')||'';if(!/^[a-z0-9-]+$/.test(n))return this.replaceChildren();const s=document.createElementNS(NS,'svg'),u=document.createElementNS(NS,'use');s.setAttribute('viewBox','0 0 24 24');s.setAttribute('aria-hidden','true');u.setAttribute('href','/_barebone/v1/icons.svg#'+n);s.append(u);this.replaceChildren(s)}
}
if(typeof customElements!='undefined'){if(!customElements.get('bb-number'))customElements.define('bb-number',BareboneNumber);if(!customElements.get('bb-icon'))customElements.define('bb-icon',BareboneIcon)}
