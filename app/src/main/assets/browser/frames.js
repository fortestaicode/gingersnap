(function(bridge) {
  const endpoint=window[bridge];
  if(!endpoint)return;
  const marker=bridge+'_context', tag=bridge+'_hello', targets=new Map(), discovered=new WeakMap();
  const stringify=JSON.stringify, parse=JSON.parse, nativePost=endpoint.postMessage.bind(endpoint);
  let channel='', scheduled=0, stopped=false;
  function token(){const v=new Uint32Array(4);crypto.getRandomValues(v);return Array.from(v,x=>x.toString(16)).join('-');}
  function send(value){try{nativePost(stringify(value));}catch(_){}}
  function current(context){try{return context.window.document===context.document&&(!context.root||context.document.documentElement===context.root);}catch(_){return false;}}
  function metadata(context){const w=context.window;return {token:context.token,parent:context.parent,name:String(w.name||'').slice(0,160),title:String(context.document.title||'').slice(0,160),url:w.location.href,stamp:context.token,mode:'relay'};}
  function notifyParent(){try{if(window!==window.parent)window.parent.postMessage({tag:tag,token:self.token},'*');}catch(_){}}
  function relevant(nodes){for(const node of nodes){if(node.nodeType!==1)continue;if(/^(IFRAME|FRAME|HTML)$/.test(node.tagName)||node.querySelector('iframe,frame'))return true;}return false;}
  function watch(context){
    const observer=new MutationObserver(changes=>{if(changes.some(c=>relevant(c.addedNodes)||relevant(c.removedNodes)))schedule();});
    observer.observe(context.document,{childList:true,subtree:true});context.observer=observer;
    context.load=()=>schedule();context.document.addEventListener('load',context.load,true);
  }
  function create(w,parent){
    const context={window:w,document:w.document,root:w.document.documentElement,token:token(),parent:parent,owner:self};
    // The marker identifies a document only; it exposes no native application operations.
    Object.defineProperty(w,marker,{value:context,configurable:true});targets.set(context.token,context);watch(context);return context;
  }
  const self={window:window,document:document,root:null,token:token(),parent:'',owner:null};self.owner=self;
  Object.defineProperty(window,marker,{value:self,configurable:true});targets.set(self.token,self);watch(self);
  function scan(){
    if(stopped)return;scheduled=0;if(!self.root&&document.documentElement)self.root=document.documentElement;const rows=[],seen=new Set([self.token]),visited=new Set();
    function walk(context,depth){
      if(depth>12||visited.has(context.window)||rows.length>=128||!current(context))return;visited.add(context.window);
      for(const element of context.document.querySelectorAll('iframe,frame')){
        if(rows.length>=128)break;let child=discovered.get(element);if(!child){child={token:token(),hello:'',window:element.contentWindow};discovered.set(element,child);}child.window=element.contentWindow;
        let row={token:child.hello||child.token,parent:context.token,name:String(element.name||element.id||'').slice(0,160),title:'',url:element.src||'about:blank',stamp:child.token,mode:'unavailable',reason:element.hasAttribute('sandbox')&&!element.sandbox.contains('allow-same-origin')?'opaque':'unconnected'};
        try{
          const w=element.contentWindow, doc=w.document;
          let agent=w[marker];
          // Initial about:blank and document.open()/write() can skip native document-start scripts.
          if(!agent||!current(agent))agent=create(w,context.token);
          if(agent.owner===self){agent.parent=context.token;row=metadata(agent);row.name=row.name||String(element.name||element.id||'').slice(0,160);seen.add(agent.token);rows.push(row);walk(agent,depth+1);continue;}
          row.token=agent.token;row.stamp=agent.token;row.mode='native';row.url=w.location.href;row.title=String(doc.title||'').slice(0,160);
        }catch(_){}
        rows.push(row);
      }
    }
    walk(self,0);
    for(const [id,context] of targets){if(context!==self&&!seen.has(id)){context.observer.disconnect();try{context.document.removeEventListener('load',context.load,true);}catch(_){}targets.delete(id);}}
    send({type:'inventory',channel:channel,token:self.token,current:current(self),url:location.href,title:String(document.title||'').slice(0,160),rows:rows});
  }
  function schedule(){if(stopped||scheduled)return;scheduled=setTimeout(scan,80);}
  window.addEventListener('message',event=>{
    const data=event.data;if(!data||data.tag!==tag||typeof data.token!=='string'||data.token.length>100)return;
    for(const context of targets.values())try{for(const element of context.document.querySelectorAll('iframe,frame'))if(element.contentWindow===event.source){let child=discovered.get(element);if(!child){child={token:token()};discovered.set(element,child);}child.hello=data.token;schedule();}}catch(_){}
  });
  endpoint.onmessage=function(event){
    try{
      const message=parse(event.data);
      if(message.type==='bind'){channel=message.channel;notifyParent();scan();return;}
      if(!channel||message.channel!==channel)return;
      if(message.type==='refresh'){notifyParent();scan();return;}
      if(message.type!=='execute')return;
      const context=targets.get(message.target);
      if(!context||!current(context)||context.token!==message.stamp||context.window.location.href!==message.url){const moved=!!context&&current(context)&&context.token===message.stamp;scan();send({type:'result',channel:channel,id:message.id,moved:moved,error:'The frame changed or was removed. Select its current document again.'});return;}
      let value;
      try{value=stringify(context.window.eval(message.code));if(value===undefined)value='null';}
      catch(error){send({type:'result',channel:channel,id:message.id,error:String(error.message||error).slice(0,2000)});return;}
      if(value.length>2000000){send({type:'result',channel:channel,id:message.id,error:'The frame result is too large to display.'});return;}
      send({type:'result',channel:channel,id:message.id,result:value});
    }catch(_){}
  };
  window.addEventListener('pagehide',()=>{send({type:'closed',channel:channel});channel='';stopped=true;if(scheduled)clearTimeout(scheduled);for(const context of targets.values())context.observer.disconnect();});
  window.addEventListener('pageshow',event=>{if(event.persisted){stopped=false;watch(self);ready();}});
  window.addEventListener('hashchange',()=>{send({type:'location',channel:channel,url:location.href});schedule();});
  function ready(){send({type:'ready',url:location.href,stamp:self.token,token:self.token,name:String(window.name||'').slice(0,160),title:String(document.title||'').slice(0,160)});notifyParent();}
  ready();
})
