'use strict';
// All pages share the same desktop window. Android values enter as text only.
window.control = (() => {
  const names = {panel:'Control Panel', settings:'WinDeck settings', volume:'Sound',
    display:'Display', wifi:'Wi-Fi', bluetooth:'Bluetooth', storage:'System and storage'};
  const kinds = {panel:'settings',settings:'settings',volume:'volume',display:'monitor',
    wifi:'wifi',bluetooth:'settings',storage:'computer'};
  const labels = {unknown:'Unavailable', on:'On', off:'Off', connected:'Connected',
    vpn:'VPN', ethernet:'Ethernet', cellular:'Mobile data', other:'Other', wifi:'Wi-Fi', offline:'Offline'};
  let current, system={}, small=false, unmuted=0;
  const read=()=>call('readControls');
  const write=(key,value)=>call('setting',key+'='+value);
  const known=v=>Number.isFinite(v) && v>=0;
  function bytes(n){
    if(!known(n))return 'Unavailable';
    let i=0;
    while(n>=1024 && i<4){n/=1024;i++;}
    return n.toFixed(i?1:0)+' '+['B','KB','MB','GB','TB'][i];
  }
  const level=s=>s.volumeMax>s.volumeMin && known(s.volume)
      ? Math.round(100*(s.volume-s.volumeMin)/(s.volumeMax-s.volumeMin))+'%' : 'Unavailable';
  const brightness=s=>known(s.brightness) ? s.brightness+'%' : 'Device default';
  function power(){
    const raw=state.battery;
    if(!Number.isFinite(raw)||raw<0||raw>100)return {level:null,mode:'unknown',label:'',text:'Unavailable',title:'Battery unavailable'};
    const level=Math.round(raw),external=state.plugged===true||(state.plugged==null&&state.charging===true);
    const mode=!external?'battery':level===100?'full':state.charging===true?'charging':'plugged';
    const label=mode==='full'?'Fully charged':mode==='charging'?'Charging':mode==='plugged'?'Plugged in':'';
    const text=level+'%'+(label?' · '+label:'');
    return {level,mode,label,text,title:'Battery '+text}
  }
  const batteryLine=()=>power().text;
  const device=s=>[s.device||state.model,(s.android||state.android)?'Android '+(s.android||state.android):'',
    power().level!==null?power().title:''].filter(Boolean).join('   ·   ');
  function accept(o){
    if(!o || typeof o!=='object')return;
    system=o;
    if(current && current.root.parentNode===current.client) current.sync();
  }
  function mount(client,id='panel'){
    if(!Object.hasOwnProperty.call(names,id))id='panel';
    if(current && current.client===client){
      // A shell redraw may temporarily detach the client contents.
      if(current.root.parentNode!==client){
        client.replaceChildren(current.root);
        accept(state.system);
      }else current.go(id);
      return;
    }
    if(state.system)system=state.system;
    const root=node('section','cp'), nav=node('div','cp-nav'), body=node('div','cp-body');
    const history=id==='panel'?['panel']:['panel',id];
    let index=history.length-1, bindings=[], query='';
    const back=button('←',()=>travel(-1),'cp-orb','Back');
    const forward=button('→',()=>travel(1),'cp-orb','Forward');
    const crumb=button('',()=>go('panel'),'cp-home','Control Panel Home');
    crumb.append(pic('settings'),node('span','','Control Panel'));
    const here=node('span','cp-current');
    const refresh=button('↻',read,'cp-refresh','Refresh device status');
    const input=node('input','cp-search');
    input.type='search'; input.placeholder='Search Control Panel';
    input.setAttribute('aria-label',input.placeholder);
    input.autocomplete='off';
    nav.append(back,forward,box('div','cp-path',crumb,here,refresh),input);
    root.append(nav,body);
    client.replaceChildren(root);
    function sync(){for(const fn of bindings)fn(system);}
    function bind(fn){bindings.push(fn);}
    function dynamic(fn,cls=''){
      const n=node('span',cls);
      if(fn===device||fn===batteryLine)n.dataset.power=fn===device?'device':'level';
      bind(s=>n.textContent=fn(s));return n;
    }
    function go(key){
      if(!Object.hasOwnProperty.call(names,key)){open(key);return;}
      if(key!==history[index]){history.splice(index+1);history.push(key);index++;}
      input.value=query='';render();read();
    }
    function travel(delta){
      if(index+delta<0 || index+delta>=history.length)return;
      index+=delta;
      input.value=query='';render();read();
    }
    function link(key,caption,cls='cp-link'){
      return button(caption||names[key],()=>go(key),cls);
    }
    function text(t){return node('p','cp-note',t);}
    function heading(t){return node('h3','cp-section',t);}
    function fact(label,fn){
      return box('div','cp-fact',node('span','',label),dynamic(fn));
    }
    function art(key){
      const macIcon=window.macShell?.settingArt(key);if(macIcon)return macIcon;
      if(key==='bluetooth'){
        const i=node('i','cp-bluetooth');i.setAttribute('aria-hidden','true');return i;
      }
      return pic(kinds[key]||key);
    }
    function action(key,icon,label,description){
      const b=link(key,label,'cp-action');
      b.replaceChildren(art(icon),box('span','',node('strong','',label),node('small','',description)));
      return b;
    }
    function categories(){
      const items=[
        ['storage','System and storage',s=>s.storageTotal?bytes(s.storageFree)+' available':'Device information',
          ['computer','Browse drives and folders'],'memory ram android battery capacity files disk device'],
        ['wifi','Network and devices',s=>'Wi-Fi   ·   '+(labels[s.wifi]||labels.unknown),
          ['bluetooth',s=>'Bluetooth   ·   '+(labels[s.bluetooth]||labels.unknown)],'internet wireless wi-fi bluetooth connections'],
        ['volume','Sound',s=>'Media volume   ·   '+level(s),
          ['volume','Adjust the volume'],'audio speaker mute hardware'],
        ['display','Display',s=>'Brightness   ·   '+brightness(s),
          ['display','Change brightness settings'],'screen auto permission light monitor'],
        ['personal','Desktop & Appearance',()=>window.winClassic?.options.find(([k])=>k===winClassic.current())?.[1]||(state.skin==='meadow'?'Windows XP · Luna':'Windows 7 · Aero'),
          ['wallpaper','Wallpaper'],'personalize theme desktop wallpaper background live video colors'],
        ['settings','WinDeck settings',()=>[state.box?'Box64':'FEX',state.profile].filter(Boolean).join(' · '),
          ['tests','Graphics and performance'],'profile graphics engine driver diagnostics library licenses']
      ];
      const view=button(small?'Small icons ▾':'Category ▾',()=>{small=!small;render();},'cp-link cp-view','Change view');
      const head=box('div','cp-heading',node('h2','',query?'Search results':'Adjust your settings'),
          box('div','cp-mode',node('span','','View by'),view));
      const grid=node('div','cp-grid'+(small?' cp-small':''));
      for(const [key,label,detail,[other,sub],tags] of items){
        if(query && !query.split(/\s+/).every(part=>(label+' '+tags+' '+detail(system)+' '+(typeof sub==='string'?sub:sub(system))).toLowerCase().includes(part)))continue;
        const main=link(key,label,'cp-main');
        main.replaceChildren(art(key==='personal'?'wallpaper':key),
            box('span','',node('strong','',label),dynamic(detail)));
        const second=link(other,'','cp-link cp-sub');
        if(typeof sub==='string')second.textContent=sub;
        else second.replaceChildren(dynamic(sub));
        grid.append(box('div','cp-category',main,second));
      }
      if(!grid.childElementCount)grid.append(text('No settings match your search.'));
      body.append(box('div','cp-overview',head,grid),box('footer','cp-footer',pic('computer'),dynamic(device)));
    }
    function slider(key,title){
      const audio=key==='volume', track=node('input','cp-range'), value=node('output');
      track.type='range';track.step='1';track.setAttribute('aria-label',title);
      let editing=false, stamp=0, sent;
      function preview(n){
        const ratio=(n-Number(track.min))/Math.max(1,Number(track.max)-Number(track.min));
        track.style.setProperty('--cp-fill',Math.max(0,Math.min(100,ratio*100))+'%');
        value.textContent=audio?n+' / '+track.max:n+'%';
        track.setAttribute('aria-valuetext',value.textContent);
      }
      track.oninput=()=>{
        editing=true;const n=Number(track.value);preview(n);
        if(Date.now()-stamp>100){write(key,n);stamp=Date.now();sent=n;}
      };
      track.onchange=()=>{
        const n=Number(track.value);
        editing=false;
        if(audio)window.deskCues?.volume(n);
        if(sent!==n)write(key,n);
        sent=undefined;read();
      };
      track.onpointercancel=()=>{editing=false;sent=undefined;read();};
      track.onblur=()=>{if(editing)track.onchange();};
      bind(s=>{
        if(editing)return;
        track.min=audio?(s.volumeMin||0):1;
        track.max=audio?Math.max(1,s.volumeMax||0):100;
        track.disabled=audio?(s.volumeFixed!==false||!(s.volumeMax>s.volumeMin)):!s.brightnessScope;
        track.value=known(s[key])?s[key]:50;
        preview(Number(track.value));
        if(audio && !(s.volumeMax>s.volumeMin))value.textContent='Unavailable';
        if(!audio && !known(s[key]))value.textContent='Default';
      });
      const endpoints=audio?['Quiet','Loud']:['Dim','Bright'];
      return box('div','cp-slider',box('div','cp-between',node('span','',title),value),track,
        box('div','cp-between cp-scale',...endpoints.map(t=>node('span','',t))));
    }
    function sound(p){
      const mute=button('Mute',()=>write('volume',system.volume===0?
        Math.min(system.volumeMax,unmuted||1):0),'cp-command');
      bind(s=>{
        if(s.volume>0)unmuted=s.volume;
        mute.textContent=s.volume===0?'Unmute':'Mute';
        mute.disabled=!!s.volumeFixed||s.volumeMin!==0||!(s.volumeMax>0);
      });
      const scheme=node('select'),sample=node('select'),level=node('input'),label=node('span'),source=node('small');
      scheme.setAttribute('aria-label','Sound scheme');sample.setAttribute('aria-label','Program event');
      for(const [id,name] of [['auto','Theme + personal sounds'],['builtin','Theme sounds'],['off','No sounds']]){
        const opt=node('option','',name);opt.value=id;scheme.append(opt)
      }
      for(const [id,name] of deskCues.events){
        const text=window.macShell?.active()?name:name.replace('Trash','Recycle Bin');
        const opt=node('option','',text);opt.value=id;sample.append(opt)
      }
      sample.value='notify';
      const fast=node('input');
      fast.type='checkbox';
      fast.onchange=()=>call('wineAudioFast',fast.checked?'1':'0');
      const fastRow=box('label','wd-extra-cues',fast,node('span','','Low-latency audio for Windows apps (experimental)'));
      const fastInfo=node('p','cp-note','Uses 48 kHz when supported. Close all Windows apps and reopen them to apply. Turn this off if sound breaks up.');
      const extras=node('input');
      extras.type='checkbox';
      extras.onchange=()=>call('eventSound',extras.checked?'extras-on':'extras-off');
      const check=box('label','wd-extra-cues',extras,node('span','','Extra window and menu sounds'));
      const test=button('Test',()=>call('testCue',sample.value),'cp-command');
      scheme.onchange=()=>call('eventSound',scheme.value);
      level.type='range';level.min=0;level.max=100;level.setAttribute('aria-label','Event sound level');
      level.oninput=()=>label.textContent=level.value+'%';
      level.onchange=()=>call('eventSound',level.value);
      bind(()=>{
        scheme.value=state.soundScheme||'auto';
        if(document.activeElement!==level){level.value=state.soundLevel??65;label.textContent=level.value+'%'}
        fast.checked=!!state.wineAudioFast;
        extras.checked=!!state.soundExtras;
        extras.disabled=level.disabled=scheme.value==='off';
        test.disabled=sample.disabled=level.disabled||Number(level.value)===0;
        const profile=deskCues.profile();
        source.textContent=scheme.value==='off'||Number(level.value)===0?'Desktop events are silent.':
          profile+(state.soundPersonal?' · Music / WinDeck Sounds':' · Built-in sounds');
      });
      p.append(slider('volume','Media volume'),mute,heading('Program events'),
        box('div','wd-cues',scheme,level,label,source),box('div','wd-cues',sample,test),check,
        heading('Windows playback'),fastRow,fastInfo,heading('Media volume'),
        dynamic(s=>s.volumeFixed?'This device controls the output volume.':
          'Changes affect apps and games using Android media audio.','cp-note'));
    }
    function display(p){
      const reset=button('Use device brightness',()=>write('brightnessReset',true),'cp-command');
      const grant=button('Allow system brightness changes',()=>call('grantBrightness'),'cp-command');
      const auto=node('input');auto.type='checkbox';
      auto.onchange=()=>write('autoBrightness',auto.checked);
      const autoRow=box('label','cp-check',auto,node('span','','Use automatic brightness'));
      bind(s=>{
        auto.checked=!!s.autoBrightness;
        auto.disabled=!s.canWriteSettings;
        autoRow.hidden=!s.autoBrightnessAvailable;
        reset.hidden=!s.windowOverride;
        grant.hidden=s.canWriteSettings!==false;
      });
      const size=node('select');size.setAttribute('aria-label','Windows text and dialog size');
      for(const [v,label] of [[0,'Automatic'],[96,'100% · 96 DPI'],[120,'125% · 120 DPI'],[144,'150% · 144 DPI'],[168,'175% · 168 DPI'],[192,'200% · 192 DPI']]){
        const entry=node('option','',label);entry.value=String(v);size.append(entry)
      }
      size.value=String(state.wineDpi||0);
      size.onchange=()=>{state.wineDpi=Number(size.value);call('wineDpi',size.value)};
      p.append(heading('Windows text and dialogs'),box('label','wd-cues',node('span','','Text size'),size),
        node('p','cp-note','Takes effect the next time Windows programs start. Some classic games use fixed-size artwork.'));
      p.append(action('wallpaper','wallpaper','Wallpaper','Choose a picture, video, color or time of day'),slider('brightness','Screen brightness'),reset,
        heading('Brightness settings'),autoRow,
        dynamic(s=>{
          if(!s.brightnessScope)return 'Reading device settings…';
          if(s.brightnessScope==='system')return 'The slider changes brightness for the entire device.';
          if(!s.canWriteSettings)return 'The slider changes only this WinDeck window. Android permission is required to change device settings.';
          if(s.autoBrightness)return 'Automatic brightness is on. The slider overrides brightness only in this window.';
          return 'Only window brightness is available on this device.';
        },'cp-note'),grant);
    }
    function capacity(title,total,free){
      const fill=node('span'), bar=box('div','cp-meter',fill);
      bind(s=>{
        const ratio=s[total] && known(s[free])?Math.min(1,Math.max(0,1-s[free]/s[total])):0;
        fill.style.width=100*ratio+'%';
        fill.classList.toggle('cp-low',ratio>.9 && total==='storageTotal');
      });
      return box('div','cp-drive',heading(title),bar,dynamic(s=>s[total] && known(s[free])?
        bytes(s[free])+' available of '+bytes(s[total]):'Unavailable','cp-note'));
    }
    function storage(p){
      p.append(fact('Device',s=>s.device||state.model||'Unavailable'),
        fact('Android',s=>[s.android||state.android,s.sdk?'API '+s.sdk:''].filter(Boolean).join(' · ')),
        fact('Battery',batteryLine),
        capacity('Internal storage','storageTotal','storageFree'),capacity('Memory','ramTotal','ramFree'),
        link('computer','Browse drives and folders'));
    }
    function network(p,id){
      const wifi=id==='wifi', route=wifi?'bluetooth':'wifi';
      p.append(box('div','cp-connection',art(id),box('div','',node('strong','',names[id]),
        dynamic(s=>labels[s[id]]||labels.unknown,'cp-status'))),
        heading('Connection details'),fact('Active network',s=>labels[s.network]||labels.unknown),
        fact(names[route],s=>labels[s[route]]||labels.unknown),
        dynamic(s=>{
          if(!s[id]||s[id]==='unknown')return 'Android is not reporting the '+names[id]+' status.';
          if(wifi)return 'Use Android Wi-Fi settings to join a network or change your connection.';
          return 'Use Android Bluetooth settings to pair or disconnect a device.';
        },'cp-note'),button('Refresh status',read,'cp-command'));
    }
    function settings(p){
      p.append(dynamic(device,'cp-note'),heading('Windows workspace'),
        action('profile','monitor','Performance profile',state.profile||'Select a graphics profile'),
        action('tests','test','Graphics and diagnostics','Test Direct3D and manage graphics drivers'),
        action('configure','settings','Workspace options','Configure the Windows environment'));
      if(state.old)p.append(action('engine','app','Change engine',state.box?'Box64':'FEX'));
      p.append(heading('Desktop and programs'),
        action('personal','wallpaper','Personalization','Themes and wallpaper'),
        action('wallpaper','wallpaper','Wallpaper','Desktop pictures and videos'),
        action('native','start','Classic WinDeck library','Manage your programs'),
        action('license','help','Credits','Software licenses'));
    }
    function render(){
      bindings=[];
      const id=query?'panel':history[index];
      back.disabled=index===0;forward.disabled=index===history.length-1;
      here.textContent=query?'Search results':id==='panel'?'':names[id];
      body.replaceChildren();body.scrollTop=0;
      if(id==='panel')categories();
      else{
        const aside=node('aside','cp-side'), p=node('section','cp-detail');
        aside.append(link('panel',window.win11?.active()?'Settings Home':'Control Panel Home','cp-link cp-top'));
        for(const key of ['volume','display','wifi','bluetooth','storage','settings']){
          const b=link(key);
          if(key===id)b.setAttribute('aria-current','page');
          aside.append(b);
        }
        p.append(node('h2','',names[id]));
        if(id==='volume')sound(p);
        else if(id==='display')display(p);
        else if(id==='storage')storage(p);
        else if(id==='wifi'||id==='bluetooth')network(p,id);
        else settings(p);
        body.append(box('div','cp-layout',aside,p));
      }
      root.querySelector('.mac-settings-side')?.remove();
      const mac=window.macShell?.active();
      const name=mac?'System Settings':window.win11?.active()?'Settings':'Control Panel';
      if(window.win11?.active()||crumb.title==='Settings Home'){
        crumb.title=window.win11?.active()?'Settings Home':'Control Panel Home';crumb.setAttribute('aria-label',crumb.title)
      }
      crumb.querySelector('span').textContent=name;input.placeholder='Search '+name;input.setAttribute('aria-label',input.placeholder);
      if(mac)macShell.settings(root,go,id);
      window.win11?.sidebar(root,go,id);
      sync();
    }
    input.oninput=()=>{query=input.value.trim().toLowerCase();render();};
    input.onkeydown=e=>{
      if(e.key==='Enter'){body.querySelector('.cp-main')?.click();input.blur();}
      if(e.key==='Escape'){input.value=query='';render();input.blur();}
      e.stopPropagation();
    };
    current={client,root,sync,go,render};
    render();read();
  }
  function powerChanged(){
    if(!current?.root.isConnected)return;
    for(const el of current.root.querySelectorAll('[data-power]'))
      el.textContent=el.dataset.power==='device'?device(system):batteryLine()
  }
  return {mount,power,powerChanged,update:accept,restyle:()=>{if(current?.root.isConnected)current.render()},sounds:()=>current?.sync()};
})();
