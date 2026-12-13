-- Explicit runtime selected by the unchanged Alpine binary's LITE_XL_RUNTIME.
-- Use stock core, Doc, renderer, SDL keyboard/text/pointer and software window.
local bridge=assert(package.loadlib(EXEDIR.."/lib/wdbridge.so","luaopen_wdbridge"))()
package.path=DATADIR.."/?/init.lua;"..DATADIR.."/?.lua"
package.cpath=""
package.searchers={package.searchers[1],package.searchers[2]}
package.loadlib=nil
system.load_native_plugin,system.exec=nil,nil
os.execute,os.remove,os.rename,io.popen=nil,nil,nil,nil
loadfile,dofile=nil,function() error("Disabled profile file") end
local open=io.open
io.open=function(name,mode)
  if (name=="Document.txt" and mode=="rb") or (name=="Output.txt" and (mode=="wb" or mode=="rb")) then
    return open(name,mode)
  end
  return nil,"Unavailable"
end
local core=require "core"
local config=require "core.config"
local style=require "core.style"
local function withFallbacks(primary)
  local fonts={primary}
  local function add(path)
    local ok,font=pcall(renderer.font.load,path,15*SCALE,{antialiasing="grayscale",hinting="slight"})
    if ok and font then fonts[#fonts+1]=font end
  end
  local cjk="/system/fonts/NotoSansCJK-Regular.ttc"
  if system.get_file_info(cjk) then add(cjk) end
  add(DATADIR.."/fonts/NotoEmoji.ttf")
  return #fonts>1 and renderer.font.group(fonts) or primary
end
style.code_font=withFallbacks(style.code_font)
style.font=withFallbacks(style.font)

-- Change the display only. Opening and saving always use the two fixed slots.
local caption="Untitled"
local tabPadding=style.padding.x+style.icon_font:get_width("C")+style.divider_size*2+6
local function label(text)
  if #text>0 and #text<=512 and utf8.len(text) and not text:find("[%z\1-\31\127/\\]") then
    caption=text
    style.tab_width=math.max(170,math.min(480,style.font:get_width(text.."*")+tabPadding))
  end
end
local search=require "core.doc.search"
local translate=require "core.doc.translate"
config.transitions=false
config.message_timeout=0
local time=0
-- Give each complete Android commit its own Lite XL undo transaction.
system.get_time=function() return time end
config.borderless=false
config.disable_blink=true
config.max_undos=192
config.undo_merge_timeout=0.3
config.tab_close_button=false
system.window_has_focus=function() return true end
function core.load_user_directory() return true end
function core.load_project_module() return true end
function core.load_plugins()
  return true,{userdir={plugins={}},datadir={plugins={}}}
end
function core.add_project_directory(name)
  core.project_directories={{name=name,files={},files_limit=false}}
end
local doc,view,command,good,staged,clip
local pressed=false
local function content() return table.concat(doc.lines) end
-- SDL2 limits individual text events to 31 bytes. Reassemble the exact UTF-8
-- packets before the original core handler so a 4 KiB paste remains undoable.
local batch
local dispatch=core.on_event
function core.on_event(kind,...)
  if kind=="textinput" and batch then
    local piece=...
    batch.parts[#batch.parts+1]=piece
    batch.received=batch.received+#piece
    if batch.received<#batch.expected then return false end
    local joined=table.concat(batch.parts)
    assert(joined==batch.expected)
    batch=nil
    return dispatch(kind,joined)
  end
  return dispatch(kind,...)
end
-- For long lines use the same delimiter list as core.doc.translate.
-- The distribution's byte-wise Doc:position_offset loop becomes expensive
-- for minified lines. The separators here are ASCII and include LF.
local delimiters="["..config.non_word_chars:gsub("([%%%]%^%-])","%%%1").."]"
local start_word,end_word=translate.start_of_word,translate.end_of_word
function translate.start_of_word(d,l,c)
  local line=d.lines[l]
  if #line<=1024 then return start_word(d,l,c) end
  local n=line:sub(1,c-1):reverse():find(delimiters)
  return l,n and c+1-n or 1
end
function translate.end_of_word(d,l,c)
  local line=d.lines[l]
  if #line<=1024 then return end_word(d,l,c) end
  return l,line:find(delimiters,c) or #line
end
-- The fixed .txt slot has a single plain-text font, without syntax plugins.
-- Let its stock native font method measure a whole prefix on long lines.
local function wide_metrics()
  local original=view.get_col_x_offset
  local prev,at,pixels
  function view:get_col_x_offset(l,c)
    local line=doc.lines[l]
    if not line or #line<=1024 or c<=1 then return original(self,l,c) end
    if line~=prev or c~=at then
      local font=self:get_font()
      local _,tabs=doc:get_indent_info()
      font:set_tab_size(tabs)
      prev,at,pixels=line,c,font:get_width(line:sub(1,c-1))
    end
    return pixels
  end
end
local measured,width
local function limit_x()
  local all=content()
  if measured~=all then
    measured=all
    local font=view:get_font()
    local _,size=doc:get_indent_info()
    font:set_tab_size(size)
    width=0
    for _,line in ipairs(doc.lines) do
      width=math.max(width,font:get_width(line:sub(1,-2)))
    end
  end
  return math.max(0,width+view:get_gutter_width()+style.padding.x*2-view.size.x)
end
local function read(filename)
  local f=assert(io.open(filename,"rb"))
  local raw=f:read(32770)
  f:close()
  assert(raw and #raw<=32769 and raw:sub(-1)=="\n" and utf8.len(raw))
  assert(not raw:find("[%z\1-\8\11-\31\127]"))
  return raw
end
local function init()
  local original=read("Document.txt")
  core.init()
  command=require "core.command"
  view=core.active_view
  doc=assert(view.doc)
  assert(#core.docs==1 and doc.filename=="Document.txt" and not doc.new_file)
  assert(content()==original and #doc.lines<=2048)
  wide_metrics()
  good=original
  local proc=rawget(_G,"process")
  if type(proc)=="table" then proc.start=nil end
  function doc:is_dirty() return content()~=good end
  function doc:get_name() return caption end
  function view:get_filename() return self:get_name() end
  -- Stock 2.1 truncates by byte. Fit the caption on UTF-8 boundaries before
  -- handing it to the tab painter. The status bar keeps the full basename.
  function view:get_name()
    local suffix=doc:is_dirty() and "*" or ""
    local title=caption..suffix
    local width=math.max(48,math.min(style.tab_width,self.size.x)-tabPadding)
    local font=style.font
    if font:get_width(title)<=width then return title end
    local tail=caption:match("(%.[%w]+)$") or ""
    if #tail>8 then tail="" end
    local rest="…"..tail..suffix
    if font:get_width(rest)>width then rest="…"..suffix end
    local prefix=""
    for _,cp in utf8.codes(caption:sub(1,#caption-#tail)) do
      local next=prefix..utf8.char(cp)
      if font:get_width(next..rest)>width then break end
      prefix=next
    end
    return prefix..rest
  end
end
local function save()
  local name,path=doc.filename,doc.abs_filename
  local written=pcall(function()
    doc:save("Output.txt",core.project_absolute_path("Output.txt"))
    assert(read("Output.txt")==content())
  end)
  doc:set_filename(name,path)
  return written
end
local function update()
  core.redraw=true
  core.step()
end
local function floor(n) return math.floor(n+0.5) end
local function reply(code)
  local l,c=doc:get_selection()
  local x,y=view:get_line_screen_position(l,c)
  local flags=(doc:is_dirty() and 1 or 0)+(doc:has_selection() and 8 or 0)
      +(doc.undo_stack[doc.undo_stack.idx-1] and 2 or 0)
      +(doc.redo_stack[doc.redo_stack.idx-1] and 4 or 0)
  bridge.context(content(),doc:get_selection())
  local top=floor(view.position.y)
  bridge.frame(code,flags,l,c,#content()-1,floor(x),floor(y),floor(view:get_line_height()),
               top,top+floor(view.size.y),clip,#doc.lines,floor(collectgarbage("count")*1024))
end
local moves={"previous-char","next-char","previous-line","next-line","start-of-line","end-of-line",
             "start-of-doc","end-of-doc","previous-page","next-page"}
local function erase(a,b)
  if doc:has_selection() then doc:delete_to();return end
  local back=a==11 or a==16
  local step=back and translate.previous_char or translate.next_char
  local l,c=doc:get_selection()
  local ll,cc=l,c
  local count=math.max(1,math.min(48,b))
  while count>0 do
    local ln,cn=step(doc,ll,cc)
    if ln==ll and cn==cc then break end
    local lead=doc:get_char(back and ln or ll,back and cn or cc):byte()
    count=count-((a>=16 and lead and lead>=240) and 2 or 1)
    ll,cc=ln,cn
  end
  if l~=ll or c~=cc then doc:delete_to(function() return ll,cc end) end
end
local function trim(stack)
  local i=stack.idx-97
  local boundary=stack[i] and stack[i].time
  if not boundary then return end
  while stack[i+1] and stack[i+1].time==boundary and i+1<stack.idx do i=i+1 end
  while stack[i] do stack[i]=nil;i=i-1 end
end
local function insert(text)
  if not utf8.len(text) then return 8 end
  local l,c,ll,cc=doc:get_selection(true)
  local removed=doc:get_text(l,c,ll,cc)
  local _,nl=text:gsub("\n","")
  if #content()-1-#removed+#text>32768 or #doc.lines-(ll-l)+nl>2048 then return 1 end
  if #text>31 then batch={expected=text,parts={},received=0} end
  bridge.input(text)
  return 0
end
local function action(op,a,b,text)
  if staged then
    assert(op==7)
    if a==1 then good=content();label(text) end
    staged=false
    return a==1 and 5 or 6
  end
  if op==1 then
    label(text)
    bridge.size(a,b)
    update()
  elseif op==2 or op==11 or op==18 or op==19 or op==20 then
    local p,s=view.position,view.size
    if op==19 or op==20 then
      if not pressed then return 0 end
      a=math.max(p.x,math.min(p.x+s.x-1,a))
      b=math.max(p.y,math.min(p.y+s.y-1,b))
    elseif a<p.x or a>=p.x+s.x or b<p.y or b>=p.y+s.y then
      return 0
    end
    bridge.pointer(op,floor(a),floor(b))
    pressed=op==18 or op==19
  elseif op==3 or op==17 then
    if op==17 then text="\n" end
    return insert(text)
  elseif op==4 then doc:undo()
  elseif op==5 then doc:redo()
  elseif op==6 then
    staged=save()
    return staged and 4 or 3
  elseif op==9 then command.perform("doc:backspace")
  elseif op==10 then
    view.scroll.to.y=math.max(0, math.min(view.scroll.to.y+a,view:get_line_height()*(#doc.lines-1)))
    if b~=0 then view.scroll.to.x=math.max(0,math.min(view.scroll.to.x+b,limit_x())) end
  elseif op==12 then command.perform("doc:select-all")
  elseif op>=13 and op<=16 then command.perform("doc:move-to-"..moves[op-12])
  elseif op==22 then
    if moves[a] then command.perform("doc:"..(b==1 and "select-to-" or "move-to-")..moves[a])
    elseif a==11 or a==12 or a==16 or a==17 then erase(a,b)
    elseif a==13 then return insert("\n")
    elseif a==14 then return insert("\t")
    elseif a==15 then local l,c=doc:get_selection();doc:set_selection(l,c)
    else return 8 end
  elseif op==23 or op==24 then
    if not doc:has_selection() then return 8 end
    clip=doc:get_text(doc:get_selection(true))
    if #clip==0 then return 8 end
    if op==24 then doc:delete_to() end
    return 7
  elseif op==25 then
    if text:find("\n",1,true) or not utf8.len(text) then return 8 end
    local _,_,line,col=doc:get_selection(true)
    local l,c,ll,cc=search.find(doc,line,col,text,{wrap=true,no_case=true,pattern=false})
    if not l then return 2 end
    doc:set_selection(ll,cc,l,c)
  elseif op==26 then
    local l,c,ll,cc=bridge.seek(content(),a,b)
    if not l then return 8 end
    doc:set_selection(l,c,ll,cc)
  elseif op~=21 then return 8 end
  return 0
end
local function run()
  while true do
    local op,a,b,text=bridge.receive()
    clip=""
    time=time+1
    if op==8 then reply(9);return end
    local code=action(op,a,b,text)
    -- The host consumes STAGED internally. Keep the last published pixels
    -- unchanged until ACK, including the dirty marker on a rejected save.
    if op~=6 then update() end
    assert(not batch)
    trim(doc.undo_stack)
    trim(doc.redo_stack)
    assert(core.active_view==view and view.doc==doc)
    reply(code)
  end
end
return {init=init,run=run,on_error=function() end}
