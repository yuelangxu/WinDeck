'use strict';
// Presentation of the desktop's catalog. Themes can change this view without
// changing launch registration or file associations.
// Artwork is a catalog hint only. File opening always goes through the host's current openPlan.
const programShelf=(()=>{
 const installed=new Map(),byPath=new Map();
 const artwork=new Map([
   ['Basic','calc'],['Tip','receipt'],['Tip (WinDeck)','receipt'],['Temperature','thermometer'],['Pressure','monitor'],
   ['HydrateMate','hydration'],['PixelDesk','paint'],['Rating','rating'],['Meter','meter'],['Track','meter'],
   ['linuxink','paint'],['linuxbreakout','games'],['linuxlite','notepad'],['linuxxl','notepad'],
   ['linuxapps','run'],['linuxtouch','run'],['TabKit.app','documents'],['PocketNotes.app','notepad'],
   ['TableDesk.app','tables'],['QueryDesk.app','search'],['Tally.app','test'],['pace','timer']
 ]);
 const picture=(key,fallback='app')=>artwork.get(key)||fallback;
 window.desktopArt={picture,file:path=>byPath.get(path)};
 let filter='All';
 for(const [id,title,platform,key,path] of (typeof Desk.programs==='function'?JSON.parse(Desk.programs()):[])){
    const entry='program:'+id,icon=picture(key);
    installed.set(entry,{title,platform,key,path});
    byPath.set(path,icon);
    register(entry,title,icon,platform+' application');
 }
 function launch(id){
    const p=installed.get(id);if(!p)return;
    switch(p.platform){
      case 'Linux':open(p.key);break;
      case 'macOS':compatibilityLab.openProgram(p.key);break;
      case 'iOS':call('ios',JSON.stringify({action:'sample',name:p.key,document:''}));break
    }
 }
 function mount(client,names){
    const strip=ribbon(['store','downloads','jobs']);
    strip.append(button('Program folders',workspace.programFolders),button('Add to Programs…',workspace.catalogLink));
    const tabs=node('div','wd-platforms'),body=node('div','wd-platform-list');
    const groups=new Map([['Android',['android','androidspace','googleplay',...workspace.androidKeys().filter(k=>k.startsWith('apk:local.windeck.'))]],
      ['iOS',[]],['Linux',['linux']],['macOS',[]],['Windows',[...names,'notepad','winefile','fifteen','mines','taskmgr','winecfg','tests']]]);
    for(const [key,p] of installed)groups.get(p.platform)?.push(key);
    if(!installed.size)groups.get('Linux').push('linuxapps','linuxlite','linuxxl','linuxtouch','linuxink','linuxbreakout');
    const labels=['All',...groups.keys()];
    function update(){
       for(const el of tabs.children)el.setAttribute('aria-pressed',String(el.textContent===filter));
       const set=new Set(filter==='All'?[...groups.values()].flat().concat(['lab']):groups.get(filter));
       const ids=[...set].sort((a,b)=>look(a).name.localeCompare(look(b).name,'en',{sensitivity:'base'}));
       body.replaceChildren(items(ids))
    }
    for(const label of labels)tabs.append(button(label,()=>{filter=label;update()}));
    client.append(strip,tabs,body);update()
 }
 return {mount,open:launch,get:id=>installed.get(id)};
})();

