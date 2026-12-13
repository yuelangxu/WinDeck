/* InputConnection metadata for the approved 32 KiB UTF-8 document.
 * Android offsets count UTF-16 units. Lite XL uses 1-based byte columns. */
struct ime_context {
    uint32_t anchor,caret,left,right,marked,extra,lines,heap;
    unsigned char text[576];
};
static struct ime_context state;
_Static_assert(offsetof(struct ime_context,text)==32,"header");
struct span {const unsigned char *begin,*end;};
struct point {int line,col,index;const unsigned char *ptr;};
static struct span doc(lua_State *L){
    size_t n;
    const unsigned char *s=(const unsigned char*)luaL_checklstring(L,1,&n);
    if(!n || n>32769 || s[n-1]!='\n')luaL_error(L,"document bounds");
    return (struct span){s,s+n-1};
}
static int seek(struct span s,struct point *p,int by_index){
    int line=1,col=1,index=0;
    const unsigned char *ptr=s.begin;
    for(;;) {
        if(by_index ? index==p->index : (line==p->line && col==p->col)) {
            *p=(struct point){line,col,index,ptr};
            return 1;
        }
        if(ptr>=s.end || (by_index && index>p->index))return 0;
        unsigned char lead=*ptr;
        int n=lead<128?1:lead<194?0:lead<224?2:lead<240?3:lead<=244?4:0;
        if(!n || s.end-ptr<n)return 0;
        for(int j=1;j<n;j++)if((ptr[j]&192)!=128)return 0;
        ptr+=n;
        if(lead=='\n'){line++;col=1;}else col+=n;
        index+=n==4?2:1;
    }
}
static int ime_seek(lua_State *L){
    struct span s=doc(L);
    struct point a={.index=(int)luaL_checkinteger(L,2)};
    struct point b={.index=(int)luaL_checkinteger(L,3)};
    if(!seek(s,&a,1) || !seek(s,&b,1))return 0;
    lua_pushinteger(L,b.line);lua_pushinteger(L,b.col);
    lua_pushinteger(L,a.line);lua_pushinteger(L,a.col);
    return 4;
}
static int ime_snapshot(lua_State *L){
    struct span s=doc(L);
    struct point b={.line=(int)luaL_checkinteger(L,2),.col=(int)luaL_checkinteger(L,3)};
    struct point a={.line=(int)luaL_checkinteger(L,4),.col=(int)luaL_checkinteger(L,5)};
    if(!seek(s,&a,0) || !seek(s,&b,0))return luaL_error(L,"invalid caret");
    const unsigned char *first=a.ptr<b.ptr?a.ptr:b.ptr,*last=a.ptr>b.ptr?a.ptr:b.ptr;
    const unsigned char *left=first-s.begin>192?first-192:s.begin;
    const unsigned char *right=s.end-last>192?last+192:s.end;
    while(left<first && (*left&192)==128)left++;
    while(right>last && (*right&192)==128)right--;
    state.anchor=a.index;state.caret=b.index;state.left=first-left;state.right=right-last;
    state.marked=last-first<=192?(uint32_t)(last-first):0;
    memcpy(state.text,left,state.left);
    memcpy(state.text+state.left,last,state.right);
    memcpy(state.text+state.left+state.right,first,state.marked);
    return 0;
}
